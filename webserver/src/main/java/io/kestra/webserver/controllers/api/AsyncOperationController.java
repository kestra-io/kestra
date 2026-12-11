package io.kestra.webserver.controllers.api;

import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.webserver.models.api.ApiAsyncOperation;
import io.kestra.webserver.models.api.UnsortedPagination;
import io.kestra.webserver.services.AsyncOperationStateService;
import io.kestra.webserver.services.SseConnectionMetrics;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.RequestBean;
import io.micronaut.http.sse.Event;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import reactor.core.publisher.Flux;

/**
 * Async operations are read by the user who submitted them, whatever endpoint submitted them, so the routes carry
 * no tenant, as for notifications.
 */
@Controller("/api/v1/operations")
public class AsyncOperationController {

    private final AsyncOperationStateService asyncOperationStateService;
    private final SseConnectionMetrics sseConnectionMetrics;

    @Inject
    public AsyncOperationController(AsyncOperationStateService asyncOperationStateService, SseConnectionMetrics sseConnectionMetrics) {
        this.asyncOperationStateService = asyncOperationStateService;
        this.sseConnectionMetrics = sseConnectionMetrics;
    }

    @Get(uri = "/{operationId}")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(
        tags = { "Async Operations" }, summary = "Get the state of an async operation",
        description = "Returns one page of the items of an async operation the current user submitted, with their outcome and, for an operation that answers with a value, how it ended."
    )
    public HttpResponse<ApiAsyncOperation> getOperation(
        @Parameter(description = "The async operation id") @PathVariable String operationId,
        @Valid @RequestBean UnsortedPagination paging,
        @Parameter(description = "Only the items that ended this way") @Nullable @QueryValue NotificationItemOutcome outcome) {
        return asyncOperationStateService.find(resolveCurrentUserId(), operationId, paging.toPageable(), outcome)
            .map(HttpResponse::ok)
            .orElseGet(HttpResponse::notFound);
    }

    @Get(uri = "/{operationId}/follow", produces = MediaType.TEXT_EVENT_STREAM)
    @ExecuteOn(TaskExecutors.IO)
    @Operation(
        tags = { "Async Operations" }, summary = "Follow the state of an async operation",
        description = "Server-Sent Events stream: pushes the state of an async operation the current user submitted, first as it is, then after each change, and completes once every item ended."
    )
    public HttpResponse<Flux<Event<ApiAsyncOperation>>> followOperation(
        @Parameter(description = "The async operation id") @PathVariable String operationId) {
        return asyncOperationStateService.follow(resolveCurrentUserId(), operationId)
            .map(states -> HttpResponse.ok(sseConnectionMetrics.track(states.map(Event::of), "async-operation", () -> {})))
            .orElseGet(HttpResponse::notFound);
    }

    /**
     * The authenticated user's id, or {@code null} when OSS has no real user model. Overridden in EE.
     */
    @Nullable
    protected String resolveCurrentUserId() {
        return null;
    }
}
