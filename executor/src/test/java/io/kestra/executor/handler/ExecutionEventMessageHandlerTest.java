package io.kestra.executor.handler;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.events.EventId;
import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.Concurrency;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.quota.Quota;
import io.kestra.core.models.flows.sla.SLA;
import io.kestra.core.models.flows.sla.types.AvgDurationSLA;
import io.kestra.core.models.flows.sla.types.MaxDurationSLA;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.ExecutionEvent;
import io.kestra.core.runners.ExecutionEventType;
import io.kestra.core.runners.WorkerJobEvent;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.services.QuotaService;
import io.kestra.core.utils.IdUtils;
import io.kestra.executor.ExecutorContext;
import io.kestra.executor.KillSwitchActionService;
import io.kestra.executor.SLAMonitorStateStore;
import io.kestra.plugin.core.flow.WorkingDirectory;
import io.kestra.plugin.core.log.Log;

import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@KestraTest
class ExecutionEventMessageHandlerTest {
    @Inject
    private ExecutionEventMessageHandler executionEventMessageHandler;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    KillSwitchService killSwitchService;

    @Inject
    KillSwitchActionService killSwitchActionService;

    @Inject
    QuotaService quotaService;

    @Inject
    SLAMonitorStateStore slaMonitorStateStore;

    @Inject
    KeyedDispatchQueueInterface<WorkerJobEvent> workerJobEventQueue;

    @MockBean(KillSwitchService.class)
    KillSwitchService killSwitchService() {
        return mock(KillSwitchService.class);
    }

    @MockBean(KillSwitchActionService.class)
    KillSwitchActionService killSwitchActionService() {
        return mock(KillSwitchActionService.class);
    }

    @MockBean(QuotaService.class)
    QuotaService quotaService() {
        return mock(QuotaService.class);
    }

    @MockBean(SLAMonitorStateStore.class)
    SLAMonitorStateStore slaMonitorStateStore() {
        return mock(SLAMonitorStateStore.class);
    }

    @BeforeEach
    void setUp() {
        reset(slaMonitorStateStore);
        when(killSwitchService.evaluate(any(ExecutionEvent.class))).thenReturn(EvaluationType.PASS);
    }

    @Test
    void shouldReturnEmptyForNonExistingExecution() {
        var executionEvent = new ExecutionEvent("tenant", "namespace", "flow", "execution", Instant.now(), ExecutionEventType.CREATED);

        var maybeExecutor = executionEventMessageHandler.handle(executionEvent);

        assertThat(maybeExecutor).isEmpty();
    }

    @Test
    void shouldReturnAnExecutorForExistingExecution() {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);

        var maybeExecutor = executionEventMessageHandler.handle(executionEvent);

        assertThat(maybeExecutor).isPresent();
        assertThat(maybeExecutor.get().getExecution().getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(maybeExecutor.get().getExecution().getTaskRunList()).hasSize(1);
    }

    @Test
    void shouldStampTheClaimedConcurrencyScopesOnAdmission() {
        // Given: a flow with a concurrency limit
        var flow = flowRepository.create(
            GenericFlow.of(
                Fixtures.flowWithConcurrency(
                    Concurrency.builder().behavior(Concurrency.Behavior.QUEUE).limit(2).build()
                )
            )
        );
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);

        // When
        var maybeExecutor = executionEventMessageHandler.handle(new ExecutionEvent(execution, ExecutionEventType.CREATED));

        // Then: the execution remembers the scopes it claimed a slot in, so the release
        // decrements exactly these even if the limit definition changes while it runs
        assertThat(maybeExecutor).isPresent();
        assertThat(maybeExecutor.get().getExecution().getMetadata().getConcurrencyScopes())
            .containsExactly("tenant|namespace|" + flow.getId());
    }

    @Test
    void shouldNotStampConcurrencyScopesWhenNoLimitApplies() {
        // Given: a flow without any concurrency limit
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);

        // When
        var maybeExecutor = executionEventMessageHandler.handle(new ExecutionEvent(execution, ExecutionEventType.CREATED));

        // Then
        assertThat(maybeExecutor).isPresent();
        assertThat(maybeExecutor.get().getExecution().getMetadata().getConcurrencyScopes()).isNull();
    }

    @Test
    void shouldNotApplyKillActionWhenKillSwitchPasses() {
        // PASS (default from setUp) → kill action never called
        var executionEvent = new ExecutionEvent("tenant", "namespace", "flow", "exec-nonexistent", null, ExecutionEventType.UPDATED);

        executionEventMessageHandler.handle(executionEvent);

        verify(killSwitchActionService, never()).handle(any(), any(), any());
    }

    @Test
    void shouldReturnEmptyAndCallKillActionWhenKillSwitched() {
        // Save an execution so findById returns it
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.UPDATED);
        when(killSwitchService.evaluate(executionEvent)).thenReturn(EvaluationType.IGNORE);

        Optional<ExecutorContext> result = executionEventMessageHandler.handle(executionEvent);

        assertThat(result).isEmpty();
        verify(killSwitchActionService).handle(EvaluationType.IGNORE, execution.getTenantId(), execution.getId());
    }

    @Test
    void shouldNotApplyKillActionWhenFindByIdReturnsNull() {
        // Non-existent execution → findById returns null → guard skips kill action
        var executionEvent = new ExecutionEvent("tenant", "namespace", "flow", "exec-missing", null, ExecutionEventType.UPDATED);
        when(killSwitchService.evaluate(executionEvent)).thenReturn(EvaluationType.IGNORE);

        executionEventMessageHandler.handle(executionEvent);

        verify(killSwitchActionService, never()).handle(any(), any(), any());
    }

    @Test
    void shouldNotApplyKillActionWhenExecutionIsAlreadyKilling() {
        // KILL evaluation but execution is already KILLING → isKillSwitched returns false
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var execution = Execution.newExecution(flow, Collections.emptyList()).withState(State.Type.KILLING);
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.UPDATED);
        when(killSwitchService.evaluate(executionEvent)).thenReturn(EvaluationType.KILL);

        executionEventMessageHandler.handle(executionEvent);

        verify(killSwitchActionService, never()).handle(any(), any(), any());
    }

    @Test
    void shouldFailExecutionWhenQuotaExceededWithFailBehavior() {
        // Given
        var quota = Quota.builder()
            .duration(Duration.ofHours(1))
            .limit(10L)
            .behavior(Quota.Behavior.FAIL)
            .build();
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flowWithQuotas(quota)));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);
        when(quotaService.checkAndIncrement(any())).thenReturn(Optional.of(quota));

        // When
        var maybeExecutor = executionEventMessageHandler.handle(executionEvent);

        // Then
        assertThat(maybeExecutor).isPresent();
        assertThat(maybeExecutor.get().getExecution().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldCancelExecutionWhenQuotaExceededWithCancelBehavior() {
        // Given
        var quota = Quota.builder()
            .duration(Duration.ofHours(1))
            .limit(10L)
            .behavior(Quota.Behavior.CANCEL)
            .build();
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flowWithQuotas(quota)));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);
        when(quotaService.checkAndIncrement(any())).thenReturn(Optional.of(quota));

        // When
        var maybeExecutor = executionEventMessageHandler.handle(executionEvent);

        // Then
        assertThat(maybeExecutor).isPresent();
        assertThat(maybeExecutor.get().getExecution().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    void shouldCreateSlaMonitorForNonLoopExecution() {
        // Given
        SLA sla = MaxDurationSLA.builder().id("max-duration").type(SLA.Type.MAX_DURATION).behavior(SLA.Behavior.FAIL).duration(Duration.ofHours(1)).build();
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flowWithSla(sla)));
        var execution = Execution.newExecution(flow, null, Collections.emptyList(), Optional.empty(), ExecutionKind.NORMAL);
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);

        // When
        executionEventMessageHandler.handle(executionEvent);

        // Then
        verify(slaMonitorStateStore).save(any());
    }

    @Test
    void shouldNotCreateSlaMonitorForLoopExecution() {
        // Given: a Loop execution, which re-triggers the parent flow's SLA on each iteration
        // and must not accumulate a monitor per iteration
        SLA sla = MaxDurationSLA.builder().id("max-duration").type(SLA.Type.MAX_DURATION).behavior(SLA.Behavior.FAIL).duration(Duration.ofHours(1)).build();
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flowWithSla(sla)));
        var execution = Execution.newExecution(flow, null, Collections.emptyList(), Optional.empty(), ExecutionKind.LOOP);
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);

        // When
        executionEventMessageHandler.handle(executionEvent);

        // Then
        verify(slaMonitorStateStore, never()).save(any());
    }

    @Test
    void shouldNotCreateSlaMonitorForAvgDurationSlaWithoutEnoughHistory() {
        // Given
        SLA sla = AvgDurationSLA.builder().id("avg-duration").type(SLA.Type.AVG_DURATION).behavior(SLA.Behavior.FAIL).lookbackPeriod(Duration.ofDays(7)).build();
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flowWithSla(sla)));
        var execution = Execution.newExecution(flow, null, Collections.emptyList(), Optional.empty(), ExecutionKind.NORMAL);
        executionRepository.save(execution);
        var executionEvent = new ExecutionEvent(execution, ExecutionEventType.CREATED);

        // When
        executionEventMessageHandler.handle(executionEvent);

        // Then
        verify(slaMonitorStateStore, never()).save(any());
    }

    @Test
    void shouldResubmitSubmittedTaskRunToWorkerJobQueue() throws Exception {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var executionId = IdUtils.create();
        var taskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("log")
            .state(new State().withState(State.Type.CREATED).withState(State.Type.SUBMITTED))
            .build();
        var execution = Execution.builder()
            .id(executionId)
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(taskRun))
            .build();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<WorkerTask> emitted = new AtomicReference<>();
        var subscriber = workerJobEventQueue.subscriber(null).subscribe(either ->
        {
            if (either.isLeft() && either.getLeft().job() instanceof WorkerTask workerTask && taskRun.getId().equals(workerTask.getTaskRun().getId())) {
                emitted.set(workerTask);
                latch.countDown();
            }
        });
        try {
            var eventId = EventId.create();
            var prepared = executionEventMessageHandler.prepareResubmitWorkerTask(flow, execution, taskRun.getId(), eventId);
            assertThat(prepared.execution().findTaskRunByTaskRunId(taskRun.getId()).getResubmitted()).isTrue();
            assertThat(prepared.execution().findTaskRunByTaskRunId(taskRun.getId()).getPendingResubmitEventId()).isEqualTo(eventId);
            assertThat(prepared.execution().findTaskRunByTaskRunId(taskRun.getId()).hasDispatchedResubmit(eventId)).isFalse();
            assertThat(latch.getCount()).isEqualTo(1);

            executionEventMessageHandler.emitResubmittedWorkerTask(prepared);

            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(emitted.get().getTaskRun().getId()).isEqualTo(taskRun.getId());
            assertThat(emitted.get().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.SUBMITTED);
            assertThat(emitted.get().getTaskRun().getResubmitted()).isTrue();
            assertThat(emitted.get().getTaskRun().hasDispatchedResubmit(eventId)).isTrue();
            assertThat(emitted.get().getTask().getId()).isEqualTo("log");

            var resubmittedAgain = executionEventMessageHandler.prepareResubmitWorkerTask(flow, prepared.execution(), taskRun.getId(), EventId.create());
            assertThat(resubmittedAgain.execution().findTaskRunByTaskRunId(taskRun.getId()).getResubmitted()).isTrue();
        } finally {
            subscriber.close();
        }
    }

    @Test
    void shouldPreserveStickyWorkerRoutingWhenResubmittingTaskInsideWorkingDirectory() throws Exception {
        var log = Log.builder().id("log").type(Log.class.getName()).message("Hello World").build();
        var workingDirectory = WorkingDirectory.builder()
            .id("wd")
            .type(WorkingDirectory.class.getName())
            .tasks(List.of(log))
            .build();
        var flow = flowRepository.create(
            GenericFlow.of(
                Fixtures.flow().toBuilder().tasks(List.of(workingDirectory)).build()
            )
        );
        var executionId = IdUtils.create();
        var workingDirectoryTaskRunId = IdUtils.create();
        var workingDirectoryTaskRun = TaskRun.builder()
            .id(workingDirectoryTaskRunId)
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("wd")
            .state(new State().withState(State.Type.SUCCESS))
            .build();
        var openTaskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("wd_open")
            .parentTaskRunId(workingDirectoryTaskRunId)
            .state(new State().withState(State.Type.SUCCESS))
            .attempts(List.of(TaskRunAttempt.builder().workerId("worker-1").state(new State().withState(State.Type.SUCCESS)).build()))
            .build();
        var taskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("log")
            .parentTaskRunId(workingDirectoryTaskRunId)
            .state(new State().withState(State.Type.SUBMITTED))
            .build();
        var execution = Execution.builder()
            .id(executionId)
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(workingDirectoryTaskRun, openTaskRun, taskRun))
            .build();

        var prepared = executionEventMessageHandler.prepareResubmitWorkerTask(flow, execution, taskRun.getId(), EventId.create());

        assertThat(prepared.stickyWorkerId()).contains("worker-1");
        assertThat(prepared.workerTask().getWorkingDirectoryId()).isEqualTo(workingDirectoryTaskRunId);
    }

    @Test
    void shouldRejectResubmitWhenTaskRunIsNotSubmitted() {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var executionId = IdUtils.create();
        var taskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("log")
            .state(new State().withState(State.Type.RUNNING))
            .build();
        var execution = Execution.builder()
            .id(executionId)
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(taskRun))
            .build();

        assertThatThrownBy(() -> executionEventMessageHandler.prepareResubmitWorkerTask(flow, execution, taskRun.getId(), EventId.create()))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("not submitted");
    }

    @Test
    void shouldRejectResubmitWhenExecutionIsBeingKilled() {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var executionId = IdUtils.create();
        var taskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(flow.getTenantId())
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("log")
            .state(new State().withState(State.Type.SUBMITTED))
            .build();
        var execution = Execution.builder()
            .id(executionId)
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.KILLING))
            .taskRunList(List.of(taskRun))
            .build();

        assertThatThrownBy(() -> executionEventMessageHandler.prepareResubmitWorkerTask(flow, execution, taskRun.getId(), EventId.create()))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("is being killed");
    }
}
