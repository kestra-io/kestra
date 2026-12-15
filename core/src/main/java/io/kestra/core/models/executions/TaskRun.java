package io.kestra.core.models.executions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import io.kestra.core.events.EventId;
import io.kestra.core.models.TenantInterface;
import io.kestra.core.models.assets.AssetsInOut;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.validations.TenantId;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.*;

@ToString
@EqualsAndHashCode
@AllArgsConstructor
@Getter
@Builder(toBuilder = true)
@JsonIgnoreProperties({ "assets", "assetEmits" })
public class TaskRun implements TenantInterface {
    @NotNull
    @Hidden
    @TenantId
    String tenantId;

    @NotNull
    String id;

    @NotNull
    String executionId;

    @NotNull
    String namespace;

    @NotNull
    String flowId;

    @NotNull
    String taskId;

    String parentTaskRunId;

    @With
    String value;

    @With
    List<TaskRunAttempt> attempts;

    @NotNull
    State state;

    @With
    Integer iteration;

    @With
    Boolean dynamic;

    // Set it to true to force execution even if the execution is killed
    @With
    Boolean forceExecution;

    @With
    @Nullable
    Boolean resubmitted;

    @With
    @Nullable
    @Hidden
    EventId pendingResubmitEventId;

    @With
    @Nullable
    @Hidden
    Set<EventId> dispatchedResubmitEventIds;

    /**
     * @deprecated should only be used inside the pre-2.0 compatibility layer.
     */
    @Hidden
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Nullable
    @Schema(implementation = Object.class)
    @Deprecated(forRemoval = true, since = "2.0.0")
    Map<String, Object> outputs;

    public TaskRun(String tenantId,
        String id,
        String executionId,
        String namespace,
        String flowId,
        String taskId,
        String parentTaskRunId,
        String value,
        List<TaskRunAttempt> attempts,
        State state,
        Integer iteration,
        Boolean dynamic,
        Boolean forceExecution,
        Map<String, Object> outputs) {
        this(tenantId, id, executionId, namespace, flowId, taskId, parentTaskRunId, value, attempts, state, iteration, dynamic, forceExecution, null, outputs);
    }

    public TaskRun(String tenantId,
        String id,
        String executionId,
        String namespace,
        String flowId,
        String taskId,
        String parentTaskRunId,
        String value,
        List<TaskRunAttempt> attempts,
        State state,
        Integer iteration,
        Boolean dynamic,
        Boolean forceExecution,
        Boolean resubmitted,
        Map<String, Object> outputs) {
        this(tenantId, id, executionId, namespace, flowId, taskId, parentTaskRunId, value, attempts, state, iteration, dynamic, forceExecution, resubmitted, null, null, outputs);
    }

    /**
     * @deprecated should only be used inside the pre-2.0 compatibility layer.
     */
    @Deprecated(forRemoval = true, since = "2.0.0")
    public TaskRun clearOutputs() {
        this.outputs = null;
        return this;
    }

    public TaskRun withState(State.Type state) {
        return new TaskRun(
            this.tenantId,
            this.id,
            this.executionId,
            this.namespace,
            this.flowId,
            this.taskId,
            this.parentTaskRunId,
            this.value,
            this.attempts,
            this.state.withState(state),
            this.iteration,
            this.dynamic,
            this.forceExecution,
            this.resubmittedForState(state),
            this.pendingResubmitEventIdForState(state),
            this.dispatchedResubmitEventIds,
            this.outputs
        );
    }

    public TaskRun withStateAndAttempt(State.Type state) {
        List<TaskRunAttempt> newAttempts = new ArrayList<>(ListUtils.emptyOnNull(this.attempts));

        if (newAttempts.isEmpty()) {
            newAttempts.add(TaskRunAttempt.builder().state(new State(state)).build());
        } else {
            TaskRunAttempt updatedLast = newAttempts.getLast().withState(state);
            newAttempts.set(newAttempts.size() - 1, updatedLast);
        }

        return new TaskRun(
            this.tenantId,
            this.id,
            this.executionId,
            this.namespace,
            this.flowId,
            this.taskId,
            this.parentTaskRunId,
            this.value,
            newAttempts,
            this.state.withState(state),
            this.iteration,
            this.dynamic,
            this.forceExecution,
            this.resubmittedForState(state),
            this.pendingResubmitEventIdForState(state),
            this.dispatchedResubmitEventIds,
            this.outputs
        );
    }

    /**
     * Fail a task run: set its state to FAILED and create a new attempt.
     * <p>
     * If there is an already running attempt, it will be failed. Otherwise, a new attempt will be created.
     */
    public TaskRun fail() {
        TaskRunAttempt attempt;
        if (!ListUtils.isEmpty(this.attempts) && this.attempts.getLast().getState().isRunning()) {
            attempt = this.attempts.getLast().withState(State.Type.FAILED);
        } else {
            attempt = TaskRunAttempt.builder().state(new State().withState(State.Type.FAILED)).build();
        }

        return this.withNewStateAndAttempt(State.Type.FAILED, attempt);
    }

    /**
     * Start running a task run: set its state to RUNNING and create a new attempt.
     */
    public TaskRun run() {
        var attempt = TaskRunAttempt.builder().state(new State().withState(State.Type.RUNNING)).build();
        return this.withNewStateAndAttempt(State.Type.RUNNING, attempt);
    }

    private TaskRun withNewStateAndAttempt(State.Type newState, TaskRunAttempt attempt) {
        // Copy defensively: this.attempts may be immutable (e.g. after deserialization).
        List<TaskRunAttempt> newAttempts = this.attempts == null ? new ArrayList<>(1) : new ArrayList<>(this.attempts);
        newAttempts.add(attempt);

        return new TaskRun(
            this.tenantId,
            this.id,
            this.executionId,
            this.namespace,
            this.flowId,
            this.taskId,
            this.parentTaskRunId,
            this.value,
            newAttempts,
            this.state.withState(newState),
            this.iteration,
            this.dynamic,
            this.forceExecution,
            this.resubmittedForState(newState),
            this.pendingResubmitEventIdForState(newState),
            this.dispatchedResubmitEventIds,
            this.outputs
        );
    }

    private Boolean resubmittedForState(State.Type state) {
        return state == State.Type.SUBMITTED ? this.resubmitted : null;
    }

    private EventId pendingResubmitEventIdForState(State.Type state) {
        return state == State.Type.SUBMITTED ? this.pendingResubmitEventId : null;
    }

    public boolean hasDispatchedResubmit(EventId eventId) {
        return dispatchedResubmitEventIds != null && dispatchedResubmitEventIds.contains(eventId);
    }

    public TaskRun withDispatchedResubmit(EventId eventId) {
        var dispatched = dispatchedResubmitEventIds == null ? new HashSet<EventId>() : new HashSet<>(dispatchedResubmitEventIds);
        dispatched.add(eventId);
        return toBuilder()
            .pendingResubmitEventId(eventId.equals(pendingResubmitEventId) ? null : pendingResubmitEventId)
            .dispatchedResubmitEventIds(Set.copyOf(dispatched))
            .build();
    }

    TaskRun withResubmitHistoryFrom(TaskRun previous) {
        var history = previous.dispatchedResubmitEventIds;
        if (history == null || (dispatchedResubmitEventIds != null && dispatchedResubmitEventIds.containsAll(history))) {
            return this;
        }
        if (dispatchedResubmitEventIds == null) {
            return withDispatchedResubmitEventIds(history);
        }
        var merged = new HashSet<>(history);
        merged.addAll(dispatchedResubmitEventIds);
        return withDispatchedResubmitEventIds(Set.copyOf(merged));
    }

    /**
     * Derive a TaskRun for a child execution when restarting or replaying.
     */
    public TaskRun forChildExecution(Map<String, String> remapTaskRunId, String executionId, State state) {
        return TaskRun.builder()
            .tenantId(this.getTenantId())
            .id(remapTaskRunId.get(this.getId()))
            .executionId(executionId != null ? executionId : this.getExecutionId())
            .namespace(this.getNamespace())
            .flowId(this.getFlowId())
            .taskId(this.getTaskId())
            .parentTaskRunId(this.getParentTaskRunId() != null ? remapTaskRunId.getOrDefault(this.getParentTaskRunId(), this.getParentTaskRunId()) : null)
            .value(this.getValue())
            .attempts(this.getAttempts())
            .state(state == null ? this.getState() : state)
            .iteration(this.getIteration())
            .build();
    }

    public static TaskRun of(Execution execution, ResolvedTask resolvedTask) {
        return TaskRun.builder()
            .tenantId(execution.getTenantId())
            .id(IdUtils.create())
            .executionId(execution.getId())
            .namespace(execution.getNamespace())
            .flowId(execution.getFlowId())
            .taskId(resolvedTask.getTask().getId())
            .parentTaskRunId(resolvedTask.getParentId())
            .value(resolvedTask.getValue())
            .iteration(resolvedTask.getIteration())
            .state(new State())
            .build();
    }

    public int attemptNumber() {
        if (this.attempts == null) {
            return 0;
        }

        return this.attempts.size();
    }

    public TaskRunAttempt lastAttempt() {
        if (this.attempts == null || this.attempts.isEmpty()) {
            return null;
        }

        return this.attempts.getLast();
    }

    public TaskRun onRunningResend() {
        TaskRunBuilder taskRunBuilder = this.toBuilder();

        if (taskRunBuilder.attempts == null || taskRunBuilder.attempts.isEmpty()) {
            taskRunBuilder.attempts = new ArrayList<>();

            taskRunBuilder.attempts.add(
                TaskRunAttempt.builder()
                    .state(new State(this.state, State.Type.RESUBMITTED))
                    .build()
            );
        } else {
            ArrayList<TaskRunAttempt> taskRunAttempts = new ArrayList<>(taskRunBuilder.attempts);
            TaskRunAttempt lastAttempt = taskRunAttempts.get(taskRunBuilder.attempts.size() - 1);
            if (!lastAttempt.getState().isTerminated()) {
                taskRunAttempts.set(taskRunBuilder.attempts.size() - 1, lastAttempt.withState(State.Type.RESUBMITTED));
            } else {
                taskRunAttempts.add(
                    TaskRunAttempt.builder()
                        .state(new State().withState(State.Type.RESUBMITTED))
                        .build()
                );
            }

            taskRunBuilder.attempts(taskRunAttempts);
        }

        return taskRunBuilder.build();
    }

    public boolean isSame(TaskRun taskRun) {
        return this.getId().equals(taskRun.getId()) &&
            ((this.getValue() == null && taskRun.getValue() == null) || (this.getValue() != null && this.getValue().equals(taskRun.getValue()))) &&
            ((this.getIteration() == null && taskRun.getIteration() == null) || (this.getIteration() != null && this.getIteration().equals(taskRun.getIteration())));
    }

    public String toString(boolean pretty) {
        if (!pretty) {
            return super.toString();
        }

        return "TaskRun(" +
            "id=" + this.getId() +
            ", taskId=" + this.getTaskId() +
            ", value=" + this.getValue() +
            ", parentTaskRunId=" + this.getParentTaskRunId() +
            ", state=" + this.getState().getCurrent().toString() +
            ", attempts=" + this.getAttempts() +
            ")";
    }

    public String toStringState() {
        return "TaskRun(" +
            "id=" + this.getId() +
            ", taskId=" + this.getTaskId() +
            ", value=" + this.getValue() +
            ", state=" + this.getState().getCurrent().toString() +
            ")";
    }

    /**
     * This method is used when the retry is apply on a task
     * but the retry type is NEW_EXECUTION
     *
     * @param retry Contains the retry configuration
     * @param execution Contains the attempt number and original creation date
     * @return The next retry date, null if maxAttempt || maxDuration is reached
     */
    public Instant nextRetryDate(AbstractRetry retry, Execution execution) {
        if (this.attempts == null || this.attempts.isEmpty() || retry.getMaxAttempts() != null && execution.getMetadata().getAttemptNumber() >= retry.getMaxAttempts()) {
            return null;
        }
        Instant base = this.lastAttempt().getState().maxDate();
        Instant nextDate = retry.nextRetryDate(execution.getMetadata().getAttemptNumber(), base);
        if (retry.getMaxDuration() != null && nextDate.isAfter(execution.getMetadata().getOriginalCreatedDate().plus(retry.getMaxDuration()))) {

            return null;
        }

        return nextDate;
    }

    /**
     * This method is used when the Retry definition comes from the flow
     *
     * @param retry The retry configuration
     * @return The next retry date, null if maxAttempt || maxDuration is reached
     */
    public Instant nextRetryDate(AbstractRetry retry) {
        if (this.attempts == null || this.attempts.isEmpty() || (retry.getMaxAttempts() != null && this.attemptNumber() >= retry.getMaxAttempts())) {

            return null;
        }
        Instant base = this.lastAttempt().getState().maxDate();
        Instant nextDate = retry.nextRetryDate(this.attempts.size(), base);
        if (retry.getMaxDuration() != null && nextDate.isAfter(this.attempts.getFirst().getState().minDate().plus(retry.getMaxDuration()))) {

            return null;
        }

        return nextDate;
    }

    public boolean shouldBeRetried(AbstractRetry retry) {
        if (retry == null) {
            return false;
        }
        return this.nextRetryDate(retry) != null;
    }

    public TaskRun incrementIteration() {
        int iteration = this.iteration == null ? 0 : this.iteration;
        return this.toBuilder()
            .iteration(iteration + 1)
            .build();
    }

    public TaskRun resetAttempts() {
        State.Type lastCreationState = this.state.getHistories()
            .reversed()
            .stream()
            .filter(history -> history.getState().isCreated())
            .findFirst().get()
            .getState();
        return this.toBuilder()
            .state(new State(lastCreationState, this.state.getHistories()))
            .attempts(null)
            .build();
    }

    public TaskRun addAttempt(TaskRunAttempt attempt) {
        if (this.attempts == null) {
            this.attempts = new ArrayList<>();
        }
        this.attempts.add(attempt);
        return this;
    }

    public static class TaskRunBuilder {
        /**
         * @deprecated assets are written when the task emits them, so this is ignored; kept so plugins built against 2.0 that still call it keep linking.
         */
        @Deprecated(forRemoval = true, since = "2.1.0")
        public TaskRunBuilder assetEmits(List<AssetsInOut> assetEmits) {
            return this;
        }
    }
}
