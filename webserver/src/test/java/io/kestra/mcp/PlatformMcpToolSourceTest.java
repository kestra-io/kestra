package io.kestra.mcp;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.webserver.services.ai.agent.AgentPrincipalResolver;
import io.kestra.webserver.services.ai.agent.DefaultAgentPrincipalResolver;
import io.kestra.webserver.services.ai.agent.tool.AgentToolPermissionEvaluator;
import io.kestra.webserver.services.ai.agent.tool.DocsMcpToolProvider;
import io.kestra.webserver.services.ai.agent.tool.ToolCatalog;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.annotation.MockBean;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
@Property(name = "kestra.mcp.platform-server.enabled", value = "true")
class PlatformMcpToolSourceTest {
    @Inject
    PlatformMcpToolSource toolSource;

    @Inject
    ToolCatalog toolCatalog;

    @Inject
    AgentToolPermissionEvaluator permissionEvaluator;

    @Inject
    AgentPrincipalResolver principalResolver;

    @Inject
    PlatformMcpServerConfig config;

    @MockBean(DefaultAgentPrincipalResolver.class)
    DefaultAgentPrincipalResolver principalResolver() {
        DefaultAgentPrincipalResolver resolver = mock(DefaultAgentPrincipalResolver.class);
        when(resolver.reachableTenants("alice")).thenReturn(List.of("main", "sales"));
        when(resolver.reachableTenants("bob")).thenReturn(List.of("main"));
        return resolver;
    }

    @MockBean(DocsMcpToolProvider.class)
    DocsMcpToolProvider docsMcpToolProvider() {
        DocsMcpToolProvider provider = mock(DocsMcpToolProvider.class);
        when(provider.tools()).thenReturn(Map.of());
        return provider;
    }

    @Test
    void shouldListCallersTenantsAsTenantEnumWhenToolsAreBuilt() {
        List<McpServerFeatures.AsyncToolSpecification> tools = toolSource.view(context("alice")).tools();

        assertThat(tools).isNotEmpty().allSatisfy(tool ->
            assertThat(tool.tool().inputSchema())
                .extractingByKey("properties", InstanceOfAssertFactories.MAP)
                .extractingByKey(PlatformMcpToolSource.TENANT_ARGUMENT, InstanceOfAssertFactories.MAP)
                .containsEntry("enum", List.of("main", "sales"))
        );
    }

    @Test
    void shouldGiveEachToolItsTitleWhenToolsAreBuilt() {
        List<McpServerFeatures.AsyncToolSpecification> tools = toolSource.view(context("alice")).tools();

        assertThat(tools)
            .filteredOn(tool -> "read_flow".equals(tool.tool().name()))
            .singleElement()
            .satisfies(tool -> assertThat(tool.tool().title()).isEqualTo("Read flow"));
    }

    @Test
    void shouldNotShareBuiltToolsWhenCallersReachDifferentTenants() {
        McpToolView alice = toolSource.view(context("alice"));
        McpToolView bob = toolSource.view(context("bob"));

        assertThat(alice.cacheKey()).isNotEqualTo(bob.cacheKey());
    }

    @Test
    void shouldRefuseCallWhenToolIsDisabledOnRequestedTenant() {
        FilteredToolSource source = filteredToolSource();
        source.filter = (tool, tenant) -> !("read_flow".equals(tool) && "sales".equals(tenant));

        McpSchema.CallToolResult result = call(readFlow(source), Map.of(PlatformMcpToolSource.TENANT_ARGUMENT, "sales"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Tool 'read_flow' is disabled on tenant 'sales'.");
    }

    @Test
    void shouldRefuseCallWhenToolIsDisabledOnEveryTenant() {
        FilteredToolSource source = filteredToolSource();
        McpServerFeatures.AsyncToolSpecification readFlow = readFlow(source);
        source.filter = (tool, tenant) -> !"read_flow".equals(tool);

        McpSchema.CallToolResult result = call(readFlow, Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Tool 'read_flow' is disabled on every tenant you can act on.");
    }

    private FilteredToolSource filteredToolSource() {
        return new FilteredToolSource(toolCatalog, permissionEvaluator, principalResolver, config);
    }

    private static McpServerFeatures.AsyncToolSpecification readFlow(PlatformMcpToolSource source) {
        return source.view(context("alice")).tools().stream()
            .filter(tool -> "read_flow".equals(tool.tool().name()))
            .findFirst()
            .orElseThrow();
    }

    private static McpSchema.CallToolResult call(McpServerFeatures.AsyncToolSpecification tool, Map<String, Object> arguments) {
        McpAsyncServerExchange exchange = mock(McpAsyncServerExchange.class);
        when(exchange.transportContext()).thenReturn(context("alice"));
        return tool.callHandler().apply(exchange, new McpSchema.CallToolRequest("read_flow", arguments)).block();
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private static KestraMcpTransportContext context(String userId) {
        return KestraMcpTransportContext.builder().serverId("platform").userId(userId).build();
    }

    private static final class FilteredToolSource extends PlatformMcpToolSource {
        private BiPredicate<String, String> filter = (tool, tenant) -> true;

        private FilteredToolSource(
            ToolCatalog toolCatalog,
            AgentToolPermissionEvaluator permissionEvaluator,
            AgentPrincipalResolver principalResolver,
            PlatformMcpServerConfig config) {
            super(toolCatalog, permissionEvaluator, principalResolver, config);
        }

        @Override
        protected BiPredicate<String, String> toolFilter() {
            return filter;
        }
    }
}
