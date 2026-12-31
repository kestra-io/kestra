package io.kestra.core.runners.pebble.filters;

import java.time.Instant;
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
            return String.valueOf(toEpochNano(date.toEpochSecond(), date.getNano()));
        } catch (ArithmeticException e) {
            throw new PebbleException(
                e,
                "The date '%s' cannot be represented as a nanosecond timestamp, which only covers dates from %s to %s.".formatted(
                    input, Instant.ofEpochSecond(0, Long.MIN_VALUE), Instant.ofEpochSecond(0, Long.MAX_VALUE)
                ),
                lineNumber,
                self.getName()
            );
        }
    }

    // Exact arithmetic, as in Instant.toEpochMilli(): a negative second with a positive nano part is shifted by one
    // second so that the lowest representable instant does not overflow.
    private static long toEpochNano(long seconds, int nanos) {
        if (seconds < 0 && nanos > 0) {
            return Math.addExact(Math.multiplyExact(seconds + 1, NANOS_PER_SECOND), nanos - NANOS_PER_SECOND);
        }
        return Math.addExact(Math.multiplyExact(seconds, NANOS_PER_SECOND), nanos);
    }
}
