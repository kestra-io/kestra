package io.kestra.executor;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.plugin.core.flow.Loop;

import static org.assertj.core.api.Assertions.assertThat;

class LoopInFlightIterationsTest {

    @Test
    void shouldMergeAdjacentRangesWhenAddingTheMissingIndex() {
        LoopInFlightIterations iterations = LoopInFlightIterations.ofRange(0, 1);
        iterations.add(3);

        iterations.add(2);

        assertThat(iterations.toOutput()).containsExactly(List.of(0, 3));
    }

    @Test
    void shouldSplitRangeWhenRemovingAnIndexInTheMiddle() {
        LoopInFlightIterations iterations = LoopInFlightIterations.ofRange(0, 4);

        iterations.remove(2);

        assertThat(iterations.toOutput()).containsExactly(List.of(0, 1), List.of(3, 4));
        assertThat(iterations.contains(2)).isFalse();
        assertThat(iterations.contains(3)).isTrue();
    }

    @Test
    void shouldReadBackWhatWasWrittenToOutputs() {
        LoopInFlightIterations iterations = LoopInFlightIterations.ofRange(2, 5);

        var read = LoopInFlightIterations.from(Map.of(Loop.IN_FLIGHT_ITERATIONS_OUTPUT, iterations.toOutput()));

        assertThat(read).isPresent();
        assertThat(read.get().contains(5)).isTrue();
        assertThat(read.get().contains(6)).isFalse();
    }

    @Test
    void shouldBeAbsentWhenOutputsPredateTheTracking() {
        assertThat(LoopInFlightIterations.from(Map.of())).isEmpty();
    }
}
