package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.hierarchies.Relation;
import io.kestra.core.models.hierarchies.RelationType;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.FlowableTask;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.runners.ExecutionDelay;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.FlowableUtils;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.Services;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.DateUtils;
import io.kestra.core.utils.GraphUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.PebbleUtil;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.UriProvider;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

/**
 * A subclass extends the review through the protected hooks {@link #beforeDecision()}, {@link #approveTasks()},
 * {@link #denyTasks()}, {@link #denyBehavior()}, {@link #finallyTasks()} and {@link #autoApproved(RunContext)}.
 * The executor and the webserver call each of them several times per pass, to draw the graph, list the child tasks, and resolve the next
 * tasks and the state, so an override runs on the executor and must not block (no I/O, no lock, no wait), must have no
 * side effect, and must be a pure function of the task's properties and, for {@code autoApproved}, of its run context:
 * every call returns equal tasks with the same ids, since task runs are matched to tasks by id.
 */
@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Pause the flow until a reviewer approves or denies it.",
    description = """
        Runs `onWait`, then pauses the execution until a reviewer decides `onApprove` or `onDeny` from the UI, the `/executions/{id}/actions/review` API, or an EE app.

        `onDeny` always runs on a denial; `denyBehavior` (`CANCEL` by default) then decides what happens to the execution.

        Each approval is a case of kind Approval, listed on the Approvals page and not on Cases."""
)
@Plugin(
    examples = {
        @Example(
            full = true,
            code = """
                id: approval
                namespace: company.team

                tasks:
                  - id: approval
                    type: io.kestra.plugin.core.flow.Approval
                    onApprove:
                      - id: approved
                        type: io.kestra.plugin.core.log.Log
                        message: Approved
                    onDeny:
                      - id: denied
                        type: io.kestra.plugin.core.log.Log
                        message: Denied
                """
        )
    }
)
public class Approval extends Task implements FlowableTask<Approval.Output>, PausableTask {
    public static final String DECISION_OUTPUT = "decision";
    public static final String AUTO_OUTPUT = "auto";
    public static final String BY_OUTPUT = "by";
    public static final String ON_OUTPUT = "on";
    public static final String COMMENT_OUTPUT = "comment";
    public static final String INPUTS_OUTPUT = "inputs";
    public static final String DUE_OUTPUT = "due";
    public static final String TITLE_OUTPUT = "title";
    public static final String URL_OUTPUT = "url";
    public static final String CASE_ID_OUTPUT = "caseId";
    public static final String COMMENT_REQUIRED_OUTPUT = "commentRequired";
    public static final String DECISION_NAMES_OUTPUT = "decisionNames";
    private static final String OPEN_ERROR_OUTPUT = "openError";
    private static final String APPROVE_BRANCH = "approve";
    private static final String DENY_BRANCH = "deny";

    @Schema(
        title = "Fields on the review dialog, in the same shape as flow inputs."
    )
    @PluginProperty
    private List<@Valid Input<?>> inputs;

    @Valid
    @Schema(
        title = "Names of the two decisions in the dialog and in the app.",
        description = "for instance Continue and Stop for a question asked by an agent. A decision left unset shows the translated Approve or Deny label."
    )
    private Decisions decisions;

    @Schema(
        title = "Whether the reviewer has to comment."
    )
    @NotNull
    @Builder.Default
    private Property<CommentRequired> commentRequired = Property.ofValue(CommentRequired.NEVER);

    @Schema(
        title = "Skip the review and approve automatically when true.",
        description = "No pause, no `onWait`, no case and no notification; `onApprove` runs straight away with `auto: true` in the outputs."
    )
    @NotNull
    @Builder.Default
    private Property<Boolean> autoApprove = Property.ofValue(false);

    @Schema(
        title = "What happens to the execution after `onApprove` finishes."
    )
    @NotNull
    @Builder.Default
    private Property<Behavior> approveBehavior = Property.ofValue(Behavior.CONTINUE);

    @Schema(
        title = "What happens to the execution after `onDeny` finishes."
    )
    @NotNull
    @Builder.Default
    private Property<Behavior> denyBehavior = Property.ofValue(Behavior.CANCEL);

    @Schema(
        title = "What happens to the execution when the request expires without a decision."
    )
    @NotNull
    @Builder.Default
    private Property<Behavior> expireBehavior = Property.ofValue(Behavior.CANCEL);

    @Schema(
        title = "Title of the request, shown to the reviewers.",
        description = "Enterprise Edition only."
    )
    private Property<String> title;

    @Schema(
        title = "Users and groups allowed to review the request.",
        description = "Enterprise Edition only."
    )
    private Assignment assignment;

    @JsonProperty("case")
    @Getter(AccessLevel.NONE)
    @Schema(
        title = "Approval case opened for the request.",
        description = "Enterprise Edition only. A case is opened even without this property, unless `enabled` is false."
    )
    private CaseConfig _case;

    @Schema(
        title = "Whether the assignees and the requester get in-app notifications, true when unset.",
        description = "Enterprise Edition only."
    )
    private Property<Boolean> inAppNotification;

    @Schema(
        title = "Tasks executed before the execution pauses."
    )
    @PluginProperty
    private List<@Valid Task> onWait;

    @Schema(
        title = "Tasks executed after approval."
    )
    @PluginProperty
    private List<@Valid Task> onApprove;

    @Schema(
        title = "Tasks executed after denial."
    )
    @PluginProperty
    private List<@Valid Task> onDeny;

    protected List<@Valid Task> errors;

    @JsonProperty("finally")
    @Getter(AccessLevel.NONE)
    protected List<@Valid Task> _finally;

    /** Ignored by Jackson, which serializes the {@code finally} field instead, so that a subclass's own finally tasks never enter a stored flow. */
    @JsonIgnore
    @Override
    public List<Task> getFinally() {
        return this.finallyTasks();
    }

    public CaseConfig getCase() {
        return this._case;
    }

    @Override
    public List<Task> getErrors() {
        return errors;
    }

    /**
     * Tasks run before anything is decided, none by default: {@code autoApprove} is rendered, and the request opened,
     * only once they all succeeded, so both can read their outputs. A failed one never lets the request be decided,
     * even with {@code allowFailure}: {@code errors} and {@code finally} run instead.
     */
    protected List<Task> beforeDecision() {
        return List.of();
    }

    /** The tasks run once approved, {@code onApprove} by default; an override may run its own around them. */
    protected List<Task> approveTasks() {
        return this.onApprove;
    }

    /** The tasks run once denied, {@code onDeny} by default; an override may run its own around them. */
    protected List<Task> denyTasks() {
        return this.onDeny;
    }

    /** What happens to the execution once the deny tasks succeeded, {@code denyBehavior} by default. */
    protected Property<Behavior> denyBehavior() {
        return this.denyBehavior;
    }

    /** The tasks run last whatever happened, {@code finally} by default; an override may run its own around them. */
    protected List<Task> finallyTasks() {
        return this._finally;
    }

    /**
     * Whether the request is approved without a review, {@code autoApprove} rendered by default. With
     * {@link #beforeDecision()} tasks it is called only once they all succeeded, so it can read their outputs.
     */
    protected boolean autoApproved(RunContext runContext) throws IllegalVariableEvaluationException {
        return runContext.render(this.autoApprove).as(Boolean.class).orElse(false);
    }

    @Override
    public GraphCluster tasksTree(Execution execution, TaskRun taskRun, List<String> parentValues) throws IllegalVariableEvaluationException {
        GraphCluster subGraph = new GraphCluster(this, taskRun, parentValues, RelationType.CHOICE);
        List<Task> beforeBranch = ListUtils.emptyOnNull(ListUtils.concat(this.beforeDecision(), this.onWait));
        if (ListUtils.isEmpty(beforeBranch) && ListUtils.isEmpty(this.approveTasks()) && ListUtils.isEmpty(this.denyTasks())) {
            subGraph.addEdge(subGraph.getTaskNode(), subGraph.getFinally(), new Relation());
        }

        GraphUtils.sequentialThenSwitchCase(
            subGraph,
            beforeBranch,
            Map.of(
                APPROVE_BRANCH, ListUtils.emptyOnNull(this.approveTasks()),
                DENY_BRANCH, ListUtils.emptyOnNull(this.denyTasks())
            ),
            this.errors,
            this.finallyTasks(),
            taskRun,
            execution
        );

        return subGraph;
    }

    @Override
    public List<Task> allChildTasks() {
        return ListUtils.concat(this.beforeDecision(), this.onWait, this.approveTasks(), this.denyTasks(), this.errors, this.finallyTasks());
    }

    @Override
    public List<ResolvedTask> childTasks(RunContext runContext, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        Decision.Type decision = decisionType(MapUtils.emptyOnNull(runContext.currentOutput()));
        if (decision == null && this.decidesAfterTasks()) {
            return FlowableUtils.resolveTasks(ListUtils.concat(this.beforeDecision(), this.onWait), parentTaskRun);
        }
        // autoApprove records its decision at creation, so it goes straight to its branch instead of running onWait.
        if (decision == null) {
            return FlowableUtils.resolveTasks(this.onWait, parentTaskRun);
        }
        return FlowableUtils.resolveTasks(ListUtils.concat(this.beforeDecision(), this.branchTasks(decision)), parentTaskRun);
    }

    private List<Task> branchTasks(Decision.Type decision) {
        return switch (decision) {
            case APPROVED -> ListUtils.emptyOnNull(this.approveTasks());
            case DENIED -> ListUtils.emptyOnNull(this.denyTasks());
            case EXPIRED -> Collections.emptyList();
        };
    }

    @Override
    public List<NextTaskRun> resolveNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        Map<String, Object> current = this.openWhenReady(runContext, execution, parentTaskRun);
        Decision.Type decision = decisionType(current);
        if (decision == null) {
            Optional<List<NextTaskRun>> beforeDecisionNexts = this.beforeDecisionNexts(runContext, execution, parentTaskRun, current);
            if (beforeDecisionNexts.isPresent()) {
                return beforeDecisionNexts.get();
            }

            // the Branch phase never schedules 'finally' when onWait failed, so it is scheduled here.
            Optional<State.Type> waitState = this.resolveWaitState(runContext, execution, parentTaskRun);
            boolean onWaitFailed = waitState.isPresent() && waitState.get().isTerminatedInError();

            return FlowableUtils.resolveSequentialNexts(
                execution,
                FlowableUtils.resolveTasks(this.onWait, parentTaskRun),
                FlowableUtils.resolveTasks(this.errors, parentTaskRun),
                onWaitFailed ? FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun) : null,
                parentTaskRun
            );
        }

        return FlowableUtils.resolveSequentialNexts(
            execution,
            FlowableUtils.resolveTasks(this.branchTasks(decision), parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun),
            parentTaskRun
        );
    }

    @Override
    public Optional<State.Type> resolveState(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        Map<String, Object> current = this.storedOutputs(runContext, parentTaskRun);
        Decision.Type decision = decisionType(current);
        if (decision == null) {
            return this.isRequestOpen(runContext, execution, parentTaskRun, current)
                ? this.resolveWaitState(runContext, execution, parentTaskRun)
                : this.beforeDecisionState(runContext, execution, parentTaskRun);
        }

        Optional<State.Type> branchState = this.resolveBranchState(runContext, execution, parentTaskRun, decision);

        if (branchState.isEmpty() || branchState.get().isTerminatedInError()) {
            return branchState;
        }

        Behavior behavior = runContext.render(this.behaviorFor(decision)).as(Behavior.class).orElse(Behavior.CONTINUE);
        return Optional.of(this.applyBehavior(behavior, branchState.get()));
    }

    private boolean decidesAfterTasks() {
        return !ListUtils.isEmpty(this.beforeDecision());
    }

    /**
     * The next tasks until the request is open, empty once the tasks before the decision all succeeded and {@link #openWhenReady}
     * opened it; a failed open runs errors and finally, as a failed task before the decision does.
     */
    private Optional<List<NextTaskRun>> beforeDecisionNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun, Map<String, Object> current) {
        if (!this.decidesAfterTasks()) {
            return Optional.empty();
        }
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        boolean succeeded = beforeState.isPresent() && !beforeState.get().isTerminatedInError();
        boolean openFailed = hasOpenFailed(current);
        if (succeeded && !openFailed) {
            return Optional.empty();
        }
        return Optional.of(FlowableUtils.resolveSequentialNexts(
            execution,
            FlowableUtils.resolveTasks(this.beforeDecision(), parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            beforeState.isPresent() ? FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun) : null,
            parentTaskRun,
            openFailed ? State.Type.FAILED : null
        ));
    }

    private static boolean hasOpenFailed(Map<String, Object> current) {
        return current.get(OPEN_ERROR_OUTPUT) != null;
    }

    /** Whether the review is waiting for a decision: no tasks before it, or they all succeeded and the request opened. */
    private boolean isRequestOpen(RunContext runContext, Execution execution, TaskRun parentTaskRun, Map<String, Object> current) {
        if (!this.decidesAfterTasks()) {
            return true;
        }
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        return beforeState.isPresent() && !beforeState.get().isTerminatedInError() && !hasOpenFailed(current);
    }

    /** The state while the request is not open: the tasks before the decision run, one of them failed, or the request failed to open. */
    private Optional<State.Type> beforeDecisionState(RunContext runContext, Execution execution, TaskRun parentTaskRun) {
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        if (beforeState.isEmpty()) {
            return Optional.empty();
        }
        return FlowableUtils.resolveState(
            execution,
            FlowableUtils.resolveTasks(this.beforeDecision(), parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun),
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning(),
            beforeState.get().isTerminatedInError() ? State.Type.SUCCESS : State.Type.FAILED
        );
    }

    /** Ignores allowFailure, so that a failed beforeDecision never lets the request be decided. */
    private Optional<State.Type> resolveBeforeDecisionState(RunContext runContext, Execution execution, TaskRun parentTaskRun) {
        return FlowableUtils.resolveState(execution, FlowableUtils.resolveTasks(this.beforeDecision(), parentTaskRun), null, null, parentTaskRun, runContext, false, false);
    }

    /** The Branch phase's own resolved state, before a configured behavior is mapped over it. */
    private Optional<State.Type> resolveBranchState(RunContext runContext, Execution execution, TaskRun parentTaskRun, Decision.Type decision) throws IllegalVariableEvaluationException {
        List<ResolvedTask> childTasks = FlowableUtils.resolveTasks(this.branchTasks(decision), parentTaskRun).stream()
            .filter(resolvedTask -> !resolvedTask.getTask().getDisabled())
            .toList();

        List<ResolvedTask> finallyTasks = FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun);

        // computeFinalState(null, ...) ignores real children, so an empty branch with a 'finally' must go through resolveState().
        if (ListUtils.isEmpty(childTasks) && ListUtils.isEmpty(finallyTasks)) {
            return Optional.of(execution.computeFinalState(null, parentTaskRun, this.isAllowFailure(), this.isAllowWarning()));
        }

        return FlowableUtils.resolveState(
            execution,
            childTasks,
            FlowableUtils.resolveTasks(this.getErrors(), parentTaskRun),
            finallyTasks,
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning()
        );
    }

    private Property<Behavior> behaviorFor(Decision.Type decision) {
        return switch (decision) {
            case APPROVED -> this.approveBehavior;
            case DENIED -> this.denyBehavior();
            case EXPIRED -> this.expireBehavior;
        };
    }

    /** A branch that resolved without error is mapped through the configured behavior; a genuine failure inside the branch is never hidden by it. */
    private State.Type applyBehavior(Behavior behavior, State.Type branchState) {
        return switch (behavior) {
            case CONTINUE -> branchState;
            case WARN -> State.Type.WARNING;
            case FAIL -> State.Type.FAILED;
            case SUCCEED -> State.Type.SUCCESS;
            case CANCEL -> State.Type.CANCELLED;
            case KILL -> State.Type.KILLED;
        };
    }

    /** Execution-level target state of a decided task run (SUCCEED/CANCEL/KILL only), empty when the branch itself failed. */
    @Override
    public Optional<State.Type> executionLevelOutcome(RunContext runContext, Execution execution, TaskRun taskRun) throws IllegalVariableEvaluationException {
        Decision.Type decision = decisionType(this.storedOutputs(runContext, taskRun));
        if (decision == null) {
            return Optional.empty();
        }

        Optional<State.Type> branchState = this.resolveBranchState(runContext, execution, taskRun, decision);
        if (branchState.isEmpty() || branchState.get().isTerminatedInError()) {
            return Optional.empty();
        }

        Behavior behavior = runContext.render(this.behaviorFor(decision)).as(Behavior.class).orElse(Behavior.CONTINUE);
        return switch (behavior) {
            case SUCCEED -> Optional.of(State.Type.SUCCESS);
            case CANCEL -> Optional.of(State.Type.CANCELLED);
            case KILL -> Optional.of(State.Type.KILLED);
            case CONTINUE, WARN, FAIL -> Optional.empty();
        };
    }

    /** PAUSING while onWait runs, its error state if onWait failed, PAUSED once it succeeded (immediately, when onWait is empty). */
    private Optional<State.Type> resolveWaitState(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        List<ResolvedTask> onWaitTasks = FlowableUtils.resolveTasks(this.onWait, parentTaskRun);
        if (ListUtils.isEmpty(onWaitTasks)) {
            return this.paused(runContext);
        }

        Optional<State.Type> waitResult = FlowableUtils.resolveState(
            execution,
            onWaitTasks,
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            null,
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning()
        );

        if (waitResult.isEmpty()) {
            return parentTaskRun.getState().getCurrent() == State.Type.PAUSING ? Optional.empty() : Optional.of(State.Type.PAUSING);
        }

        return waitResult.get().isTerminatedInError() ? waitResult : this.paused(runContext);
    }

    /** Renders {@code commentRequired} before pausing, so an invalid value fails the task instead of leaving a request no review can decide. */
    private Optional<State.Type> paused(RunContext runContext) throws IllegalVariableEvaluationException {
        runContext.render(this.commentRequired).as(CommentRequired.class);
        return Optional.of(State.Type.PAUSED);
    }

    private static Decision.Type decisionType(Map<String, Object> outputs) {
        Object decision = outputs.get(DECISION_OUTPUT);
        return decision == null ? null : Decision.Type.valueOf((String) decision);
    }

    /** The outputs saved for the task run, read again while the request may have been opened after the run context was built. */
    private Map<String, Object> storedOutputs(RunContext runContext, TaskRun taskRun) {
        Map<String, Object> current = MapUtils.emptyOnNull(runContext.currentOutput());
        if (!this.decidesAfterTasks() || current.get(DECISION_OUTPUT) != null || current.get(CASE_ID_OUTPUT) != null || hasOpenFailed(current)) {
            return current;
        }
        try {
            return ((DefaultRunContext) runContext).services().additionalService(TaskOutputService.class).getOutputs(taskRun);
        } catch (InternalException e) {
            throw new KestraRuntimeException("Cannot read the outputs of task run '%s'.".formatted(taskRun.getId()), e);
        }
    }

    /**
     * Once the tasks before the decision all succeeded, approves the request automatically or opens it, and saves the result on
     * the task run, since the run context of this executor pass was built before. An open that throws is saved as a failure, which
     * runs errors and finally. Returns the outputs of the task run.
     */
    private Map<String, Object> openWhenReady(RunContext runContext, Execution execution, TaskRun taskRun) {
        Map<String, Object> current = this.storedOutputs(runContext, taskRun);
        if (!this.decidesAfterTasks() || taskRun.getState().getCurrent() != State.Type.RUNNING
            || current.get(DECISION_OUTPUT) != null || current.get(CASE_ID_OUTPUT) != null || hasOpenFailed(current)) {
            return current;
        }
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, taskRun);
        if (beforeState.isEmpty() || beforeState.get().isTerminatedInError()) {
            return current;
        }

        Map<String, Object> defaults = new HashMap<>();
        Map<String, Object> opened;
        try {
            defaults.put(URL_OUTPUT, this.executionUrl(runContext));
            defaults.put(TITLE_OUTPUT, this.renderTitle(runContext));
            opened = this.autoApproved(runContext)
                ? Map.of(DECISION_OUTPUT, Decision.Type.APPROVED.name(), AUTO_OUTPUT, true)
                : this.open(runContext, execution, taskRun);
        } catch (Exception e) {
            runContext.logger().error("Failed to open the approval request of task run {}: {}", taskRun.getId(), e.getMessage(), e);
            opened = Map.of(OPEN_ERROR_OUTPUT, String.valueOf(e.getMessage()));
        }

        TaskOutputService taskOutputService = ((DefaultRunContext) runContext).services().additionalService(TaskOutputService.class);
        try {
            // The handler may have saved outputs of its own while opening the request.
            Map<String, Object> merged = MapUtils.merge(MapUtils.merge(defaults, taskOutputService.getOutputs(taskRun)), opened);
            taskOutputService.saveOutputs(taskRun, merged);
            return merged;
        } catch (InternalException e) {
            throw new KestraRuntimeException("Cannot save the outputs of task run '%s'.".formatted(taskRun.getId()), e);
        }
    }

    private Map<String, Object> open(RunContext runContext, Execution execution, TaskRun taskRun) throws Exception {
        Services services = ((DefaultRunContext) runContext).services();
        FlowInterface flow = services.additionalService(FlowMetaStoreInterface.class).findByExecution(execution)
            .orElseThrow(() -> new IllegalStateException("Cannot open the approval request: the flow of execution '%s' was not found.".formatted(execution.getId())));
        return this.openedOutputs(services.additionalService(ApprovalRequestHandler.class).open(flow, execution, taskRun, this, runContext), runContext);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Approval.Output outputs(RunContext runContext) throws Exception {
        Map<String, Object> current = runContext.currentOutput();
        Decision.Type decision = decisionType(MapUtils.emptyOnNull(current));
        if (decision == null && this.decidesAfterTasks()) {
            // resolveNexts saves the opening itself, after this run context was built: returning nothing keeps it.
            return null;
        }

        String title = current != null && current.get(TITLE_OUTPUT) != null ? (String) current.get(TITLE_OUTPUT) : this.renderTitle(runContext);
        String url = current != null && current.get(URL_OUTPUT) != null ? (String) current.get(URL_OUTPUT) : this.executionUrl(runContext);
        String caseId = current == null ? null : (String) current.get(CASE_ID_OUTPUT);

        if (decision == null) {
            if (!this.decidesAfterTasks() && this.autoApproved(runContext)) {
                return Output.builder().url(url).title(title).decision(Decision.Type.APPROVED).auto(true).build();
            }
            return Output.builder()
                .url(url)
                .title(title)
                .caseId(caseId)
                .build();
        }

        return Output.builder()
            .url(url)
            .title(title)
            .caseId(caseId)
            .decision(decision)
            .auto(Boolean.TRUE.equals(current.get(AUTO_OUTPUT)))
            .by((String) current.get(BY_OUTPUT))
            .on(current.get(ON_OUTPUT) == null ? null : Instant.parse(current.get(ON_OUTPUT).toString()))
            .comment((String) current.get(COMMENT_OUTPUT))
            .inputs((Map<String, Object>) current.get(INPUTS_OUTPUT))
            .due(current.get(DUE_OUTPUT) == null ? null : Instant.parse(current.get(DUE_OUTPUT).toString()))
            .build();
    }

    private String renderTitle(RunContext runContext) throws IllegalVariableEvaluationException {
        return this.title == null ? null : runContext.render(this.title).as(String.class).orElse(null);
    }

    private String executionUrl(RunContext runContext) {
        UriProvider uriProvider = ((DefaultRunContext) runContext).services().uriProvider();
        var flowInfo = runContext.flowInfo();
        var taskRunInfo = runContext.taskRunInfo();
        var uri = uriProvider.executionUrl(flowInfo.tenantId(), flowInfo.namespace(), flowInfo.id(), taskRunInfo.executionId());
        return uri == null ? null : uri.toString();
    }

    @Override
    public List<Input<?>> resumeInputs() {
        return this.inputs;
    }

    @Override
    public Map<String, Object> resumeOutputs(Map<String, Object> inputs, Resumed resumed, @Nullable Decision decision) {
        Output build = Output.builder()
            .decision(decision != null ? decision.type() : null)
            .auto(false)
            .by(resumed.by())
            .on(resumed.on().atZone(ZoneId.systemDefault()).toInstant())
            .comment(decision != null ? decision.comment() : null)
            .inputs(inputs)
            .build();

        return JacksonMapper.toMap(build);
    }

    @Override
    public State.Type resumedTaskRunState(State.Type newState) {
        return switch (newState) {
            case CANCELLED -> State.Type.CANCELLED;
            case KILLING -> State.Type.KILLED;
            default -> State.Type.RUNNING;
        };
    }

    @Override
    public Optional<ExecutionDelay> pauseDelay(TaskRun taskRun, RunContext runContext) throws IllegalVariableEvaluationException, InternalException {
        if (this.getTimeout() == null) {
            return Optional.empty();
        }

        Duration timeout = runContext.render(this.getTimeout()).as(Duration.class).orElse(null);
        if (timeout == null) {
            return Optional.empty();
        }

        // state is unused for Approval: the delay records expiredDecision() instead of resuming the task run.
        return Optional.of(
            ExecutionDelay.builder()
                .taskRunId(taskRun.getId())
                .executionId(taskRun.getExecutionId())
                .date(DateUtils.plusOrThrow(taskRun.getState().maxDate(), timeout))
                .state(State.Type.FAILED)
                .delayType(ExecutionDelay.DelayType.RESUME_FLOW)
                .build()
        );
    }

    @Override
    public Map<String, Object> created(FlowInterface flow, Execution execution, TaskRun taskRun, RunContext runContext) throws Exception {
        Services services = ((DefaultRunContext) runContext).services();
        ApprovalRequestHandler approvalRequestHandler = services.additionalService(ApprovalRequestHandler.class);
        approvalRequestHandler.validate(this);

        if (this.decidesAfterTasks() || services.additionalService(TaskOutputService.class).getOutputs(taskRun).get(DECISION_OUTPUT) != null) {
            return Map.of();
        }

        return this.openedOutputs(approvalRequestHandler.open(flow, execution, taskRun, this, runContext), runContext);
    }

    private Map<String, Object> openedOutputs(ApprovalRequestHandler.OpenedRequest opened, RunContext runContext) {
        Map<String, Object> outputs = new HashMap<>();
        if (opened.url() != null) {
            outputs.put(URL_OUTPUT, opened.url());
        }
        if (opened.caseId() != null) {
            outputs.put(CASE_ID_OUTPUT, opened.caseId());
            runContext.logger().info("Approval {} opened.", opened.caseId());
        }
        return outputs;
    }

    @Override
    public Map<String, Object> pausedOutputs(RunContext runContext, Optional<ExecutionDelay> delay) throws IllegalVariableEvaluationException {
        Map<String, Object> outputs = new HashMap<>();
        delay.ifPresent(d -> outputs.put(DUE_OUTPUT, d.getDate().toString()));
        outputs.put(COMMENT_REQUIRED_OUTPUT, runContext.render(this.commentRequired).as(CommentRequired.class).orElse(CommentRequired.NEVER).name());
        Map<String, String> decisionNames = this.renderDecisionNames(runContext);
        if (!decisionNames.isEmpty()) {
            outputs.put(DECISION_NAMES_OUTPUT, decisionNames);
        }
        return outputs;
    }

    // A name that fails to render is left out, so the dialog falls back to Approve or Deny instead of failing the task.
    private Map<String, String> renderDecisionNames(RunContext runContext) {
        if (this.decisions == null) {
            return Map.of();
        }
        Map<String, String> rendered = new HashMap<>(2);
        this.renderDecision(runContext, "approve", this.decisions.getApprove()).ifPresent(name -> rendered.put("approve", name));
        this.renderDecision(runContext, "deny", this.decisions.getDeny()).ifPresent(name -> rendered.put("deny", name));
        return rendered;
    }

    private Optional<String> renderDecision(RunContext runContext, String decision, Property<String> name) {
        try {
            return runContext.render(name).as(String.class);
        } catch (IllegalVariableEvaluationException e) {
            runContext.logger().warn("Cannot render the name of the '{}' decision: {}", decision, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<Decision> expiredDecision() {
        return Optional.of(new Decision(Decision.Type.EXPIRED, null));
    }

    @SuperBuilder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "The decision: APPROVED, DENIED or EXPIRED.")
        private Decision.Type decision;

        @Schema(title = "True when the request was approved automatically, without a reviewer.")
        private boolean auto;

        @Schema(title = "Username of the reviewer, empty when expired or auto-approved.")
        private String by;

        @Schema(title = "When the decision was made.")
        private Instant on;

        @Schema(title = "The reviewer's comment.")
        private String comment;

        @Schema(title = "Values entered in the review dialog.")
        private Map<String, Object> inputs;

        @Schema(title = "When the request expires without a decision, computed from `timeout`. Empty without one.")
        private Instant due;

        @Schema(title = "A link to the execution page.")
        private String url;

        @Schema(title = "The rendered request title. Enterprise Edition only.")
        private String title;

        @Schema(title = "Identifier of the approval case. Enterprise Edition only.")
        private String caseId;

        @Schema(title = "The rendered `commentRequired`, while the request waits for a decision.")
        private CommentRequired commentRequired;

        @Schema(title = "The rendered names of the decisions, while the request waits for a decision.")
        private Map<String, String> decisionNames;
    }

    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    @ToString
    public static class Assignment {
        @Schema(
            title = "Users allowed to review the request.",
            description = "Each item of the list can be a Pebble expression, such as `[\"{{ inputs.reviewer }}\"]`; an item rendering to an empty value is ignored. "
                + "A single expression for the whole list, such as `{{ inputs.reviewers }}` on an `ARRAY` input, must render to a JSON array: "
                + "a plain string such as `alice` or `alice,bob` fails the task, so put a single name inside a list instead."
        )
        private Property<List<String>> users;

        @Schema(
            title = "Groups allowed to review the request.",
            description = "Each item of the list can be a Pebble expression, such as `[\"{{ inputs.group }}\"]`; an item rendering to an empty value is ignored. "
                + "A single expression for the whole list, such as `{{ inputs.groups }}` on an `ARRAY` input, must render to a JSON array: "
                + "a plain string such as `ops` or `ops,dba` fails the task, so put a single name inside a list instead."
        )
        private Property<List<String>> groups;

        /** Renders the users and groups, dropping the ones that render to a blank value. */
        public Assignees render(RunContext runContext) throws IllegalVariableEvaluationException {
            return new Assignees(renderItems(runContext, this.users), renderItems(runContext, this.groups));
        }

        /** The users and groups written literally, leaving out a list or an item that is a Pebble expression, since who it names is only known once rendered. */
        public Assignees literal() {
            return new Assignees(literalItems(this.users), literalItems(this.groups));
        }

        /** False when both lists are unset or literally empty; an expression may still render to someone, so it counts as assigned. */
        public boolean hasAssignees() {
            return mayHaveItems(this.users) || mayHaveItems(this.groups);
        }

        private static List<String> renderItems(RunContext runContext, @Nullable Property<List<String>> items) throws IllegalVariableEvaluationException {
            // asList hands back a YAML item that is not a string, such as 2024, as it was parsed.
            List<?> rendered = runContext.render(items).asList(String.class);
            return rendered.stream()
                .filter(Objects::nonNull)
                .map(item -> String.valueOf(item).strip())
                .filter(item -> !item.isEmpty())
                .toList();
        }

        private static List<String> literalItems(@Nullable Property<List<String>> items) {
            if (items == null) {
                return List.of();
            }
            try {
                return Property.asStaticList(items, String.class).orElse(List.of()).stream()
                    .filter(item -> item != null && !PebbleUtil.containsOpeningBlockDelimiter(item))
                    .toList();
            } catch (IllegalVariableEvaluationException e) {
                return List.of();
            }
        }

        private static boolean mayHaveItems(@Nullable Property<List<String>> items) {
            if (items == null) {
                return false;
            }
            try {
                return Property.asStaticList(items, String.class).map(list -> !list.isEmpty()).orElse(true);
            } catch (IllegalVariableEvaluationException e) {
                return true;
            }
        }
    }

    public record Assignees(List<String> users, List<String> groups) {
    }

    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    @ToString
    public static class CaseConfig {
        @Schema(title = "Open an approval case for the request, true when unset.")
        private Property<Boolean> enabled;

        @Schema(title = "Identifier of an existing case of the same execution to reuse, for multi-step approvals.")
        private Property<String> id;

        @Schema(title = "Severity of the case.")
        private Property<String> severity;

        @Schema(title = "Description of the case.")
        private Property<String> description;

        @Schema(title = "Deadline of the case, defaults to `timeout`.")
        private Property<Duration> sla;

        @Schema(
            title = "Reuse the open approval case an earlier execution of this flow created with the same key.",
            description = "The case takes the new title and description and follows this execution's request; the execution that was waiting on it is killed, so only the latest request can be decided. Another flow using the same key gets its own case, and so does another request of the same execution, its loop iterations and its subflows included."
        )
        private Property<String> deduplicationKey;
    }

    public enum CommentRequired {
        NEVER,
        ALWAYS,
        ON_DENY,
        ON_APPROVE
    }

    public enum Behavior {
        CONTINUE,
        WARN,
        FAIL,
        SUCCEED,
        CANCEL,
        KILL
    }

    @Builder
    @Getter
    public static class Decisions {
        private Property<String> approve;

        private Property<String> deny;
    }
}
