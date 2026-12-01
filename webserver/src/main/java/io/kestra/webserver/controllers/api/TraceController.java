package io.kestra.webserver.controllers.api;

import java.util.List;
import java.util.Objects;

import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Resource;
import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.SpanRepositoryInterface;
import io.kestra.core.tenant.TenantService;
import io.kestra.webserver.converters.QueryFilterFormat;
import io.kestra.webserver.models.api.Pagination;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.RequestBean;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import jakarta.inject.Inject;
import jakarta.validation.Valid;

@Controller("/api/v1/{tenant}/traces")
@Requires(beans = SpanRepositoryInterface.class)
public class TraceController {
    private final SpanRepositoryInterface spanRepository;
    private final TenantService tenantService;

    @Inject
    public TraceController(SpanRepositoryInterface spanRepository, TenantService tenantService) {
        this.spanRepository = Objects.requireNonNull(spanRepository);
        this.tenantService = Objects.requireNonNull(tenantService);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get
    @Operation(tags = { "Traces" }, summary = "Search for spans, the most recent first by default")
    public PagedResults<SpanEntry> search(
        @Valid @RequestBean Pagination paging,
        @Parameter(
            description = "Filters. PHP-style nested query is used - examples: `filters[namespace][EQUALS]=company.team`, `filters[flowId][EQUALS]=hello-world`, `filters[traceId][EQUALS]=0af7651916cd43dd8448eb211c80319c`, `filters[startDate][GREATER_THAN]=2026-01-01T00:00:00Z`",
            in = ParameterIn.QUERY
        ) @Nullable @QueryFilterFormat(Resource.TRACE) List<QueryFilter> filters) {
        return PagedResults.of(spanRepository.find(tenantService.resolveTenant(), paging.toPageable(sort -> sort), filters));
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/{id}")
    @Operation(tags = { "Traces" }, summary = "Get the spans of a trace, ordered by start date")
    public PagedResults<SpanEntry> searchByTraceId(
        @Valid @RequestBean Pagination paging,
        @Parameter(description = "The trace id") @PathVariable String id) {
        return PagedResults.of(spanRepository.findByTraceId(tenantService.resolveTenant(), id, paging.toPageable(sort -> sort)));
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/executions/{executionId}")
    @Operation(tags = { "Traces" }, summary = "Get the spans of the traces of a specific execution, ordered by start date")
    public PagedResults<SpanEntry> searchByExecution(
        @Valid @RequestBean Pagination paging,
        @Parameter(description = "The execution id") @PathVariable String executionId) {
        return PagedResults.of(spanRepository.findByExecutionId(tenantService.resolveTenant(), executionId, paging.toPageable(sort -> sort)));
    }
}
