package io.kestra.webserver.controllers.api;

import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.exceptions.FlowNotFoundException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.InvalidException;
import io.kestra.core.http.KestraMediaTypes;
import io.kestra.core.models.HasSource;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.QueryFilter.Resource;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.hierarchies.FlowGraph;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.topologies.FlowTopologyGraph;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.validations.ManualConstraintViolation;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.models.validations.ValidateConstraintViolation;
import io.kestra.core.models.validations.ValidationError;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.security.SecurityConfiguration;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.services.ExpressionCategory;
import io.kestra.core.services.ExpressionContext;
import io.kestra.core.services.ExpressionContextService;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.GraphService;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.topologies.FlowTopologyService;
import io.kestra.core.utils.IdUtils;
import io.kestra.webserver.controllers.domain.IdWithNamespace;
import io.kestra.webserver.converters.QueryFilterFormat;
import io.kestra.webserver.models.flows.SourceSearchReplaceApplyRequest;
import io.kestra.webserver.models.flows.SourceSearchReplaceApplyResponse;
import io.kestra.webserver.models.flows.SourceSearchReplaceLineRequest;
import io.kestra.webserver.models.flows.SourceSearchReplacePreviewRequest;
import io.kestra.webserver.models.flows.SourceSearchReplacePreviewResponse;
import io.kestra.webserver.models.flows.SourceSearchResult;
import io.kestra.webserver.responses.BulkResponse;
import io.kestra.webserver.responses.PagedResults;
import io.kestra.webserver.services.SourceSearchService;
import io.kestra.webserver.utils.CSVUtils;
import io.kestra.webserver.errors.ProblemDetail;
import io.kestra.webserver.errors.ProblemError;
import io.kestra.webserver.errors.ProblemType;
import io.kestra.webserver.errors.ProblemTypes;
import io.kestra.webserver.exceptions.BulkValidationException;
import io.kestra.webserver.models.api.Pagination;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.*;
import io.micronaut.http.annotation.*;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.authentication.AuthorizationException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static io.kestra.core.utils.Rethrow.throwConsumer;
import static io.kestra.core.utils.Rethrow.throwFunction;
import static io.kestra.core.utils.Rethrow.throwPredicate;

@Controller("/api/v1/{tenant}/flows")
@Slf4j
public class FlowController {
    private static final String MESSAGE_PARAMETER_DESCRIPTION = "Why the flow changed, stored on the revision this save creates. A save that changes nothing creates no revision, so its message is not stored.";

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private FlowParsingService flowParsingService;

    @Inject
    private ModelValidator modelValidator;

    @Inject
    private FlowTopologyService flowTopologyService;

    @Inject
    private FlowService flowService;

    @Inject
    private GraphService graphService;

    @Inject
    private TenantService tenantService;

    @Inject
    private ObjectMapper objectMapper;

    @Inject
    private ExpressionContextService expressionContextService;

    @Inject
    private SecurityConfiguration securityConfiguration;

    @Inject
    private SourceSearchService sourceSearchService;

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/{id}/graph")
    @Operation(
        tags = { "Flows" },
        summary = "Generate a graph for a flow",
        responses = {
            @ApiResponse(
                responseCode = "200",
                description = "Return a FlowGraph object"
            )
        }
    )
    public FlowGraph generateFlowGraph(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @Parameter(description = "The flow revision") @QueryValue Optional<Integer> revision,
        @Parameter(description = "The subflow tasks to display") @Nullable @QueryValue List<String> subflows) throws IllegalVariableEvaluationException, FlowProcessingException {
        FlowWithSource flow = flowRepository
            .findByIdWithSource(tenantService.resolveTenant(), namespace, id, revision)
            .orElse(null);

        String flowUid = revision.isEmpty() ? FlowId.uidWithoutRevision(tenantService.resolveTenant(), namespace, id) : FlowId.uid(tenantService.resolveTenant(), namespace, id, revision);
        if (flow == null) {
            throw new NoSuchElementException(
                "Unable to find flow " + flowUid
            );
        }

        if (flow instanceof FlowWithException fwe) {
            throw new InvalidException(
                fwe,
                "Cannot generate a graph for flow '%s': the flow itself is invalid. Cause: %s"
                    .formatted(flowUid, fwe.getException())
            );
        }

        try {
            return graphService.flowGraph(flow, subflows);
        } catch (FlowProcessingException e) {
            if (e.getCause() instanceof ConstraintViolationException cve) {
                throw cve;
            } else {
                throw e;
            }
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "graph", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(tags = { "Flows" }, summary = "Generate a graph for a flow source")
    public FlowGraph generateFlowGraphFromSource(
        @RequestBody(description = "The flow source code") @Body String flow,
        @Parameter(description = "The subflow tasks to display") @Nullable @QueryValue List<String> subflows)
        throws ConstraintViolationException, IllegalVariableEvaluationException, FlowProcessingException {
        try {
            FlowWithSource flowParsed = flowParsingService.parse(tenantService.resolveTenant(), flow, false);
            modelValidator.validate(flowParsingService.parseForValidation(flowParsed));
            return graphService.flowGraph(flowParsed, subflows);
        } catch (FlowProcessingException e) {
            if (e.getCause() instanceof ConstraintViolationException cve) {
                throw cve;
            } else {
                throw e;
            }
        }

    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/{id}")
    @Operation(tags = { "Flows" }, summary = "Get a flow")
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = FlowWithSource.class)) })
    //FIXME we return Object instead of Flow as Micronaut, since 4, has an issue with subtypes serialization, see https://github.com/micronaut-projects/micronaut-core/issues/10294.
    public Object getFlow(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @Parameter(description = "Include the source code") @QueryValue(defaultValue = "false") boolean source,
        @Parameter(description = "Get latest revision by default") @Nullable @QueryValue Integer revision,
        @Parameter(description = "Get flow even if deleted") @QueryValue(defaultValue = "false") boolean allowDeleted) {
        return source ? flowRepository
            .findByIdWithSource(tenantService.resolveTenant(), namespace, id, Optional.ofNullable(revision), allowDeleted)
            .orElse(null)
            : flowRepository
                .findById(tenantService.resolveTenant(), namespace, id, Optional.ofNullable(revision), allowDeleted)
                .orElse(null);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/{id}/revisions")
    @Operation(tags = { "Flows" }, summary = "Get revisions for a flow")
    public List<FlowWithSource> listFlowRevisions(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @QueryValue(defaultValue = "false") Boolean allowDelete) {
        return flowRepository.findRevisions(tenantService.resolveTenant(), namespace, id, allowDelete);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/{id}/tasks/{taskId}")
    @Operation(tags = { "Flows" }, summary = "Get a flow task")
    //FIXME we return Object instead of Task as Micronaut, since 4, has an issue with subtypes serialization, see https://github.com/micronaut-projects/micronaut-core/issues/10294.
    @Schema(implementation = Task.class)
    public Object getTaskFromFlow(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @Parameter(description = "The task id") @PathVariable String taskId,
        @Parameter(description = "The flow revision") @Nullable @QueryValue Integer revision) {
        return flowRepository
            .findById(tenantService.resolveTenant(), namespace, id, Optional.ofNullable(revision))
            .flatMap(flow ->
            {
                try {
                    return Optional.of(flow.findTaskByTaskId(taskId));
                } catch (InternalException e) {
                    return Optional.empty();
                }
            })
            .orElse(null);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/search")
    @Operation(tags = { "Flows" }, summary = "Search for flows")
    public PagedResults<Flow> searchFlows(
        @Valid @RequestBean Pagination paging,
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) throws HttpStatusException {
        return PagedResults.of(
            flowRepository.find(
                paging.toPageable(),
                tenantService.resolveTenant(),
                filters
            )
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/{namespace}")
    @Operation(tags = { "Flows" }, summary = "Retrieve all flows from a given namespace")
    public List<Flow> listFlowsByNamespace(
        @Parameter(description = "Namespace to filter flows") @PathVariable String namespace) throws HttpStatusException {
        return flowRepository.findByNamespace(tenantService.resolveTenant(), namespace);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/source")
    @Operation(tags = { "Flows" }, summary = "Search for flows source code")
    public PagedResults<SourceSearchResult> searchFlowsBySourceCode(
        @Valid @RequestBean Pagination paging,
        @Parameter(description = "A string filter") @Nullable @QueryValue(value = "q") String query,
        @Parameter(description = "A namespace filter prefix") @Nullable @QueryValue String namespace,
        @Parameter(description = "Whether the query must match with exact case") @QueryValue(defaultValue = "false") boolean caseSensitive,
        @Parameter(description = "Whether the query must match on word boundaries only") @QueryValue(defaultValue = "false") boolean wholeWord,
        @Parameter(description = "Whether the query is a regular expression rather than a literal string") @QueryValue(defaultValue = "false") boolean regex,
        @Parameter(description = "Restricts matches to a top-level section of the flow YAML") @QueryValue(defaultValue = "all") SourceSearchScope scope) throws HttpStatusException {
        return PagedResults.of(
            sourceSearchService.search(
                paging.toPageable(),
                tenantService.resolveTenant(),
                namespace,
                query,
                caseSensitive,
                wholeWord,
                regex,
                scope
            )
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/source/replace/preview")
    @Operation(
        tags = { "Flows" }, summary = "Preview a Source Search replace-all operation",
        description = "Computes the matched lines and their proposed replacement for every matching flow, without persisting anything."
    )
    public SourceSearchReplacePreviewResponse previewReplaceBySourceCode(
        @RequestBody(description = "The search query and replacement") @Body @Valid SourceSearchReplacePreviewRequest request) {
        return sourceSearchService.preview(
            tenantService.resolveTenant(),
            request.namespace(),
            request.query(),
            request.caseSensitive(),
            request.wholeWord(),
            request.regex(),
            request.scopeOrAll(),
            request.replacement()
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/source/replace/apply")
    @Operation(
        tags = { "Flows" }, summary = "Apply a Source Search replace-all operation",
        description = "Replaces every match in the given flows and persists the new revisions. Flows the caller is not allowed to edit are skipped."
    )
    public SourceSearchReplaceApplyResponse applyReplaceBySourceCode(
        @RequestBody(description = "The search query, replacement and target flows") @Body @Valid SourceSearchReplaceApplyRequest request) throws QueueException {
        return sourceSearchService.apply(
            tenantService.resolveTenant(),
            request.query(),
            request.caseSensitive(),
            request.wholeWord(),
            request.regex(),
            request.scopeOrAll(),
            request.replacement(),
            request.flows()
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/source/replace/line")
    @Operation(
        tags = { "Flows" }, summary = "Apply a Source Search replace on a single match line",
        description = "Replaces the matches on one line of one flow and persists the new revision. Returns the flow as skipped if it is not editable or fails validation."
    )
    public SourceSearchReplaceApplyResponse replaceLineBySourceCode(
        @RequestBody(description = "The search query, replacement and target match line") @Body @Valid SourceSearchReplaceLineRequest request) throws QueueException {
        return sourceSearchService.applyLine(
            tenantService.resolveTenant(),
            request.query(),
            request.caseSensitive(),
            request.wholeWord(),
            request.regex(),
            request.replacement(),
            request.namespace(),
            request.id(),
            request.line(),
            request.column()
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(tags = { "Flows" }, summary = "Create a flow from yaml source")
    public HttpResponse<FlowWithSource> createFlow(
        @RequestBody(description = "The flow source code") @Body String flow,
        @Parameter(description = "Save the flow as a draft. Drafts are not picked up by webhooks, schedules or subflows and are not validated for constraint violations.")
        @QueryValue(defaultValue = "false") boolean draft,
        @Parameter(description = MESSAGE_PARAMETER_DESCRIPTION)
        @QueryValue @Nullable @Size(max = AbstractFlow.MESSAGE_MAX_LENGTH) String message) throws ConstraintViolationException {
        final String tenantId = tenantService.resolveTenant();

        // Draft is metadata about the revision, not part of the YAML body, so it comes from the
        // request parameter (similar to how `revision` is excluded). A draft may be saved with a
        // constraint-invalid body (unknown properties, missing tasks, ...): we fall back to reading
        // the identity from the raw source. Unlike updateFlow, the create path has no path variables,
        // so the body must still be parseable enough to extract `namespace` and `id` - a flow cannot
        // be persisted without them, so a syntactically unparsable create is still rejected.
        GenericFlow genericFlow;
        try {
            genericFlow = parseFlowSource(flow).toBuilder().draft(draft).message(StringUtils.trimToNull(message)).build();
        } catch (ConstraintViolationException e) {
            if (!draft) {
                throw e;
            }
            Map<String, Object> raw = YamlParser.parse(flow, Map.class, false);
            genericFlow = draftFromSource(
                tenantId,
                Objects.toString(raw.get("namespace"), null),
                Objects.toString(raw.get("id"), null),
                flow,
                message
            );
        }
        return HttpResponse.ok(doCreate(genericFlow));
    }

    /**
     * Builds a draft {@link GenericFlow} from a source that failed constraint validation, keeping
     * the provided identity. Drafts are deliberately allowed to be invalid since the backend is
     * the authoritative validator.
     */
    private static GenericFlow draftFromSource(final String tenantId, final String namespace, final String id, final String source, @Nullable final String message) {
        return GenericFlow.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .id(id)
            .source(source)
            .draft(true)
            .message(StringUtils.trimToNull(message))
            .build();
    }

    private static boolean hasValidIdentity(final GenericFlow flow) {
        return flow.getId() != null && flow.getId().length() <= AbstractFlow.ID_MAX_LENGTH && flow.getId().matches(AbstractFlow.ID_PATTERN)
            && flow.getNamespace() != null && flow.getNamespace().length() <= AbstractFlow.NAMESPACE_MAX_LENGTH && flow.getNamespace().matches(NamespaceInterface.ID_PATTERN);
    }

    @SneakyThrows
    protected FlowWithSource doCreate(final GenericFlow flow) {
        try {
            return flowService.create(flow);
        } catch (FlowProcessingException e) {
            if (e.getCause() instanceof ConstraintViolationException cve) {
                throw cve;
            } else {
                throw e;
            }
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "{namespace}", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(
        tags = { "Flows" },
        summary = "Update a complete namespace from yaml source",
        description = "All flow will be created / updated for this namespace.\n" +
            "Flow that already created but not in `flows` will be deleted if the query delete is `true`"
    )
    public List<FlowInterface> updateFlowsInNamespace(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @RequestBody(description = "A list of flows source code") @Body @Nullable String flows,
        @Parameter(description = "If missing flow should be deleted") @QueryValue(defaultValue = "true") Boolean delete,
        @Parameter(description = MESSAGE_PARAMETER_DESCRIPTION)
        @QueryValue @Nullable @Size(max = AbstractFlow.MESSAGE_MAX_LENGTH) String message) throws Exception {
        List<GenericFlow> genericFlows = parseMultiFlowSource(flows);

        return this.bulkUpdateOrCreate(namespace, genericFlows, delete, false, message);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "{namespace}", consumes = MediaType.MULTIPART_FORM_DATA)
    @Operation(
        tags = { "Flows" },
        summary = "Update a complete namespace from yaml source",
        description = "All flows will be created / updated for this namespace.\n" +
            "Existing flows missing from `flows` will be deleted if the query delete is `true`"
    )
    public List<FlowInterface> updateFlowsInNamespace(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @RequestBody(description = "A list of flow files") @Part("flows") Publisher<CompletedFileUpload> flowsPublisher,
        @Parameter(description = "If namespace of all provided flows should be overridden") @QueryValue(defaultValue = "false") Boolean override,
        @Parameter(description = "If missing flows should be deleted") @QueryValue(defaultValue = "true") Boolean delete,
        @Parameter(description = MESSAGE_PARAMETER_DESCRIPTION)
        @QueryValue @Nullable @Size(max = AbstractFlow.MESSAGE_MAX_LENGTH) String message) throws Exception {
        List<CompletedFileUpload> flowFiles = Flux.from(flowsPublisher)
            .collectList()
            .blockOptional()
            .orElse(Collections.emptyList());

        List<GenericFlow> genericFlows = new ArrayList<>();
        for (CompletedFileUpload flowFile : flowFiles) {
            String source = new String(flowFile.getBytes()).trim();
            if (override) {
                source = source.replaceFirst("(?m)^namespace:.+", "namespace: " + Matcher.quoteReplacement(namespace));
            }

            genericFlows.add(parseFlowSource(source));
        }

        return this.bulkUpdateOrCreate(namespace, genericFlows, delete, false, message);
    }

    protected List<FlowInterface> bulkUpdateOrCreate(@Nullable String namespace, List<GenericFlow> parsedFlows, Boolean delete, Boolean allowNamespaceChild, @Nullable String message) throws Exception {
        String trimmedMessage = StringUtils.trimToNull(message);
        List<GenericFlow> flows = parsedFlows.stream()
            .<GenericFlow> map(flow -> flow.toBuilder().message(trimmedMessage).build())
            .toList();

        // list all uids of updated flows
        Set<String> uids = flows
            .stream()
            .map(FlowId::uidWithoutRevision)
            .collect(Collectors.toSet());

        // delete all not in updated uids
        List<FlowWithSource> deleted = new ArrayList<>();
        if (delete) {
            if (namespace != null) {
                deleted = flowRepository
                    .findByNamespaceWithSource(tenantService.resolveTenant(), namespace);
            } else {
                deleted = flowRepository
                    .findAllWithSource(tenantService.resolveTenant());
            }
            deleted = deleted.stream()
                .filter(flow -> !uids.contains(FlowId.uidWithoutRevision(flow)))
                .toList();
        }

        validateBulkUpdate(flows, deleted);

        if (namespace != null) {
            // control namespace to update
            Set<ManualConstraintViolation<GenericFlow>> invalids = flows
                .stream()
                .filter(
                    flow -> flow.getNamespace() == null
                        || (!flow.getNamespace().equals(namespace) && (!NamespaceInterface.isDescendantOrSelf(namespace, flow.getNamespace()) || !allowNamespaceChild))
                )
                .map(
                    flow -> ManualConstraintViolation.of(
                        flow.getNamespace() == null
                            ? String.format("%s - flow namespace is required", flow.getId())
                            : String.format("%s - flow namespace is invalid", flow.uid()),
                        flow,
                        GenericFlow.class,
                        "flow.namespace",
                        flow.getNamespace()
                    )
                )
                .collect(Collectors.toSet());

            if (!invalids.isEmpty()) {
                throw new ConstraintViolationException(invalids);
            }
        }

        // multiple same flows
        if (uids.size() < flows.size()) {
            throw new ConstraintViolationException(
                Collections.singleton(
                    ManualConstraintViolation.of(
                        "Duplicate flow id",
                        flows,
                        List.class,
                        "flow.id",
                        List.copyOf(uids)
                    )
                )
            );
        }

        for (GenericFlow flow : flows) {
            try {
                flowService.validateFlow(flow);
            } catch (FlowProcessingException e) {
                if (e.getCause() instanceof ConstraintViolationException cve) {
                    throw cve;
                }
                throw e;
            }
        }

        deleted.forEach(flowService::delete);

        // update or create flows
        List<? extends FlowInterface> updatedOrCreated = flows.stream()
            .map(
                throwFunction(
                    flow -> flowRepository.findById(tenantService.resolveTenant(), flow.getNamespace(), flow.getId())
                        .map(throwFunction(existing -> this.doUpdateFlow(flow, existing)))
                        .orElseGet(() -> this.doCreate(flow))
                )
            )
            .toList();
        return Stream.concat(deleted.stream(), updatedOrCreated.stream()).toList();
    }

    @Put(uri = "{namespace}/{id}", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Flows" }, summary = "Update a flow") // force deprecated = false otherwise it is marked as deprecated, dont know why
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = FlowWithSource.class)) })
    public HttpResponse<FlowWithSource> updateFlow(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @RequestBody(description = "The flow source code") @Body String source,
        @Parameter(description = "Save the flow as a draft. Drafts are not picked up by webhooks, schedules or subflows and are not validated for constraint violations.")
        @QueryValue(defaultValue = "false") boolean draft,
        @Parameter(description = MESSAGE_PARAMETER_DESCRIPTION)
        @QueryValue @Nullable @Size(max = AbstractFlow.MESSAGE_MAX_LENGTH) String message) throws ConstraintViolationException, FlowProcessingException, QueueException {
        final String tenantId = tenantService.resolveTenant();
        Optional<Flow> existingFlow = flowRepository.findById(tenantId, namespace, id);

        if (existingFlow.isEmpty()) {
            throw new FlowNotFoundException(namespace, id);
        }

        // Parse source as RawFlow. Draft is metadata about the revision, not part of the YAML
        // the user wrote (similar to how `revision` is excluded), so it comes from the request
        // parameter rather than from the YAML body.
        // For draft saves, tolerate unparsable YAML by falling back to the path-variable identity.
        GenericFlow genericFlow;
        try {
            genericFlow = GenericFlow.fromYaml(tenantId, source).toBuilder().draft(draft).message(StringUtils.trimToNull(message)).build();
        } catch (ConstraintViolationException e) {
            if (!draft) {
                throw e;
            }
            genericFlow = draftFromSource(tenantId, namespace, id, source, message);
        }

        try {
            return HttpResponse.ok(doUpdateFlow(genericFlow, existingFlow.get()));
        } catch (FlowProcessingException e) {
            if (e.getCause() instanceof ConstraintViolationException cve) {
                throw cve;
            } else {
                throw e;
            }
        }
    }

    protected FlowWithSource doUpdateFlow(GenericFlow current, FlowInterface previous) throws FlowProcessingException, QueueException {
        return flowService.update(current, previous);
    }

    @Put(uri = "{namespace}/{id}/draft", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @ExecuteOn(TaskExecutors.IO)
    @Operation(
        tags = { "Flows" },
        summary = "Validate a flow and save it as a draft",
        description = "Validates the source and saves it as the flow's draft revision in a single call, replacing the head revision when it is already a draft. " +
            "When `baseSourceHash` does not match the head revision's source, nothing is saved and the head revision is returned with `conflict` set. " +
            "Until the flow is first published, a source carrying another id or namespace renames it: the returned flow has the new identity and the previous one is deleted."
    )
    public DraftSaveResult saveDraft(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @RequestBody(description = "The flow source code") @Body String source,
        @Parameter(description = "Java `String.hashCode()` of the head revision's source the edit started from; omit it to overwrite whatever is there.")
        @Nullable @QueryValue Integer baseSourceHash) throws FlowProcessingException, QueueException {
        final String tenantId = tenantService.resolveTenant();
        FlowWithSource existing = flowRepository.findByIdWithSource(tenantId, namespace, id)
            .orElseThrow(() -> new FlowNotFoundException(namespace, id));

        ValidateConstraintViolation validation = flowService.validate(tenantId, List.of(new FlowSource(null, source))).getFirst();
        if (baseSourceHash != null && baseSourceHash != existing.getSource().hashCode()) {
            return new DraftSaveResult(existing, validation, true);
        }

        GenericFlow genericFlow;
        try {
            genericFlow = GenericFlow.fromYaml(tenantId, source).toBuilder().draft(true).build();
        } catch (ConstraintViolationException e) {
            genericFlow = draftFromSource(tenantId, namespace, id, source, null);
        }
        boolean isRenamed = !existing.getNamespace().equals(genericFlow.getNamespace()) || !existing.getId().equals(genericFlow.getId());
        // A draft skips validation, and its id and namespace end up in storage paths and URLs: only a well-formed identity is created.
        if (isRenamed && hasValidIdentity(genericFlow) && existing.isDraft() && !flowService.hasPublishedRevision(existing)) {
            return new DraftSaveResult(doRenameDraft(genericFlow, existing), validation, false);
        }
        try {
            return new DraftSaveResult(doUpdateFlow(genericFlow, existing), validation, false);
        } catch (ConflictException e) {
            FlowWithSource head = flowRepository.findByIdWithSource(tenantId, namespace, id)
                .orElseThrow(() -> new FlowNotFoundException(namespace, id));
            return new DraftSaveResult(head, validation, true);
        }
    }

    /**
     * Renames a flow that was never published: creates it under its new identity, then deletes the previous one.
     * The draft id is kept, so the playground executions of the previous identity stay attached. Overridden in EE.
     */
    protected FlowWithSource doRenameDraft(GenericFlow renamed, FlowWithSource previous) throws QueueException {
        String draftId = previous.getDraftId() != null ? previous.getDraftId() : IdUtils.create();
        FlowWithSource created = doCreate(renamed.toBuilder().draftId(draftId).build());
        flowService.delete(previous);
        return created;
    }

    /**
     * Called once by a bulk update with the flows to create or update and the flows to delete, before anything is written, so that an override can reject the whole request on a permission or policy check. The content of the flows is validated right after it, still before the deletions.
     */
    protected void validateBulkUpdate(List<GenericFlow> flows, List<FlowWithSource> toDelete) {
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "bulk", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(
        tags = { "Flows" },
        summary = "Update from multiples yaml sources",
        description = "All flow will be created / updated for this namespace.\n" +
            "Flow that already created but not in `flows` will be deleted if the query delete is `true`"
    )
    public List<FlowInterface> bulkUpdateFlows(
        @RequestBody(description = "A list of flows source code split with \"---\"") @Body @Nullable String flows,
        @Parameter(description = "If missing flow should be deleted") @QueryValue(defaultValue = "true") Boolean delete,
        @Parameter(description = "The namespace where to update flows") @QueryValue @Nullable String namespace,
        @Parameter(description = "If namespace child should are allowed to be updated") @QueryValue(defaultValue = "false") Boolean allowNamespaceChild,
        @Parameter(description = MESSAGE_PARAMETER_DESCRIPTION)
        @QueryValue @Nullable @Size(max = AbstractFlow.MESSAGE_MAX_LENGTH) String message) throws Exception {
        List<GenericFlow> genericFlows = parseMultiFlowSource(flows);
        return this.bulkUpdateOrCreate(namespace, genericFlows, delete, allowNamespaceChild, message);
    }

    @Delete(uri = "{namespace}/{id}")
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Flows" }, summary = "Delete a flow")
    @ApiResponse(responseCode = "204", description = "On success")
    public HttpResponse<Void> deleteFlow(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id) throws QueueException {
        Optional<FlowWithSource> flow = flowRepository.findByIdWithSource(tenantService.resolveTenant(), namespace, id);
        if (flow.isPresent()) {
            flowService.delete(flow.get());
            return HttpResponse.status(HttpStatus.NO_CONTENT);
        } else {
            return HttpResponse.status(HttpStatus.NOT_FOUND);
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Delete(uri = "{namespace}/{id}/revisions")
    @Operation(tags = { "Flows" }, summary = "Delete revisions for a flow")
    public HttpResponse<Void> deleteRevisions(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @QueryValue @NotEmpty List<@Min(1) Integer> revisions) {
        Optional<FlowWithSource> flow = flowRepository.findByIdWithSource(tenantService.resolveTenant(), namespace, id);
        if (flow.isPresent()) {
            flowRepository.deleteRevisions(tenantService.resolveTenant(), namespace, id, revisions);
            return HttpResponse.status(HttpStatus.NO_CONTENT);
        } else {
            return HttpResponse.status(HttpStatus.NOT_FOUND);
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "distinct-namespaces")
    @Operation(tags = { "Flows" }, summary = "List all distinct namespaces")
    public List<String> listDistinctNamespaces(
        @Parameter(description = "A string filter") @Nullable @QueryValue(value = "q") String query) {
        return flowRepository.findDistinctNamespace(tenantService.resolveTenant(), query);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/{id}/dependencies")
    @Operation(tags = { "Flows" }, summary = "Get flow dependencies")
    public FlowTopologyGraph getFlowDependencies(
        @Parameter(description = "The flow namespace") @PathVariable String namespace,
        @Parameter(description = "The flow id") @PathVariable String id,
        @Parameter(description = "If true, list only destination dependencies, otherwise list also source dependencies") @QueryValue(defaultValue = "false") boolean destinationOnly,
        @Parameter(description = "If true, expand all dependencies recursively") @QueryValue(defaultValue = "false") boolean expandAll) {
        Stream<FlowTopology> flowTopologyStream = flowService.findDependencies(tenantService.resolveTenant(), namespace, id, destinationOnly, expandAll);

        return flowTopologyService.graph(
            flowTopologyStream,
            (flowNode -> flowNode)
        );
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(
        uri = "validate", consumes = {
            KestraMediaTypes.APPLICATION_X_YAML,
            MediaType.APPLICATION_YAML,
            MediaType.MULTIPART_FORM_DATA
        }
    )
    @Operation(
        tags = { "Flows" },
        summary = "Validate a list of flows"
    )
    @RequestBody(
        description = "Flows as YAML string or multipart files",
        required = true,
        content = {
            @Content(
                mediaType = "application/x-yaml",
                schema = @Schema(type = "string")
            ),
            @Content(
                mediaType = MediaType.MULTIPART_FORM_DATA,
                schema = @Schema(
                    type = "object",
                    requiredProperties = { "flows" }
                )
            )
        }
    )
    public List<ValidateConstraintViolation> validateFlows(
        @Parameter(hidden = true) @Body @Nullable String body,
        @Parameter(hidden = true) @Part("flows") @Nullable Publisher<CompletedFileUpload> flowsPublisher,
        HttpRequest<?> request) throws IOException {
        String tenantId = tenantService.resolveTenant();

        MediaType contentType = request.getHeaders().contentType().orElse(MediaType.APPLICATION_JSON_TYPE);

        // If multipart parts are provided, process files
        if (contentType.matches(MediaType.MULTIPART_FORM_DATA_TYPE)) {
            List<CompletedFileUpload> flowFiles = (flowsPublisher == null ? Flux.<CompletedFileUpload> empty() : Flux.from(flowsPublisher))
                .collectList()
                .blockOptional()
                .orElse(Collections.emptyList());

            List<FlowSource> flowSources = new ArrayList<>();
            for (CompletedFileUpload flowFile : flowFiles) {
                String source = new String(flowFile.getBytes()).trim();
                flowSources.add(new FlowSource(flowFile.getFilename(), source));
            }

            return flowService.validate(tenantId, flowSources);
        } else {
            // Fallback to YAML body
            String content = (body == null ? "" : body).trim();
            List<FlowSource> flowSources = YamlParser.splitDocuments(content)
                .stream()
                .map(flow -> new FlowSource(null, flow))
                .toList();

            return flowService.validate(tenantId, flowSources);
        }
    }

    // This endpoint is not used by the Kestra UI nor our CLI but is provided for the API users for convenience
    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/validate/task", consumes = MediaType.APPLICATION_JSON)
    @Operation(tags = { "Flows" }, summary = "Validate task")
    public ValidateConstraintViolation validateTask(
        @RequestBody(description = "The task") @Schema(implementation = Object.class) @Body String task) {
        ValidateConstraintViolation.ValidateConstraintViolationBuilder<?, ?> validateConstraintViolationBuilder = ValidateConstraintViolation.builder();

        try {
            var parsedTask = parseTaskTrigger(task, Task.class);
            modelValidator.validate(parsedTask);
        } catch (ConstraintViolationException e) {
            validateConstraintViolationBuilder.errors(ValidationError.ofException(e));
        } catch (RuntimeException re) {
            // In case of any error, we add a validation violation so the error is displayed in the UI.
            // We may change that by throwing an internal error and handle it in the UI, but this should not occur except for rare cases
            // in dev like incompatible plugin versions.
            log.error("Unable to validate the task", re);
            validateConstraintViolationBuilder.errors(List.of(ValidationError.of("Unable to validate the task: " + re.getMessage())));
        }

        return validateConstraintViolationBuilder.build();
    }

    // This endpoint is not used by the Kestra UI nor our CLI but is provided for the API users for convenience
    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/validate/trigger", consumes = MediaType.APPLICATION_JSON)
    @Operation(tags = { "Flows" }, summary = "Validate trigger")
    public ValidateConstraintViolation validateTrigger(
        @RequestBody(description = "The trigger") @Schema(implementation = Object.class) @Body String trigger) {
        ValidateConstraintViolation.ValidateConstraintViolationBuilder<?, ?> validateConstraintViolationBuilder = ValidateConstraintViolation.builder();

        try {
            var parsedTrigger = parseTaskTrigger(trigger, AbstractTrigger.class);
            modelValidator.validate(parsedTrigger);
        } catch (ConstraintViolationException e) {
            validateConstraintViolationBuilder.errors(ValidationError.ofException(e));
        } catch (RuntimeException re) {
            // In case of any error, we add a validation violation so the error is displayed in the UI.
            // We may change that by throwing an internal error and handle it in the UI, but this should not occur except for rare cases
            // in dev like incompatible plugin versions.
            log.error("Unable to validate the trigger", re);
            validateConstraintViolationBuilder.errors(List.of(ValidationError.of("Unable to validate the trigger: " + re.getMessage())));
        }
        return validateConstraintViolationBuilder.build();
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/validate/task", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(tags = { "Flows" }, summary = "Validate a task")
    public ValidateConstraintViolation validateTask(
        @RequestBody(description = "A task definition that can be from tasks or triggers") @Schema(implementation = Object.class) @Body String task,
        @Parameter(description = "The flow section the definition belongs to (triggers, or any task-holding section: tasks, errors, finally, afterExecution)") @QueryValue String section) {
        ValidateConstraintViolation.ValidateConstraintViolationBuilder<?, ?> validateConstraintViolationBuilder = ValidateConstraintViolation.builder();

        try {
            if ("triggers".equalsIgnoreCase(section)) {
                AbstractTrigger triggerParse = YamlParser.parse(task, AbstractTrigger.class);
                modelValidator.validate(triggerParse);
            } else {
                // Every other section (tasks, errors, finally, afterExecution) holds tasks.
                Task taskParse = YamlParser.parse(task, Task.class);
                modelValidator.validate(taskParse);
            }
        } catch (ConstraintViolationException e) {
            validateConstraintViolationBuilder.errors(ValidationError.ofException(e));
        } catch (RuntimeException re) {
            // In case of any error, we add a validation violation so the error is displayed in the UI.
            // We may change that by throwing an internal error and handle it in the UI, but this should not occur except for rare cases
            // in dev like incompatible plugin versions.
            log.error("Unable to validate the flow", re);
            validateConstraintViolationBuilder.errors(List.of(ValidationError.of("Unable to validate the flow: " + re.getMessage())));
        }
        return validateConstraintViolationBuilder.build();
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "/export/by-query", produces = MediaType.APPLICATION_OCTET_STREAM)
    @Operation(
        tags = { "Flows" },
        summary = "Export flows as a ZIP archive of yaml sources."
    )
    public HttpResponse<byte[]> exportFlowsByQuery(
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) throws IOException {
        // Drafts are not exportable: a draft-headed flow falls back to its last saved revision, and a
        // flow that has only ever been a draft is omitted. Consumers such as the Git sync plugin read
        // this ZIP as the authoritative set of saved flows.
        var flows = flowRepository.findWithSourceExcludingDrafts(Pageable.UNPAGED, tenantService.resolveTenant(), filters);
        var bytes = HasSource.asZipFile(flows, flow -> flow.getNamespace() + "-" + flow.getId() + ".yml");

        return HttpResponse.ok(bytes).header("Content-Disposition", "attachment; filename=\"flows.zip\"");
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/export/by-ids", produces = MediaType.APPLICATION_OCTET_STREAM)
    @Operation(
        tags = { "Flows" },
        summary = "Export flows as a ZIP archive of yaml sources."
    )
    public HttpResponse<byte[]> exportFlowsByIds(
        @RequestBody(description = "A list of tuple flow ID and namespace as flow identifiers") @Body List<IdWithNamespace> ids) throws IOException {
        var flows = ids.stream()
            .map(id -> flowRepository.findByIdWithSource(tenantService.resolveTenant(), id.getNamespace(), id.getId()).orElseThrow())
            .toList();
        var bytes = HasSource.asZipFile(flows, flow -> flow.getNamespace() + "." + flow.getId() + ".yaml");
        return HttpResponse.ok(bytes).header("Content-Disposition", "attachment; filename=\"flows.zip\"");
    }

    @ExecuteOn(TaskExecutors.IO)
    @Delete(uri = "/delete/by-query")
    @Operation(
        tags = { "Flows" },
        summary = "Delete flows returned by the query parameters."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    public HttpResponse<BulkResponse> deleteFlowsByQuery(
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) throws QueueException {
        List<Flow> list = flowRepository
            .findWithSource(Pageable.UNPAGED, tenantService.resolveTenant(), filters)
            .stream()
            .peek(throwConsumer(flow -> flowService.delete(flow)))
            .collect(Collectors.toList());

        return HttpResponse.ok(BulkResponse.builder().count(list.size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Delete(uri = "/delete/by-ids")
    @Operation(
        tags = { "Flows" },
        summary = "Delete flows by their IDs."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    @ApiResponse(responseCode = "400", description = "Validation errors", content = { @Content(schema = @Schema(implementation = ProblemDetail.class)) })
    public HttpResponse<BulkResponse> deleteFlowsByIds(
        @RequestBody(description = "A list of tuple flow ID and namespace as flow identifiers") @Body List<IdWithNamespace> ids) throws QueueException {
        List<FlowWithSource> flows = findFlowsByIds(ids, "One or more flows could not be deleted.");

        flows.forEach(throwConsumer(flow -> flowService.delete(flow)));

        return HttpResponse.ok(BulkResponse.builder().count(flows.size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/disable/by-query")
    @Operation(
        tags = { "Flows" },
        summary = "Disable flows returned by the query parameters."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    public HttpResponse<BulkResponse> disableFlowsByQuery(
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) throws Exception {
        return HttpResponse.ok(BulkResponse.builder().count(setFlowsDisableByQuery(filters, true).size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/disable/by-ids")
    @Operation(
        tags = { "Flows" },
        summary = "Disable flows by their IDs."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    @ApiResponse(responseCode = "400", description = "Validation errors", content = { @Content(schema = @Schema(implementation = ProblemDetail.class)) })
    public HttpResponse<BulkResponse> disableFlowsByIds(
        @RequestBody(description = "A list of tuple flow ID and namespace as flow identifiers") @Body List<IdWithNamespace> ids) throws Exception {

        return HttpResponse.ok(BulkResponse.builder().count(setFlowsDisableByIds(ids, true).size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/enable/by-query")
    @Operation(
        tags = { "Flows" },
        summary = "Enable flows returned by the query parameters."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    public HttpResponse<BulkResponse> enableFlowsByQuery(
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) throws Exception {
        return HttpResponse.ok(BulkResponse.builder().count(setFlowsDisableByQuery(filters, false).size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/enable/by-ids")
    @Operation(
        tags = { "Flows" },
        summary = "Enable flows by their IDs."
    )
    @ApiResponse(responseCode = "200", description = "On success", content = { @Content(schema = @Schema(implementation = BulkResponse.class)) })
    @ApiResponse(responseCode = "400", description = "Validation errors", content = { @Content(schema = @Schema(implementation = ProblemDetail.class)) })
    public HttpResponse<BulkResponse> enableFlowsByIds(
        @RequestBody(description = "A list of tuple flow ID and namespace as flow identifiers") @Body List<IdWithNamespace> ids) throws Exception {

        return HttpResponse.ok(BulkResponse.builder().count(setFlowsDisableByIds(ids, false).size()).build());
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "/import", consumes = MediaType.MULTIPART_FORM_DATA)
    @Operation(
        tags = { "Flows" },
        summary = """
                Import flows as a ZIP archive of yaml sources or a multi-objects YAML file.
                When sending a Yaml that contains one or more flows, a list of index is returned.
                When sending a ZIP archive, a list of files that couldn't be imported is returned.
                When a flow targets a namespace the user cannot import into, the allowed flows are still imported and a 403 is returned instead of the list.
            """
    )
    @ApiResponse(responseCode = "200", description = "On success")
    @ApiResponse(responseCode = "403", description = "At least one flow targets a namespace the user is not allowed to import into")
    public HttpResponse<List<String>> importFlows(
        @Parameter(description = "The file to import, can be a ZIP archive or a multi-objects YAML file")
        @Part CompletedFileUpload fileUpload,
        @Parameter(description = "If should fail on invalid flows") @QueryValue(defaultValue = "false") Boolean failOnError) throws IOException {
        String tenantId = tenantService.resolveTenant();
        final List<String> wrongFiles = new ArrayList<>();
        final List<AuthorizationException> refusals = new ArrayList<>();
        try {
            HasSource.readSourceFile(securityConfiguration.zipBombProtection(), fileUpload, (source, name) ->
            {
                try {
                    this.importFlow(tenantId, source);
                } catch (AuthorizationException e) {
                    refusals.add(e);
                } catch (Exception e) {
                    wrongFiles.add(name);
                }
            });
        } catch (IOException e) {
            log.error("Unexpected error while importing flows", e);
            IOUtils.closeQuietly(fileUpload);
            return HttpResponse.badRequest();
        }
        if (!refusals.isEmpty()) {
            throw refusals.getFirst();
        }
        if (failOnError && !wrongFiles.isEmpty()) {
            throw new IllegalArgumentException("Following invalid flows were not imported: " + String.join(", ", wrongFiles));
        }
        return HttpResponse.ok(wrongFiles);
    }

    @Get(uri = "/export/by-query/csv", produces = MediaType.TEXT_CSV)
    @ExecuteOn(TaskExecutors.IO)
    @Operation(tags = { "Flows" }, summary = "Export all flows as a streamed CSV file")
    @SuppressWarnings("unchecked")
    public MutableHttpResponse<Flux<String>> exportFlows(
        @Parameter(description = "Filters. PHP-style nested query is used - examples: `filters[labels][NOT_EQUALS][foo]=bar`, `filters[namespace][CONTAINS]=test`", in = ParameterIn.QUERY)
        @QueryFilterFormat(Resource.FLOW) List<QueryFilter> filters) {
        return HttpResponse.ok(
            CSVUtils.toCSVFlux(
                flowRepository.findAsync(this.tenantService.resolveTenant(), filters),
                objectMapper
            )
        )
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=flows.csv");
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "expressions", consumes = { KestraMediaTypes.APPLICATION_X_YAML, MediaType.APPLICATION_YAML })
    @Operation(
        tags = { "Flows" },
        summary = "Get available Pebble expressions for a flow",
        description = "Returns a categorized map of expression strings available for autocompletion in the No-Code editor."
    )
    @ApiResponse(responseCode = "200", description = "Categorized expressions map")
    public ExpressionContext expressions(
        @RequestBody(description = "The flow source code") @Body String source,
        @Parameter(description = "Optional task ID to scope outputs to prior tasks") @Nullable @QueryValue String taskId) throws ConstraintViolationException {
        try {
            FlowWithSource flowParsed = flowParsingService.parse(tenantService.resolveTenant(), source, false);
            return expressionContextService.buildExpressionContext(flowParsed, taskId, excludedExpressionCategories(flowParsed));
        } catch (FlowProcessingException e) {
            if (e.getCause() instanceof ConstraintViolationException cve) {
                throw cve;
            }
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * Hook for subclasses to exclude expression categories the caller is not permitted
     * to see. Default (OSS): no exclusions. Overridden in EE to gate SECRETS / KV_PAIRS /
     * NAMESPACE_FILES on the corresponding namespace permissions.
     */
    protected Set<ExpressionCategory> excludedExpressionCategories(Flow flow) {
        return Set.of();
    }

    protected List<GenericFlow> parseMultiFlowSource(@Nullable String flows) {
        return YamlParser.splitDocuments(flows)
            .stream()
            .map(this::parseFlowSource)
            .toList();
    }

    protected GenericFlow parseFlowSource(final String source) {
        return GenericFlow.fromYaml(tenantService.resolveTenant(), source);
    }

    protected void importFlow(String tenantId, String source) throws FlowProcessingException {
        flowService.importFlow(tenantId, source);
    }

    protected List<FlowWithSource> setFlowsDisableByIds(List<IdWithNamespace> ids, boolean disable) throws Exception {
        return findFlowsByIds(ids, "One or more flows could not be %s.".formatted(disable ? "disabled" : "enabled"))
            .stream()
            .filter(throwPredicate(flow -> flowService.setDisabled(flow, disable)))
            .toList();
    }

    protected List<FlowWithSource> setFlowsDisableByQuery(List<QueryFilter> filters, boolean disable) throws Exception {
        return flowRepository
            .findWithSource(Pageable.UNPAGED, tenantService.resolveTenant(), filters)
            .stream()
            .filter(throwPredicate(flow -> flowService.setDisabled(flow, disable)))
            .toList();
    }

    protected <T> T parseTaskTrigger(String input, Class<T> cls) throws ConstraintViolationException {
        try {
            return JacksonMapper.ofJson(true).readValue(input, cls);
        } catch (JsonProcessingException e) {
            throw YamlParser.toConstraintViolationException(input, cls.getSimpleName(), e);
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get("/deprecated")
    @Operation(tags = { "Flows" }, summary = "List flows containing deprecated tasks")
    public List<FlowWithDeprecatedTasks> listDeprecated(
        @Parameter(description = "A namespace filter prefix") @Nullable @QueryValue String namespace) {
        List<Flow> flows = namespace != null
            ? flowService.findByNamespace(tenantService.resolveTenant(), namespace)
            : flowService.findAll(tenantService.resolveTenant());
        return flows.stream()
            .map(flow ->
            {
                List<FlowService.TaskDeprecation> deprecatedTasks = flowService.findDeprecatedTasks(flow);
                if (deprecatedTasks.isEmpty())
                    return null;
                return new FlowWithDeprecatedTasks(
                    flow.getNamespace(),
                    flow.getId(),
                    flow.getRevision(),
                    deprecatedTasks
                );
            })
            .filter(Objects::nonNull)
            .toList();
    }

    public record DraftSaveResult(FlowWithSource flow, ValidateConstraintViolation validation, boolean conflict) {
    }

    public record FlowWithDeprecatedTasks(
        String namespace,
        String flowId,
        Integer revision,
        List<FlowService.TaskDeprecation> deprecatedTasks) {
    }

    private List<FlowWithSource> findFlowsByIds(List<IdWithNamespace> ids, String errorMessage) {
        List<FlowWithSource> flows = new ArrayList<>();
        List<ProblemError> invalids = new ArrayList<>();

        for (IdWithNamespace id : ids) {
            Optional<FlowWithSource> flow = flowRepository.findByIdWithSource(tenantService.resolveTenant(), id.getNamespace(), id.getId());
            if (flow.isPresent()) {
                flows.add(flow.get());
            } else {
                invalids.add(flowProblem(id, "flow not found", ProblemTypes.NOT_FOUND));
            }
        }
        if (!invalids.isEmpty()) {
            throw new BulkValidationException(errorMessage, invalids);
        }

        return flows;
    }

        private static ProblemError flowProblem(IdWithNamespace id, String detail, ProblemType type) {
        return ProblemError.ofItem(detail, "flows[" + id.getNamespace() + "." + id.getId() + "]", type);
    }
}
