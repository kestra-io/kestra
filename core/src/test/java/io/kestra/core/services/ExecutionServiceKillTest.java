package io.kestra.core.services;

import java.util.List;
import java.util.Optional;

import io.kestra.core.async.AsyncOperationsConfiguration;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithException;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.repositories.CheckpointRepositoryInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.repositories.MetricRepositoryInterface;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.LogEntryEmitter;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.storages.StorageInterface;

import io.micronaut.context.event.ApplicationEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class ExecutionServiceKillTest {
    @Mock
    private ApplicationEventPublisher<CrudEvent<Execution>> eventPublisher;

    @Mock
    private ConcurrencyLimitService concurrencyLimitService;

    @Mock
    private FlowParsingService flowParsingService;

    @Mock
    private ApprovalRequestHandler approvalRequestHandler;

    private ExecutionService executionService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        executionService = new ExecutionService(
            mock(StorageInterface.class),
            mock(ExecutionRepositoryInterface.class),
            mock(LogDataStoreInterface.class),
            mock(MetricRepositoryInterface.class),
            mock(FlowInputOutput.class),
            eventPublisher,
            concurrencyLimitService,
            flowParsingService,
            mock(TaskOutputService.class),
            mock(RunContextFactory.class),
            approvalRequestHandler,
            mock(ExecutionOutputService.class),
            mock(SearchableDataRepositoryInterface.class),
            mock(CheckpointRepositoryInterface.class),
            mock(DispatchQueueInterface.class),
            mock(BroadcastQueueInterface.class),
            mock(DispatchQueueInterface.class),
            mock(AsyncOperationWaiter.class),
            mock(AsyncOperationsConfiguration.class),
            mock(TriggerEventQueue.class),
            mock(LogEntryEmitter.class),
            Optional.empty()
        );
    }

    private static TaskRun taskRun(String id, State.Type state) {
        return TaskRun.builder()
            .id(id)
            .executionId("execution")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .taskId(id)
            .state(new State().withState(state))
            .build();
    }

    @Test
    void shouldKillPausedExecutionWhenFlowIsUnreadable() {
        // Given
        Flow flow = Flow.builder().id("flow").namespace("io.kestra.tests").build();
        FlowWithException unreadable = FlowWithException.from(flow, new IllegalStateException("cannot deserialize"));
        Execution paused = Execution.builder()
            .id("execution")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(new State())
            .taskRunList(List.of(taskRun("hello", State.Type.SUCCESS), taskRun("wait", State.Type.PAUSED)))
            .build()
            .withState(State.Type.PAUSED);

        // When
        Execution killed = executionService.kill(paused, unreadable);

        // Then
        assertThat(killed.getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(killed.findTaskRunsByTaskId("hello").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(killed.findTaskRunsByTaskId("wait").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    @Test
    void shouldEndWithAfterKillStateWhenFlowIsUnreadable() {
        // Given
        Flow flow = Flow.builder().id("flow").namespace("io.kestra.tests").build();
        FlowWithException unreadable = FlowWithException.from(flow, new IllegalStateException("cannot deserialize"));
        Execution paused = Execution.builder()
            .id("execution")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(new State())
            .taskRunList(List.of(taskRun("wait", State.Type.PAUSED)))
            .build()
            .withState(State.Type.PAUSED);

        // When
        Execution result = executionService.kill(paused, unreadable, Optional.of(State.Type.CANCELLED));

        // Then
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(result.findTaskRunsByTaskId("wait").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    @Test
    void shouldKillBreakpointExecutionWhenFlowIsUnreadable() {
        // Given
        Flow flow = Flow.builder().id("flow").namespace("io.kestra.tests").build();
        FlowWithException unreadable = FlowWithException.from(flow, new IllegalStateException("cannot deserialize"));
        Execution breakpoint = Execution.builder()
            .id("execution")
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(new State())
            .taskRunList(List.of(taskRun("hello", State.Type.SUCCESS), taskRun("stop", State.Type.BREAKPOINT)))
            .build()
            .withState(State.Type.BREAKPOINT);

        // When
        Execution killed = executionService.kill(breakpoint, unreadable);

        // Then
        assertThat(killed.getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(killed.findTaskRunsByTaskId("hello").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(killed.findTaskRunsByTaskId("stop").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }
}
