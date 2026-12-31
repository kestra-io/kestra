package io.kestra.core.runners.pebble.filters;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import io.kestra.core.runners.pebble.AbstractDate;

import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.extension.Filter;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;

public class TimestampNanoFilter extends AbstractDate implements Filter {
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    @Override
    public List<String> getArgumentNames() {
        return List.of("timeZone", "existingFormat");
    }

    @Override
    public Object apply(Object input, Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) throws PebbleException {
        if (input == null) {
            return null;
        }

        final String timeZone = (String) args.get("timeZone");
        final String existingFormat = (String) args.get("existingFormat");

        ZoneId zoneId = zoneId(timeZone);
        ZonedDateTime date = convert(input, zoneId, existingFormat);

        try {
            return String.valueOf(toEpochNano(date));
        } catch (ArithmeticException e) {
            throw new PebbleException(
                e,
                "Cannot convert '%s' to nanoseconds: value is outside the signed 64-bit integer range.".formatted(date),
                lineNumber,
                self.getName()
            );
        }
    }

    private static long toEpochNano(ZonedDateTime date) {
        long seconds = date.toEpochSecond();
        int nanos = date.getNano();
        if (seconds < 0 && nanos > 0) {
            return Math.addExact(Math.multiplyExact(seconds + 1, NANOS_PER_SECOND), nanos - NANOS_PER_SECOND);
        }
        return Math.addExact(Math.multiplyExact(seconds, NANOS_PER_SECOND), nanos);
    }
}
