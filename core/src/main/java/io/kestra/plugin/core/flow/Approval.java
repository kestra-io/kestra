package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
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
    private static final String OPEN_FAILED_OUTPUT = "openFailed";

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
                "approve", ListUtils.emptyOnNull(this.approveTasks()),
                "deny", ListUtils.emptyOnNull(this.denyTasks())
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
        Decision.Type decision = this.decisionType(runContext);
        if (decision == null && this.decidesAfterTasks()) {
            // the decision is taken from the outputs of beforeDecision before it is stored, so its branch may already run.
            return FlowableUtils.resolveTasks(ListUtils.concat(this.beforeDecision(), this.onWait, this.approveTasks()), parentTaskRun);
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
        Decision.Type decision = this.decisionType(runContext, execution, parentTaskRun);
        if (decision == null) {
            Optional<List<NextTaskRun>> beforeDecisionNexts = this.beforeDecisionNexts(runContext, execution, parentTaskRun);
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

        if (this.decisionType(runContext) == null) {
            this.recordAutoApproval(parentTaskRun, runContext);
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
        Decision.Type decision = this.decisionType(runContext, execution, parentTaskRun);
        if (decision == null) {
            return this.isRequestOpen(runContext, execution, parentTaskRun)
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

    /** The stored decision, or the automatic approval decided once beforeDecision succeeded, before it is stored. */
    private Decision.Type decisionType(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        Decision.Type stored = this.decisionType(runContext);
        if (stored != null || !this.decidesAfterTasks()) {
            return stored;
        }

        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        boolean succeeded = beforeState.isPresent() && !beforeState.get().isTerminatedInError();
        return succeeded && this.autoApproved(runContext) ? Decision.Type.APPROVED : null;
    }

    private boolean decidesAfterTasks() {
        return !ListUtils.isEmpty(this.beforeDecision());
    }

    /** The next tasks until the request is open, empty once it is; opens it once the tasks before the decision succeeded. */
    private Optional<List<NextTaskRun>> beforeDecisionNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (!this.decidesAfterTasks()) {
            return Optional.empty();
        }
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        boolean succeeded = beforeState.isPresent() && !beforeState.get().isTerminatedInError();
        if (succeeded) {
            // errors and finally only start once the open failed, so they mark a failed open that must not be retried.
            if (parentTaskRun.getState().getCurrent() == State.Type.RUNNING && !this.hasErrorsOrFinallyStarted(execution, parentTaskRun) && !this.hasOpenedCase(runContext, parentTaskRun)) {
                this.openRequest(execution, parentTaskRun, runContext);
            }
            if (!this.hasOpenFailed(runContext, parentTaskRun)) {
                return Optional.empty();
            }
        }
        return Optional.of(FlowableUtils.resolveSequentialNexts(
            execution,
            FlowableUtils.resolveTasks(this.beforeDecision(), parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            beforeState.isPresent() ? FlowableUtils.resolveTasks(this.finallyTasks(), parentTaskRun) : null,
            parentTaskRun,
            succeeded ? State.Type.FAILED : null
        ));
    }

    /** Whether the review is waiting for a decision: no tasks before it, or they all succeeded and the request opened. */
    private boolean isRequestOpen(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (!this.decidesAfterTasks()) {
            return true;
        }
        Optional<State.Type> beforeState = this.resolveBeforeDecisionState(runContext, execution, parentTaskRun);
        return beforeState.isPresent() && !beforeState.get().isTerminatedInError() && !this.hasOpenFailed(runContext, parentTaskRun);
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

    private void recordAutoApproval(TaskRun taskRun, RunContext runContext) throws IllegalVariableEvaluationException {
        this.mergeOutputs(taskRun, runContext, Map.of("decision", Decision.Type.APPROVED.name(), "auto", true));
    }

    private boolean hasErrorsOrFinallyStarted(Execution execution, TaskRun parentTaskRun) {
        return !execution.findTaskRunByTasks(FlowableUtils.resolveTasks(ListUtils.concat(this.errors, this.finallyTasks()), parentTaskRun), parentTaskRun).isEmpty();
    }

    /** Records a failure instead of throwing it, since the executor only logs what {@link #resolveNexts} throws and the task would stay paused. */
    private void openRequest(Execution execution, TaskRun taskRun, RunContext runContext) throws IllegalVariableEvaluationException {
        Services services = ((DefaultRunContext) runContext).services();
        try {
            FlowInterface flow = services.additionalService(FlowMetaStoreInterface.class).findByExecution(execution).orElseThrow();
            ApprovalRequestHandler.OpenedRequest opened = services.additionalService(ApprovalRequestHandler.class).open(flow, execution, taskRun, this, runContext);
            Map<String, Object> outputs = new HashMap<>();
            if (opened.url() != null) {
                outputs.put("url", opened.url());
            }
            if (opened.caseId() != null) {
                outputs.put("caseId", opened.caseId());
                runContext.logger().info("Approval {} opened.", opened.caseId());
            }
            this.mergeOutputs(taskRun, runContext, outputs);
        } catch (Exception e) {
            runContext.logger().error("Unable to open the approval request: {}", e.getMessage(), e);
            this.mergeOutputs(taskRun, runContext, Map.of(OPEN_FAILED_OUTPUT, true));
        }
    }

    /** Whether a case is already recorded for this request, so another executor pass on a still RUNNING task run does not open a second one. */
    private boolean hasOpenedCase(RunContext runContext, TaskRun taskRun) throws IllegalVariableEvaluationException {
        return this.storedOutputs(runContext, taskRun).get("caseId") != null;
    }

    /** Read from the stored outputs, since the run context's outputs predate what {@link #openRequest} saved in the same pass. */
    private boolean hasOpenFailed(RunContext runContext, TaskRun taskRun) throws IllegalVariableEvaluationException {
        return Boolean.TRUE.equals(this.storedOutputs(runContext, taskRun).get(OPEN_FAILED_OUTPUT));
    }

    private Map<String, Object> storedOutputs(RunContext runContext, TaskRun taskRun) throws IllegalVariableEvaluationException {
        TaskOutputService taskOutputService = ((DefaultRunContext) runContext).services().additionalService(TaskOutputService.class);
        try {
            return MapUtils.emptyOnNull(taskOutputService.getOutputs(taskRun));
        } catch (InternalException e) {
            throw new IllegalVariableEvaluationException(e);
        }
    }

    private void mergeOutputs(TaskRun taskRun, RunContext runContext, Map<String, Object> outputs) throws IllegalVariableEvaluationException {
        if (outputs.isEmpty()) {
            return;
        }
        TaskOutputService taskOutputService = ((DefaultRunContext) runContext).services().additionalService(TaskOutputService.class);
        try {
            taskOutputService.saveOutputs(taskRun, MapUtils.merge(taskOutputService.getOutputs(taskRun), outputs));
        } catch (InternalException e) {
            throw new IllegalVariableEvaluationException(e);
        }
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
        Decision.Type decision = this.decisionType(runContext, execution, taskRun);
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

    @SuppressWarnings("unchecked")
    private Decision.Type decisionType(RunContext runContext) {
        Map<String, Object> outputs = runContext.currentOutput();
        Object decision = outputs == null ? null : outputs.get("decision");
        return decision == null ? null : Decision.Type.valueOf((String) decision);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Approval.Output outputs(RunContext runContext) throws Exception {
        Map<String, Object> current = runContext.currentOutput();
        Decision.Type decision = this.decisionType(runContext);

        String title = current != null && current.get("title") != null ? (String) current.get("title") : this.renderTitle(runContext);
        String url = current != null && current.get("url") != null ? (String) current.get("url") : this.executionUrl(runContext);
        String caseId = current == null ? null : (String) current.get("caseId");

        if (decision == null) {
            // with beforeDecision, the automatic approval is stored once it ran, since its outputs do not exist yet.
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
            .auto(Boolean.TRUE.equals(current.get("auto")))
            .by((String) current.get("by"))
            .on(current.get("on") == null ? null : Instant.parse(current.get("on").toString()))
            .comment((String) current.get("comment"))
            .inputs((Map<String, Object>) current.get("inputs"))
            .due(current.get("due") == null ? null : Instant.parse(current.get("due").toString()))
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

        if (this.decidesAfterTasks() || services.additionalService(TaskOutputService.class).getOutputs(taskRun).get("decision") != null) {
            return Map.of();
        }

        ApprovalRequestHandler.OpenedRequest opened = approvalRequestHandler.open(flow, execution, taskRun, this, runContext);
        Map<String, Object> outputs = new HashMap<>();
        if (opened.url() != null) {
            outputs.put("url", opened.url());
        }
        if (opened.caseId() != null) {
            outputs.put("caseId", opened.caseId());
            runContext.logger().info("Approval {} opened.", opened.caseId());
        }
        return outputs;
    }

    @Override
    public Map<String, Object> pausedOutputs(RunContext runContext, Optional<ExecutionDelay> delay) throws IllegalVariableEvaluationException {
        Map<String, Object> outputs = new HashMap<>();
        delay.ifPresent(d -> outputs.put("due", d.getDate().toString()));
        outputs.put("commentRequired", runContext.render(this.commentRequired).as(CommentRequired.class).orElse(CommentRequired.NEVER).name());
        return outputs;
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
    }

    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    @ToString
    public static class Assignment {
        @Schema(title = "Users allowed to review the request.")
        private List<String> users;

        @Schema(title = "Groups allowed to review the request.")
        private List<String> groups;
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
            title = "Reuse the open approval case created with the same key, from any execution.",
            description = "The case takes the new title and description and follows this execution's request; the execution that was waiting on it is killed, so only the latest request can be decided."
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
