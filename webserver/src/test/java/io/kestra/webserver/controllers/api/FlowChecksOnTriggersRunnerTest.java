package io.kestra.webserver.controllers.api;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.repositories.McpServerRepositoryInterface;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.models.property.Property;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.trigger.McpToolTrigger;
import io.kestra.plugin.core.trigger.Webhook;

import io.micronaut.data.model.Pageable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.ProtocolVersions;
import jakarta.inject.Inject;
import tools.jackson.databind.json.JsonMapper;

import static io.micronaut.http.HttpRequest.POST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

@KestraTest(startRunner = true)
@io.micronaut.context.annotation.Property(name = "kestra.mcp.tool-execution-timeout", value = "PT5S")
class FlowChecksOnTriggersRunnerTest {
    private static final String TEST_NAMESPACE = "io.kestra.test";
    private static final String WEBHOOK_KEY = "checkskey";
    private static final McpJsonMapper MCP_MAPPER = new JacksonMcpJsonMapper(JsonMapper.builder().build());

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    McpServerRepositoryInterface mcpServerRepository;

    @Inject
    FlowRepositoryInterface flowRepository;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    @Test
    void shouldBlockExecutionWhenCheckFailsOnWebhookCall() {
        String flowId = saveFlowWithFailingCheck(saveServer(), Check.Behavior.BLOCK_EXECUTION);

        HttpClientResponseException e = catchThrowableOfType(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(webhookPost(flowId), String.class)
        );

        assertThat(e).isNotNull();
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(executionsSettledFor(flowId)).isEmpty();
    }

    @Test
    void shouldCreateFailedExecutionWhenFailingCheckFailsOnWebhookCall() {
        String flowId = saveFlowWithFailingCheck(saveServer(), Check.Behavior.FAIL_EXECUTION);

        client.toBlocking().exchange(webhookPost(flowId), String.class);

        assertFailedWithoutRunningTasks(flowId);
    }

    @Test
    void shouldBlockExecutionWhenCheckFailsOnMcpToolCall() throws IOException {
        String serverId = saveServer();
        String flowId = saveFlowWithFailingCheck(serverId, Check.Behavior.BLOCK_EXECUTION);

        String body = callTool(serverId, flowId);

        assertThat(body).contains("\"isError\":true").contains("Never allowed");
        assertThat(executionsSettledFor(flowId)).isEmpty();
    }

    @Test
    void shouldCreateFailedExecutionWhenFailingCheckFailsOnMcpToolCall() throws IOException {
        String serverId = saveServer();
        String flowId = saveFlowWithFailingCheck(serverId, Check.Behavior.FAIL_EXECUTION);

        String body = callTool(serverId, flowId);

        assertThat(body).contains("\"isError\":true");
        assertFailedWithoutRunningTasks(flowId);
    }

    @Test
    void shouldReturnFailedExecutionWhenFailingCheckFailsOnWaitingWebhookCall() {
        String flowId = saveFlowWithFailingCheck(saveServer(), Check.Behavior.FAIL_EXECUTION, true);

        long started = System.currentTimeMillis();
        try {
            client.toBlocking().exchange(webhookPost(flowId), String.class);
        } catch (HttpClientResponseException _) {
            // whatever status a failed execution maps to, the call must return
        }

        assertThat(System.currentTimeMillis() - started).isLessThan(4000);
        assertFailedWithoutRunningTasks(flowId);
    }

    private void assertFailedWithoutRunningTasks(String flowId) {
        List<Execution> executions = executionsSettledFor(flowId);
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(executions.getFirst().getTaskRunList()).isNullOrEmpty();
    }

    private MutableHttpRequest<String> webhookPost(String flowId) {
        return POST("/api/v1/main/executions/webhook/" + TEST_NAMESPACE + "/" + flowId + "/" + WEBHOOK_KEY, "{}");
    }

    private String callTool(String serverId, String flowId) throws IOException {
        HttpResponse<?> initialized = client.toBlocking().exchange(
            mcpPost(
                serverId,
                new McpSchema.JSONRPCRequest(
                    McpSchema.JSONRPC_VERSION, McpSchema.METHOD_INITIALIZE, 1,
                    new McpSchema.InitializeRequest(
                        ProtocolVersions.MCP_2025_03_26,
                        new McpSchema.ClientCapabilities(null, null, null, null),
                        new McpSchema.Implementation("test", "1.0.0")
                    )
                )
            ),
            Map.class
        );
        return client.toBlocking().retrieve(
            mcpPost(
                serverId,
                new McpSchema.JSONRPCRequest(
                    McpSchema.JSONRPC_VERSION, McpSchema.METHOD_TOOLS_CALL, 3,
                    new McpSchema.CallToolRequest(toolName(flowId), Map.of(), null)
                )
            ).header(HttpHeaders.MCP_SESSION_ID, initialized.getHeaders().get(HttpHeaders.MCP_SESSION_ID)),
            String.class
        );
    }

    private List<Execution> executionsSettledFor(String flowId) {
        try {
            await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(100))
                .until(() -> !executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged()).isEmpty());
        } catch (ConditionTimeoutException _) {
            // none appeared
        }
        return executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged());
    }

    private String saveServer() {
        McpServer mcpServer = new McpServer(
            TenantService.MAIN_TENANT, "server-" + IdUtils.create().toLowerCase(), null,
            null, McpServer.ServerType.PUBLIC, null, null, null, false, false, false, null, null
        );
        return mcpServerRepository.save(null, mcpServer).id();
    }

    private static String toolName(String flowId) {
        return "tool-" + flowId.toLowerCase();
    }

    private String saveFlowWithFailingCheck(String serverId, Check.Behavior behavior) {
        return saveFlowWithFailingCheck(serverId, behavior, false);
    }

    private String saveFlowWithFailingCheck(String serverId, Check.Behavior behavior, boolean waitingWebhook) {
        String flowId = IdUtils.create();
        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(flowId)
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .checks(List.of(Check.builder().when("{{ false }}").message("Never allowed").behavior(behavior).build()))
                    .tasks(List.of(Return.builder().id("return").type(Return.class.getName()).format(Property.ofValue("ran")).build()))
                    .triggers(
                        List.of(
                            Webhook.builder().id("webhook").type(Webhook.class.getName()).key(WEBHOOK_KEY).wait(waitingWebhook).build(),
                            McpToolTrigger.builder()
                                .id("mcp")
                                .type(McpToolTrigger.class.getName())
                                .toolName(toolName(flowId))
                                .title("Test Tool")
                                .toolDescription("A tool on a flow whose check always fails")
                                .mcpServer(serverId)
                                .build()
                        )
                    )
                    .build()
            )
        );
        return flowId;
    }

    private MutableHttpRequest<String> mcpPost(String serverId, McpSchema.JSONRPCMessage message) throws IOException {
        return POST("/api/v1/main/mcp/" + serverId, MCP_MAPPER.writeValueAsString(message))
            .accept(MediaType.TEXT_EVENT_STREAM_TYPE, MediaType.APPLICATION_JSON_TYPE)
            .contentType(MediaType.APPLICATION_JSON);
    }
}
