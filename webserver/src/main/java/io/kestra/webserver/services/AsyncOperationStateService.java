package io.kestra.webserver.services;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import io.kestra.core.async.AsyncEventStreamingService;
import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.NotificationService;
import io.kestra.core.notification.model.Notification;
import io.kestra.core.notification.model.NotificationItem;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.UntypedOutput;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.worker.models.WorkerOperationResult;
import io.kestra.webserver.models.api.ApiAsyncOperation;

import io.micronaut.data.model.Pageable;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import reactor.core.Disposable;
import reactor.core.publisher.ConnectableFlux;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Reads, or follows, the state of an async operation for the user who submitted it.
 */
@Singleton
public class AsyncOperationStateService {
    private final NotificationService notificationService;
    private final NotificationItemRepositoryInterface notificationItemRepository;
    private final AsyncEventStreamingService asyncEventStreamingService;

    @Inject
    public AsyncOperationStateService(NotificationService notificationService,
        NotificationItemRepositoryInterface notificationItemRepository,
        AsyncEventStreamingService asyncEventStreamingService) {
        this.notificationService = Objects.requireNonNull(notificationService);
        this.notificationItemRepository = Objects.requireNonNull(notificationItemRepository);
        this.asyncEventStreamingService = Objects.requireNonNull(asyncEventStreamingService);
    }

    /**
     * @param outcome narrows the items to the ones that ended this way, or {@code null} for every item.
     * @return the operation with one page of its items, or empty when it does not exist, was submitted by another
     *     user, or belongs to a tenant the user no longer has access to.
     */
    public Optional<ApiAsyncOperation> find(@Nullable String userId, String operationId, Pageable pageable, @Nullable NotificationItemOutcome outcome) {
        return notificationService.findOperation(userId, operationId).map(notification ->
        {
            ArrayListTotal<NotificationItem> items = notificationItemRepository.findByOperationId(pageable, notification.getTenantId(), operationId, outcome);
            return state(notification, items, items.getTotal());
        });
    }

    /**
     * Streams the state of the operation, starting with its current one, then after each change, until it ended.
     *
     * @return empty when the operation does not exist, was submitted by another user, or belongs to a tenant the user
     *     no longer has access to.
     * @throws IllegalArgumentException when the operation has more than one item, since each follower would hold
     *     all of them.
     */
    public Optional<Flux<ApiAsyncOperation>> follow(@Nullable String userId, String operationId) {
        return notificationService.findOperation(userId, operationId).map(notification ->
        {
            long total = firstItem(notification).getTotal();
            if (total > 1) {
                throw new IllegalArgumentException(
                    "Operation '%s' has %d items, and only an operation with a single item can be followed. Read its items page by page instead.".formatted(operationId, total)
                );
            }
            return follow(notification);
        });
    }

    private Flux<ApiAsyncOperation> follow(Notification notification) {
        String operationId = notification.getReferenceId();
        return Flux.defer(() ->
        {
            ConnectableFlux<AsyncOperationProcessedEvent> events = Flux.<AsyncOperationProcessedEvent> create(sink ->
            {
                String subscriberId = IdUtils.create();
                asyncEventStreamingService.registerOperationSubscriber(operationId, subscriberId, sink);
                sink.onDispose(() -> asyncEventStreamingService.unregisterOperationSubscriber(operationId, subscriberId));
            }).replay();
            // subscribed before reading the stored state, so that no event falls between the two
            Disposable connection = events.connect();
            ApiAsyncOperation stored = stored(notification);
            Flux<AsyncOperationProcessedEvent> updates = notification.getExpiresAt() == null || stored.items().isEmpty()
                ? events
                : events.mergeWith(Mono.delay(untilExpiry(notification)).map(_ -> expired(notification, stored.items().getFirst().resourceId())));
            return updates
                .scan(stored, ApiAsyncOperation::apply)
                .takeUntil(ApiAsyncOperation::isDone)
                .doFinally(_ -> connection.dispose());
        });
    }

    private ApiAsyncOperation stored(Notification notification) {
        ArrayListTotal<NotificationItem> items = firstItem(notification);
        return state(notification, items, items.getTotal());
    }

    private ArrayListTotal<NotificationItem> firstItem(Notification notification) {
        return notificationItemRepository.findByOperationId(Pageable.from(1, 1), notification.getTenantId(), notification.getReferenceId(), null);
    }

    private static Duration untilExpiry(Notification notification) {
        Duration remaining = Duration.between(Instant.now(), notification.getExpiresAt());
        return remaining.isNegative() ? Duration.ZERO : remaining;
    }

    private static AsyncOperationProcessedEvent expired(Notification notification, String itemId) {
        OperationResult<UntypedOutput> expired = new OperationResult.Expired<>(notification.getExpiresAt());
        return new AsyncOperationProcessedEvent(
            notification.getReferenceId(),
            notification.getTenantId(),
            itemId,
            AsyncOperationProcessedEvent.Outcome.FAILED,
            WorkerOperationResult.errorOf(expired),
            null,
            null,
            expired,
            notification.getExpiresAt()
        );
    }

    private static ApiAsyncOperation state(Notification notification, List<NotificationItem> stored, long total) {
        boolean expired = notification.isExpiredAt(Instant.now());
        List<ApiAsyncOperation.Item> items = stored.stream()
            .map(
                item -> expired && NotificationItemOutcome.PENDING == item.getOutcome() ? expiredItem(notification, item)
                    : new ApiAsyncOperation.Item(
                        item.getResourceId(),
                        item.getOutcome(),
                        NotificationItemOutcome.PENDING == item.getOutcome() ? null : item.getUpdated(),
                        item.getError(),
                        null,
                        null,
                        item.getResult()
                    )
            )
            .toList();
        return new ApiAsyncOperation(
            notification.getReferenceId(),
            notification.getAsyncOperationType(),
            notification.getTitle(),
            notification.getResourceType(),
            notification.getCreatedDate(),
            Optional.ofNullable(notification.getDetails()).orElse(Map.of()),
            items,
            total
        );
    }

    private static ApiAsyncOperation.Item expiredItem(Notification notification, NotificationItem item) {
        AsyncOperationProcessedEvent event = expired(notification, item.getResourceId());
        return new ApiAsyncOperation.Item(item.getResourceId(), NotificationItemOutcome.FAILED, event.timestamp(), event.error(), null, null, event.result());
    }
}
