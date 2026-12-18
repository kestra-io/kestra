package io.kestra.core.models.executions;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.chrono.ChronoZonedDateTime;
import java.util.*;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.google.common.collect.ImmutableMap;

import io.kestra.core.debug.Breakpoint;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.HasUID;
import io.kestra.core.models.Label;
import io.kestra.core.models.SoftDeletable;
import io.kestra.core.models.TenantInterface;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.ExecutableTask;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.runners.FlowableUtils;
import io.kestra.core.runners.RunContextLogger;
import io.kestra.core.serializers.ListOrMapOfLabelDeserializer;
import io.kestra.core.serializers.ListOrMapOfLabelSerializer;
import io.kestra.core.services.LabelService;
import io.kestra.core.test.flow.TaskFixture;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.*;
import lombok.experimental.FieldDefaults;
import lombok.experimental.NonFinal;
import lombok.extern.slf4j.Slf4j;

/**
 * An execution of a flow revision.
 *
 * <h2>Executions of a deleted or disabled flow</h2>
 * Deleting or disabling a flow stops it from starting new runs, not the runs already started.
 * <ol>
 *   <li><b>A new run is refused</b> when the flow is deleted or disabled: a new execution from the API, a webhook, a
 *   trigger, a subflow or a replay, and a retry in a new execution ({@code CREATE_NEW_EXECUTION}), which ends the
 *   retried execution {@code FAILED} instead. An explicitly requested revision is refused once the flow is deleted,
 *   but a revision saved before the flow was disabled may still run.</li>
 *   <li><b>An execution that has not terminated runs to its end.</b> Every action on it is allowed whatever the state
 *   of the flow: resume, resume from a breakpoint, force-run, unqueue, pause, kill, task retries and timeouts.</li>
 *   <li><b>Reopening a terminated execution is a new run</b> and follows rule 1: restart, changing the state of a task
 *   run, and the restart of a subflow execution by its parent's restart, where the parent's task run fails.</li>
 *   <li><b>Actions that run nothing are always allowed:</b> reading an execution and its logs, changing its labels or
 *   its final state, and deleting it.</li>
 * </ol>
 * Whether the flow is deleted or disabled is read without ACL checks, but an explicitly requested revision must be
 * readable by the caller. Restart and task run state change are checked when they are requested.
 */
@Builder(toBuilder = true)
@Slf4j
@Getter
@FieldDefaults(makeFinal = true, level = AccessLevel.PRIVATE)
@AllArgsConstructor
@ToString
@EqualsAndHashCode
public class Execution implements SoftDeletable<Execution>, TenantInterface, HasUID {

    public static final String STATE_START_DATE_FIELD = "state.startDate";
    public static final String STATE_END_DATE_FIELD = "state.endDate";

    @NotNull
    @With
    @Hidden
    @Pattern(regexp = "^[a-z0-9][a-z0-9_-]*")
    String tenantId;

    @NotNull
    String id;

    @NotNull
    String namespace;

    @NotNull
    String flowId;

    @NotNull
    @With
    Integer flowRevision;

    @With
    List<TaskRun> taskRunList;

    @With
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @Schema(implementation = Object.class)
    Map<String, Object> inputs;

    @With
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @Schema(implementation = Object.class)
    Map<String, Object> outputs;

    @JsonSerialize(using = ListOrMapOfLabelSerializer.class)
    @JsonDeserialize(using = ListOrMapOfLabelDeserializer.class)
    List<Label> labels;

    @With
    @Schema(implementation = Object.class)
    Map<String, Object> variables;

    @NotNull
    State state;

    String parentId;

    String originalId;

    @With
    ExecutionTrigger trigger;

    @NotNull
    @Builder.Default
    boolean deleted = false;

    @With
    ExecutionMetadata metadata;

    @With
    @Nullable
    Instant scheduleDate;

    @NonFinal
    @Setter
    String traceParent;

    @With
    @Nullable
    List<TaskFixture> fixtures;

    @Nullable
    ExecutionKind kind;

    @Nullable
    List<Breakpoint> breakpoints;

    @Override
    @JsonIgnore
    public String uid() {
        return id;
    }

    /**
     * Factory method for constructing a new {@link Execution} object for the given {@link Flow}.
     *
     * @param flow The Flow.
     * @param labels The Flow labels.
     * @return a new {@link Execution}.
     */
    public static Execution newExecution(final FlowInterface flow, final List<Label> labels) {
        return newExecution(flow, null, labels, Optional.empty());
    }

    public List<Label> getLabels() {
        return ListUtils.emptyOnNull(this.labels);
    }

    /**
     * Factory method for constructing a new {@link Execution} object for the given {@link Flow} and
     * inputs.
     *
     * @param flow The Flow.
     * @param inputs The Flow's inputs.
     * @param labels The Flow labels.
     * @return a new {@link Execution}.
     */
    public static Execution newExecution(final FlowInterface flow,
        final BiFunction<FlowInterface, Execution, Map<String, Object>> inputs,
        final List<Label> labels,
        final Optional<ZonedDateTime> scheduleDate) {
        return newExecution(flow, inputs, labels, scheduleDate, null);
    }

    /**
     * Factory method for constructing a new {@link Execution} object for the given {@link Flow} and
     * inputs.
     *
     * @param flow The Flow.
     * @param inputs The Flow's inputs.
     * @param labels The Flow labels.
     * @param kind The ExecutionKind.
     *
     * @return a new {@link Execution}.
     */
    public static Execution newExecution(final FlowInterface flow,
        final BiFunction<FlowInterface, Execution, Map<String, Object>> inputs,
        final List<Label> labels,
        final Optional<ZonedDateTime> scheduleDate,
        @Nullable final ExecutionKind kind) {
        Execution execution = builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State())
            .scheduleDate(scheduleDate.map(ChronoZonedDateTime::toInstant).orElse(null))
            .variables(flow.getVariables())
            .kind(kind)
            .build();

        List<Label> executionLabels = new ArrayList<>(LabelService.labelsExcludingSystem(flow.getLabels()));
        if (labels != null) {
            executionLabels.addAll(labels);
        }
        if (executionLabels.stream().noneMatch(label -> Label.CORRELATION_ID.equals(label.key()))) {
            // add a correlation ID if none exist
            executionLabels.add(new Label(Label.CORRELATION_ID, execution.getId()));
        }
        execution = execution.withLabels(executionLabels);

        if (inputs != null) {
            execution = execution.withInputs(inputs.apply(flow, execution));
        }

        return execution;
    }

    /**
     * Customization of Lombok-generated builder.
     */
    public static class ExecutionBuilder {

        /**
         * Enforce unique values of {@link Label} when using the builder.
         *
         * @param labels The labels.
         * @return Deduplicated labels.
         */
        public ExecutionBuilder labels(List<Label> labels) {
            this.labels = Label.deduplicate(labels);
            return this;
        }

        void prebuild() {
            this.originalId = this.id;
            this.metadata = ExecutionMetadata.builder()
                .originalCreatedDate(Instant.now())
                .build();
        }
    }

    public static ExecutionBuilder builder() {
        return new CustomExecutionBuilder();
    }

    private static class CustomExecutionBuilder extends ExecutionBuilder {

        @Override
        public Execution build() {
            this.prebuild();
            return super.build();
        }
    }

    public Execution withState(State.Type state) {
        return new Execution(
            this.tenantId,
            this.id,
            this.namespace,
            this.flowId,
            this.flowRevision,
            this.taskRunList,
            this.inputs,
            this.outputs,
            this.labels,
            this.variables,
            this.state.withState(state),
            this.parentId,
            this.originalId,
            this.trigger,
            this.deleted,
            this.metadata,
            this.scheduleDate,
            this.traceParent,
            this.fixtures,
            this.kind,
            this.breakpoints
        );
    }

    public Execution withLabels(List<Label> labels) {
        return new Execution(
            this.tenantId,
            this.id,
            this.namespace,
            this.flowId,
            this.flowRevision,
            this.taskRunList,
            this.inputs,
            this.outputs,
            Label.deduplicate(labels),
            this.variables,
            this.state,
            this.parentId,
            this.originalId,
            this.trigger,
            this.deleted,
            this.metadata,
            this.scheduleDate,
            this.traceParent,
            this.fixtures,
            this.kind,
            this.breakpoints
        );
    }

    public Execution withTaskRun(TaskRun taskRun) throws InternalException {
        List<TaskRun> newTaskRunList = this.taskRunList == null ? new ArrayList<>() : new ArrayList<>(this.taskRunList);

        boolean b = Collections.replaceAll(
            newTaskRunList,
            this.findTaskRunByTaskRunId(taskRun.getId()),
            taskRun
        );

        if (!b) {
            throw new IllegalStateException(
                "Can't replace taskRun '" + taskRun.getId() + "' on execution'" + this.getId()
                    + "'"
            );
        }

        return new Execution(
            this.tenantId,
            this.id,
            this.namespace,
            this.flowId,
            this.flowRevision,
            newTaskRunList,
            this.inputs,
            this.outputs,
            this.labels,
            this.variables,
            this.state,
            this.parentId,
            this.originalId,
            this.trigger,
            this.deleted,
            this.metadata,
            this.scheduleDate,
            this.traceParent,
            this.fixtures,
            this.kind,
            this.breakpoints
        );
    }

    public Execution withBreakpoints(List<Breakpoint> newBreakpoints) {
        return new Execution(
            this.tenantId,
            this.id,
            this.namespace,
            this.flowId,
            this.flowRevision,
            this.taskRunList,
            this.inputs,
            this.outputs,
            this.labels,
            this.variables,
            this.state,
            this.parentId,
            this.originalId,
            this.trigger,
            this.deleted,
            this.metadata,
            this.scheduleDate,
            this.traceParent,
            this.fixtures,
            this.kind,
            newBreakpoints
        );
    };

    public Execution addLabel(Label label) {
        List<Label> existingLabel = this.labels == null ? new ArrayList<>(1) : new ArrayList<>(this.labels);
        if (existingLabel.stream().noneMatch(l -> l.key().equals(label.key()))) {
            existingLabel.add(label);
        }

        return withLabels(existingLabel);
    }

    public Execution childExecution(String childExecutionId, List<TaskRun> taskRunList,
        State state) {
        return new Execution(
            this.tenantId,
            childExecutionId != null ? childExecutionId : this.getId(),
            this.namespace,
            this.flowId,
            this.flowRevision,
            taskRunList,
            this.inputs,
            this.outputs,
            this.labels,
            this.variables,
            state,
            childExecutionId != null ? this.getId() : null,
            this.originalId,
            this.trigger,
            this.deleted,
            this.metadata,
            this.scheduleDate,
            this.traceParent,
            this.fixtures,
            this.kind,
            this.breakpoints
        );
    }

    public List<TaskRun> findTaskRunsByTaskId(String id) {
        if (this.taskRunList == null) {
            return Collections.emptyList();
        }

        return this.taskRunList
            .stream()
            .filter(taskRun -> taskRun.getTaskId().equals(id))
            .toList();
    }

    public TaskRun findTaskRunByTaskRunId(String id) throws InternalException {
        Optional<TaskRun> find = (this.taskRunList == null ? Collections.<TaskRun> emptyList()
            : this.taskRunList)
            .stream()
            .filter(taskRun -> taskRun.getId().equals(id))
            .findFirst();

        if (find.isEmpty()) {
            throw new InternalException(
                "Can't find taskrun with taskrunId '" + id + "' on execution '" + this.id + "' "
                    + this.toStringState()
            );
        }

        return find.get();
    }

    public TaskRun findTaskRunByTaskIdAndValue(String id, List<String> values)
        throws InternalException {
        Optional<TaskRun> find = (this.taskRunList == null ? Collections.<TaskRun> emptyList()
            : this.taskRunList)
            .stream()
            .filter(
                taskRun -> taskRun.getTaskId().equals(id) && findParentsValues(
                    taskRun,
                    true
                ).equals(values)
            )
            .findFirst();

        if (find.isEmpty()) {
            throw new InternalException(
                "Can't find taskrun with taskrunId '" + id + "' & value '" + values
                    + "' on execution '" + this.id + "' " + this.toStringState()
            );
        }

        return find.get();
    }

    /**
     * Determine if the current execution is on error &amp; normal tasks Used only from the flow
     *
     * @param resolvedTasks normal tasks
     * @param resolvedErrors errors tasks
     * @param resolvedFinally finally tasks
     * @return the flow we need to follow
     */
    public List<ResolvedTask> findTaskDependingFlowState(
        List<ResolvedTask> resolvedTasks,
        List<ResolvedTask> resolvedErrors,
        List<ResolvedTask> resolvedFinally) {
        return this.findTaskDependingFlowState(resolvedTasks, resolvedErrors, resolvedFinally, null);
    }

    /**
     * Determine if the current execution is on error &amp; normal tasks
     * <p>
     * if the current have errors, return tasks from errors if not, return the normal tasks
     *
     * @param resolvedTasks normal tasks
     * @param resolvedErrors errors tasks
     * @param resolvedFinally finally tasks
     * @param parentTaskRun the parent task
     * @return the flow we need to follow
     */
    public List<ResolvedTask> findTaskDependingFlowState(
        List<ResolvedTask> resolvedTasks,
        @Nullable List<ResolvedTask> resolvedErrors,
        @Nullable List<ResolvedTask> resolvedFinally,
        TaskRun parentTaskRun) {
        return findTaskDependingFlowState(resolvedTasks, resolvedErrors, resolvedFinally, parentTaskRun, null);
    }

    /**
     * Determine if the current execution is on error &amp; normal tasks
     * <p>
     * if the current have errors, return tasks from errors if not, return the normal tasks
     *
     * @param resolvedTasks normal tasks
     * @param resolvedErrors errors tasks
     * @param resolvedFinally finally tasks
     * @param parentTaskRun the parent task
     * @param terminalState the parent task terminal state
     * @return the flow we need to follow
     */
    public List<ResolvedTask> findTaskDependingFlowState(
        List<ResolvedTask> resolvedTasks,
        @Nullable List<ResolvedTask> resolvedErrors,
        @Nullable List<ResolvedTask> resolvedFinally,
        TaskRun parentTaskRun,
        @Nullable State.Type terminalState) {
        resolvedTasks = removeDisabled(resolvedTasks);
        resolvedErrors = removeDisabled(resolvedErrors);
        resolvedFinally = removeDisabled(resolvedFinally);

        List<TaskRun> errorsFlow = this.findTaskRunByTasks(resolvedErrors, parentTaskRun);
        List<TaskRun> finallyFlow = this.findTaskRunByTasks(resolvedFinally, parentTaskRun);

        // finally is already started, just continue these finally
        if (!finallyFlow.isEmpty()) {
            return resolvedFinally == null ? Collections.emptyList() : resolvedFinally;
        }

        // check if the parent task should fail, and there is error tasks so we start them
        if (errorsFlow.isEmpty() && terminalState == State.Type.FAILED) {
            return resolvedErrors == null ? resolvedFinally == null ? Collections.emptyList() : resolvedFinally : resolvedErrors;
        }

        // Check if flow has failed tasks
        if (!errorsFlow.isEmpty() || this.hasFailed(resolvedTasks, parentTaskRun)) {
            // Check if among the failed task, they will be retried
            if (!this.hasFailedNoRetry(resolvedTasks, parentTaskRun) && terminalState != State.Type.FAILED) {
                return Collections.emptyList();
            }

            if (resolvedFinally != null && resolvedErrors != null && !this.isTerminated(resolvedErrors, parentTaskRun)) {
                return resolvedErrors;
            } else if (resolvedFinally == null) {
                return resolvedErrors == null ? Collections.emptyList() : resolvedErrors;
            }
        }

        if (
            resolvedFinally != null && (this.isTerminated(resolvedTasks, parentTaskRun) || this.hasFailedNoRetry(
                resolvedTasks, parentTaskRun
            ))
        ) {
            return resolvedFinally;
        }

        return resolvedTasks;
    }

    /**
     * Remove disabled tasks from the list of resolved tasks.
     */
    public List<ResolvedTask> removeDisabled(List<ResolvedTask> tasks) {
        if (tasks == null) {
            return null;
        }

        return tasks
            .stream()
            .filter(resolvedTask -> !resolvedTask.getTask().getDisabled())
            .toList();
    }

    public List<TaskRun> findTaskRunByTasks(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        if (resolvedTasks == null || this.taskRunList == null) {
            return Collections.emptyList();
        }

        return this
            .getTaskRunList()
            .stream()
            .filter(
                t -> resolvedTasks
                    .stream()
                    .anyMatch(
                        resolvedTask -> FlowableUtils.isTaskRunFor(resolvedTask, t, parentTaskRun)
                    )
            )
            .toList();
    }

    public Optional<TaskRun> findFirstByState(State.Type state) {
        if (this.taskRunList == null) {
            return Optional.empty();
        }

        return this.taskRunList
            .stream()
            .filter(t -> t.getState().getCurrent() == state)
            .findFirst();
    }

    public Optional<TaskRun> findFirstRunning() {
        if (this.taskRunList == null) {
            return Optional.empty();
        }

        return this.taskRunList
            .stream()
            .filter(t -> t.getState().isRunning())
            .findFirst();
    }

    /*
     * Using reversed().findFirst() is intended for better performance,
     * as these methods are used heavily.
     * Do not replace it with Streams.findLast() in these methods,
     * as Streams.findLast() performs worse.
     *
     * See: @see <a href="https://github.com/kestra-io/kestra/pull/14385">KESTRA#14385</a>
     */
    public Optional<TaskRun> findLastNotTerminated() {
        if (this.taskRunList == null) {
            return Optional.empty();
        }

        return this.taskRunList
            .reversed()
            .stream()
            .filter(t -> !t.getState().isTerminated() && !t.getState().isPaused())
            .findFirst();
    }

    public Optional<TaskRun> findLastByState(List<TaskRun> taskRuns, State.Type state) {
        return taskRuns
            .reversed()
            .stream()
            .filter(t -> t.getState().getCurrent() == state)
            .findFirst();
    }

    public Optional<TaskRun> findLastCreated(List<TaskRun> taskRuns) {
        return taskRuns
            .reversed()
            .stream()
            .filter(t -> t.getState().isCreated())
            .findFirst();
    }

    public Optional<TaskRun> findLastSubmitted(List<TaskRun> taskRuns) {
        return taskRuns
            .reversed()
            .stream()
            .filter(t -> t.getState().getCurrent() == State.Type.SUBMITTED)
            .findFirst();
    }

    public Optional<TaskRun> findLastRunning(List<TaskRun> taskRuns) {
        return taskRuns
            .reversed()
            .stream()
            .filter(t -> t.getState().isRunning())
            .findFirst();
    }

    public Optional<TaskRun> findLastTerminated(List<TaskRun> taskRuns) {
        return taskRuns
            .reversed()
            .stream()
            .filter(t -> t.getState().isTerminated())
            .findFirst();
    }

    public boolean isTerminated(List<ResolvedTask> resolvedTasks) {
        return this.isTerminated(resolvedTasks, null);
    }

    public boolean isTerminated(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        // Per-task coverage: every resolved task must have at least one terminated task run.
        // A bare count of terminated task runs can be inflated by a duplicated task run
        // (e.g. a retry race appending a second run for the same task id), letting the
        // execution report terminated while a task never ran.
        Set<String> terminatedTaskUids = this
            .findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            .filter(taskRun -> taskRun.getState().isTerminated())
            .map(taskRun -> IdUtils.fromParts(taskRun.getTaskId(), taskRun.getValue()))
            .collect(Collectors.toSet());

        return resolvedTasks.stream().allMatch(resolvedTask -> terminatedTaskUids.contains(IdUtils.fromParts(resolvedTask.getTask().getId(), resolvedTask.getValue())));
    }

    public boolean hasWarning() {
        return this.taskRunList != null && this.taskRunList
            .stream()
            .anyMatch(taskRun -> taskRun.getState().getCurrent() == State.Type.WARNING);
    }

    public boolean hasWarning(List<ResolvedTask> resolvedTasks) {
        return this.hasWarning(resolvedTasks, null);
    }

    public boolean hasWarning(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        return this.findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            .anyMatch(taskRun -> taskRun.getState().getCurrent() == State.Type.WARNING);
    }

    public boolean hasFailed() {
        return this.taskRunList != null && this.taskRunList
            .stream()
            .anyMatch(taskRun -> taskRun.getState().isFailed());
    }

    public boolean hasFailed(List<ResolvedTask> resolvedTasks) {
        return this.hasFailed(resolvedTasks, null);
    }

    public boolean hasFailed(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        return this.findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            .anyMatch(taskRun -> taskRun.getState().isFailed() || isKilledWithoutExecutionKill(taskRun, resolvedTasks));
    }

    /**
     * A killed executable task run (e.g. Subflow) in an execution that is not being killed is a failure transmitted from its child execution; worker task runs are excluded as a worker can kill them before the execution is KILLING.
     */
    private boolean isKilledWithoutExecutionKill(TaskRun taskRun, List<ResolvedTask> resolvedTasks) {
        if (!taskRun.getState().getCurrent().isKilled() || resolvedTasks == null) {
            return false;
        }

        State.Type executionState = this.state.getCurrent();
        if (executionState.isKilled() || executionState == State.Type.KILLING) {
            return false;
        }

        return resolvedTasks.stream()
            .anyMatch(resolvedTask -> resolvedTask.getTask() instanceof ExecutableTask<?> && resolvedTask.getTask().getId().equals(taskRun.getTaskId()));
    }

    public boolean hasFailedNoRetry(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        return this.findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            // NOTE: we check on isFailed first to avoid the costly shouldBeRetried() method
            .anyMatch(taskRun -> (taskRun.getState().isFailed() && shouldNotBeRetried(resolvedTasks, parentTaskRun, taskRun)) || isKilledWithoutExecutionKill(taskRun, resolvedTasks));
    }

    private static boolean shouldNotBeRetried(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun, TaskRun taskRun) {
        ResolvedTask resolvedTask = resolvedTasks.stream()
            .filter(t -> t.getTask().getId().equals(taskRun.getTaskId())).findFirst()
            .orElse(null);
        if (resolvedTask == null) {
            log.warn(
                "Can't find task for taskRun '{}' in parentTaskRun '{}'",
                taskRun.getId(), parentTaskRun.getId()
            );
            return false;
        }
        return !taskRun.shouldBeRetried(resolvedTask.getTask().getRetry());
    }

    public boolean hasCreated() {
        return this.taskRunList != null && this.taskRunList
            .stream()
            .anyMatch(taskRun -> taskRun.getState().isCreated());
    }

    public boolean hasCreated(List<ResolvedTask> resolvedTasks) {
        return this.hasCreated(resolvedTasks, null);
    }

    public boolean hasCreated(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        return this.findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            .anyMatch(taskRun -> taskRun.getState().isCreated());
    }

    public boolean hasRunning(List<ResolvedTask> resolvedTasks) {
        return this.hasRunning(resolvedTasks, null);
    }

    public boolean hasRunning(List<ResolvedTask> resolvedTasks, TaskRun parentTaskRun) {
        return this.findTaskRunByTasks(resolvedTasks, parentTaskRun)
            .stream()
            .anyMatch(taskRun -> taskRun.getState().isRunning());
    }

    public State.Type computeFinalState(Flow flow) {
        return this.computeFinalState(ResolvedTask.of(flow.getTasks()), null, false, false);
    }

    public State.Type computeFinalState(List<ResolvedTask> currentTasks, TaskRun parentTaskRun,
        boolean allowFailure, boolean allowWarning) {
        return computeFinalState(currentTasks, parentTaskRun, allowFailure, allowWarning, State.Type.SUCCESS);
    }

    public State.Type computeFinalState(List<ResolvedTask> currentTasks, TaskRun parentTaskRun,
        boolean allowFailure, boolean allowWarning, State.Type terminalState) {
        if (this.state.getCurrent() == State.Type.KILLING) {
            return State.Type.KILLED;
        }

        List<TaskRun> taskRuns = this.findTaskRunByTasks(currentTasks, parentTaskRun);

        // Single pass over taskRuns, tracking the highest-priority terminal state found.
        // Priority order: KILLED > FAILED > CANCELLED > WARNING > PAUSED
        State.Type state = terminalState;
        for (TaskRun taskRun : taskRuns) {
            State.Type current = taskRun.getState().getCurrent();
            if (current == State.Type.KILLED && !isKilledWithoutExecutionKill(taskRun, currentTasks)) {
                state = State.Type.KILLED;
                break; // highest priority, no need to continue
            } else if ((current == State.Type.FAILED || current == State.Type.KILLED) && state != State.Type.KILLED) {
                state = State.Type.FAILED;
            } else if (current == State.Type.CANCELLED && state != State.Type.KILLED && state != State.Type.FAILED) {
                state = State.Type.CANCELLED;
            } else if (current == State.Type.WARNING && state != State.Type.KILLED && state != State.Type.FAILED && state != State.Type.CANCELLED) {
                state = State.Type.WARNING;
            } else if (current == State.Type.PAUSED && state == terminalState) {
                state = State.Type.PAUSED;
            }
        }

        if (state == State.Type.FAILED && allowFailure) {
            if (allowWarning) {
                return State.Type.SUCCESS;
            }
            return State.Type.WARNING;
        }
        if (State.Type.WARNING.equals(state) && allowWarning) {
            return State.Type.SUCCESS;
        }
        return state;
    }

    @JsonIgnore
    public boolean hasTaskRunJoinable(TaskRun taskRun) {
        if (this.taskRunList == null) {
            return true;
        }

        TaskRun current = this.taskRunList
            .stream()
            .filter(r -> r.isSame(taskRun))
            .findFirst()
            .orElse(null);

        if (current == null) {
            return true;
        }

        // attempts & retry need to be saved
        if (
            (current.getAttempts() == null && taskRun.getAttempts() != null) ||
                (current.getAttempts() != null && taskRun.getAttempts() != null
                    && current.getAttempts().size() < taskRun.getAttempts().size())
        ) {
            return true;
        }

        // same status
        if (current.getState().getCurrent() == taskRun.getState().getCurrent()) {
            return false;
        }

        // failedExecutionFromExecutor call before, so the workerTaskResult
        // don't have changed to failed but taskRunList will contain a failed
        // same for restart, the CREATED status is directly on execution taskrun
        // so we don't changed if current execution is terminated
        if (current.getState().isTerminated() && !taskRun.getState().isTerminated()) {
            return false;
        }

        // restart case mostly
        // execution contains more state than taskrun so workerTaskResult is outdated
        if (current.getState().getHistories().size() > taskRun.getState().getHistories().size()) {
            return false;
        }

        return true;
    }

    /**
     * Convert an exception on Executor and add log to the current {@code RUNNING} taskRun, on the
     * lastAttempts. If no Attempt is found, we create one (must be nominal case). The executor will
     * catch the {@code FAILED} taskRun emitted and will fail the execution. In the worst case, we
     * FAILED the execution (only from {@link io.kestra.plugin.core.trigger.Flow}).
     *
     * @param e the exception throw from Executor
     * @return a new execution with taskrun failed if possible or execution failed is other case
     */
    public FailedExecutionWithLog failedExecutionFromExecutor(Exception e) {
        if (log.isWarnEnabled()) {
            log.warn(
                "[namespace: {}] [flow: {}] [execution: {}] Flow failed from executor in {} with exception '{}'",
                this.getNamespace(),
                this.getFlowId(),
                this.getId(),
                this.getState().humanDuration(),
                e.getMessage(),
                e
            );
        }

        return this
            .findLastNotTerminated()
            .map(taskRun ->
            {
                TaskRunAttempt lastAttempt = taskRun.lastAttempt();
                if (lastAttempt == null) {
                    return newAttemptsTaskRunForFailedExecution(taskRun, e);
                } else {
                    return lastAttemptsTaskRunForFailedExecution(taskRun, lastAttempt, e);
                }
            })
            .map(t ->
            {
                try {
                    return new FailedExecutionWithLog(
                        this.withTaskRun(t.taskRun()),
                        t.logs()
                    );
                } catch (InternalException ex) {
                    return null;
                }
            })
            .orElseGet(
                () -> new FailedExecutionWithLog(
                    this.state.getCurrent() != State.Type.FAILED ? this.withState(State.Type.FAILED)
                        : this,
                    RunContextLogger.logEntries(loggingEventFromException(e), LogEntry.of(this))
                )
            );
    }

    public Optional<TaskFixture> getFixtureForTaskRun(TaskRun taskRun) {
        if (this.fixtures == null) {
            return Optional.empty();
        }

        return this.fixtures.stream()
            .filter(fixture -> Objects.equals(fixture.getId(), taskRun.getTaskId()) && Objects.equals(fixture.getValue(), taskRun.getValue()))
            .findFirst();
    }

    /**
     * Create a new attempt for failed worker execution
     *
     * @param taskRun the task run where we need to add an attempt
     * @param e the exception raise
     * @return new taskRun with added attempt
     */
    private FailedTaskRunWithLog newAttemptsTaskRunForFailedExecution(TaskRun taskRun,
        Exception e) {
        return new FailedTaskRunWithLog(
            taskRun
                .withAttempts(
                    Collections.singletonList(
                        TaskRunAttempt.builder()
                            .state(new State())
                            .build()
                            .withState(State.Type.FAILED)
                    )
                )
                .withState(State.Type.FAILED),
            RunContextLogger.logEntries(loggingEventFromException(e), LogEntry.of(taskRun, kind))
        );
    }

    /**
     * Add exception log to last attempts
     *
     * @param taskRun the task run where we need to add an attempt
     * @param lastAttempt the lastAttempt found to add
     * @param e the exception raise
     * @return new taskRun with updated attempt with logs
     */
    private FailedTaskRunWithLog lastAttemptsTaskRunForFailedExecution(TaskRun taskRun, TaskRunAttempt lastAttempt, Exception e) {
        TaskRun failed = taskRun
            .withAttempts(
                Stream
                    .concat(
                        taskRun.getAttempts().stream().limit(taskRun.getAttempts().size() - 1),
                        Stream.of(lastAttempt.getState().isFailed() ? lastAttempt : lastAttempt.withState(State.Type.FAILED))
                    )
                    .toList()
            );
        return new FailedTaskRunWithLog(
            failed.getState().isFailed() ? failed : failed.withState(State.Type.FAILED),
            RunContextLogger.logEntries(loggingEventFromException(e), LogEntry.of(taskRun, kind))
        );
    }

    public record FailedTaskRunWithLog(
        TaskRun taskRun,
        List<LogEntry> logs) {
    }

    public record FailedExecutionWithLog(
        Execution execution,
        List<LogEntry> logs) {
    }

    /**
     * Transform an exception to {@link ILoggingEvent}
     *
     * @param e the current exception
     * @return the {@link ILoggingEvent} waited to generate {@link LogEntry}
     */
    public static ILoggingEvent loggingEventFromException(Throwable e) {
        LoggingEvent loggingEvent = new LoggingEvent();
        loggingEvent.setLevel(ch.qos.logback.classic.Level.ERROR);
        loggingEvent.setThrowableProxy(new ThrowableProxy(e));
        loggingEvent.setMessage(e.getMessage());
        loggingEvent.setThreadName(Thread.currentThread().getName());
        loggingEvent.setTimeStamp(Instant.now().toEpochMilli());
        loggingEvent.setLoggerName(Execution.class.getName());

        return loggingEvent;
    }

    public Map<String, Object> outputs() {
        if (this.taskRunList == null) {
            return ImmutableMap.of();
        }

        // we pre-compute the map of taskrun by id to avoid traversing the list of all taskrun for each taskrun
        Map<String, TaskRun> byIds = this.taskRunList.stream().collect(
            Collectors.toMap(
                taskRun -> taskRun.getId(),
                taskRun -> taskRun
            )
        );

        Map<String, Object> result = new HashMap<>();
        this.taskRunList.stream()
            .filter(taskRun -> taskRun.getOutputs() != null)
            .collect(Collectors.groupingBy(taskRun -> taskRun.getTaskId()))
            .forEach((taskId, taskRuns) ->
            {
                Map<String, Object> taskOutputs = new HashMap<>();
                for (TaskRun current : taskRuns) {
                    if (!MapUtils.isEmpty(current.getOutputs())) {
                        if (current.getIteration() != null) {
                            Map<String, Object> merged = MapUtils.merge(taskOutputs, outputs(current, byIds));
                            // If one of two of the map is null in the merge() method, we just return the other
                            // And if the not null map is a Variables (= read only), we cast it back to a simple
                            // hashmap to avoid taskOutputs becoming read-only
                            // i.e this happen in nested loopUntil tasks
                            if (merged instanceof Variables) {
                                merged = new HashMap<>(merged);
                            }
                            taskOutputs = merged;
                        } else {
                            taskOutputs.putAll(outputs(current, byIds));
                        }
                    }
                }
                result.put(taskId, taskOutputs);
            });

        return result;
    }

    private Map<String, Object> outputs(TaskRun taskRun, Map<String, TaskRun> byIds) {
        List<TaskRun> parents = findParents(taskRun, byIds)
            .stream()
            .filter(r -> r.getValue() != null)
            .toList();

        if (parents.isEmpty()) {
            if (taskRun.getValue() == null) {
                return taskRun.getOutputs();
            } else {
                return Map.of(taskRun.getValue(), taskRun.getOutputs());
            }
        }

        Map<String, Object> result = HashMap.newHashMap(1);
        Map<String, Object> current = result;

        for (TaskRun t : parents) {
            HashMap<String, Object> item = HashMap.newHashMap(1);
            current.put(t.getValue(), item);
            current = item;
        }

        if (taskRun.getOutputs() != null) {
            if (taskRun.getValue() != null) {
                current.put(taskRun.getValue(), taskRun.getOutputs());
            } else {
                current.putAll(taskRun.getOutputs());
            }
        }

        return result;
    }

    public List<Map<String, Object>> parents(TaskRun taskRun) {
        List<Map<String, Object>> result = new ArrayList<>();

        List<TaskRun> parents = findParents(taskRun);
        Collections.reverse(parents);

        for (TaskRun childTaskRun : parents) {
            Map<String, Object> current = HashMap.newHashMap(2);

            if (childTaskRun.getValue() != null) {
                current.put("taskrun", Map.of("value", childTaskRun.getValue()));
            }

            if (childTaskRun.getOutputs() != null && !childTaskRun.getOutputs().isEmpty()) {
                current.put("outputs", childTaskRun.getOutputs());
            }

            if (!current.isEmpty()) {
                result.add(current);
            }
        }

        return result;
    }

    /**
     * Find all parents from this {@link TaskRun}. The list is starting from deeper parent and end
     * on the closest parent, so the first element is the task that starts first. This method
     * doesn't return the current tasks.
     *
     * @param taskRun current child
     * @return List of parent {@link TaskRun}
     */
    public List<TaskRun> findParents(TaskRun taskRun) {
        if (taskRun.getParentTaskRunId() == null || this.taskRunList == null) {
            return Collections.emptyList();
        }

        List<TaskRun> result = new ArrayList<>();
        boolean ended = false;
        while (!ended) {
            final TaskRun finalTaskRun = taskRun;
            Optional<TaskRun> find = this.taskRunList
                .stream()
                .filter(t -> t.getId().equals(finalTaskRun.getParentTaskRunId()))
                .findFirst();

            if (find.isPresent()) {
                result.add(find.get());
                taskRun = find.get();
            } else {
                ended = true;
            }
        }

        Collections.reverse(result);

        return result;
    }

    /**
     * Find all parents from this {@link TaskRun}. This method does the same as #findParents(TaskRun
     * taskRun) but for performance reason, as it's called a lot, we pre-compute the map of taskrun
     * by ID and use it here.
     */
    private List<TaskRun> findParents(TaskRun taskRun, Map<String, TaskRun> taskRunById) {
        if (taskRun.getParentTaskRunId() == null || taskRunById.isEmpty()) {
            return Collections.emptyList();
        }

        List<TaskRun> result = new ArrayList<>();
        boolean ended = false;
        while (!ended) {
            final TaskRun finalTaskRun = taskRun;
            TaskRun find = taskRunById.get(finalTaskRun.getParentTaskRunId());

            if (find != null) {
                result.add(find);
                taskRun = find;
            } else {
                ended = true;
            }
        }

        Collections.reverse(result);

        return result;
    }

    /**
     * Find all children of this {@link TaskRun}.
     */
    public List<TaskRun> findChildren(TaskRun parentTaskRun) {
        return taskRunList.stream()
            .filter(taskRun -> parentTaskRun.getId().equals(taskRun.getParentTaskRunId()))
            .toList();
    }

    public List<String> findParentsValues(TaskRun taskRun, boolean withCurrent) {
        return (withCurrent ? Stream.concat(findParents(taskRun).stream(), Stream.of(taskRun)) : findParents(taskRun).stream())
            .filter(t -> t.getValue() != null)
            .map(TaskRun::getValue)
            .toList();
    }

    @Override
    public Execution toDeleted() {
        return this.toBuilder()
            .deleted(true)
            .build();
    }

    public String toString(boolean pretty) {
        if (!pretty) {
            return super.toString();
        }

        return "Execution(" +
            "\n  id=" + this.getId() +
            "\n  flowId=" + this.getFlowId() +
            "\n  state=" + this.getState().getCurrent().toString() +
            "\n  taskRunList=" +
            "\n  [" +
            "\n    " +
            (this.taskRunList == null ? ""
                : this.taskRunList
                    .stream()
                    .map(t -> t.toString(true))
                    .collect(Collectors.joining(",\n    ")))
            +
            "\n  ], " +
            "\n  inputs=" + this.getInputs() +
            "\n)";
    }

    public String toStringState() {
        return "(" +
            "\n  state=" + this.getState().getCurrent().toString() +
            "\n  taskRunList=" +
            "\n  [" +
            "\n    " +
            (this.taskRunList == null ? ""
                : this.taskRunList
                    .stream()
                    .map(TaskRun::toStringState)
                    .collect(Collectors.joining(",\n    ")))
            +
            "\n  ] " +
            "\n)";
    }

    public Long toCrc32State() {
        CRC32 crc32 = new CRC32();
        crc32.update(this.toStringState().getBytes());

        return crc32.getValue();
    }
}
