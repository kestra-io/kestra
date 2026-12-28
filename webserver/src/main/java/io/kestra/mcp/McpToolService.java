package io.kestra.mcp;

import java.io.IOException;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.kestra.core.events.Actor;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.exceptions.FlowChecksFailedException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.executor.command.Create;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.models.AccessScope;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionId;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.FlowWithException;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.FlowMetaStores;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.ExecutionStreamingService;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.LabelService;
import io.kestra.core.utils.MapUtils;
import io.kestra.plugin.core.trigger.McpToolTrigger;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.sse.Event;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The {@link McpToolSource.Kind#FLOWS} tool source: exposes each enabled flow with an {@link McpToolTrigger}
 * targeting a server as one of its tools, limited to the namespaces the caller may execute flows in.
 */
@Slf4j
@Singleton
public class McpToolService implements McpToolSource {
    private final DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private final FlowRepositoryInterface flowRepositoryInterface;
    private final FlowToolSchemaMapper flowToolSchemaMapper;
    private final ExecutionStreamingService streamingService;
    private final ApplicationEventPublisher<CrudEvent<Execution>> eventPublisher;
    private final McpConfig mcpConfig;
    private final FlowInputOutput flowInputOutput;
    private final FlowMetaStoreInterface flowMetaStore;
    private final ExecutionOutputService executionOutputService;
    private final McpFlowToolAccessControl accessControl;
    private final FlowService flowService;
    private final RunContextFactory runContextFactory;
    private final Cache<ToolHandlerCacheKey, McpServerFeatures.AsyncToolSpecification> asyncToolSpecificationCache;

    private static final McpSchema.CallToolResult FLOW_ERROR_CALL_TOOL_RESULT = McpSchema.CallToolResult.builder()
        .isError(true)
        .addTextContent("Failed to execute flow")
        .build();

    private static final McpSchema.CallToolResult INVALID_INPUT_CALL_TOOL_RESULT = McpSchema.CallToolResult.builder()
        .isError(true)
        .addTextContent("Invalid input provided to the tool")
        .build();

    private static final McpSchema.CallToolResult FORBIDDEN_CALL_TOOL_RESULT = McpSchema.CallToolResult.builder()
        .isError(true)
        .addTextContent("Not permitted to execute this tool")
        .build();

    public McpToolService(
        DispatchQueueInterface<ExecutionCommand> executionCommandQueue,
        FlowRepositoryInterface flowRepositoryInterface,
        FlowToolSchemaMapper flowToolSchemaMapper,
        ExecutionStreamingService streamingService, ApplicationEventPublisher<CrudEvent<Execution>> eventPublisher,
        McpConfig mcpConfig,
        FlowInputOutput flowInputOutput,
        FlowMetaStoreInterface flowMetaStore,
        ExecutionOutputService executionOutputService,
        McpFlowToolAccessControl accessControl,
        FlowService flowService,
        RunContextFactory runContextFactory) {
        this.executionCommandQueue = executionCommandQueue;
        this.flowRepositoryInterface = flowRepositoryInterface;
        this.flowToolSchemaMapper = flowToolSchemaMapper;
        this.streamingService = streamingService;
        this.eventPublisher = eventPublisher;
        this.mcpConfig = mcpConfig;
        this.flowInputOutput = flowInputOutput;
        this.flowMetaStore = flowMetaStore;
        this.executionOutputService = executionOutputService;
        this.accessControl = accessControl;
        this.flowService = flowService;
        this.runContextFactory = runContextFactory;
        asyncToolSpecificationCache = Caffeine.newBuilder()
            .maximumSize(mcpConfig.toolCacheConfig().maximumSize())
            .expireAfterAccess(mcpConfig.toolCacheConfig().expireAfterAccess())
            .build();
    }

    @Override
    public Kind kind() {
        return Kind.FLOWS;
    }

    @Override
    public McpToolView view(KestraMcpTransportContext context) {
        AccessScope scope = accessControl.executableScope(context.getUserId(), context.getTenantId(), context.getServerId());
        return new FlowToolView(this, context.getTenantId(), context.getServerId(), scope);
    }

    public List<McpServerFeatures.AsyncToolSpecification> listToolSpecsForServer(String tenantId, String serverId, AccessScope scope) {
        return fetchFlowWithMcpToolTrigger(tenantId, serverId).stream()
            .filter(flow -> McpToolScope.allows(scope, flow.getNamespace()))
            .flatMap(
                flow -> flow.getTriggers().stream()
                    .filter(isMcpTriggerTypeAndEnabledPredicate())
                    .filter(
                        trigger -> serverId.equals(
                            Objects.requireNonNullElse(((McpToolTrigger) trigger).getMcpServer(), McpToolTrigger.DEFAULT_SERVER_ID)
                        )
                    )
                    .map(trigger -> getAsyncToolSpecification(flow, (McpToolTrigger) trigger))
            ).toList();
    }

    private McpServerFeatures.AsyncToolSpecification getAsyncToolSpecification(Flow flow, McpToolTrigger toolTrigger) {
        ToolHandlerCacheKey toolHandlerCacheKey = new ToolHandlerCacheKey(flow, toolTrigger);
        return asyncToolSpecificationCache.get(
            toolHandlerCacheKey,
            (_) -> buildAsyncToolSpecification(flow, toolTrigger)
        );
    }

    private McpServerFeatures.AsyncToolSpecification buildAsyncToolSpecification(Flow flow, McpToolTrigger toolTrigger) {
        log.debug("Building AsyncToolSpecification for flowid: {}/{}/{}, trigger: {}", flow.getTenantId(), flow.getNamespace(), flow.getId(), toolTrigger.getId());
        return new McpServerFeatures.AsyncToolSpecification(
            flowToolSchemaMapper.buildTool(flow, toolTrigger),
            buildCallHandler(flow, toolTrigger)
        );
    }

    private BiFunction<McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>> buildCallHandler(
        Flow flow,
        McpToolTrigger toolTrigger) {
        final List<String> defaultsInputs = flow.resolvableInputs()
            .stream().map(Input::getId).toList();

        return (exchange, request) ->
        {
            Map<String, Object> input = request.arguments().entrySet().stream()
                .filter(entry -> defaultsInputs.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

            Map<String, Object> additionalInputs = request.arguments().entrySet().stream()
                .filter(entry -> !defaultsInputs.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

            KestraMcpTransportContext context = (KestraMcpTransportContext) exchange.transportContext();

            // tools are only built from published revisions: a draft is never executed on a caller's behalf
            if (flow.isDraft()) {
                log.debug(
                    "Rejecting MCP tool '{}' call for flow {}/{}/{}: revision {} is a draft",
                    toolTrigger.getToolName(), flow.getTenantId(), flow.getNamespace(), flow.getId(), flow.getRevision()
                );
                return Mono.just(FORBIDDEN_CALL_TOOL_RESULT);
            }

            AccessScope callerScope = accessControl.executableScope(
                context.getUserId(), context.getTenantId(), context.getServerId()
            );
            if (!McpToolScope.allows(callerScope, flow.getNamespace())) {
                log.debug(
                    "Rejecting MCP tool '{}' call for flow {}/{}/{}: caller '{}' cannot execute in that namespace",
                    toolTrigger.getToolName(), flow.getTenantId(), flow.getNamespace(), flow.getId(), context.getUserId()
                );
                return Mono.just(FORBIDDEN_CALL_TOOL_RESULT);
            }

            Execution execution = toolTrigger.evaluate(flow, input, additionalInputs, McpExecutionLabels.of(context));

            RuntimeView runtime = runtimeView(flow, execution);
            FlowInputOutput.TypedInputs resolvedInputs = flowInputOutput.resolveTypedInputs(
                runtime.flow().getInputs(), runtime.flow(), runtime.execution(), input
            );
            List<String> validationErrors = resolvedInputs.errors();
            if (!validationErrors.isEmpty()) {
                deleteStoredFiles(runtime);
                log.debug(
                    "Rejecting MCP tool '{}' call for flow {}/{}/{} (execution {}): {} invalid input(s): {}",
                    toolTrigger.getToolName(), flow.getTenantId(), flow.getNamespace(), flow.getId(),
                    execution.getId(), validationErrors.size(), validationErrors
                );
                return Mono.just(context.getUserId() == null ? INVALID_INPUT_CALL_TOOL_RESULT : invalidInputResult(validationErrors));
            }

            List<Check> failedChecks = flowService.getFailedChecks(runtime.flow(), resolvedInputs.values(), false);
            Check.Behavior behavior = Check.resolveBehavior(failedChecks);
            if (Check.Behavior.BLOCK_EXECUTION.equals(behavior)) {
                deleteStoredFiles(runtime);
                return Mono.just(errorResult(new FlowChecksFailedException(failedChecks).getMessage()));
            }
            Execution resolved = execution.withInputs(resolvedInputs.values());
            Execution toRun = Check.Behavior.FAIL_EXECUTION.equals(behavior) ? resolved.withState(State.Type.FAILED) : resolved;

            return runFlowForMcpTask(flow, toRun, context.getActor())
                .flatMap(executionResult ->
                {
                    try {
                        Map<String, Object> outputs = executionResult.getState().isSuccess() ? executionOutputService.getOutputs(executionResult) : null;
                        return Mono.just(
                            McpSchema.CallToolResult.builder()
                                .structuredContent(MapUtils.emptyOnNull(outputs))
                                .isError(!executionResult.getState().isSuccess())
                                .build()
                        );
                    } catch (InternalException e) {
                        return Mono.error(e);
                    }
                })
                .onErrorReturn(Exception.class, FLOW_ERROR_CALL_TOOL_RESULT);
        };
    }

    List<String> collectInputValidationErrors(Flow flow, Execution execution, Map<String, Object> input) {
        RuntimeView runtime = runtimeView(flow, execution);
        return flowInputOutput.resolveTypedInputs(runtime.flow().getInputs(), runtime.flow(), runtime.execution(), input).errors();
    }

    private void deleteStoredFiles(RuntimeView runtime) {
        try {
            runContextFactory.of(runtime.flow(), runtime.execution()).storage().deleteExecutionFiles();
        } catch (IOException e) {
            log.warn("Unable to delete the files stored for the rejected MCP tool execution {}", runtime.execution().getId(), e);
        }
    }

    private RuntimeView runtimeView(Flow flow, Execution execution) {
        // An input renders against the execution's labels, which the trigger deliberately limits to what it
        // contributes, so validate against the merge the executor will build, on the flow it will build it
        // from. Otherwise an input defaulting to {{ labels.something }} is rejected here and accepted there.
        // a flow governance blocks resolves to a FlowWithException, which carries no input: the authored ones
        // are validated instead, and the block itself fails the execution once it is created
        ProcessedFlow processedFlow = FlowMetaStores.findForRuntimeOrRaw(flowMetaStore, flow);
        Flow resolvedFlow = processedFlow.flow() instanceof FlowWithException ? flow : processedFlow.flow();
        Execution forValidation = execution.withLabels(
            LabelService.forExecution(
                resolvedFlow,
                LabelService.withoutPinned(execution.getLabels(), processedFlow.pinnedLabelKeys()),
                execution.getId()
            )
        );
        return new RuntimeView(resolvedFlow, forValidation);
    }

    private static McpSchema.CallToolResult invalidInputResult(List<String> validationErrors) {
        return errorResult(
            "Invalid input provided to the tool:" + System.lineSeparator()
                + String.join(System.lineSeparator(), validationErrors)
        );
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        return McpSchema.CallToolResult.builder()
            .isError(true)
            .addTextContent(message)
            .build();
    }

    private Mono<Execution> runFlowForMcpTask(
        Flow flow,
        Execution execution,
        @Nullable Actor actor) {
        try {
            executionCommandQueue.emit(
                Create.of(new ExecutionId(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), execution.getId(), execution.getFlowRevision()))
                    .withKind(execution.getKind())
                    .withStateType(execution.getState().isFailed() ? State.Type.FAILED : null)
                    .withTrigger(execution.getTrigger())
                    .withLabels(execution.getLabels())
                    .withInputs(execution.getInputs())
            );
            try (PropagatedContext.Scope _ = Actor.propagate(actor)) {
                eventPublisher.publishEvent(CrudEvent.create(execution));
            }

            String subscriberId = UUID.randomUUID().toString();
            return Flux.<Event<Execution>> create(
                emitter -> streamingService.registerSubscriber(
                    execution.getTenantId(),
                    execution.getId(),
                    subscriberId,
                    emitter,
                    flow
                )
            )
                .timeout(mcpConfig.toolExecutionTimeout())
                .last()
                .map(Event::getData)
                .doFinally(signalType -> streamingService.unregisterSubscriber(execution.getTenantId(), execution.getId(), subscriberId));
        } catch (QueueException e) {
            return Mono.error(e);
        }
    }

    /**
     * Which flows a server exposes is a property of the server, not of whoever asks: the caller's own
     * permissions are applied by the {@link AccessScope} filter in
     * {@link #listToolSpecsForServer(String, String, AccessScope)} and again when a tool is invoked. This
     * path also serves the tool refresh, which carries no caller to resolve permissions from.
     */
    private List<Flow> fetchFlowWithMcpToolTrigger(String tenantId, String serverId) {
        return flowRepositoryInterface.findWithNoAcl(Pageable.unpaged(), tenantId, McpToolTrigger.class)
            .stream()
            .filter(
                flow -> !flow.isDisabled() && !flow.isDraft() &&
                    flow.getTriggers().stream().anyMatch(
                        trigger -> trigger.getClass().equals(McpToolTrigger.class) && serverId.equals(
                            Objects.requireNonNullElse(((McpToolTrigger) trigger).getMcpServer(), McpToolTrigger.DEFAULT_SERVER_ID)
                        )
                    )
            ).toList();
    }

    private static Predicate<AbstractTrigger> isMcpTriggerTypeAndEnabledPredicate() {
        return trigger -> trigger.getClass().equals(McpToolTrigger.class) && !trigger.isDisabled();
    }

    /**
     * Callers granted the same namespaces see the same tools, which keeps this to one server per distinct
     * permission set rather than one per user.
     */
    private record FlowToolView(
        McpToolService service,
        String tenantId,
        String serverId,
        AccessScope scope) implements McpToolView {
        @Override
        public String cacheKey() {
            return McpToolScope.cacheKey(scope);
        }

        @Override
        public List<McpServerFeatures.AsyncToolSpecification> tools() {
            return service.listToolSpecsForServer(tenantId, serverId, scope);
        }
    }

    private record RuntimeView(Flow flow, Execution execution) {
    }

    private record ToolHandlerCacheKey(
        FlowId flowid,
        String toolTriggerId) {
        private ToolHandlerCacheKey(Flow flow, McpToolTrigger toolTrigger) {
            this(FlowId.of(flow.getTenantId(), flow.getNamespace(), flow.getId(), flow.getRevision()), toolTrigger.getId());
        }
    }
}
