package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.tasks.TaskForExecution;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.tasks.test.ApprovalAfterTask;
import io.kestra.core.utils.ListUtils;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@KestraTest(startRunner = true)
public class ApprovalTest {

    @Inject
    TestRunnerUtils runnerUtils;
    @Inject
    Suite suite;
    @Inject
    ExecutionService executionService;
    @Inject
    FlowRepositoryInterface flowRepository;
    @Inject
    ExecutionRepositoryInterface executionRepository;
    @Inject
    TaskOutputService taskOutputService;

    @Test
    void shouldLinkTheTaskToTheClusterEndWhenItHasNoBranch() throws Exception {
        Approval approval = Approval.builder().id("approval").type(Approval.class.getName()).build();

        GraphCluster graph = approval.tasksTree(null, null, null);

        assertThat(graph.getGraph().edges()).anyMatch(edge -> edge.getSource() == graph.getTaskNode() && edge.getTarget() == graph.getEnd());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRunOnApproveWhenApproved() throws Exception {
        Map<String, Object> outputs = suite.approve(runnerUtils);
        assertThat((String) outputs.get("url")).contains("/executions/");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRunOnDenyWhenDenied() throws Exception {
        Map<String, Object> outputs = suite.deny(runnerUtils);
        assertThat((String) outputs.get("url")).contains("/executions/");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-in-loop.yaml" })
    void shouldCompleteTheParentExecutionWhenAnApprovalInALoopIterationIsApproved() throws Exception {
        Execution parent = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-in-loop", null, null, Duration.ofSeconds(30));
        Execution sub = executionRepository.findLoopSubExecutions(MAIN_TENANT, parent.getId(), "each_task").getFirst();
        Flow flow = flowRepository.findByExecution(sub);
        String taskRunId = sub.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(sub, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null), Map.of());
        runnerUtils.emitAndAwaitExecution(e -> e.getState().isTerminated(), decided);
        Execution result = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), parent);

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(result.findTaskRunsByTaskId("last")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-in-loop.yaml" })
    void shouldEndTheLoopCancelledAndRunTheNextTaskWhenAnApprovalInALoopIterationIsCancelled() throws Exception {
        Execution parent = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-in-loop", null, null, Duration.ofSeconds(30));
        Execution sub = executionRepository.findLoopSubExecutions(MAIN_TENANT, parent.getId(), "each_task").getFirst();
        Flow flow = flowRepository.findByExecution(sub);
        String taskRunId = sub.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution cancelled = executionService.cancelApproval(sub, flow, taskRunId, null, false);
        runnerUtils.emitAndAwaitExecution(e -> e.getState().isTerminated(), cancelled);
        Execution result = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), parent);

        assertThat(result.findTaskRunsByTaskId("each_task").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(result.findTaskRunsByTaskId("last")).hasSize(1);
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-in-loop-expire.yaml" })
    void shouldEndTheLoopCancelledAndRunTheNextTaskWhenAnApprovalInALoopIterationExpires() throws Exception {
        Execution parent = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-in-loop-expire", null, null, Duration.ofSeconds(30));

        Execution result = runnerUtils.awaitExecution(e -> e.getId().equals(parent.getId()) && e.getState().isTerminated(), parent, Duration.ofSeconds(30));

        assertThat(result.findTaskRunsByTaskId("each_task").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(result.findTaskRunsByTaskId("last")).hasSize(1);
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-always.yaml" })
    void shouldThrowWhenCommentRequiredAlwaysAndCommentMissing() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-always", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        assertThatThrownBy(() -> executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null), Map.of()
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseResumeAndForceRunOfAnApprovalWithoutDecision() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);

        assertThatThrownBy(() -> executionService.resume(execution, flow, State.Type.RUNNING, PausableTask.Resumed.now()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("review");
        assertThatThrownBy(() -> executionService.forceRun(execution, flow))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("review");
    }

    @ParameterizedTest
    @ValueSource(strings = { "approval-pause-mix-first", "approval-pause-mix-last" })
    @LoadFlows({ "flows/valids/approval-pause-mix-first.yaml", "flows/valids/approval-pause-mix-last.yaml" })
    void shouldResumeThePauseWhateverTheOrderOfAnApprovalPausedBesideIt(String flowId) throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", flowId, null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);

        Execution resumed = executionService.resume(execution, flow, State.Type.RUNNING, PausableTask.Resumed.now());

        assertThat(resumed.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(resumed.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(executionService.isPausedOnApproval(resumed, flow)).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-pause-inputs-mix.yaml" })
    void shouldAskTheResumeInputsOfThePauseRatherThanTheApprovalInputsWhenBothArePaused() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-pause-inputs-mix", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);

        var resumeInputs = executionService.validateForResume(execution, flow).block();

        assertThat(resumeInputs).extracting(i -> i.input().getId()).containsExactly("ticket");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldCancelTheExecutionWithoutRunningAnyBranchWhenTheApprovalIsCancelled() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution cancelled = executionService.cancelApproval(execution, flow, taskRunId, null, false);

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && ListUtils.emptyOnNull(e.getTaskRunList()).stream().allMatch(t -> t.getState().isTerminated()),
            cancelled
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("last")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-flow-finally-deny.yaml" })
    void shouldRunTheFlowFinallyWhenTheApprovalIsDenied() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-flow-finally-deny", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("denied")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("after")).hasSize(1).allMatch(t -> t.getState().getCurrent() == State.Type.SKIPPED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("cleanup").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-flow-finally-expire.yaml" })
    void shouldRunTheFlowFinallyWhenTheApprovalExpires() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-flow-finally-expire", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();

        execution = runnerUtils.awaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            execution,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("after")).hasSize(1).allMatch(t -> t.getState().getCurrent() == State.Type.SKIPPED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("cleanup").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-flow-finally-succeed.yaml" })
    void shouldRunTheFlowFinallyWhenTheApprovalSucceedsTheExecution() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-flow-finally-succeed", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("after")).hasSize(1).allMatch(t -> t.getState().getCurrent() == State.Type.SKIPPED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-flow-finally-deny.yaml" })
    void shouldNotRunTheFlowFinallyWhenTheApprovalIsCancelled() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-flow-finally-deny", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution cancelled = executionService.cancelApproval(execution, flow, taskRunId, null, false);

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            cancelled,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-ee-property.yaml" })
    void shouldFailWhenAnEnterpriseOnlyPropertyIsUsed() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-ee-property", null, null, Duration.ofSeconds(30));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-ee-property-run-if-false.yaml" })
    void shouldSkipAnApprovalUsingAnEnterpriseOnlyPropertyWhenRunIfIsFalse() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-ee-property-run-if-false", null, null, Duration.ofSeconds(30));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.SKIPPED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldKillAnExecutionPausedOnAnApproval() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);

        Execution killing = executionService.kill(execution, flow);

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.KILLED
                && ListUtils.emptyOnNull(e.getTaskRunList()).stream().allMatch(t -> t.getState().isTerminated()),
            killing
        );

        TaskRun approval = execution.findTaskRunsByTaskId("approval").getFirst();
        assertThat(approval.getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(taskOutputService.getOutputs(approval)).containsKey("url");
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-on-deny.yaml" })
    void shouldAllowApprovalWithoutCommentWhenCommentRequiredOnDeny() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-on-deny", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-on-deny.yaml" })
    void shouldThrowWhenCommentRequiredOnDenyAndDenyingWithoutComment() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-on-deny", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        assertThatThrownBy(() -> executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, null), Map.of()
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-expression.yaml" })
    void shouldExposeTheRenderedCommentRequiredWhileWaitingForADecision() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-expression", null, null, Duration.ofSeconds(30));

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());

        assertThat(outputs.get("commentRequired")).isEqualTo("ON_DENY");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-expression.yaml" })
    void shouldExposeTheRenderedDecisionNamesWhileWaitingForADecision() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-expression", null, null, Duration.ofSeconds(30));

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());

        assertThat(outputs.get(Approval.DECISION_NAMES_OUTPUT)).isEqualTo(Map.of("approve", "Ship it", "deny", "ON_DENY"));
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-from-onwait.yaml" })
    void shouldKeepTheOutputsAndRenderCommentRequiredAfterOnWaitWhenItReadsAnOnWaitOutput() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-comment-from-onwait", null, null, Duration.ofSeconds(30));

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());

        assertThat((String) outputs.get("url")).contains("/executions/");
        assertThat(outputs.get("commentRequired")).isEqualTo("ALWAYS");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-expression.yaml" })
    void shouldFailTheApprovalInsteadOfPausingWhenCommentRequiredRendersAnInvalidValue() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-comment-expression", null,
            (flow, e) -> Map.of("commentRequired", "BOGUS"));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-inputs.yaml" })
    @SuppressWarnings("unchecked")
    void shouldStoreDecisionInputsInOutputs() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-inputs", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of("reason", "urgent fix")
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat((Map<String, Object>) outputs.get("inputs")).containsEntry("reason", "urgent fix");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-empty-wait.yaml" })
    void shouldPauseImmediatelyWhenOnWaitIsEmpty() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-empty-wait", null, null, Duration.ofSeconds(30));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-parallel.yaml" })
    void shouldPauseSiblingApprovalsIndependently() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-parallel", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approvalA").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approvalB").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        String taskRunIdA = execution.findTaskRunsByTaskId("approvalA").getFirst().getId();
        String taskRunIdB = execution.findTaskRunsByTaskId("approvalB").getFirst().getId();

        Execution decidedA = executionService.decide(
            execution, flow, taskRunIdA, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );
        Execution decidedB = executionService.decide(
            decidedA, flow, taskRunIdB, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decidedB
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("approvedA")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("approvedB")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-url-merge.yaml" })
    void shouldExposeUrlToOnApproveTasks() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-url-merge", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        Map<String, Object> approvedOutputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approved").getFirst());
        assertThat((String) approvedOutputs.get("value")).contains("/executions/");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRecordReviewerIdentityWhenResumedProvided() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of(),
            PausableTask.Resumed.now("alice", State.Type.RUNNING), true
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat(outputs.get("by")).isEqualTo("alice");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseASecondDecisionOnTheSameTaskRun() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        assertThatThrownBy(() -> executionService.decide(
            decided, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "changed my mind"), Map.of()
        )).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("is not paused");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-auto-approve.yaml" })
    void shouldSkipWaitAndApproveAutomaticallyWhenAutoApproveIsTrue() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-auto-approve");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getState().getHistories().stream().map(State.History::getState))
            .doesNotContain(State.Type.PAUSING, State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getHistories().stream().map(State.History::getState))
            .doesNotContain(State.Type.PAUSING, State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("notify")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat(outputs.get("decision")).isEqualTo("APPROVED");
        assertThat(outputs.get("auto")).isEqualTo(true);
        assertThat(outputs.get("by")).isNull();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-auto-approve-conditional.yaml" })
    void shouldRenderAutoApprovePerExecutionNotFromAFirstRenderCache() throws Exception {
        Execution first = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-auto-approve-conditional", null,
            (flow, execution) -> Map.of("autoApprove", true));
        assertThat(first.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Execution second = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-auto-approve-conditional", null,
            (flow, execution) -> Map.of("autoApprove", false), Duration.ofSeconds(30));
        assertThat(second.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    void shouldMarkATaskExtendingApprovalAsAnApprovalForTheExecutionPage() {
        ApprovalAfterTask task = ApprovalAfterTask.builder().id("approval").type(ApprovalAfterTask.class.getName()).build();

        assertThat(TaskForExecution.of(task).getApproval()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldApproveAutomaticallyFromTheOutputsOfTheTasksBeforeTheDecision() throws Exception {
        Execution execution = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null,
            (flow, e) -> Map.of("auto", true)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getState().getHistories().stream().map(State.History::getState)).doesNotContain(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst()))
            .containsEntry("decision", "APPROVED")
            .containsEntry("auto", true);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldFailWithoutAskingForADecisionWhenATaskBeforeTheDecisionFails() throws Exception {
        Execution execution = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null,
            (flow, e) -> Map.of("fail", true, "auto", true)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getState().getHistories().stream().map(State.History::getState)).doesNotContain(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approval_prepare")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-after-loop.yaml" })
    void shouldWaitBetweenTheAttemptsOfALoopUntilBeforeTheDecision() throws Exception {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT, "io.kestra.tests", "approval-after-loop", null, null, Duration.ofSeconds(30),
            e -> e.getState().isPaused() && e.findTaskRunsByTaskId("approval_loop").stream().anyMatch(taskRun -> taskRun.getState().isSuccess())
        );

        TaskRun loop = execution.findTaskRunsByTaskId("approval_loop").getFirst();
        assertThat(taskOutputService.getOutputs(loop)).containsEntry("iterationCount", 3);
        List<State.History> histories = loop.getState().getHistories();
        List<Duration> pauses = new ArrayList<>();
        for (int i = 0; i < histories.size() - 1; i++) {
            if (histories.get(i).getState() == State.Type.PAUSED) {
                pauses.add(Duration.between(histories.get(i).getDate(), histories.get(i + 1).getDate()));
            }
        }
        assertThat(pauses).hasSize(2).allSatisfy(pause -> assertThat(pause).isGreaterThanOrEqualTo(Duration.ofMillis(900)));

        Flow flow = flowRepository.findByExecution(execution);
        Execution decided = executionService.decide(
            execution, flow, execution.findTaskRunsByTaskId("approval").getFirst().getId(), new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );
        Execution ended = runnerUtils.emitAndAwaitExecution(e -> e.getState().isTerminated(), decided, Duration.ofSeconds(30));
        assertThat(ended.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(ended.findTaskRunsByTaskId("approved")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-expire.yaml" })
    void shouldExpireWithDefaultBehaviorWhenTimeoutElapses() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-expire", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Instant pausedAt = execution.getState().getHistories().stream()
            .filter(history -> history.getState() == State.Type.PAUSED)
            .findFirst()
            .orElseThrow()
            .getDate();

        execution = runnerUtils.awaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && ListUtils.emptyOnNull(e.getTaskRunList()).stream().allMatch(t -> t.getState().isTerminated()),
            execution,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
        TaskRun cleanup = execution.findTaskRunsByTaskId("cleanup").getFirst();
        assertThat(cleanup.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        TaskRun approval = execution.findTaskRunsByTaskId("approval").getFirst();
        assertThat(approval.getState().getEndDate()).isPresent();
        assertThat(cleanup.getState().getEndDate()).isPresent();
        assertThat(approval.getState().getEndDate().get()).isAfterOrEqualTo(cleanup.getState().getEndDate().get());

        Map<String, Object> outputs = taskOutputService.getOutputs(approval);
        assertThat(outputs.get("decision")).isEqualTo("EXPIRED");
        assertThat(outputs.get("auto")).isEqualTo(false);
        assertThat(outputs.get("by")).isNull();
        assertThat((String) outputs.get("due")).isNotNull();
        Instant due = Instant.parse((String) outputs.get("due"));
        assertThat(due).isCloseTo(pausedAt.plusSeconds(1), within(500, ChronoUnit.MILLIS));
    }

    @Test
    @LoadFlows({ "flows/valids/approval-expire-no-finally.yaml" })
    void shouldExpireWithDefaultBehaviorWhenNoFinallyIsConfigured() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-expire-no-finally", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();

        execution = runnerUtils.awaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            execution,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat(outputs.get("decision")).isEqualTo("EXPIRED");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-expire-parallel-sibling.yaml" })
    void shouldNotExpireADecisionAlreadyMadeWhileASiblingIsStillRunning() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-expire-parallel-sibling", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        // The sleeping sibling keeps the execution RUNNING well past the approval's timeout, so the
        // matured delay is processed while the execution is NOT terminated and the approval task run is
        // no longer PAUSED — exactly the case the processor's not-currently-paused guard must catch.
        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat(outputs.get("decision")).isEqualTo("APPROVED");
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-deny-behavior-cancel.yaml" })
    void shouldCancelExecutionOnDenyByDefault() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-deny-behavior-cancel", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("denied")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("after")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-approve-behavior-succeed-with-failing-onapprove.yaml" })
    void shouldNotHideAFailingBranchBehindTheConfiguredBehavior() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-approve-behavior-succeed-with-failing-onapprove", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-deny-behavior-kill.yaml" })
    void shouldKillRunningSiblingsWhenDenyBehaviorIsKill() throws Exception {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT, "io.kestra.tests", "approval-deny-behavior-kill", null, null, Duration.ofSeconds(30),
            e -> e.findTaskRunsByTaskId("approval").stream().anyMatch(t -> t.getState().getCurrent() == State.Type.PAUSED)
                && e.findTaskRunsByTaskId("sleep").stream().anyMatch(t -> t.getState().isRunning())
        );
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && e.findTaskRunsByTaskId("sleep").stream().allMatch(t -> t.getState().isTerminated()),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-deny-behavior-cancel-with-running-sibling.yaml" })
    void shouldLetARunningSiblingFinishWhenDenyBehaviorIsCancel() throws Exception {
        Execution execution = runnerUtils.runOneUntil(
            MAIN_TENANT, "io.kestra.tests", "approval-deny-behavior-cancel-with-running-sibling", null, null, Duration.ofSeconds(30),
            e -> e.findTaskRunsByTaskId("approval").stream().anyMatch(t -> t.getState().getCurrent() == State.Type.PAUSED)
                && e.findTaskRunsByTaskId("sleep").stream().anyMatch(t -> t.getState().isRunning())
        );
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && e.findTaskRunsByTaskId("sleep").stream().allMatch(t -> t.getState().isTerminated()),
            decided,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("sleep").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-parallel.yaml" })
    void shouldCancelTheWholeExecutionEvenWhenASiblingApprovalIsApproved() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-parallel", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunIdA = execution.findTaskRunsByTaskId("approvalA").getFirst().getId();
        String taskRunIdB = execution.findTaskRunsByTaskId("approvalB").getFirst().getId();

        // markAs keeps the execution PAUSED while any sibling is still PAUSED (shared with Pause), so
        // neither branch runs until both are decided.
        Execution decidedA = executionService.decide(
            execution, flow, taskRunIdA, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );
        Execution decidedB = executionService.decide(
            decidedA, flow, taskRunIdB, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decidedB
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("deniedA")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-parallel-approved-sibling.yaml" })
    void shouldEndAnApprovedSiblingApprovalWhenAnotherApprovalCancelsTheExecution() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-parallel-approved-sibling", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunIdA = execution.findTaskRunsByTaskId("approvalA").getFirst().getId();
        String taskRunIdB = execution.findTaskRunsByTaskId("approvalB").getFirst().getId();

        Execution decidedA = executionService.decide(
            execution, flow, taskRunIdA, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );
        Execution decidedB = executionService.decide(
            decidedA, flow, taskRunIdB, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && e.findTaskRunsByTaskId("approvedA").stream().allMatch(t -> t.getState().isTerminated()),
            decidedB,
            Duration.ofSeconds(30)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.getTaskRunList()).allMatch(t -> t.getState().isTerminated());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-approve-behavior-succeed.yaml" })
    void shouldSucceedTheWholeExecutionWhenApproveBehaviorIsSucceed() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-approve-behavior-succeed", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("after")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-approve-behavior-fail.yaml" })
    void shouldFailTheWholeExecutionThroughFlowLevelErrorsWhenApproveBehaviorIsFail() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-approve-behavior-fail", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-finally-fail.yaml" })
    void shouldRunFinallyOnceWhenOnWaitFailsWithoutAllowFailure() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-finally-fail");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-finally-allow-failure.yaml" })
    void shouldPauseAndRunFinallyOnceWhenOnWaitFailsWithAllowFailure() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-finally-allow-failure", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).isEmpty();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-finally-success.yaml" })
    void shouldRunFinallyOnceAfterBranchOnSuccessPath() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-finally-success", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        assertThat(execution.findTaskRunsByTaskId("cleanup")).isEmpty();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().getCurrent() == State.Type.SUCCESS,
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"APPROVED", "DENIED"})
    @LoadFlows({ "flows/valids/approval-finally-no-branch.yaml" })
    void shouldRunFinallyAndEndWhenTheDecidedBranchIsNotDefined(String decisionType) throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-finally-no-branch", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution decided = executionService.decide(
            execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.valueOf(decisionType), "ok"), Map.of()
        );

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated(),
            decided
        );

        assertThat(execution.getState().getCurrent()).isEqualTo("APPROVED".equals(decisionType) ? State.Type.SUCCESS : State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("last")).hasSize("APPROVED".equals(decisionType) ? 1 : 0);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-finally-no-branch.yaml" })
    void shouldNotRunFinallyWhenTheApprovalIsCancelled() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-finally-no-branch", null, null, Duration.ofSeconds(30));
        String executionId = execution.getId();
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        Execution cancelled = executionService.cancelApproval(execution, flow, taskRunId, null, false);

        execution = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(executionId) && e.getState().isTerminated()
                && ListUtils.emptyOnNull(e.getTaskRunList()).stream().allMatch(t -> t.getState().isTerminated()),
            cancelled
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).isEmpty();
    }

    @Singleton
    public static class Suite {
        @Inject
        ExecutionService executionService;

        @Inject
        FlowRepositoryInterface flowRepository;

        @Inject
        TaskOutputService taskOutputService;

        public Map<String, Object> approve(TestRunnerUtils runnerUtils) throws Exception {
            Map<String, Object> outputs = decide(runnerUtils, PausableTask.Decision.Type.APPROVED, "looks good");

            assertThat(outputs.get("decision")).isEqualTo("APPROVED");
            assertThat(outputs.get("comment")).isEqualTo("looks good");

            return outputs;
        }

        public Map<String, Object> deny(TestRunnerUtils runnerUtils) throws Exception {
            Map<String, Object> outputs = decide(runnerUtils, PausableTask.Decision.Type.DENIED, "needs changes");

            assertThat(outputs.get("decision")).isEqualTo("DENIED");
            assertThat(outputs.get("comment")).isEqualTo("needs changes");

            return outputs;
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> decide(TestRunnerUtils runnerUtils, PausableTask.Decision.Type decisionType, String comment) throws Exception {
            // Given — the execution runs the Approval's onWait tasks before pausing
            Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-basic", null, null, Duration.ofSeconds(30));
            String executionId = execution.getId();
            Flow flow = flowRepository.findByExecution(execution);

            // Then — the Approval and its execution were PAUSING while onWait ran, then PAUSED once it finished
            assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
            assertThat(execution.getState().getHistories().stream().map(State.History::getState)).contains(State.Type.PAUSING);
            assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getHistories().stream().map(State.History::getState))
                .containsSubsequence(State.Type.RUNNING, State.Type.PAUSING, State.Type.PAUSED);
            assertThat(execution.findTaskRunsByTaskId("notify")).hasSize(1);
            assertThat(execution.findTaskRunsByTaskId("notify").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

            String approvalTaskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

            // When — the request is decided
            Execution decided = executionService.decide(
                execution,
                flow,
                approvalTaskRunId,
                new PausableTask.Decision(decisionType, comment),
                Map.of()
            );

            execution = runnerUtils.emitAndAwaitExecution(
                e -> e.getId().equals(executionId) && e.getState().isTerminated(),
                decided
            );

            // Then — only the decided branch ran; the default denyBehavior (CANCEL) ends a denial CANCELLED.
            if (decisionType == PausableTask.Decision.Type.APPROVED) {
                assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
                assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
                assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
            } else {
                assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
                assertThat(execution.findTaskRunsByTaskId("denied")).hasSize(1);
                assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
            }

            Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
            assertThat(outputs.get("auto")).isEqualTo(false);
            assertThat(outputs.get("by")).isNull();
            assertThat(outputs.get("on")).isNotNull();

            return outputs;
        }
    }
}
