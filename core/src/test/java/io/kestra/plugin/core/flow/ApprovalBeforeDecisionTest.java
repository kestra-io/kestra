package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.MapUtils;

import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@KestraTest(startRunner = true)
class ApprovalBeforeDecisionTest {
    private static final Set<String> FAILED_ONCE = ConcurrentHashMap.newKeySet();
    private static final String HANDLER_OUTPUT = "savedByTheHandler";

    @Inject
    TestRunnerUtils runnerUtils;
    @Inject
    ExecutionService executionService;
    @Inject
    FlowRepositoryInterface flowRepository;
    @Inject
    ApprovalRequestHandler approvalRequestHandler;
    @Inject
    RunContextFactory runContextFactory;
    @Inject
    TaskOutputService taskOutputService;

    @MockBean(ApprovalRequestHandler.class)
    ApprovalRequestHandler approvalRequestHandler() throws Exception {
        ApprovalRequestHandler handler = spy(new ApprovalRequestHandler.NoopApprovalRequestHandler());
        doAnswer(invocation -> {
            Execution execution = invocation.getArgument(1);
            if (Boolean.TRUE.equals(MapUtils.emptyOnNull(execution.getInputs()).get("failOpen"))) {
                throw new IllegalArgumentException("The assignment names a user that does not exist.");
            }
            if (Boolean.TRUE.equals(MapUtils.emptyOnNull(execution.getInputs()).get("failOpenOnce")) && FAILED_ONCE.add(execution.getId())) {
                throw new IllegalStateException("The case service is unavailable.");
            }
            if (execution.findTaskRunsByTaskId("approval_prepare").stream().noneMatch(taskRun -> taskRun.getState().getCurrent() == State.Type.SUCCESS)) {
                throw new IllegalStateException("The request was opened before approval_prepare succeeded.");
            }
            invocation.callRealMethod();
            TaskRun taskRun = invocation.getArgument(2);
            taskOutputService.saveOutputs(taskRun, MapUtils.merge(taskOutputService.getOutputs(taskRun), Map.of(HANDLER_OUTPUT, true)));
            return new ApprovalRequestHandler.OpenedRequest(null, "case-" + execution.getId());
        }).when(handler).open(any(), any(), any(), any(), any());
        doNothing().when(handler).validate(any());
        return handler;
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldOpenTheRequestOnceAfterTheTasksBeforeTheDecisionSucceeded() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, null, Duration.ofSeconds(30));

        assertThat(paused.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(paused.findTaskRunsByTaskId("approved")).isEmpty();

        Execution decided = executionService.decide(
            paused,
            flowRepository.findByExecution(paused),
            paused.findTaskRunsByTaskId("approval").getFirst().getId(),
            new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null),
            Map.of()
        );
        Execution done = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(paused.getId()) && e.getState().isTerminated(), decided);

        assertThat(done.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(done.findTaskRunsByTaskId("approved")).hasSize(1);
        verify(approvalRequestHandler, times(1)).open(any(), argThat(e -> e.getId().equals(paused.getId())), any(), any(), any());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldKeepTheOutputsTheHandlerSavesWhenItOpensTheRequest() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, null, Duration.ofSeconds(30));

        Map<String, Object> outputs = taskOutputService.getOutputs(paused.findTaskRunsByTaskId("approval").getFirst());

        assertThat(outputs).containsEntry(HANDLER_OUTPUT, true).containsEntry(Approval.CASE_ID_OUTPUT, "case-" + paused.getId());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldExposeTheExecutionUrlToOnWaitWhenTheHandlerReturnsNoUrl() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, null, Duration.ofSeconds(30));

        assertThat((String) taskOutputService.getOutputs(paused.findTaskRunsByTaskId("notify").getFirst()).get("value"))
            .endsWith("/executions/io.kestra.tests/approval-before-decision/" + paused.getId());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldNotOpenTheRequestAgainWhenItsCaseIsAlreadyRecorded() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(paused);
        TaskRun stillRunning = paused.findTaskRunsByTaskId("approval").getFirst().withState(State.Type.RUNNING);
        Execution execution = paused.withTaskRun(stillRunning);
        Approval approval = (Approval) flow.findTaskByTaskId("approval");

        approval.resolveNexts(runContextFactory.of(flow, approval, execution, stillRunning), execution, stillRunning);

        verify(approvalRequestHandler, times(1)).open(any(), argThat(e -> e.getId().equals(paused.getId())), any(), any(), any());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldRunTheDenyTasksOfTheSubclassBeforeOnDenyAndApplyItsDenyBehaviorWhenDenied() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, null, Duration.ofSeconds(30));

        Execution decided = executionService.decide(
            paused,
            flowRepository.findByExecution(paused),
            paused.findTaskRunsByTaskId("approval").getFirst().getId(),
            new PausableTask.Decision(PausableTask.Decision.Type.DENIED, null),
            Map.of()
        );
        Execution done = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(paused.getId()) && e.getState().isTerminated(), decided);

        assertThat(done.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(done.findTaskRunsByTaskId("approval_denied")).hasSize(1);
        assertThat(done.findTaskRunsByTaskId("rejected")).hasSize(1);
        assertThat(done.findTaskRunsByTaskId("approved")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldRunTheApproveTasksOfTheSubclassBeforeOnApproveWhenApproved() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, (flow, e) -> Map.of("auto", true));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getTaskRunList().stream().map(TaskRun::getTaskId).filter(id -> id.equals("approval_applied") || id.equals("approved")))
            .containsExactly("approval_applied", "approved");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-with-finally.yaml" })
    void shouldRunTheFinallyTasksOfTheSubclassWhenATaskBeforeTheDecisionFails() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-with-finally", null, (flow, e) -> Map.of("fail", true));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approval_settled")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldNotOpenTheRequestWhenApprovedAutomaticallyOrWhenATaskBeforeTheDecisionFails() throws Exception {
        Execution autoApproved = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, (flow, e) -> Map.of("auto", true));
        Execution failed = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null, (flow, e) -> Map.of("fail", true));

        assertThat(autoApproved.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(failed.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        verify(approvalRequestHandler, never()).open(any(), argThat(e -> e.getId().equals(autoApproved.getId()) || e.getId().equals(failed.getId())), any(), any(), any());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-auto-after-tasks.yaml" })
    void shouldStoreTheAutomaticApprovalWhenNoTaskRunsAfterTheDecision() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "approval-auto-after-tasks", null, null, Duration.ofSeconds(30));

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst());
        assertThat(outputs.get(Approval.DECISION_OUTPUT)).isEqualTo("APPROVED");
        assertThat(outputs.get(Approval.AUTO_OUTPUT)).isEqualTo(true);
        assertThat(outputs.get(Approval.TITLE_OUTPUT)).isEqualTo("Review approval-auto-after-tasks");
        assertThat((String) outputs.get(Approval.URL_OUTPUT)).endsWith(execution.getId());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldFailTheTaskWhenTheRequestCannotBeOpened() throws Exception {
        Execution execution = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null,
            (flow, e) -> Map.of("failOpen", true),
            Duration.ofSeconds(15)
        );

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getState().getHistories().stream().map(State.History::getState)).doesNotContain(State.Type.PAUSED);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision-errors.yaml" })
    void shouldRunErrorsAndFinallyAndAllowTheFailureWhenTheRequestCannotBeOpened() throws Exception {
        Execution execution = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-before-decision-errors", null,
            (flow, e) -> Map.of("failOpen", true),
            Duration.ofSeconds(15)
        );

        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.WARNING);
        assertThat(execution.findTaskRunsByTaskId("openFailed")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("cleanup")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("after")).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.WARNING);
        verify(approvalRequestHandler, times(1)).open(any(), argThat(e -> e.getId().equals(execution.getId())), any(), any(), any());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-before-decision.yaml" })
    void shouldPauseWhenTheRequestOpensOnRestartAfterFailingToOpen() throws Exception {
        Execution failed = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-before-decision", null,
            (flow, e) -> Map.of("failOpenOnce", true),
            Duration.ofSeconds(15)
        );
        assertThat(failed.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        verify(approvalRequestHandler, times(1)).open(any(), argThat(e -> e.getId().equals(failed.getId())), any(), any(), any());

        Execution restarted = executionService.restart(failed, flowRepository.findByExecution(failed), null);
        Execution paused = runnerUtils.restartExecution(e -> e.getId().equals(failed.getId()) && e.getState().getCurrent() == State.Type.PAUSED, restarted);

        Execution decided = executionService.decide(
            paused,
            flowRepository.findByExecution(paused),
            paused.findTaskRunsByTaskId("approval").getFirst().getId(),
            new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null),
            Map.of()
        );
        Execution done = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(failed.getId()) && e.getState().isTerminated(), decided);

        assertThat(done.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(done.findTaskRunsByTaskId("approved")).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-with-finally.yaml" })
    void shouldRunTheApproveTasksWhenApprovedOnRestartAfterTheFinallyTasksOfTheSubclassRanOnAFailedOpen() throws Exception {
        Execution failed = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "approval-with-finally", null,
            (flow, e) -> Map.of("failOpenOnce", true),
            Duration.ofSeconds(15)
        );
        assertThat(failed.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(failed.findTaskRunsByTaskId("approval_settled")).hasSize(1);

        Execution restarted = executionService.restart(failed, flowRepository.findByExecution(failed), null);
        Execution paused = runnerUtils.restartExecution(
            e -> e.getId().equals(failed.getId()) && (e.getState().getCurrent() == State.Type.PAUSED || e.getState().isTerminated()),
            restarted
        );
        assertThat(paused.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(paused.findTaskRunsByTaskId("approval_settled")).isEmpty();

        Execution decided = executionService.decide(
            paused,
            flowRepository.findByExecution(paused),
            paused.findTaskRunsByTaskId("approval").getFirst().getId(),
            new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null),
            Map.of()
        );
        Execution done = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(failed.getId()) && e.getState().isTerminated(), decided);

        assertThat(done.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(done.findTaskRunsByTaskId("approval_applied")).hasSize(1);
        assertThat(done.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(done.findTaskRunsByTaskId("approval_settled")).hasSize(1);
        verify(approvalRequestHandler, times(2)).open(any(), argThat(e -> e.getId().equals(failed.getId())), any(), any(), any());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-with-finally.yaml" })
    void shouldKeepTheFinallyTasksOfTheSubclassOutOfTheSerializedFlow() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "approval-with-finally").orElseThrow();

        Flow roundTripped = JacksonMapper.ofJson().readValue(JacksonMapper.ofJson().writeValueAsString(flow), Flow.class);

        assertThat(roundTripped.allTasksWithChilds().stream().map(Task::getId).filter("approval_settled"::equals)).hasSize(1);
    }
}
