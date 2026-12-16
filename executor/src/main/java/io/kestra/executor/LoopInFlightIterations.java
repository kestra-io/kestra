package io.kestra.executor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import io.kestra.plugin.core.flow.Loop;

/**
 * Indexes of the Loop iterations that were started and have not reported a terminal state yet, kept as merged
 * inclusive ranges so that a Loop without a concurrency limit does not rewrite one entry per iteration.
 */
public final class LoopInFlightIterations {
    private final TreeMap<Integer, Integer> ranges = new TreeMap<>();

    private LoopInFlightIterations() {
    }

    public static LoopInFlightIterations ofRange(int from, int to) {
        LoopInFlightIterations iterations = new LoopInFlightIterations();
        if (from <= to) {
            iterations.ranges.put(from, to);
        }
        return iterations;
    }

    /**
     * Empty when the outputs predate the tracking, as is the case for a Loop already running at upgrade.
     */
    public static Optional<LoopInFlightIterations> from(Map<String, Object> outputs) {
        if (!(outputs.get(Loop.IN_FLIGHT_ITERATIONS_OUTPUT) instanceof List<?> stored)) {
            return Optional.empty();
        }
        LoopInFlightIterations iterations = new LoopInFlightIterations();
        for (Object range : stored) {
            if (range instanceof List<?> bounds && bounds.size() == 2 && bounds.get(0) instanceof Number from && bounds.get(1) instanceof Number to) {
                iterations.ranges.put(from.intValue(), to.intValue());
            }
        }
        return Optional.of(iterations);
    }

    public boolean contains(int index) {
        Map.Entry<Integer, Integer> range = ranges.floorEntry(index);
        return range != null && index <= range.getValue();
    }

    public void add(int index) {
        int from = index;
        int to = index;
        Map.Entry<Integer, Integer> before = ranges.floorEntry(index);
        if (before != null) {
            if (index <= before.getValue()) {
                return;
            }
            if (before.getValue() == index - 1) {
                from = before.getKey();
                ranges.remove(before.getKey());
            }
        }
        Integer afterStart = ranges.higherKey(index);
        if (afterStart != null && afterStart == index + 1) {
            to = ranges.remove(afterStart);
        }
        ranges.put(from, to);
    }

    public void remove(int index) {
        Map.Entry<Integer, Integer> range = ranges.floorEntry(index);
        if (range == null || index > range.getValue()) {
            return;
        }
        ranges.remove(range.getKey());
        if (range.getKey() < index) {
            ranges.put(range.getKey(), index - 1);
        }
        if (index < range.getValue()) {
            ranges.put(index + 1, range.getValue());
        }
    }

    public List<List<Integer>> toOutput() {
        List<List<Integer>> output = new ArrayList<>(ranges.size());
        ranges.forEach((from, to) -> output.add(List.of(from, to)));
        return output;
    }
}
