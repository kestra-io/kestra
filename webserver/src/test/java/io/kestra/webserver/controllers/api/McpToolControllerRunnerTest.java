package io.kestra.webserver.controllers.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.Actor;
import io.kestra.core.events.CrudEventType;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.repositories.McpServerRepositoryInterface;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.DependsOn;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.FormInput;
import io.kestra.core.models.flows.input.SecretInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.CountDownLatchTask;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.execution.Fail;
import io.kestra.plugin.core.trigger.McpToolTrigger;
import io.kestra.webserver.services.ActorResolver;
import io.kestra.webserver.services.DefaultActorResolver;

import io.micronaut.data.model.Pageable;
import io.micronaut.http.*;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.test.annotation.MockBean;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.ProtocolVersions;
import jakarta.inject.Inject;
import tools.jackson.databind.json.JsonMapper;

import static io.micronaut.http.HttpRequest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

/**
 * Integration tests for MCP tool invocation that require a running executor.
 * <p>
 * The {@code execution-timeout} is set to {@code PT5S} so that:
 * <ul>
 * <li>Success tests complete well within the window (~1-2 s with queue overhead).</li>
 * <li>The timeout test finishes exactly at 5 s instead of the default 5-minute wait.</li>
 * </ul>
 */
@KestraTest(startRunner = true)
@io.micronaut.context.annotation.Property(name = "kestra.mcp.tool-execution-timeout", value = "PT5S")
class McpToolControllerRunnerTest {

    private static final String MCP_TOOL_PATH = "/api/v1/main/mcp";
    private static final String TEST_NAMESPACE = "io.kestra.test";

    private static final McpJsonMapper MCP_MAPPER = new JacksonMcpJsonMapper(JsonMapper.builder().build());

    private static final Actor ACTOR = new Actor("actor-id", "10.0.0.1", null);
    private static final McpSchema.JSONRPCRequest INITIALIZE_REQUEST = new McpSchema.JSONRPCRequest(
        McpSchema.JSONRPC_VERSION,
        McpSchema.METHOD_INITIALIZE,
        1,
        new McpSchema.InitializeRequest(
            ProtocolVersions.MCP_2025_03_26,
            new McpSchema.ClientCapabilities(null, null, null, null),
            new McpSchema.Implementation("test", "1.0.0")
        )
    );

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @MockBean(DefaultActorResolver.class)
    ActorResolver actorResolver() {
        return () -> ACTOR;
    }

    @Inject
    McpServerRepositoryInterface mcpServerRepository;

    @Inject
    FlowRepositoryInterface flowRepository;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    // -------------------------------------------------------------------------
    // Tool invocation — requires a running executor to process executions
    // -------------------------------------------------------------------------

    @Test
    void shouldReturnSuccessResultViaSseWhenToolCallWithValidInput() throws InterruptedException {
        // Given
        String serverId = saveServer(false, null);
        CountDownLatch completionLatch = new CountDownLatch(1);
        CountDownLatch continueLatch = new CountDownLatch(1);
        String toolName = saveFlowWithCountDownLatch(serverId, completionLatch, continueLatch);
        String sessionId = initialize(serverId);

        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(toolName, Map.of(), null)
        );

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.schedule(continueLatch::countDown, 1, TimeUnit.SECONDS);
        try {
            // When
            String body = client.toBlocking().retrieve(
                mcpPost(serverId, callRequest, sessionId),
                String.class
            );

            // Then
            assertThat(completionLatch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(body).contains("\"result\"");
            assertThat(body).contains("\"isError\":false");
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    void shouldReturnErrorResultViaSseWhenToolCallWithMissingRequiredInput() {
        // Given
        String serverName = saveServer(false, null);
        String toolName = saveFlowWithToolAndConditionalFail(serverName);
        String sessionId = initialize(serverName);

        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(toolName, Map.of(), null) // "message" arg omitted
        );

        // When
        String body = client.toBlocking().retrieve(
            mcpPost(serverName, callRequest, sessionId),
            String.class
        );

        // Then
        assertThat(body).contains("\"result\"");
        assertThat(body).contains("\"isError\":true");
    }

    @Test
    void shouldReturnTimeoutErrorViaSseWhenToolCallExecutionTimesOut() {
        // Given
        String serverId = saveServer(false, null);
        CountDownLatch neverReleasedLatch = new CountDownLatch(1); // intentionally never counted down
        String toolName = saveFlowWithBlockingCountDownLatch(serverId, neverReleasedLatch);
        String sessionId = initialize(serverId);

        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(toolName, Map.of(), null)
        );

        // When
        String body = client.toBlocking().retrieve(
            mcpPost(serverId, callRequest, sessionId),
            String.class
        );

        // Then
        assertThat(body).contains("\"result\"");
        assertThat(body).contains("\"isError\":true");
        assertThat(body).contains("Failed to execute flow");
    }

    @Test
    void shouldLabelAndAttributeExecutionToCallerWhenToolCreatesIt() throws InterruptedException {
        // Given
        String serverId = saveServer(false, null);
        String flowId = IdUtils.create();
        McpToolTrigger trigger = McpToolTrigger.builder()
            .id("mcp-trigger")
            .type(McpToolTrigger.class.getName())
            .toolName("tool-" + flowId.toLowerCase())
            .title("Label Test Tool")
            .toolDescription("Verifies MCP labels are stamped on the execution")
            .mcpServer(serverId)
            .build();

        CountDownLatch completionLatch = new CountDownLatch(1);
        CountDownLatch continueLatch = new CountDownLatch(1);
        CountDownLatchTask task = CountDownLatchTask.getTaskForCountDownLatch(completionLatch, continueLatch, Duration.ofSeconds(10));
        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(flowId)
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .tasks(List.of(task))
                    .triggers(List.of(trigger))
                    .build()
            )
        );

        String sessionId = initialize(serverId);
        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(trigger.getToolName(), Map.of(), null)
        );

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.schedule(continueLatch::countDown, 1, TimeUnit.SECONDS);
        try {
            // When
            client.toBlocking().retrieve(mcpPost(serverId, callRequest, sessionId), String.class);
            assertThat(completionLatch.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            scheduler.shutdown();
        }

        // Then
        ArrayListTotal<Execution> executions = executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged());
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getLabels())
            .extracting(Label::key, Label::value)
            .contains(
                tuple(Label.FROM, Label.FromLabel.MCP.value),
                tuple(Label.MCP_SERVER_ID, serverId),
                tuple(Label.MCP_SESSION_ID, sessionId)
            );
        String executionId = executions.getFirst().getId();
        Actor creator = await().atMost(Duration.ofSeconds(10)).until(
            () -> ExecutionControllerRunnerTest.ExecutionCrudEventListener.events().stream()
                .filter(event -> CrudEventType.CREATE.equals(event.getType()) && executionId.equals(event.getModel().getId()))
                .findFirst(),
            Optional::isPresent
        ).orElseThrow().getActor();
        assertThat(creator).isEqualTo(ACTOR);
    }

    @Test
    void shouldNestFormGroupedInputsWhenExecutionCreated() throws InterruptedException {
        // Given a flow whose only input is a FORM grouping a single child
        String serverId = saveServer(false, null);
        String flowId = IdUtils.create();
        McpToolTrigger trigger = McpToolTrigger.builder()
            .id("mcp-trigger")
            .type(McpToolTrigger.class.getName())
            .toolName("tool-" + flowId.toLowerCase())
            .title("Form Test Tool")
            .toolDescription("Verifies FORM-grouped inputs are nested on the execution")
            .mcpServer(serverId)
            .build();

        FormInput environmentForm = FormInput.builder()
            .id("environment")
            .type(Type.FORM)
            .inputs(
                List.of(
                    StringInput.builder()
                        .id("region")
                        .type(Type.STRING)
                        .required(false)
                        .build()
                )
            )
            .build();

        CountDownLatch completionLatch = new CountDownLatch(1);
        CountDownLatch continueLatch = new CountDownLatch(1);
        CountDownLatchTask task = CountDownLatchTask.getTaskForCountDownLatch(completionLatch, continueLatch, Duration.ofSeconds(10));
        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(flowId)
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .inputs(List.of(environmentForm))
                    .tasks(List.of(task))
                    .triggers(List.of(trigger))
                    .build()
            )
        );

        String sessionId = initialize(serverId);
        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            // The MCP schema exposes the FORM child by its dotted leaf path
            new McpSchema.CallToolRequest(trigger.getToolName(), Map.of("environment.region", "EU"), null)
        );

        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.schedule(continueLatch::countDown, 1, TimeUnit.SECONDS);
        try {
            // When
            client.toBlocking().retrieve(mcpPost(serverId, callRequest, sessionId), String.class);
            assertThat(completionLatch.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            scheduler.shutdown();
        }

        // Then the stored execution inputs are nested under the form id, not flat-dotted
        ArrayListTotal<Execution> executions = executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged());
        assertThat(executions).hasSize(1);
        assertThat(executions.getFirst().getInputs())
            .isEqualTo(Map.of("environment", Map.of("region", "EU")));
    }

    @Test
    void shouldStoreSecretInputEncryptedWhenExecutionCreated() {
        // Given
        String serverId = saveServer(false, null);
        SecretInput token = SecretInput.builder().id("token").type(Type.SECRET).build();
        Flow flow = saveToolFlowWithInputs(serverId, List.of(token));

        // When
        String body = callTool(serverId, toolNameOf(flow), Map.of("token", "plain-text-token"));

        // Then
        assertThat(body).contains("\"isError\":false");
        Map<String, Object> inputs = storedInputs(flow);
        assertThat(inputs.get("token")).isNotEqualTo("plain-text-token");
        assertThat(inputs.toString())
            .contains(EncryptedString.TYPE)
            .doesNotContain("plain-text-token");
    }

    @Test
    void shouldNotExplainInvalidInputWhenCallerIsAnonymous() throws IOException {
        // Given
        String serverId = savePublicServer();
        Flow flow = saveToolFlowWithInputs(serverId, List.of(FileInput.builder().id("document").type(Type.FILE).build()));
        Path hostFile = Files.createTempFile("mcp-host-file", ".txt");

        try {
            // When
            String existing = callTool(serverId, toolNameOf(flow), Map.of("document", hostFile.toString()));
            String missing = callTool(serverId, toolNameOf(flow), Map.of("document", hostFile + "-missing"));

            // Then
            assertThat(existing).contains("\"isError\":true").doesNotContain("mcp-host-file");
            assertThat(missing).isEqualTo(existing);
        } finally {
            Files.deleteIfExists(hostFile);
        }
    }

    @Test
    void shouldNotStoreDisabledInputWhenExecutionCreated() {
        // Given an input that its dependsOn condition disables for the submitted mode
        String serverId = saveServer(false, null);
        StringInput mode = StringInput.builder()
            .id("mode")
            .type(Type.STRING)
            .defaults(Property.ofValue("safe"))
            .build();
        StringInput restricted = StringInput.builder()
            .id("restricted")
            .type(Type.STRING)
            .required(false)
            .dependsOn(new DependsOn(List.of("mode"), "{{ inputs.mode == 'strict' }}"))
            .build();
        Flow flow = saveToolFlowWithInputs(serverId, List.of(mode, restricted));

        // When
        String body = callTool(serverId, toolNameOf(flow), Map.of("mode", "safe", "restricted", "submitted-anyway"));

        // Then
        assertThat(body).contains("\"isError\":false");
        assertThat(storedInputs(flow)).isEqualTo(Map.of("mode", "safe"));
    }

    // -------------------------------------------------------------------------
    // Draft revisions — never exposed nor executed through a flow tool
    // -------------------------------------------------------------------------

    @Test
    void shouldNotListNorExecuteToolWhenFlowOnlyHasDraftRevisions() {
        // Given a public server and a flow that was only ever saved as a draft
        String serverId = savePublicServer();
        String flowId = IdUtils.create();
        String toolName = "tool-" + flowId.toLowerCase();
        flowRepository.create(
            GenericFlow.of(toolFlow(flowId, serverId, toolName, "Draft only tool")).toBuilder().draft(true).build()
        );
        String sessionId = initialize(serverId);

        // When
        String listBody = listTools(serverId, sessionId);
        callToolQuietly(serverId, sessionId, toolName);

        // Then
        ArrayListTotal<Execution> executions = executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged());
        assertSoftly(softly ->
        {
            softly.assertThat(listBody).doesNotContain(toolName);
            softly.assertThat(executions).isEmpty();
        });
    }

    @Test
    void shouldListAndExecutePublishedRevisionWhenLatestRevisionIsDraft() {
        // Given a public server and a published tool flow with a draft revision saved on top of it
        String serverId = savePublicServer();
        String flowId = IdUtils.create();
        String toolName = "tool-" + flowId.toLowerCase();
        FlowWithSource published = flowRepository.create(
            GenericFlow.of(toolFlow(flowId, serverId, toolName, "Published description"))
        );
        FlowWithSource draft = flowRepository.update(
            GenericFlow.of(toolFlow(flowId, serverId, toolName, "Draft description")).toBuilder().draft(true).build(),
            published
        );
        assertThat(draft.isDraft()).isTrue();
        assertThat(draft.getRevision()).isGreaterThan(published.getRevision());
        String sessionId = initialize(serverId);

        // When
        String listBody = listTools(serverId, sessionId);
        callToolQuietly(serverId, sessionId, toolName);

        // Then
        ArrayListTotal<Execution> executions = executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flowId, Pageable.unpaged());
        assertSoftly(softly ->
        {
            softly.assertThat(listBody).contains("Published description").doesNotContain("Draft description");
            softly.assertThat(executions).extracting(Execution::getFlowRevision).containsExactly(published.getRevision());
        });
    }

    private String savePublicServer() {
        String serverName = "server-" + IdUtils.create().toLowerCase();
        McpServer mcpServer = new McpServer(
            TenantService.MAIN_TENANT, serverName, null,
            null, McpServer.ServerType.PUBLIC, null, null, null, false, false, false, null, null
        );
        return mcpServerRepository.save(null, mcpServer).id();
    }

    private static Flow toolFlow(String flowId, String serverId, String toolName, String toolDescription) {
        return Flow.builder()
            .id(flowId)
            .namespace(TEST_NAMESPACE)
            .tenantId(TenantService.MAIN_TENANT)
            .tasks(List.of(Return.builder().id("return").type(Return.class.getName()).format(Property.ofValue(toolDescription)).build()))
            .triggers(
                List.of(
                    McpToolTrigger.builder()
                        .id("mcp-trigger")
                        .type(McpToolTrigger.class.getName())
                        .toolName(toolName)
                        .title("Test Tool")
                        .toolDescription(toolDescription)
                        .mcpServer(serverId)
                        .build()
                )
            )
            .build();
    }

    private Flow saveToolFlowWithInputs(String serverId, List<Input<?>> inputs) {
        String flowId = IdUtils.create();
        Flow flow = toolFlow(flowId, serverId, "tool-" + flowId.toLowerCase(), "A test MCP tool with inputs")
            .toBuilder()
            .inputs(inputs)
            .build();
        flowRepository.create(GenericFlow.of(flow));
        return flow;
    }

    private static String toolNameOf(Flow flow) {
        return ((McpToolTrigger) flow.getTriggers().getFirst()).getToolName();
    }

    private String callTool(String serverId, String toolName, Map<String, Object> arguments) {
        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(toolName, arguments, null)
        );
        return client.toBlocking().retrieve(mcpPost(serverId, callRequest, initialize(serverId)), String.class);
    }

    private Map<String, Object> storedInputs(Flow flow) {
        ArrayListTotal<Execution> executions = executionRepository.findByFlowId(TenantService.MAIN_TENANT, TEST_NAMESPACE, flow.getId(), Pageable.unpaged());
        assertThat(executions).hasSize(1);
        return executions.getFirst().getInputs();
    }

    private String listTools(String serverId, String sessionId) {
        McpSchema.JSONRPCRequest listRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_LIST,
            2,
            null
        );
        return client.toBlocking().retrieve(mcpPost(serverId, listRequest, sessionId), String.class);
    }

    /** Calls a tool that may not be exposed: only the executions it creates, or not, matter to the caller. */
    private void callToolQuietly(String serverId, String sessionId, String toolName) {
        McpSchema.JSONRPCRequest callRequest = new McpSchema.JSONRPCRequest(
            McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_TOOLS_CALL,
            3,
            new McpSchema.CallToolRequest(toolName, Map.of(), null)
        );
        try {
            client.toBlocking().retrieve(mcpPost(serverId, callRequest, sessionId), String.class);
        } catch (HttpClientResponseException _) {
            // an unknown tool may be answered with an HTTP error rather than a JSON-RPC one
        }
    }

    private String saveServer(boolean disabled, String instructions) {
        String serverName = "server-" + IdUtils.create();
        McpServer mcpServer = new McpServer(
            TenantService.MAIN_TENANT, serverName, null,
            instructions, null, null, null, null, disabled, false, false, null, null
        );
        return mcpServerRepository.save(null, mcpServer).id();
    }

    private String serverUrl(String serverName) {
        return MCP_TOOL_PATH + "/" + serverName;
    }

    private MutableHttpRequest<String> mcpPost(String serverName, String body) {
        return POST(serverUrl(serverName), body)
            .accept(MediaType.TEXT_EVENT_STREAM_TYPE, MediaType.APPLICATION_JSON_TYPE)
            .contentType(MediaType.APPLICATION_JSON);
    }

    private MutableHttpRequest<String> mcpPost(String serverName, McpSchema.JSONRPCMessage message) {
        try {
            return mcpPost(serverName, MCP_MAPPER.writeValueAsString(message));
        } catch (IOException e) {
            throw new RuntimeException("Failed to serialize MCP message", e);
        }
    }

    private MutableHttpRequest<String> mcpPost(String serverName, McpSchema.JSONRPCMessage message, String sessionId) {
        return mcpPost(serverName, message).header(HttpHeaders.MCP_SESSION_ID, sessionId);
    }

    private String initialize(String serverId) {
        HttpResponse<?> response = client.toBlocking().exchange(
            mcpPost(serverId, INITIALIZE_REQUEST), Map.class
        );
        String sessionId = response.getHeaders().get(HttpHeaders.MCP_SESSION_ID);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private String saveFlowWithCountDownLatch(String serverId, CountDownLatch completionLatch, CountDownLatch continueLatch) {
        String toolName = "tool-" + IdUtils.create().toLowerCase();

        McpToolTrigger trigger = McpToolTrigger.builder()
            .id("mcp-trigger")
            .type(McpToolTrigger.class.getName())
            .toolName(toolName)
            .title("Test Tool")
            .toolDescription("A test MCP tool")
            .mcpServer(serverId)
            .build();

        CountDownLatchTask task = CountDownLatchTask.getTaskForCountDownLatch(
            completionLatch, continueLatch, Duration.ofSeconds(10)
        );

        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(IdUtils.create())
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .tasks(List.of(task))
                    .triggers(List.of(trigger))
                    .build()
            )
        );
        return toolName;
    }

    private String saveFlowWithBlockingCountDownLatch(String serverName, CountDownLatch neverReleasedLatch) {
        String toolName = "tool-" + IdUtils.create().toLowerCase();

        McpToolTrigger trigger = McpToolTrigger.builder()
            .id("mcp-trigger")
            .type(McpToolTrigger.class.getName())
            .toolName(toolName)
            .title("Test Tool")
            .toolDescription("A test MCP tool that blocks until the MCP execution timeout fires")
            .mcpServer(serverName)
            .build();

        CountDownLatchTask task = CountDownLatchTask.getTaskForCountDownLatch(
            new CountDownLatch(1), // completion latch — never reached; await blocks first
            neverReleasedLatch, // await latch — never counts down within the test window
            Duration.ofSeconds(60) // longer than PT5S MCP timeout so the MCP fires first
        );

        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(IdUtils.create())
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .tasks(List.of(task))
                    .triggers(List.of(trigger))
                    .build()
            )
        );
        return toolName;
    }

    private String saveFlowWithToolAndConditionalFail(String serverName) {
        String toolName = "tool-" + IdUtils.create().toLowerCase();

        McpToolTrigger trigger = McpToolTrigger.builder()
            .id("mcp-trigger")
            .type(McpToolTrigger.class.getName())
            .toolName(toolName)
            .title("Test Tool")
            .toolDescription("A test MCP tool that requires a 'message' input")
            .mcpServer(serverName)
            .build();

        StringInput messageInput = StringInput.builder()
            .id("message")
            .type(Type.STRING)
            .required(true)
            .build();

        // Fails only when inputs.message is absent/empty
        Fail conditionalFail = Fail.builder()
            .id("fail-if-no-input")
            .type(Fail.class.getName())
            .condition(Property.ofExpression("{{ inputs.message is empty }}"))
            .build();

        flowRepository.create(
            GenericFlow.of(
                Flow.builder()
                    .id(IdUtils.create())
                    .namespace(TEST_NAMESPACE)
                    .tenantId(TenantService.MAIN_TENANT)
                    .inputs(List.of(messageInput))
                    .tasks(List.of(conditionalFail))
                    .triggers(List.of(trigger))
                    .build()
            )
        );
        return toolName;
    }
}
