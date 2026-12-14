package io.kestra.webserver.models.api;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.models.operations.OperationResult;
import io.kestra.core.models.operations.UntypedOutput;
import io.kestra.core.notification.model.AsyncOperationType;
import io.kestra.core.notification.model.NotificationItemOutcome;

import jakarta.annotation.Nullable;

/**
 * @param type the {@link io.kestra.core.notification.model.AsyncOperationType} of the operation.
 * @param resourceType the kind of resource each item is, when the operation targets resources.
 * @param details what the operation targets, by name, such as the worker it runs on.
 * @param items the items of the operation, or one page of them.
 * @param total how many items match, of which {@code items} may be one page.
 */
public record ApiAsyncOperation(
    String operationId,
    String type,
    String title,
    @Nullable AsyncOperationType.ResourceType resourceType,
    Instant created,
    Map<String, String> details,
    List<Item> items,
    long total) {

    public boolean isDone() {
        return items.stream().noneMatch(item -> NotificationItemOutcome.PENDING == item.outcome());
    }

    public ApiAsyncOperation apply(AsyncOperationProcessedEvent event) {
        Map<String, Item> byId = new LinkedHashMap<>();
        items.forEach(item -> byId.put(item.resourceId(), item));
        Item current = byId.getOrDefault(event.itemId(), new Item(event.itemId(), NotificationItemOutcome.PENDING, null, null, null, null, null));
        byId.put(event.itemId(), switch (event.outcome()) {
            case RUNNING -> new Item(current.resourceId(), current.outcome(), null, null, event.progress(), event.partial(), current.result());
            case SUCCEEDED -> new Item(current.resourceId(), NotificationItemOutcome.SUCCEEDED, event.timestamp(), null, current.progress(), current.partial(), event.result());
            case FAILED -> new Item(current.resourceId(), NotificationItemOutcome.FAILED, event.timestamp(), event.error(), current.progress(), current.partial(), event.result());
        });
        return new ApiAsyncOperation(operationId, type, title, resourceType, created, details, List.copyOf(byId.values()), byId.size());
    }

    /**
     * @param ended when the item ended, once it did.
     * @param error why the item failed, when it did.
     * @param progress the last progress reported while the item ran, only while following the operation.
     * @param partial the last intermediate value reported while the item ran, only while following the operation.
     * @param result how the item ended, for an operation that answers with a value.
     */
    public record Item(
        String resourceId,
        NotificationItemOutcome outcome,
        @Nullable Instant ended,
        @Nullable String error,
        @Nullable AsyncOperationProcessedEvent.Progress progress,
        @Nullable UntypedOutput partial,
        @Nullable OperationResult<UntypedOutput> result) {
    }
}
