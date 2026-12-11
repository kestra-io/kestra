package io.kestra.mcp;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.ai.agent.models.AgentPrincipal;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.webserver.services.ai.agent.AgentCallContext;
import io.kestra.webserver.services.ai.agent.AgentPrincipalResolver;
import io.kestra.webserver.services.ai.agent.tool.AgentToolPermissionEvaluator;
import io.kestra.webserver.services.ai.agent.tool.McpExposedTool;
import io.kestra.webserver.services.ai.agent.tool.ToolCatalog;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.internal.JsonSchemaElementJsonUtils;
import io.micronaut.core.annotation.Nullable;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * The {@link McpToolSource.Kind#PLATFORM} tool source: exposes every {@link McpExposedTool} of the
 * {@link ToolCatalog} across tenants, with an extra {@value #TENANT_ARGUMENT} argument naming the tenant a call
 * acts on.
 * <p>
 * A caller sees the tools they may use in at least one tenant the server allows, and every call runs through
 * {@link ToolCatalog#dispatch} as that caller in the requested tenant, where the permission checks apply.
 */
@Slf4j
@Singleton
@RequiresPlatformMcpServer
public class PlatformMcpToolSource implements McpToolSource {
    static final String TENANT_ARGUMENT = "tenant";

    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final String TENANT_DESCRIPTION = "The tenant to act on. Required when you can act on more than one tenant.";

    private final ToolCatalog toolCatalog;
    private final AgentToolPermissionEvaluator permissionEvaluator;
    private final AgentPrincipalResolver principalResolver;
    private final PlatformMcpServerConfig config;

    @Inject
    public PlatformMcpToolSource(
        ToolCatalog toolCatalog,
        AgentToolPermissionEvaluator permissionEvaluator,
        AgentPrincipalResolver principalResolver,
        PlatformMcpServerConfig config) {
        this.toolCatalog = toolCatalog;
        this.permissionEvaluator = permissionEvaluator;
        this.principalResolver = principalResolver;
        this.config = config;
    }

    @Override
    public Kind kind() {
        return Kind.PLATFORM;
    }

    @Override
    public McpToolView view(KestraMcpTransportContext context) {
        List<String> tenants = tenants(context.getUserId());
        Map<String, AgentPrincipal> principals = new HashMap<>();
        tenants.forEach(tenant -> principals.put(tenant, principalResolver.resolve(context.getUserId(), tenant)));
        BiPredicate<String, String> enabled = toolFilter();

        List<AllowedTool> allowed = toolCatalog.entries().stream()
            .filter(entry -> entry.tool() instanceof McpExposedTool)
            .sorted(Comparator.comparing(ToolCatalog.ToolEntry::name))
            .map(
                entry -> new AllowedTool(
                    entry,
                    tenants.stream()
                        .filter(tenant -> enabled.test(entry.name(), tenant) && permissionEvaluator.isAllowed(entry, tenant, principals.get(tenant)))
                        .toList()
                )
            )
            .filter(tool -> !tool.tenants().isEmpty())
            .toList();
        return new PlatformToolView(this, allowed);
    }

    private McpServerFeatures.AsyncToolSpecification toolSpecification(ToolCatalog.ToolEntry entry, List<String> tenants) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
            .name(entry.name())
            .title(((McpExposedTool) entry.tool()).title())
            .description(entry.specification().description())
            .inputSchema(inputSchema(entry.specification(), tenants))
            .annotations(McpToolAnnotationsMapper.toToolAnnotations(((McpExposedTool) entry.tool()).annotations()))
            .build();
        return new McpServerFeatures.AsyncToolSpecification(
            tool,
            (exchange, request) -> Mono.fromCallable(() -> call(entry.name(), (KestraMcpTransportContext) exchange.transportContext(), request))
                .subscribeOn(Schedulers.boundedElastic())
        );
    }

    private McpSchema.CallToolResult call(String toolName, KestraMcpTransportContext context, McpSchema.CallToolRequest request) {
        Map<String, Object> arguments = new LinkedHashMap<>(MapUtils.emptyOnNull(request.arguments()));
        Object requestedTenant = arguments.remove(TENANT_ARGUMENT);
        try {
            BiPredicate<String, String> enabled = toolFilter();
            List<String> reachable = tenants(context.getUserId());
            List<String> usable = reachable.stream().filter(t -> enabled.test(toolName, t)).toList();
            if (requestedTenant != null && reachable.contains(requestedTenant.toString()) && !usable.contains(requestedTenant.toString())) {
                return error("Tool '%s' is disabled on tenant '%s'.".formatted(toolName, requestedTenant));
            }
            if (usable.isEmpty() && !reachable.isEmpty()) {
                return error("Tool '%s' is disabled on every tenant you can act on.".formatted(toolName));
            }
            String tenant = tenant(requestedTenant, usable);
            AgentCallContext.Context callContext = AgentCallContext.Context.builder()
                .tenant(tenant)
                .principal(principalResolver.resolve(context.getUserId(), tenant))
                .actor(context.getActor())
                .originLabels(McpExecutionLabels.of(context))
                .build();
            ToolExecutionRequest execution = ToolExecutionRequest.builder()
                .id(IdUtils.create())
                .name(toolName)
                .arguments(MAPPER.writeValueAsString(arguments))
                .build();
            ToolCatalog.DispatchResult result = toolCatalog.dispatch(execution, callContext);
            return McpSchema.CallToolResult.builder().addTextContent(result.text()).build();
        } catch (JsonProcessingException e) {
            return error("The arguments of tool '%s' could not be read.".formatted(toolName));
        } catch (RuntimeException e) {
            log.debug("Platform MCP tool '{}' failed for caller '{}'", toolName, context.getUserId(), e);
            return error(e.getMessage() != null ? e.getMessage() : "Tool '%s' failed.".formatted(toolName));
        }
    }

    /**
     * @return which of the tenants a caller can reach this server may act on, asked once per listing and per call
     */
    protected Predicate<String> tenantFilter() {
        return config::allowsTenant;
    }

    /**
     * @return whether a tool, by name, may be used in a tenant through this server, asked once per listing and per call
     */
    protected BiPredicate<String, String> toolFilter() {
        return (toolName, tenant) -> true;
    }

    private List<String> tenants(@Nullable String callerId) {
        return principalResolver.reachableTenants(callerId).stream().filter(tenantFilter()).toList();
    }

    private static String tenant(@Nullable Object requested, List<String> tenants) {
        if (requested == null || requested.toString().isBlank()) {
            if (tenants.size() == 1) {
                return tenants.getFirst();
            }
            throw new IllegalArgumentException(
                tenants.isEmpty()
                    ? "There is no tenant you can act on through this server."
                    : "Pass the tenant to act on, one of: %s.".formatted(String.join(", ", tenants))
            );
        }
        String tenant = requested.toString();
        if (!tenants.contains(tenant)) {
            throw new IllegalArgumentException(
                "You cannot act on tenant '%s' through this server. Use one of: %s.".formatted(tenant, String.join(", ", tenants))
            );
        }
        return tenant;
    }

    @SuppressWarnings("unchecked")
    private static McpSchema.JsonSchema inputSchema(ToolSpecification specification, List<String> tenants) {
        Map<String, Object> schema = specification.parameters() == null ? Map.of() : JsonSchemaElementJsonUtils.toMap(specification.parameters());
        Map<String, Object> properties = new LinkedHashMap<>((Map<String, Object>) schema.getOrDefault("properties", Map.of()));
        properties.put(TENANT_ARGUMENT, Map.of("type", "string", "description", TENANT_DESCRIPTION, "enum", tenants));
        List<String> required = ((List<Object>) schema.getOrDefault("required", List.of())).stream()
            .map(String::valueOf)
            .collect(Collectors.toList());
        return new McpSchema.JsonSchema(
            "object", properties, required, false, (Map<String, Object>) schema.get("$defs"), null
        );
    }

    private static McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().isError(true).addTextContent(message).build();
    }

    private record AllowedTool(ToolCatalog.ToolEntry entry, List<String> tenants) {
    }

    /**
     * Callers allowed the same tools in the same tenants share one built server, since each tool's tenants are part of its schema.
     */
    private record PlatformToolView(PlatformMcpToolSource source, List<AllowedTool> allowed) implements McpToolView {
        @Override
        public String cacheKey() {
            return allowed.stream()
                .map(tool -> tool.entry().name() + "=" + tool.tenants().stream().sorted().collect(Collectors.joining(";")))
                .collect(Collectors.joining(","));
        }

        @Override
        public List<McpServerFeatures.AsyncToolSpecification> tools() {
            return allowed.stream().map(tool -> source.toolSpecification(tool.entry(), tool.tenants())).toList();
        }
    }
}
