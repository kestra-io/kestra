package io.kestra.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import io.kestra.core.utils.IdUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link AbstractScheduler#canRelease(Execution, Instant, Duration)}, which decides whether the
 * lock of a trigger held by a terminated execution is released.
 */
class SchedulerTerminatedExecutionLockReleaseTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(5);

    @Test
    void shouldReleaseLockWhenExecutionTerminatedBeforeTheTimeout() {
        // Given an execution that ended before the timeout, without the trigger being reset
        Instant endDate = Instant.now().minus(TIMEOUT).minusSeconds(1);
        Execution execution = execution(State.Type.SUCCESS, endDate.minusSeconds(60), endDate);

        // When - Then
        assertThat(AbstractScheduler.canRelease(execution, endDate.minusSeconds(60), TIMEOUT)).isTrue();
    }

    @Test
    void shouldKeepLockWhenExecutionTerminatedWithinTheTimeout() {
        // Given an execution that just ended: the Executor may still be resetting the trigger
        Instant endDate = Instant.now().minusSeconds(5);
        Execution execution = execution(State.Type.KILLED, endDate.minusSeconds(60), endDate);

        // When - Then
        assertThat(AbstractScheduler.canRelease(execution, endDate.minusSeconds(60), TIMEOUT)).isFalse();
    }

    @Test
    void shouldKeepLockWhenExecutionIsStillRunning() {
        // Given an execution that started long ago and is still running
        Instant startDate = Instant.now().minus(TIMEOUT).minusSeconds(60);
        Execution execution = execution(State.Type.RUNNING, startDate, null);

        // When - Then
        assertThat(AbstractScheduler.canRelease(execution, startDate, TIMEOUT)).isFalse();
    }

    private static Execution execution(State.Type current, Instant startDate, Instant endDate) {
        List<State.History> histories = new ArrayList<>(List.of(
            new State.History(State.Type.CREATED, startDate),
            new State.History(State.Type.RUNNING, startDate)
        ));
        if (endDate != null) {
            histories.add(new State.History(current, endDate));
        }
        return Execution.builder()
            .id(IdUtils.create())
            .state(State.of(current, histories))
            .build();
    }
}
