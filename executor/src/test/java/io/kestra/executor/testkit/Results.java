package io.kestra.executor.testkit;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.executor.ExecutorContext;

/**
 * Builds the {@link WorkerTaskResult}s a worker would emit, from the worker tasks the executor
 * emitted. Attempt end dates are explicit so retry-date assertions are deterministic arithmetic.
 */
public final class Results {
    private Results() {
        // utility class pattern
    }

    public static WorkerTaskResult failed(ExecutorContext.ExecutorWorkerTask emitted, Instant attemptEnd) {
        return terminated(emitted, State.Type.FAILED, attemptEnd, null);
    }

    /**
     * A failed result carrying {@code attemptCount} FAILED attempts, the last one ending at
     * {@code lastAttemptEnd} and the previous ones one minute apart — for retry-exhaustion cases.
     */
    public static WorkerTaskResult failedAttempts(ExecutorContext.ExecutorWorkerTask emitted, int attemptCount, Instant lastAttemptEnd) {
        return failedAttempts(emitted.workerTask(), attemptCount, lastAttemptEnd);
    }

    public static WorkerTaskResult failedAttempts(WorkerTask workerTask, int attemptCount, Instant lastAttemptEnd) {
        List<TaskRunAttempt> attempts = new java.util.ArrayList<>(attemptCount);
        for (int i = attemptCount - 1; i >= 0; i--) {
            Instant end = lastAttemptEnd.minusSeconds(60L * i);
            attempts.add(
                TaskRunAttempt.builder()
                    .state(
                        new State(
                            State.Type.FAILED, List.of(
                                new State.History(State.Type.CREATED, end.minusSeconds(1)),
                                new State.History(State.Type.FAILED, end)
                            )
                        )
                    )
                    .build()
            );
        }

        TaskRun taskRun = workerTask.getTaskRun()
            .withAttempts(attempts)
            .withState(State.Type.FAILED);
        return new WorkerTaskResult(taskRun);
    }

    public static WorkerTaskResult success(ExecutorContext.ExecutorWorkerTask emitted, Instant attemptEnd) {
        return terminated(emitted, State.Type.SUCCESS, attemptEnd, null);
    }

    public static WorkerTaskResult success(ExecutorContext.ExecutorWorkerTask emitted, Instant attemptEnd, Map<String, Object> outputs) {
        return terminated(emitted, State.Type.SUCCESS, attemptEnd, outputs);
    }

    public static WorkerTaskResult success(WorkerTask workerTask, Instant attemptEnd) {
        return terminated(workerTask, State.Type.SUCCESS, attemptEnd, null);
    }

    public static WorkerTaskResult success(WorkerTask workerTask, Instant attemptEnd, Map<String, Object> outputs) {
        return terminated(workerTask, State.Type.SUCCESS, attemptEnd, outputs);
    }

    public static WorkerTaskResult failed(WorkerTask workerTask, Instant attemptEnd) {
        return terminated(workerTask, State.Type.FAILED, attemptEnd, null);
    }

    public static WorkerTaskResult killed(WorkerTask workerTask, Instant attemptEnd) {
        return terminated(workerTask, State.Type.KILLED, attemptEnd, null);
    }

    public static WorkerTaskResult cancelled(WorkerTask workerTask, Instant attemptEnd) {
        return terminated(workerTask, State.Type.CANCELLED, attemptEnd, null);
    }

    /** Stamps every attempt with a worker id, which a WorkingDirectory needs on its open task before it dispatches its other tasks. */
    public static WorkerTaskResult onWorker(WorkerTaskResult result) {
        List<TaskRunAttempt> attempts = result.getTaskRun().getAttempts().stream()
            .map(attempt -> TaskRunAttempt.builder().state(attempt.getState()).workerId("worker").build())
            .toList();
        return new WorkerTaskResult(result.getTaskRun().withAttempts(attempts));
    }

    private static WorkerTaskResult terminated(ExecutorContext.ExecutorWorkerTask emitted, State.Type state, Instant attemptEnd, Map<String, Object> outputs) {
        return terminated(emitted.workerTask(), state, attemptEnd, outputs);
    }

    private static WorkerTaskResult terminated(WorkerTask taskRunSource, State.Type state, Instant attemptEnd, Map<String, Object> outputs) {
        TaskRun taskRun = taskRunSource.getTaskRun();

        TaskRunAttempt attempt = TaskRunAttempt.builder()
            .state(
                new State(
                    state, List.of(
                        new State.History(State.Type.CREATED, attemptEnd.minusSeconds(1)),
                        new State.History(state, attemptEnd)
                    )
                )
            )
            .build();

        TaskRun terminated = taskRun
            .withAttempts(List.of(attempt))
            .withState(state);

        return outputs == null ? new WorkerTaskResult(terminated) : new WorkerTaskResult(terminated, outputs);
    }
}
