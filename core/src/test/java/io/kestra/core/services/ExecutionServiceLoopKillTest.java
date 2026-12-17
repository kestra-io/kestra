package io.kestra.core.services;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.async.AsyncOperationsConfiguration;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilledExecution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LoopRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.repositories.CheckpointRepositoryInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.repositories.MetricRepositoryInterface;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.storages.StorageInterface;

import io.micronaut.context.event.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExecutionServiceLoopKillTest {
    private static final String TENANT = "main";
    private static final String PARENT_ID = "parent";

    private ExecutionRepositoryInterface executionRepository;
    private ExecutionService executionService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        executionRepository = mock(ExecutionRepositoryInterface.class);
        executionService = new ExecutionService(
            mock(StorageInterface.class),
            executionRepository,
            mock(LogDataStoreInterface.class),
            mock(MetricRepositoryInterface.class),
            mock(FlowInputOutput.class),
            mock(ApplicationEventPublisher.class),
            mock(ConcurrencyLimitService.class),
            mock(FlowParsingService.class),
            mock(TaskOutputService.class),
            mock(RunContextFactory.class),
            mock(ApprovalRequestHandler.class),
            mock(ExecutionOutputService.class),
            mock(SearchableDataRepositoryInterface.class),
            mock(CheckpointRepositoryInterface.class),
            mock(DispatchQueueInterface.class),
            mock(BroadcastQueueInterface.class),
            mock(DispatchQueueInterface.class),
            mock(AsyncOperationWaiter.class),
            mock(AsyncOperationsConfiguration.class),
            mock(TriggerEventQueue.class),
            Optional.empty()
        );
    }

    @Test
    void shouldKillEveryUnfinishedIterationOfTheLoopTaskRun() {
        // Given: iterations of the interrupted Loop task run in various states, and one of another Loop task run
        TaskRun loopTaskRun = TaskRun.builder().id("loop-run").tenantId(TENANT).executionId(PARENT_ID).taskId("loop").build();
        when(executionRepository.findLoopSubExecutions(TENANT, PARENT_ID, "loop")).thenReturn(List.of(
            iteration("running", "loop-run", State.Type.RUNNING),
            iteration("restarted", "loop-run", State.Type.RESTARTED),
            iteration("created", "loop-run", State.Type.CREATED),
            iteration("succeeded", "loop-run", State.Type.SUCCESS),
            iteration("other-loop-run", "other-run", State.Type.RUNNING)
        ));

        // When
        List<ExecutionKilledExecution> kills = executionService.killLoopSubExecutions(loopTaskRun);

        // Then: a just-resumed RESTARTED iteration is killed too, a terminated one or another Loop task run's is not
        assertThat(kills).extracting(ExecutionKilledExecution::getExecutionId)
            .containsExactlyInAnyOrder("running", "restarted", "created");
        assertThat(kills).allSatisfy(kill -> assertThat(kill.getIsOnKillCascade()).isTrue());
    }

    private static Execution iteration(String id, String loopTaskRunId, State.Type state) {
        return Execution.builder()
            .id(id)
            .tenantId(TENANT)
            .namespace("io.kestra.tests")
            .flowId("flow")
            .parentId(PARENT_ID)
            .kind(ExecutionKind.LOOP)
            .loopRun(new LoopRun(null, "loop", loopTaskRunId, 0, null, "a", null, false))
            .state(new State())
            .build()
            .withState(state);
    }
}
