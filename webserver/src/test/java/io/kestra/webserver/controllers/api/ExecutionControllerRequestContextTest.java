package io.kestra.webserver.controllers.api;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import io.kestra.core.events.Actor;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.events.CrudEventType;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.Await;
import io.kestra.webserver.services.ActorResolver;
import io.kestra.webserver.services.BasicAuthService;
import io.kestra.webserver.services.DefaultActorResolver;

import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.junit.jupiter.api.Test;

import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest(startRunner = true)
class ExecutionControllerRequestContextTest {
    private static final String BOUNDARY = "kestra-boundary";
    private static final Actor REQUEST_ACTOR = new Actor("request-user", "10.0.0.1", null);

    @Inject
    EmbeddedServer server;

    @Inject
    BasicAuthService.BasicAuthConfiguration basicAuth;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    @Inject
    TestRunnerUtils runnerUtils;

    @Inject
    FlowInputOutput flowIO;

    // Mirrors the EE tenant service with no fallback tenant: the tenant is only known while a request is bound.
    @MockBean(TenantService.class)
    TenantService requestScopedTenantService() {
        return new TenantService() {
            @Override
            public String resolveTenant() {
                return ServerRequestContext.currentRequest().isPresent() ? MAIN_TENANT : null;
            }
        };
    }

    // Mirrors the EE actor resolver: the actor is only known while a request is bound.
    @MockBean(DefaultActorResolver.class)
    ActorResolver requestScopedActorResolver() {
        return () -> ServerRequestContext.currentRequest().isPresent() ? REQUEST_ACTOR : null;
    }

    @Test
    @LoadFlows("flows/valids/inputs-small-files.yaml")
    void shouldReturnCreatedExecutionWhenMultipartBodyArrivesAfterInputsAreRead() throws Exception {
        String content = "x".repeat(32 * 1024);
        String head = "--" + BOUNDARY + "\r\n"
            + "Content-Disposition: form-data; name=\"f\"; filename=\"in.xlsx\"\r\n"
            + "Content-Type: application/octet-stream\r\n\r\n"
            + content;
        String tail = content + "\r\n--" + BOUNDARY + "--\r\n";
        // Stalling mid-body makes the Netty event loop, not the request thread, complete the inputs.
        Flux<ByteBuffer> body = Flux.concat(
            Mono.just(ByteBuffer.wrap(head.getBytes(StandardCharsets.UTF_8))),
            Mono.delay(Duration.ofMillis(500)).thenReturn(ByteBuffer.wrap(tail.getBytes(StandardCharsets.UTF_8)))
        );
        String credentials = basicAuth.getUsername() + ":" + basicAuth.getPassword();

        HttpResponse<String> response;
        try (HttpClient client = HttpClient.newHttpClient()) {
            response = client.send(
                HttpRequest.newBuilder(URI.create(server.getURL() + "/api/v1/main/executions/io.kestra.tests/inputs-small-files"))
                    .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
                    .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                    .POST(HttpRequest.BodyPublishers.fromPublisher(JdkFlowAdapter.publisherToFlowPublisher(body)))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
        }

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        Execution execution = JacksonMapper.ofJson().readValue(response.body(), Execution.class);
        assertThat(executionRepository.findById(TenantService.MAIN_TENANT, execution.getId())).isPresent();
    }

    @Test
    @LoadFlows("flows/valids/condition_with_input.yaml")
    void shouldReplayWithInputsWhenMultipartBodyArrivesAfterHeaders() throws Exception {
        Execution parent = runnerUtils.runOne(
            TenantService.MAIN_TENANT, "io.kestra.tests", "condition_with_input", null,
            (flow, execution) -> flowIO.readExecutionInputs(flow, execution, Map.of("condition", "fail"))
        );
        assertThat(parent.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        // Stalling mid-body forces blockingReplay to run on boundedElastic, after the request context is gone.
        String head = "--" + BOUNDARY + "\r\n"
            + "Content-Disposition: form-data; name=\"condition\"\r\n\r\n"
            + "suc";
        String tail = "cess\r\n--" + BOUNDARY + "--\r\n";
        Flux<ByteBuffer> body = Flux.concat(
            Mono.just(ByteBuffer.wrap(head.getBytes(StandardCharsets.UTF_8))),
            Mono.delay(Duration.ofMillis(500)).thenReturn(ByteBuffer.wrap(tail.getBytes(StandardCharsets.UTF_8)))
        );
        String credentials = basicAuth.getUsername() + ":" + basicAuth.getPassword();

        HttpResponse<String> response;
        try (HttpClient client = HttpClient.newHttpClient()) {
            response = client.send(
                HttpRequest.newBuilder(URI.create(server.getURL()
                        + "/api/v1/main/executions/" + parent.getId() + "/actions/replay-with-inputs"))
                    .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
                    .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                    .POST(HttpRequest.BodyPublishers.fromPublisher(JdkFlowAdapter.publisherToFlowPublisher(body)))
                    .build(),
                HttpResponse.BodyHandlers.ofString()
            );
        }

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        Execution replay = JacksonMapper.ofJson().readValue(response.body(), Execution.class);
        assertThat(executionRepository.findById(TenantService.MAIN_TENANT, replay.getId())).isPresent();
        assertThat(replay.getInputs()).containsEntry("condition", "success");

        Await.until(() -> ExecutionEvents.EVENTS.stream().anyMatch(event ->
            event.getType() == CrudEventType.UPDATE
                && event.getModel() != null
                && parent.getId().equals(event.getModel().getId())
                && REQUEST_ACTOR.equals(event.getActor())),
            Duration.ofMillis(100), Duration.ofSeconds(10));
    }

    @Singleton
    public static class ExecutionEvents implements ApplicationEventListener<CrudEvent<Execution>> {
        private static final List<CrudEvent<Execution>> EVENTS = new CopyOnWriteArrayList<>();

        @Override
        public void onApplicationEvent(CrudEvent<Execution> event) {
            if (event.getModel() instanceof Execution || event.getPreviousModel() instanceof Execution) {
                EVENTS.add(event);
            }
        }
    }
}
