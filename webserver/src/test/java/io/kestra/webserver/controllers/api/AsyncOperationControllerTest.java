package io.kestra.webserver.controllers.api;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.kestra.core.async.AsyncOperationProcessedEvent.Outcome;
import io.kestra.core.async.AsyncOperationProcessedEvent.Progress;
import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.notification.NotificationService;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.operations.OperationError;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.UntypedOutput;
import io.kestra.core.server.CoreAsyncOperationType;
import io.kestra.core.utils.IdUtils;
import io.kestra.webserver.models.api.ApiAsyncOperation;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.sse.Event;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.reactor.http.client.ReactorSseClient;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import reactor.core.Disposable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@MicronautTest(environments = { "test", "h2" }, transactional = false)
class AsyncOperationControllerTest {

    private static final String API_V1_OPERATIONS = "/api/v1/operations";
    private static final OperationResult<UntypedOutput> ANSWER = new OperationResult.Succeeded<>(new UntypedOutput(Map.of("answer", 42)));

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    @Client("/")
    ReactorSseClient sseClient;

    @Inject
    private NotificationService notificationService;

    @Inject
    private AsyncOperationService asyncOperationService;

    @Test
    void shouldReturnHowAnOperationEnded() {
        String operationId = submitted();
        notificationService.updateNotificationItemOutcome(operationId, null, operationId, NotificationItemOutcome.SUCCEEDED, null, ANSWER);

        ApiAsyncOperation state = client.toBlocking().retrieve(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId), ApiAsyncOperation.class);

        assertThat(state.isDone()).isTrue();
        assertThat(state.items()).singleElement().extracting(ApiAsyncOperation.Item::result).isEqualTo(ANSWER);
    }

    @Test
    void shouldReturnWhatAnOperationTargets() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, null, null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId), "Kill requested", Map.of("worker", "worker-1"), null);

        ApiAsyncOperation state = client.toBlocking().retrieve(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId), ApiAsyncOperation.class);

        assertThat(state.title()).isEqualTo("Kill requested");
        assertThat(state.details()).isEqualTo(Map.of("worker", "worker-1"));
        assertThat(state.created()).isNotNull();
    }

    @Test
    void shouldReturnWhyAnItemFailed() {
        String operationId = submitted();
        notificationService.updateNotificationItemOutcome(operationId, null, operationId, NotificationItemOutcome.FAILED, "The execution has already ended.", null);

        ApiAsyncOperation state = client.toBlocking().retrieve(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId), ApiAsyncOperation.class);

        assertThat(state.items()).singleElement().satisfies(item -> {
            assertThat(item.error()).isEqualTo("The execution has already ended.");
            assertThat(item.ended()).isNotNull();
        });
    }

    @Test
    void shouldKeepTheFirstResultOfAnOperation() {
        String operationId = submitted();
        OperationResult<UntypedOutput> failed = new OperationResult.Failed<>(new OperationError(OperationError.Code.WORKER_LOST, "The worker was lost."));
        notificationService.updateNotificationItemOutcome(operationId, null, operationId, NotificationItemOutcome.FAILED, "The worker was lost.", failed);
        notificationService.updateNotificationItemOutcome(operationId, null, operationId, NotificationItemOutcome.SUCCEEDED, null, ANSWER);

        ApiAsyncOperation state = client.toBlocking().retrieve(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId), ApiAsyncOperation.class);

        assertThat(state.items()).singleElement().extracting(ApiAsyncOperation.Item::result).isEqualTo(failed);
    }

    @Test
    void shouldReadAnOperationAsExpiredAndIgnoreALateAnswer() {
        Instant expiresAt = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
        String operationId = submitted(expiresAt);
        notificationService.updateNotificationItemOutcome(operationId, null, operationId, NotificationItemOutcome.SUCCEEDED, null, ANSWER);

        ApiAsyncOperation state = client.toBlocking().retrieve(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId), ApiAsyncOperation.class);

        assertThat(state.items()).singleElement().satisfies(item -> {
            assertThat(item.outcome()).isEqualTo(NotificationItemOutcome.FAILED);
            assertThat(item.result()).isEqualTo(new OperationResult.Expired<>(expiresAt));
        });
    }

    @Test
    void shouldReturnOnePageOfTheItemsThatEndedOneWay() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of("e-1", "e-2", "e-3"));
        notificationService.updateNotificationItemOutcome(operationId, null, "e-1", NotificationItemOutcome.FAILED, "The execution has already ended.", null);
        notificationService.updateNotificationItemOutcome(operationId, null, "e-2", NotificationItemOutcome.SUCCEEDED, null, null);
        notificationService.updateNotificationItemOutcome(operationId, null, "e-3", NotificationItemOutcome.FAILED, "The execution has already ended.", null);

        ApiAsyncOperation state = client.toBlocking().retrieve(
            HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId + "?outcome=FAILED&size=1"), ApiAsyncOperation.class
        );

        assertThat(state.items()).extracting(ApiAsyncOperation.Item::resourceId).containsExactly("e-1");
        assertThat(state.total()).isEqualTo(2L);
    }

    @Test
    void shouldFollowAnOperationUntilItEnds() throws Exception {
        String operationId = submitted();
        List<ApiAsyncOperation> states = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> completed = new CompletableFuture<>();

        Disposable subscription = sseClient.eventStream(
            HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId + "/follow").accept(MediaType.TEXT_EVENT_STREAM_TYPE), ApiAsyncOperation.class
        )
            .map(Event::getData)
            .subscribe(
                state -> {
                    states.add(state);
                    if (states.size() == 1) {
                        asyncOperationService.emit(new AsyncOperationProcessedEvent(operationId, null, operationId, Outcome.RUNNING, null, new Progress(1, 2), Instant.now()));
                        asyncOperationService.emit(new AsyncOperationProcessedEvent(operationId, null, operationId, Outcome.SUCCEEDED, null, null, null, ANSWER, Instant.now()));
                    }
                },
                completed::completeExceptionally,
                () -> completed.complete(null)
            );

        try {
            completed.get(10, TimeUnit.SECONDS);
        } finally {
            subscription.dispose();
        }

        assertThat(states.getFirst().isDone()).isFalse();
        assertThat(states).flatExtracting(ApiAsyncOperation::items).extracting(ApiAsyncOperation.Item::progress).contains(new Progress(1, 2));
        assertThat(states.getLast().items()).singleElement().satisfies(item -> {
            assertThat(item.outcome()).isEqualTo(NotificationItemOutcome.SUCCEEDED);
            assertThat(item.result()).isEqualTo(ANSWER);
        });
    }

    @Test
    void shouldEndTheFollowOfAnOperationWhenItExpires() {
        Instant expiresAt = Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
        String operationId = submitted(expiresAt);

        ApiAsyncOperation last = sseClient.eventStream(
            HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId + "/follow").accept(MediaType.TEXT_EVENT_STREAM_TYPE), ApiAsyncOperation.class
        )
            .map(Event::getData)
            .blockLast(Duration.ofSeconds(10));

        assertThat(last.items()).singleElement().satisfies(item -> {
            assertThat(item.outcome()).isEqualTo(NotificationItemOutcome.FAILED);
            assertThat(item.result()).isEqualTo(new OperationResult.Expired<>(expiresAt));
        });
    }

    @Test
    void shouldRefuseToFollowAnOperationWithSeveralItems() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of("e-1", "e-2"));

        HttpClientResponseException e = catchThrowableOfType(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId + "/follow").accept(MediaType.TEXT_EVENT_STREAM_TYPE))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldReturnNotFoundForAnUnknownOperation() {
        HttpClientResponseException e = catchThrowableOfType(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET(API_V1_OPERATIONS + "/" + IdUtils.create()))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldReturnNotFoundForAnOperationSubmittedByAnotherUser() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation("another-user", null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId));

        HttpClientResponseException e = catchThrowableOfType(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET(API_V1_OPERATIONS + "/" + operationId))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    private String submitted() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId));
        return operationId;
    }

    private String submitted(Instant expiresAt) {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, null, null, operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId), "Kill requested", Map.of(), expiresAt);
        return operationId;
    }
}
