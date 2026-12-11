package io.kestra.core.async;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.kestra.core.async.AsyncOperationProcessedEvent.Outcome;
import io.kestra.core.models.operations.OperationError;
import io.kestra.core.models.operations.OperationResult;
import io.kestra.core.models.operations.OperationOutput;
import io.kestra.core.models.operations.OperationScope;
import io.kestra.core.models.operations.UntypedOutput;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.MessageTooBigException;
import io.kestra.core.queues.QueueException;
import io.kestra.core.worker.models.WorkerOperationResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class AsyncOperationServiceTest {
    private static final OperationScope SCOPE = new OperationScope.Tenant("main");

    @SuppressWarnings("unchecked")
    private final BroadcastQueueInterface<AsyncOperationProcessedEvent> queue = mock(BroadcastQueueInterface.class);
    private final AsyncOperationService service = new AsyncOperationService(queue);

    @Test
    void shouldPublishAFailureWithoutTheAnswerWhenTheResultIsTooLargeToPublish() throws QueueException {
        doThrow(new MessageTooBigException("too big")).doNothing().when(queue).emit(any(AsyncOperationProcessedEvent.class));

        boolean emitted = service.emitOperationResult(WorkerOperationResult.ended("op", SCOPE, new OperationResult.Succeeded<>(UntypedOutput.of(new EchoOutput("big")))));

        assertThat(emitted).isTrue();
        AsyncOperationProcessedEvent published = published(2).getLast();
        assertThat(published.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(published.result()).isInstanceOfSatisfying(
            OperationResult.Failed.class,
            failed -> assertThat(failed.error().code()).isEqualTo(OperationError.Code.PAYLOAD_TOO_LARGE)
        );
    }

    @Test
    void shouldReportNothingEmittedWhenNeitherTheResultNorItsFailureCanBePublished() throws QueueException {
        doThrow(new QueueException("unavailable")).when(queue).emit(any(AsyncOperationProcessedEvent.class));

        boolean emitted = service.emitOperationResult(WorkerOperationResult.ended("op", SCOPE, new OperationResult.Failed<>(new OperationError(OperationError.Code.OPERATION_FAILED, "boom"))));

        assertThat(emitted).isFalse();
    }

    private List<AsyncOperationProcessedEvent> published(int count) throws QueueException {
        ArgumentCaptor<AsyncOperationProcessedEvent> captor = ArgumentCaptor.forClass(AsyncOperationProcessedEvent.class);
        verify(queue, times(count)).emit(captor.capture());
        return captor.getAllValues();
    }

    private record EchoOutput(String message) implements OperationOutput {
    }
}
