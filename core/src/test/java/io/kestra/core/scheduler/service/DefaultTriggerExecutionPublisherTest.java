package io.kestra.core.scheduler.service;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.event.Level;

import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.MessageTooBigException;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.LogEntryEmitter;
import io.kestra.core.runners.RunContextLoggerFactory;
import io.kestra.core.scheduler.events.TriggerEvent;
import io.kestra.core.scheduler.events.TriggerExecutionDeleted;
import io.kestra.core.scheduler.queue.TriggerEventQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class DefaultTriggerExecutionPublisherTest {

    @Test
    void shouldLogToTriggerLogsAndCreateNoExecutionWhenCommandExceedsQueueLimit() throws Exception {
        // Given
        @SuppressWarnings("unchecked")
        DispatchQueueInterface<ExecutionCommand> queue = mock(DispatchQueueInterface.class);
        LogEntryEmitter logEntryEmitter = mock(LogEntryEmitter.class);
        TriggerEventQueue triggerEventQueue = mock(TriggerEventQueue.class);
        DefaultTriggerExecutionPublisher publisher = new DefaultTriggerExecutionPublisher(
            queue,
            mock(RunContextLoggerFactory.class),
            new UnpublishableTriggerResultReporter(logEntryEmitter),
            triggerEventQueue
        );
        doThrow(new MessageTooBigException("message of size 1544787 has exceeded the configured limit"))
            .when(queue).emit(any(ExecutionCommand.class));
        TriggerId triggerId = TriggerId.of("tenant-1", "ns-1", "flow-1", "trig-1");
        TriggerEvaluationResult evaluation = new TriggerEvaluationResult(
            "exec-1",
            State.Type.CREATED,
            ExecutionTrigger.builder().id("trig-1").type("test").build(),
            List.of(),
            1,
            null,
            Map.of()
        );

        // When
        publisher.send(triggerId, evaluation);

        // Then
        verify(queue, times(1)).emit(any(ExecutionCommand.class));
        ArgumentCaptor<LogEntry> logged = ArgumentCaptor.forClass(LogEntry.class);
        verify(logEntryEmitter).emits(logged.capture());
        assertThat(logged.getValue().getTriggerId()).isEqualTo("trig-1");
        assertThat(logged.getValue().getFlowId()).isEqualTo("flow-1");
        assertThat(logged.getValue().getLevel()).isEqualTo(Level.ERROR);
        assertThat(logged.getValue().getMessage()).contains("exceeded the configured limit");
        assertLockReleased(triggerEventQueue, triggerId, "exec-1");
    }

    @Test
    void shouldReleaseTriggerLockWhenNoExecutionCanBeEmitted() throws Exception {
        // Given
        @SuppressWarnings("unchecked")
        DispatchQueueInterface<ExecutionCommand> queue = mock(DispatchQueueInterface.class);
        TriggerEventQueue triggerEventQueue = mock(TriggerEventQueue.class);
        DefaultTriggerExecutionPublisher publisher = new DefaultTriggerExecutionPublisher(
            queue,
            mock(RunContextLoggerFactory.class, RETURNS_DEEP_STUBS),
            mock(UnpublishableTriggerResultReporter.class),
            triggerEventQueue
        );
        doThrow(new QueueException("queue is down")).when(queue).emit(any(ExecutionCommand.class));
        TriggerId triggerId = TriggerId.of("tenant-1", "ns-1", "flow-1", "trig-1");

        // When
        publisher.send(
            triggerId, new TriggerEvaluationResult(
                "exec-2",
                State.Type.CREATED,
                ExecutionTrigger.builder().id("trig-1").type("test").build(),
                List.of(),
                1,
                null,
                Map.of()
            )
        );

        // Then
        verify(queue, times(2)).emit(any(ExecutionCommand.class));
        assertLockReleased(triggerEventQueue, triggerId, "exec-2");
    }

    private static void assertLockReleased(TriggerEventQueue triggerEventQueue, TriggerId triggerId, String executionId) {
        ArgumentCaptor<TriggerEvent> released = ArgumentCaptor.forClass(TriggerEvent.class);
        verify(triggerEventQueue).send(released.capture());
        assertThat(released.getValue()).isInstanceOfSatisfying(
            TriggerExecutionDeleted.class, event ->
            {
                assertThat(event.id().uid()).isEqualTo(triggerId.uid());
                assertThat(event.executionId()).isEqualTo(executionId);
            }
        );
    }
}
