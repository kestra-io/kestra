package io.kestra.core.models.triggers.multipleflows;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

import org.apache.commons.lang3.tuple.Pair;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.triggers.TimeWindow;

import static io.kestra.core.models.triggers.TimeWindow.Type.DURATION_WINDOW;

public interface MultipleConditionStorageInterface {
    Optional<MultipleConditionWindow> get(FlowId flow, String conditionId);

    List<MultipleConditionWindow> expired(String tenantId);

    /**
     * Locks the windows of the given multiple conditions inside a transaction, creating the missing ones, then calls the consumer.
     * The consumer must use the storage it receives, which is bound to the transaction, instead of this one.
     * Concurrent calls for the same multiple conditions are serialized.
     * <p>
     * The default implementation is not transactional, it is only safe for storages whose evaluations are already serialized (like the Kafka one).
     */
    default Execution process(FlowId flow, List<MultipleCondition> multipleConditions, Map<String, Object> outputs, BiFunction<MultipleConditionStorageInterface, List<MultipleConditionWindow>, Execution> consumer) {
        List<MultipleConditionWindow> windows = multipleConditions.stream()
            .sorted(Comparator.comparing(MultipleCondition::getId))
            .map(multipleCondition -> getOrCreate(flow, multipleCondition, outputs))
            .toList();
        return consumer.apply(this, windows);
    }

    default MultipleConditionWindow getOrCreate(FlowId flow, MultipleCondition multipleCondition, Map<String, Object> outputs) {
        return this.get(flow, multipleCondition.getId())
            .filter(m -> m.isValid(ZonedDateTime.now()))
            .orElseGet(() -> create(flow, multipleCondition, outputs));
    }

    default MultipleConditionWindow create(FlowId flow, MultipleCondition multipleCondition, Map<String, Object> outputs) {
        ZonedDateTime now = ZonedDateTime.now().withNano(0);
        TimeWindow timeWindow = multipleCondition.getTimeWindow() != null ? multipleCondition.getTimeWindow() : TimeWindow.builder().build();

        TimeWindow.Type type = timeWindow.getType() != null ? timeWindow.getType() : DURATION_WINDOW;
        var startAndEnd = switch (type) {
            case DURATION_WINDOW -> durationWindowBoundaries(now, timeWindow.getWindow(), timeWindow.getWindowAdvance());
            case SLIDING_WINDOW -> Pair.of(
                now.truncatedTo(ChronoUnit.MILLIS),
                now.truncatedTo(ChronoUnit.MILLIS).plus(timeWindow.getWindow() == null ? Duration.ofDays(1) : timeWindow.getWindow())
            );
            case DAILY_TIME_WINDOW -> Pair.of(
                now.truncatedTo(ChronoUnit.DAYS).plusSeconds(timeWindow.getStartTime().toSecondOfDay()),
                now.truncatedTo(ChronoUnit.DAYS).plusSeconds(timeWindow.getEndTime().toSecondOfDay())
            );
            case DAILY_TIME_DEADLINE -> Pair.of(
                now.truncatedTo(ChronoUnit.DAYS),
                now.truncatedTo(ChronoUnit.DAYS).plusSeconds(timeWindow.getDeadline().toSecondOfDay())
            );
        };

        return MultipleConditionWindow.builder()
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .tenantId(flow.getTenantId())
            .conditionId(multipleCondition.getId())
            .start(startAndEnd.getLeft())
            .end(startAndEnd.getRight())
            .results(new HashMap<>())
            .outputs(outputs)
            .build();
    }

    static Pair<ZonedDateTime, ZonedDateTime> durationWindowBoundaries(ZonedDateTime now, Duration window, Duration windowAdvance) {
        Duration windowDuration = window == null ? Duration.ofDays(1) : window;
        ZonedDateTime reference = now;
        if (windowDuration.toDays() > 0) {
            now = now.withHour(0).withMinute(0).withSecond(0);
        } else if (windowDuration.toMinutes() > 0) {
            ZonedDateTime startOfDay = now.truncatedTo(ChronoUnit.DAYS);
            long elapsedMinutes = Duration.between(startOfDay, now).toMinutes();
            now = startOfDay.plusMinutes(elapsedMinutes - elapsedMinutes % windowDuration.toMinutes());
        }

        ZonedDateTime startWindow = windowAdvance == null ? now : now.plus(windowAdvance).truncatedTo(ChronoUnit.MILLIS);
        if (windowDuration.isPositive() && startWindow.isAfter(reference)) {
            long windowsAhead = Math.ceilDiv(Duration.between(reference, startWindow).toNanos(), windowDuration.toNanos());
            startWindow = startWindow.minus(windowDuration.multipliedBy(windowsAhead));
        }
        return Pair.of(
            startWindow,
            startWindow.plus(windowDuration).minus(Duration.ofMillis(1)).truncatedTo(ChronoUnit.MILLIS)
        );
    }

    void save(List<MultipleConditionWindow> multipleConditionWindows);

    void delete(MultipleConditionWindow multipleConditionWindow);
}
