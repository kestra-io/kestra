package io.kestra.webserver.controllers.api;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.junit.assertions.Problems;
import io.kestra.core.models.Label;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledTaskRuns;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.statistics.ExecutionStatistic;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowForExecution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.check.Check;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.storage.FileMetas;
import io.kestra.core.models.tasks.TaskForExecution;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.ExecutionStatisticsRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.serializers.FileSerde;
import io.kestra.core.services.FlowService;
import io.kestra.core.storages.Namespace;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.Slugify;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.trigger.Flow.Dependency;
import io.kestra.webserver.controllers.api.ExecutionController.ApiFlowTriggerPreview;
import io.kestra.webserver.errors.ProblemTypes;
import io.kestra.webserver.models.api.ApiAsyncOperationResponse;
import io.kestra.webserver.responses.PagedResults;

import io.micronaut.core.type.Argument;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.*;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.util.internal.PlatformDependent;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static io.micronaut.http.HttpRequest.GET;
import static io.micronaut.http.HttpRequest.POST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Slf4j
@KestraTest
class ExecutionControllerTest {
    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private SearchableDataRepositoryInterface searchableDataRepository;

    @Inject
    private BroadcastQueueInterface<ExecutionKilled> killQueue;

    @Inject
    private ExecutionStatisticsRepositoryInterface executionStatisticsRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private FlowService flowService;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private NamespaceFactory namespaceFactory;

    @Inject
    @Client("/")
    private ReactorHttpClient client;

    @Inject
    private EmbeddedServer embeddedServer;

    public static final String TESTS_FLOW_NS = "io.kestra.tests";

    private static final String AVERAGE_DURATION_NS = "io.kestra.tests.progress";

    @Test
    void getExecutionNotFound() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/exec_id_not_found"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    private MultipartBody createExecutionInputsFlowBody() {
        // Trigger execution
        File applicationFile = new File(
            Objects.requireNonNull(
                ExecutionControllerTest.class.getClassLoader().getResource("application-test.yml")
            ).getPath()
        );

        File logbackFile = new File(
            Objects.requireNonNull(
                ExecutionControllerTest.class.getClassLoader().getResource("logback.xml")
            ).getPath()
        );

        return MultipartBody.builder()
            .addPart("string", "myString")
            .addPart("int", "42")
            .addPart("float", "42.42")
            .addPart("instant", "2019-10-06T18:27:49Z")
            .addPart("files", "file", MediaType.TEXT_PLAIN_TYPE, applicationFile)
            .addPart("files", "optionalFile", MediaType.TEXT_XML_TYPE, logbackFile)
            .addPart("secret", "secret")
            .addPart("array", "[1, 2, 3]")
            .addPart("json", "{}")
            .addPart("yaml", "{}")
            .build();
    }

    @Test
    void webhookFlowNotFound() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST(
                        "/api/v1/main/executions/webhook/not-found/webhook/not-found?name=john&age=12&age=13",
                        ImmutableMap.of("a", 1, "b", true)
                    ),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Webhook not found");

        exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .PUT(
                        "/api/v1/main/executions/webhook/not-found/webhook/not-found?name=john&age=12&age=13",
                        Collections.singletonList(ImmutableMap.of("a", 1, "b", true))
                    ),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Webhook not found");

        exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST(
                        "/api/v1/main/executions/webhook/not-found/webhook/not-found?name=john&age=12&age=13",
                        "bla"
                    ),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Webhook not found");

        exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/webhook/not-found/webhook/not-found?name=john&age=12&age=13"),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Webhook not found");

        exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST(
                        "/api/v1/main/executions/webhook/not-found/webhook/not-found?name=john&age=12&age=13",
                        "{\\\"a\\\":\\\"\\\",\\\"b\\\":{\\\"c\\\":{\\\"d\\\":{\\\"e\\\":\\\"\\\",\\\"f\\\":\\\"1\\\"}}}}"
                    ),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(Problems.detail(exception)).isEqualTo("Webhook not found");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-disabled.yaml" })
    void webhookDisabled() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST(
                        "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-disabled/webhook-disabled-key",
                        null
                    ),
                Execution.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(exception.getMessage()).contains("the trigger 'webhook' is disabled");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-draft.yaml" })
    void webhookOnDraftFlowReturnsNotFound() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-draft/webhook-draft-key"),
                Execution.class
            )
        );

        assertThat(exception.getStatus().getCode())
            .as("a webhook on a draft-only flow is treated as non-existent (404) and must not fire an execution")
            .isEqualTo(HttpStatus.NOT_FOUND.getCode());
        assertThat(exception.getMessage())
            .as("the 404 message must not distinguish a draft-only flow from a wrong webhook key (GHSA-6wcq-4vx6-rx53)")
            .contains("Webhook not found");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook.yaml" })
    void shouldNotRetainRequestBodyWhenMultipartWebhookIsRejected() throws Exception {
        assertRequestBodiesAreNotRetained(
            null, List.of(
                "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/wrong-key",
                "/api/v1/main/executions/webhook/not-found/not-found/wrong-key"
            )
        );
    }

    @Test
    void shouldNotRetainRequestBodyWhenExecutionInputsAreRejected() throws Exception {
        String basicAuth = "Basic " + Base64.getEncoder().encodeToString("admin@kestra.io:Kestra123".getBytes(StandardCharsets.UTF_8));

        assertRequestBodiesAreNotRetained(
            basicAuth, List.of(
                "/api/v1/main/executions/not-found/not-found",
                "/api/v1/main/executions/not-found/not-found/validate",
                "/api/v1/main/executions/not-found/actions/resume",
                "/api/v1/main/executions/not-found/actions/resume/validate",
                "/api/v1/main/executions/not-found/actions/replay-with-inputs"
            )
        );
    }

    private void assertRequestBodiesAreNotRetained(String authorization, List<String> paths) throws Exception {
        String boundary = "request-body-leak-boundary";
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"part.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[head.length + 512 * 1024 + tail.length];
        System.arraycopy(head, 0, payload, 0, head.length);
        System.arraycopy(tail, 0, payload, payload.length - tail.length, tail.length);

        int requests = 50;

        // the first requests of a JVM grow the pool of direct buffers, which is not a leak
        for (int i = 0; i < 40; i++) {
            postMultipart(paths.getFirst(), authorization, boundary, payload);
        }

        for (String path : paths) {
            long before = PlatformDependent.usedDirectMemory();

            for (int i = 0; i < requests; i++) {
                assertThat(postMultipart(path, authorization, boundary, payload)).as("status of %s", path).isEqualTo(HttpStatus.NOT_FOUND.getCode());
            }

            long retained = PlatformDependent.usedDirectMemory() - before;
            assertThat(retained)
                .as("the bodies of %d rejected requests of 512 KiB sent to %s must not stay in direct memory (%d bytes retained)", requests, path, retained)
                .isLessThan(5L * 1024 * 1024);
        }
    }

    private int postMultipart(String path, String authorization, String boundary, byte[] payload) throws Exception {
        // a new connection each time: a reused one would stall on the unread body of the previous request
        try (HttpClient http = HttpClient.newHttpClient()) {
            java.net.http.HttpRequest.Builder request = java.net.http.HttpRequest.newBuilder(URI.create(embeddedServer.getURL() + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(payload));
            if (authorization != null) {
                request.header("Authorization", authorization);
            }
            return http.send(request.build(), java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Test
    void nullLabels() {
        MultipartBody requestBody = createExecutionInputsFlowBody();

        // null keys are forbidden
        MutableHttpRequest<MultipartBody> requestNullKey = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/inputs?labels=:value", requestBody)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(requestNullKey, Execution.class));

        // null values are forbidden
        MutableHttpRequest<MultipartBody> requestNullValue = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/inputs?labels=key:", requestBody)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(requestNullValue, Execution.class));
    }

    @Test
    void duplicatedLabels() {
        MultipartBody requestBody = createExecutionInputsFlowBody();

        // duplicated keys are forbidden
        MutableHttpRequest<MultipartBody> requestNullKey = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/inputs?labels=key:value1&labels=key:value2", requestBody)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(requestNullKey, Execution.class));
    }

    @SuppressWarnings("DataFlowIssue")
    @Test
    @LoadFlows(value = { "flows/valids/full.yaml" })
    void getExecutionFlowForExecution() {
        FlowForExecution result = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/flows/io.kestra.tests/full"),
            FlowForExecution.class
        );

        assertThat(result).isNotNull();
        assertThat(result.getTasks()).hasSize(5);
        assertThat((result.getTasks().getFirst() instanceof TaskForExecution)).isEqualTo(true);
    }

    @Test
    @LoadFlows(value = { "flows/valids/full.yaml" })
    void getExecutionFlowForExecutionWithOldUrl() {
        FlowForExecution result = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/flows/io.kestra.tests/full"),
            FlowForExecution.class
        );

        assertThat(result).isNotNull();
        assertThat(result.getTasks()).hasSize(5);
        assertThat((result.getTasks().getFirst() instanceof TaskForExecution)).isEqualTo(true);
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void getExecutionDistinctNamespaceExecutables() {
        List<String> result = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/namespaces"),
            Argument.of(List.class, String.class)
        );

        assertThat(result.size()).isGreaterThanOrEqualTo(1);
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows(value = { "flows/valids/webhook.yaml", "flows/valids/minimal.yaml" })
    void getExecutionFlowFromNamespace() {
        List<FlowForExecution> result = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/namespaces/io.kestra.tests/flows"),
            Argument.of(List.class, FlowForExecution.class)
        );

        assertThat(result.size()).isGreaterThanOrEqualTo(2);
    }

    @SuppressWarnings("unchecked")
    @Test
    void findDistinctFieldValues_flowId_returnsListOfStrings() {
        seedExecutionWithFlowId(MAIN_TENANT, "distinct-flow-test-a");
        seedExecutionWithFlowId(MAIN_TENANT, "distinct-flow-test-b");

        List<String> all = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/distinct-field-values?field=FLOW_ID&size=100"),
            Argument.of(List.class, String.class)
        );

        assertThat(all).contains("distinct-flow-test-a", "distinct-flow-test-b");
    }

    @SuppressWarnings("unchecked")
    @Test
    void findDistinctFieldValues_flowId_narrowsByContainsFilter() {
        seedExecutionWithFlowId(MAIN_TENANT, "distinct-flow-narrow-alpha");
        seedExecutionWithFlowId(MAIN_TENANT, "distinct-flow-narrow-beta");

        List<String> filtered = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/distinct-field-values?field=FLOW_ID&filters[flowId][CONTAINS]=narrow-alpha&size=100"),
            Argument.of(List.class, String.class)
        );

        assertThat(filtered).contains("distinct-flow-narrow-alpha");
        assertThat(filtered).doesNotContain("distinct-flow-narrow-beta");
    }

    @SuppressWarnings("unchecked")
    @Test
    void findDistinctFieldValues_namespace_returnsListOfStrings() {
        seedExecutionWithFlowIdAndNamespace(MAIN_TENANT, "distinct-ns-flow", "io.kestra.distinct.alpha");
        seedExecutionWithFlowIdAndNamespace(MAIN_TENANT, "distinct-ns-flow", "io.kestra.distinct.beta");

        List<String> namespaces = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/distinct-field-values?field=NAMESPACE&size=100"),
            Argument.of(List.class, String.class)
        );

        assertThat(namespaces).contains("io.kestra.distinct.alpha", "io.kestra.distinct.beta");
    }

    @SuppressWarnings("unchecked")
    @Test
    void findDistinctFieldValues_narrowsByCrossFieldFilter() {
        seedExecutionWithFlowIdAndNamespace(MAIN_TENANT, "cross-flow-in-target", "io.kestra.cross-test.target");
        seedExecutionWithFlowIdAndNamespace(MAIN_TENANT, "cross-flow-not-in-target", "io.kestra.cross-test.other");

        List<String> filtered = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/distinct-field-values?field=FLOW_ID&filters[namespace][EQUALS]=io.kestra.cross-test.target&size=100"),
            Argument.of(List.class, String.class)
        );

        assertThat(filtered).contains("cross-flow-in-target");
        assertThat(filtered).doesNotContain("cross-flow-not-in-target");
    }

    @Test
    void findDistinctFieldValues_unsupportedField_returnsBadRequest() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/distinct-field-values?field=USERNAME&size=100"),
                Argument.of(List.class, String.class)
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    private void seedExecutionWithFlowId(String tenant, String flowId) {
        seedExecutionWithFlowIdAndNamespace(tenant, flowId, "io.kestra.distinct-test");
    }

    private void seedExecutionWithFlowIdAndNamespace(String tenant, String flowId, String namespace) {
        executionRepository.save(
            Execution.builder()
                .id(io.kestra.core.utils.IdUtils.create())
                .namespace(namespace)
                .tenantId(tenant)
                .flowId(flowId)
                .flowRevision(1)
                .state(new io.kestra.core.models.flows.State().withState(io.kestra.core.models.flows.State.Type.SUCCESS))
                .build()
        );
    }

    @Test
    void shouldActOnEveryExecutionWhenBulkActionByQueryMatchesMoreThanOneBatch() {
        String namespace = "io.kestra.tests.bulk-multiple-batches";
        int executionCount = 250;
        for (int i = 0; i < executionCount; i++) {
            seedExecutionWithFlowIdAndNamespace(MAIN_TENANT, "flow", namespace);
        }

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            POST("/api/v1/main/executions/labels/by-query?filters[namespace][EQUALS]=" + namespace, List.of(new Label("bulk", "true"))),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(executionCount);
    }

    @Test
    void searchShouldFilterByOutputs() {
        String tenant = MAIN_TENANT;
        String namespace = "io.kestra.outputs-search-test";
        seedExecutionWithFlowIdAndNamespace(tenant, "flow", namespace);
        seedExecutionWithFlowIdAndNamespace(tenant, "flow", namespace);
        seedExecutionWithFlowIdAndNamespace(tenant, "flow", namespace);
        var seeded = executionRepository
            .find(Pageable.UNPAGED, tenant, List.of(QueryFilter.builder().field(QueryFilter.Field.NAMESPACE).operation(QueryFilter.Op.EQUALS).value(namespace).build()));
        searchableDataRepository.save(new SearchableData(tenant, seeded.get(0).getId(), "orderIds", "ORD-8841"));
        searchableDataRepository.save(new SearchableData(tenant, seeded.get(1).getId(), "orderIds", "ORD-9000"));
        searchableDataRepository.save(new SearchableData(tenant, seeded.get(2).getId(), "other", "ORD-8841"));
        String search = "/api/v1/main/executions/search?filters[namespace][EQUALS]=" + namespace;

        PagedResults<?> equals = client.toBlocking().retrieve(GET(search + "&filters[searchableData][EQUALS][orderIds]=ORD-8841"), PagedResults.class);
        PagedResults<?> none = client.toBlocking().retrieve(GET(search + "&filters[searchableData][EQUALS][orderIds]=unknown"), PagedResults.class);

        PagedResults<?> notEquals = client.toBlocking().retrieve(GET(search + "&filters[searchableData][NOT_EQUALS][orderIds]=ORD-8841"), PagedResults.class);
        PagedResults<?> in = client.toBlocking().retrieve(GET(search + "&filters[searchableData][IN][orderIds]=ORD-8841,ORD-9000"), PagedResults.class);
        PagedResults<?> notIn = client.toBlocking().retrieve(GET(search + "&filters[searchableData][NOT_IN][orderIds]=ORD-9000,ORD-1"), PagedResults.class);

        assertThat(notEquals.getTotal()).isEqualTo(1);
        assertThat(in.getTotal()).isEqualTo(2);
        assertThat(notIn.getTotal()).isEqualTo(1);
        assertThat(equals.getTotal()).isEqualTo(1);
        assertThat(none.getTotal()).isZero();
    }

    @Test
    void searchShouldRejectUnsupportedOutputsOperation() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/search?filters[searchableData][STARTS_WITH][orderIds]=ORD-"), PagedResults.class
            )
        );

        Problems.assertProblem(exception, ProblemTypes.INVALID_QUERY_FILTERS);
    }

    @Test
    void searchShouldRejectOutputsFilterWithoutOutputName() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/search?filters[searchableData][EQUALS]=ORD-8841"), PagedResults.class
            )
        );

        Problems.assertProblem(exception, ProblemTypes.INVALID_QUERY_FILTERS);
    }

    @Test
    void badQueryFilters() {
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET(
                    "/api/v1/main/executions/search?filters[workerId][EQUALS]=test"
                ), PagedResults.class
            )
        );
        Problems.assertProblem(exception, ProblemTypes.INVALID_QUERY_FILTERS);
        assertThat(Problems.detail(exception)).isEqualTo(
            "Provided query filters are invalid: Field WORKER_ID is not supported for resource EXECUTION. Supported fields are QUERY, SCOPE, FLOW_ID, START_DATE, END_DATE, STATE, LABELS, TRIGGER_EXECUTION_ID, TRIGGER_ID, CHILD_FILTER, NAMESPACE, KIND, PARENT_ID, TASK_ID, LOOP_RUN_VALUE, OPERATION_ID, OPERATION_OUTCOME, ID, SEARCHABLE_DATA"
        );

        exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET(
                    "/api/v1/main/executions/search?filters[startDate][EQUALS]=2024-06-03T00:00:00.000%2B02:00&filters[endDate][EQUALS]=2023-06-05T00:00:00.000%2B02:00"
                ), PagedResults.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(Problems.detail(exception)).isEqualTo("Start date must be before End Date");

        // A syntactically invalid REGEX filter must be rejected with a 400 that carries no SQL detail,
        // instead of reaching the DB engine and leaking the rendered query (kestra-ee#10266)
        exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET(
                    "/api/v1/main/executions/search?filters[namespace][REGEX]=%5Ba-"
                ), PagedResults.class
            )
        );
        Problems.assertProblem(exception, ProblemTypes.INVALID_QUERY_FILTERS);
        assertThat(Problems.detail(exception)).doesNotContainIgnoringCase("select");
        assertThat(Problems.detail(exception)).doesNotContain("SQL [");
        assertThat(Problems.detail(exception)).contains("[a-");

        exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET(
                    "/api/v1/main/executions/search?filters[namespace][BOGUS_OP]=test"
                ), PagedResults.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" })
    void shouldValidateInputsForCreateExecutionGivenSimpleInputs() {
        // given
        String namespace = "io.kestra.tests";
        String flowId = "inputs";

        MultipartBody requestBody = MultipartBody.builder()
            .addPart("string", "myString")
            .build();
        // when
        ExecutionController.ApiValidateExecutionInputsResponse response = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + namespace + "/" + flowId + "/validate", requestBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            ExecutionController.ApiValidateExecutionInputsResponse.class
        );

        // then
        Assertions.assertNotNull(response);
        Assertions.assertEquals(flowId, response.id());
        Assertions.assertEquals(namespace, response.namespace());
        Assertions.assertFalse(response.inputs().isEmpty());
        Assertions.assertTrue(response.inputs().stream().allMatch(ExecutionController.ApiValidateExecutionInputsResponse.ApiInputAndValue::enabled));
    }

    @ParameterizedTest
    @ValueSource(strings = { "system.label:system", "system:value" })
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldRefuseSystemLabelsWhenCreatingAnExecution(String label) {
        var error = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/main/executions/io.kestra.tests/minimal?labels=" + label, null)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
                Execution.class
            )
        );

        assertThat(error.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldRejectInvalidLabelKeyWhenCreatingAnExecution() {
        var error = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/main/executions/io.kestra.tests/minimal?labels=Team:x", null)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
                Execution.class
            )
        );

        assertThat(error.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldRejectMissingExecutionsIdWhenSetLabelsOnTerminatedByIdsCalled() {
        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/executions/labels/by-ids",
                    Map.of("executionLabels", List.of(new Label("team", "data")))
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldRejectMissingExecutionLabelsWhenSetLabelsOnTerminatedByIdsCalled() {
        Execution execution = terminatedExecution();

        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/executions/labels/by-ids",
                    Map.of("executionsId", List.of(execution.getId()))
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());

        // the label must not have been silently dropped: the execution keeps its labels unchanged
        Execution reloaded = client.toBlocking().retrieve(GET("/api/v1/main/executions/" + execution.getId()), Execution.class);
        assertThat(reloaded.getLabels()).isEqualTo(execution.getLabels());
    }

    @Test
    void shouldRejectInvalidLabelKeyWhenSetLabelsOnTerminatedByIdsCalled() {
        Execution execution = terminatedExecution();

        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/executions/labels/by-ids",
                    new ExecutionController.SetLabelsByIdsRequest(List.of(execution.getId()), List.of(new Label("Team", "x")))
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @ParameterizedTest
    @ValueSource(strings = { Label.CORRELATION_ID, "system" })
    void shouldNotPartiallyApplyLabelsWhenSetLabelsOnTerminatedByIdsRejectsASystemLabel(String key) {
        Execution execution1 = terminatedExecution();
        Execution execution2 = terminatedExecution();

        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/executions/labels/by-ids",
                    new ExecutionController.SetLabelsByIdsRequest(
                        List.of(execution1.getId(), execution2.getId()),
                        List.of(new Label(key, "spoofed"))
                    )
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());

        // the batch is all-or-nothing: neither execution gained the spoofed label
        for (Execution execution : List.of(execution1, execution2)) {
            Execution reloaded = client.toBlocking().retrieve(GET("/api/v1/main/executions/" + execution.getId()), Execution.class);
            assertThat(reloaded.getLabels()).doesNotContain(new Label(key, "spoofed"));
        }
    }

    @Test
    void shouldRejectReplayValidationWhenExecutionIsNotTerminated() {
        // Given
        Execution execution = seedReplayExecution(flowSource(IdUtils.create(), "first", "hello", ""), "first", State.Type.RUNNING);

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 1));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenReplayingWholeExecutionOnChangedRevision() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "changed", ""));

        // When
        var response = validateReplay(execution, false, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenTaskBeforeTaskRunChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "second", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "changed", ""));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenTaskAfterTaskRunChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSourceSecondTaskChanged(flowId));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenOnlyIgnoredTaskAttributeChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "second", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "hello", "description: a new description"));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenInputWasRemoved() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "hello", "").replace("inputs:\n  - id: name\n    type: STRING\n", ""));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenInputTypeChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "hello", "").replace("type: STRING", "type: INT"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenInputDefaultChanged() {
        // Given
        String flowId = IdUtils.create();
        String source = flowSource(flowId, "first", "hello", "").replace("type: STRING\n", "type: STRING\n    defaults: eu\n");
        Execution execution = seedReplayExecution(source, "first", State.Type.SUCCESS);
        updateFlow(flowId, source.replace("defaults: eu", "defaults: us"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("input 'name' defaults have changed");
    }

    @Test
    void shouldRejectReplayValidationWhenInputWasAdded() {
        // Given
        String flowId = IdUtils.create();
        String source = flowSource(flowId, "first", "hello", "");
        Execution execution = seedReplayExecution(source, "first", State.Type.SUCCESS);
        updateFlow(flowId, source.replace("variables:", "  - id: region\n    type: STRING\nvariables:"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("input 'region' has been added");
    }

    @Test
    void shouldRejectReplayValidationAsMovedWhenTaskInsertedBeforeFirstTask() {
        // Given
        String flowId = IdUtils.create();
        String source = flowSource(flowId, "first", "hello", "");
        Execution execution = seedReplayExecution(source, "second", State.Type.SUCCESS);
        updateFlow(
            flowId, source.replace(
                "tasks:\n",
                "tasks:\n  - id: inserted\n    type: io.kestra.plugin.core.log.Log\n    message: new\n"
            )
        );

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("task 'first' has been moved").doesNotContain("has been removed");
    }

    @Test
    void shouldRejectReplayValidationWhenVariableChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "hello", "").replace("greeting: hi", "greeting: bye"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenSiblingBeforeTaskRunInsideFlowableChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowWithSequentialSource(flowId, "a", "b", "last"), "b", State.Type.SUCCESS);
        updateFlow(flowId, flowWithSequentialSource(flowId, "changed", "b", "last"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenOnlyTasksAfterTaskRunInsideFlowableChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowWithSequentialSource(flowId, "a", "b", "last"), "a", State.Type.SUCCESS);
        updateFlow(flowId, flowWithSequentialSource(flowId, "a", "changed", "changed"));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void shouldRejectReplayValidationWhenChildOfFlowableBeforeTaskRunChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowWithSequentialSource(flowId, "a", "b", "last"), "last", State.Type.SUCCESS);
        updateFlow(flowId, flowWithSequentialSource(flowId, "a", "changed", "last"));

        // When
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> validateReplay(execution, true, 2));

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenFlowableBeforeTaskRunIsUnchanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowWithSequentialSource(flowId, "a", "b", "last"), "last", State.Type.SUCCESS);
        updateFlow(flowId, flowWithSequentialSource(flowId, "a", "b", "last").replace("- id: seq\n", "- id: seq\n    description: a new description\n"));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void shouldAcceptReplayValidationWhenOnlyIgnoredAttributeOfFlowableChildBeforeTaskRunChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowWithSequentialSource(flowId, "a", "b", "last"), "last", State.Type.SUCCESS);
        updateFlow(flowId, flowWithSequentialSource(flowId, "a", "b", "last").replace("- id: a\n", "- id: a\n        description: a new description\n"));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    private String flowWithSequentialSource(String flowId, String messageA, String messageB, String messageLast) {
        return """
            id: %s
            namespace: %s
            tasks:
              - id: seq
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: a
                    type: io.kestra.plugin.core.log.Log
                    message: %s
                  - id: b
                    type: io.kestra.plugin.core.log.Log
                    message: %s
              - id: last
                type: io.kestra.plugin.core.log.Log
                message: %s
            """.formatted(flowId, TESTS_FLOW_NS, messageA, messageB, messageLast);
    }

    @Test
    void shouldAcceptReplayValidationWhenReplayedTaskItselfChanged() {
        // Given
        String flowId = IdUtils.create();
        Execution execution = seedReplayExecution(flowSource(flowId, "first", "hello", ""), "first", State.Type.SUCCESS);
        updateFlow(flowId, flowSource(flowId, "first", "changed", ""));

        // When
        var response = validateReplay(execution, true, 2);

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    private HttpResponse<Void> validateReplay(Execution execution, boolean fromTaskRun, int revision) {
        String uri = "/api/v1/main/executions/" + execution.getId() + "/actions/replay/validate?revision=" + revision
            + (fromTaskRun ? "&taskRunId=" + execution.getTaskRunList().getFirst().getId() : "");
        return client.toBlocking().exchange(HttpRequest.POST(uri, null));
    }

    private String flowSource(String flowId, String firstTaskId, String firstMessage, String firstTaskExtra) {
        return """
            id: %s
            namespace: %s
            inputs:
              - id: name
                type: STRING
            variables:
              greeting: hi
            tasks:
              - id: %s
                type: io.kestra.plugin.core.log.Log
                message: %s
                %s
              - id: second
                type: io.kestra.plugin.core.log.Log
                message: second
            """.formatted(flowId, TESTS_FLOW_NS, firstTaskId, firstMessage, firstTaskExtra);
    }

    private String flowSourceSecondTaskChanged(String flowId) {
        return flowSource(flowId, "first", "hello", "").replace("message: second", "message: changed");
    }

    private void updateFlow(String flowId, String source) {
        FlowWithSource previous = flowRepository.findByIdWithSource(MAIN_TENANT, TESTS_FLOW_NS, flowId).orElseThrow();
        flowRepository.update(GenericFlow.fromYaml(MAIN_TENANT, source), previous);
    }

    @Test
    void shouldListTheFlowAPlaygroundRunWouldStart() throws Exception {
        // Given - a flow listening to the flow of a Playground run that succeeded
        String upstreamId = "preview-upstream-" + IdUtils.create().toLowerCase();
        String listenerId = "preview-listener-" + IdUtils.create().toLowerCase();
        flowService.create(
            GenericFlow.of(
                Flow.builder()
                    .tenantId(MAIN_TENANT)
                    .id(listenerId)
                    .namespace(TESTS_FLOW_NS)
                    .tasks(List.of(Return.builder().id("only").type(Return.class.getName()).build()))
                    .triggers(
                        List.of(
                            io.kestra.plugin.core.trigger.Flow.builder()
                                .id("after_upstream")
                                .type(io.kestra.plugin.core.trigger.Flow.class.getName())
                                .dependsOn(List.of(Dependency.builder().namespace(TESTS_FLOW_NS).flowId(upstreamId).states(List.of(State.Type.SUCCESS)).build()))
                                .build()
                        )
                    )
                    .build()
            )
        );
        Await.until(() -> flowMetaStore.allLastVersion().stream().anyMatch(flow -> listenerId.equals(flow.getId())), Duration.ofMillis(100), Duration.ofSeconds(20));
        Execution playground = saveExecutionOf(upstreamId, ExecutionKind.PLAYGROUND);

        // When
        ApiFlowTriggerPreview preview = client.toBlocking().retrieve(GET("/api/v1/main/executions/" + playground.getId() + "/flow-triggers"), ApiFlowTriggerPreview.class);

        // Then
        assertThat(preview.flows()).extracting(ApiFlowTriggerPreview.ApiFlow::flowId).containsExactly(listenerId);
    }

    @Test
    void shouldRejectFlowTriggerPreviewWhenExecutionIsNotAPlaygroundRun() {
        Execution normal = saveExecutionOf("preview-upstream-" + IdUtils.create().toLowerCase(), ExecutionKind.NORMAL);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + normal.getId() + "/flow-triggers"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    private Execution saveExecutionOf(String flowId, ExecutionKind kind) {
        return executionRepository.save(
            Execution.builder()
                .id(IdUtils.create())
                .tenantId(MAIN_TENANT)
                .namespace(TESTS_FLOW_NS)
                .flowId(flowId)
                .flowRevision(1)
                .kind(kind)
                .state(new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS))
                .taskRunList(Collections.emptyList())
                .build()
        );
    }

    private Execution seedReplayExecution(String source, String replayedTaskId, State.Type state) {
        FlowWithSource flow = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(state))
            .taskRunList(
                List.of(
                    TaskRun.builder()
                        .id(IdUtils.create())
                        .tenantId(MAIN_TENANT)
                        .executionId("unused")
                        .namespace(flow.getNamespace())
                        .flowId(flow.getId())
                        .taskId(replayedTaskId)
                        .state(new State().withState(State.Type.SUCCESS))
                        .build()
                )
            )
            .build();
        executionRepository.save(execution);
        return execution;
    }

    @Test
    void shouldInterruptTaskRunAndItsNonTerminatedChildrenWhenInterruptingARunningTaskRun() throws Exception {
        // Given
        Execution execution = runningExecution();
        String parentTaskRunId = execution.getTaskRunList().getFirst().getId();
        String runningChildTaskRunId = execution.getTaskRunList().get(1).getId();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<ExecutionKilledTaskRuns> interrupted = new AtomicReference<>();
        killQueue.addListener(killed ->
        {
            if (killed instanceof ExecutionKilledTaskRuns taskRuns && execution.getId().equals(taskRuns.getExecutionId())) {
                interrupted.set(taskRuns);
                latch.countDown();
            }
        });

        // When
        HttpResponse<Void> response = client.toBlocking().exchange(
            POST(
                "/api/v1/main/executions/" + execution.getId() + "/actions/interrupt",
                new ExecutionController.StateRequest(parentTaskRunId, State.Type.CANCELLED)
            )
        );

        // Then
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(ExecutionControllerRunnerTest.ExecutionCrudEventListener.events())
            .anyMatch(event -> event.getModel() != null && execution.getId().equals(event.getModel().getId()));
        assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        // The terminated child and the task run of another branch are left alone.
        assertThat(interrupted.get().getTaskRunIds()).containsExactlyInAnyOrder(parentTaskRunId, runningChildTaskRunId);
        assertThat(interrupted.get().getTaskRunState()).isEqualTo(State.Type.CANCELLED);
        assertThat(interrupted.get().getState()).isEqualTo(ExecutionKilled.State.EXECUTED);
    }

    @Test
    void shouldReturnBadRequestWhenInterruptingATaskRunToANonInterruptedState() {
        Execution execution = runningExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST(
                    "/api/v1/main/executions/" + execution.getId() + "/actions/interrupt",
                    new ExecutionController.StateRequest(execution.getTaskRunList().getFirst().getId(), State.Type.SUCCESS)
                )
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldReturnConflictWhenInterruptingATaskRunThatIsNotRunning() {
        Execution execution = runningExecution();
        String terminatedTaskRunId = execution.getTaskRunList().get(2).getId();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST(
                    "/api/v1/main/executions/" + execution.getId() + "/actions/interrupt",
                    new ExecutionController.StateRequest(terminatedTaskRunId, State.Type.FAILED)
                )
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnConflictWhenInterruptingATaskRunOfATerminatedExecution() {
        Execution execution = terminatedExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST(
                    "/api/v1/main/executions/" + execution.getId() + "/actions/interrupt",
                    new ExecutionController.StateRequest(IdUtils.create(), State.Type.FAILED)
                )
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnNotFoundWhenInterruptingAnUnknownTaskRun() {
        Execution execution = runningExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST(
                    "/api/v1/main/executions/" + execution.getId() + "/actions/interrupt",
                    new ExecutionController.StateRequest("taskrun_id_not_found", State.Type.FAILED)
                )
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldReturnConflictWhenResubmittingANonSubmittedTaskRun() {
        Execution execution = runningExecution();
        String runningTaskRunId = execution.getTaskRunList().getFirst().getId();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=" + runningTaskRunId, null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnConflictWhenResubmittingATaskRunOfATerminatedExecution() {
        Execution execution = terminatedExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=" + IdUtils.create(), null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnConflictWhenResubmittingNonAfterExecutionTaskRunOfATerminatedExecution() {
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: main
                type: io.kestra.plugin.core.log.Log
                message: main
            afterExecution:
              - id: after
                type: io.kestra.plugin.core.debug.Return
                format: after
            """.formatted(IdUtils.create(), TESTS_FLOW_NS);
        FlowWithSource flow = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        String executionId = IdUtils.create();
        TaskRun mainTaskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("main")
            .state(new State().withState(State.Type.CREATED).withState(State.Type.SUBMITTED))
            .build();
        Execution execution = Execution.builder()
            .id(executionId)
            .tenantId(MAIN_TENANT)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.CREATED).withState(State.Type.RUNNING).withState(State.Type.SUCCESS))
            .taskRunList(List.of(mainTaskRun))
            .build();
        executionRepository.save(execution);

        HttpClientResponseException mainException = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=" + mainTaskRun.getId(), null)
            )
        );
        assertThat(mainException.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnNotFoundWhenResubmittingAnUnknownTaskRun() {
        Execution execution = runningExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=taskrun_id_not_found", null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldReturnNotFoundWhenResubmittingAnUnknownExecution() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/execution_id_not_found/actions/resubmit?taskRunId=" + IdUtils.create(), null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldReturnBadRequestWhenResubmittingWithoutTaskRunId() {
        Execution execution = runningExecution();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit", null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @Test
    void shouldReturnConflictWhenResubmittingANonWorkerTask() {
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: seq
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: leaf
                    type: io.kestra.plugin.core.log.Log
                    message: hello
            """.formatted(IdUtils.create(), TESTS_FLOW_NS);
        FlowWithSource flow = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        String executionId = IdUtils.create();
        TaskRun seqTaskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("seq")
            .state(new State().withState(State.Type.CREATED).withState(State.Type.SUBMITTED))
            .build();
        Execution execution = Execution.builder()
            .id(executionId)
            .tenantId(MAIN_TENANT)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(seqTaskRun))
            .build();
        executionRepository.save(execution);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=" + seqTaskRun.getId(), null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    void shouldReturnInternalServerErrorWhenResubmittedTaskIsMissingFromFlow() {
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: leaf
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(IdUtils.create(), TESTS_FLOW_NS);
        FlowWithSource flow = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        String executionId = IdUtils.create();
        TaskRun missingTaskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .executionId(executionId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .taskId("missing-task")
            .state(new State().withState(State.Type.CREATED).withState(State.Type.SUBMITTED))
            .build();
        Execution execution = Execution.builder()
            .id(executionId)
            .tenantId(MAIN_TENANT)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(missingTaskRun))
            .build();
        executionRepository.save(execution);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/resubmit?taskRunId=" + missingTaskRun.getId(), null)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.getCode());
    }

    @Test
    void shouldReturnUnprocessableEntityWhenChangingTaskRunStateWithoutState() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST(
                    "/api/v1/main/executions/" + IdUtils.create() + "/actions/state",
                    Map.of("taskRunId", "taskrun_id_not_found")
                )
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldAllowResumeWhenTheExecutionExists() {
        Execution execution = runningExecution();

        Map<?, ?> response = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/" + execution.getId() + "/actions/resume/allowed"),
            Map.class
        );

        assertThat(response.get("allowed")).isEqualTo(true);
    }

    @Test
    void shouldReturnNotFoundWhenCheckingResumeOfAnUnknownExecution() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + IdUtils.create() + "/actions/resume/allowed"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    /**
     * A running execution holding, in order: a running parent task run, a running child of that parent,
     * a terminated child of that parent, and a running task run of another branch.
     */
    private Execution runningExecution() {
        String executionId = IdUtils.create();
        TaskRun parent = taskRun(executionId, "parent", null, State.Type.RUNNING);
        TaskRun runningChild = taskRun(executionId, "running-child", parent.getId(), State.Type.RUNNING);
        TaskRun terminatedChild = taskRun(executionId, "terminated-child", parent.getId(), State.Type.SUCCESS);
        TaskRun otherBranch = taskRun(executionId, "other-branch", null, State.Type.RUNNING);

        Execution execution = Execution.builder()
            .id(executionId)
            .tenantId(MAIN_TENANT)
            .namespace(TESTS_FLOW_NS)
            .flowId("minimal")
            .flowRevision(1)
            .state(new State().withState(State.Type.RUNNING))
            .taskRunList(List.of(parent, runningChild, terminatedChild, otherBranch))
            .build();
        executionRepository.save(execution);
        return execution;
    }

    private static TaskRun taskRun(String executionId, String taskId, String parentTaskRunId, State.Type state) {
        State taskRunState = new State().withState(State.Type.RUNNING);
        if (State.Type.RUNNING != state) {
            taskRunState = taskRunState.withState(state);
        }

        return TaskRun.builder()
            .id(IdUtils.create())
            .executionId(executionId)
            .tenantId(MAIN_TENANT)
            .namespace(TESTS_FLOW_NS)
            .flowId("minimal")
            .taskId(taskId)
            .parentTaskRunId(parentTaskRunId)
            .state(taskRunState)
            .build();
    }

    private Execution terminatedExecution() {
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace(TESTS_FLOW_NS)
            .flowId("minimal")
            .flowRevision(1)
            .state(new State().withState(State.Type.SUCCESS))
            .build();
        executionRepository.save(execution);
        return execution;
    }

    @Test
    void shouldBlockExecutionAndThrowCheckErrorMessage() {
        String namespaceId = "io.othercompany";
        String flowId = "flowWithCheck";

        createFlowWithFailingCheck(namespaceId, flowId);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/main/executions/" + namespaceId + "/" + flowId, null),
                Execution.class
            )
        );
        assertThat(e.getMessage()).contains("No VM provided");
    }

    void createFlowWithFailingCheck(String namespaceId, String flowId) {
        Flow create = Flow.builder()
            .id(flowId)
            .tenantId(MAIN_TENANT)
            .namespace(namespaceId)
            .checks(List.of(Check.builder().when("{{ [] | length > 0 }}").message("No VM provided").style(Check.Style.ERROR).behavior(Check.Behavior.BLOCK_EXECUTION).build()))
            .tasks(Collections.singletonList(Return.builder().id("test").type(Return.class.getName()).format(Property.ofValue("test")).build()))
            .build();

        client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/flows", create.sourceOrGenerateIfNull()).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );
    }

    @Test
    void shouldDownloadIonFileAsJsonl() throws Exception {
        // Given - an execution with a stored Ion output file
        String execId = IdUtils.create();
        String ns = "io.kestra.test-jsonl";

        Execution execution = Execution.builder()
            .id(execId)
            .tenantId(MAIN_TENANT)
            .namespace(ns)
            .flowId("flow-jsonl")
            .flowRevision(1)
            .state(new State().withState(State.Type.SUCCESS))
            .build();
        executionRepository.save(execution);

        // Build a binary Ion file with two records
        ByteArrayOutputStream ionBaos = new ByteArrayOutputStream();
        FileSerde.write(ionBaos, Map.of("id", 1, "name", "alice"));
        FileSerde.write(ionBaos, Map.of("id", 2, "name", "bob"));

        URI ionFilePath = URI.create(
            "/" + ns.replace(".", "/") + "/flow-jsonl/executions/" + execId + "/tasks/task1/tr1/output.ion"
        );
        URI ionFileUri = storageInterface.put(
            MAIN_TENANT, ns, ionFilePath,
            new ByteArrayInputStream(ionBaos.toByteArray())
        );

        // When - download with format=JSONL
        String encodedPath = URLEncoder.encode(ionFileUri.toString(), StandardCharsets.UTF_8);
        HttpResponse<String> response = client.toBlocking().exchange(
            GET("/api/v1/main/executions/" + execId + "/file?path=" + encodedPath + "&format=JSONL"),
            String.class
        );

        // Then - response is JSON Lines with one record per line
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.header(HttpHeaders.CONTENT_DISPOSITION)).contains(".jsonl");

        String body = response.body();
        assertThat(body).isNotNull();
        String[] lines = body.split("\n");
        assertThat(lines).hasSize(2);
        // Each line must be a valid JSON object
        for (String line : lines) {
            assertThat(line.trim()).startsWith("{").endsWith("}");
        }
    }

    @Test
    void shouldNotLeakFilePreviewFromAnotherExecution() throws Exception {
        // Given - execution A exists in the repository
        String execAId = IdUtils.create();
        String execBId = IdUtils.create();
        String nsA = "io.kestra.test-ns-a";
        String nsB = "io.kestra.test-ns-b";

        Execution execA = Execution.builder()
            .id(execAId)
            .tenantId(MAIN_TENANT)
            .namespace(nsA)
            .flowId("flow-a")
            .flowRevision(1)
            .state(new State().withState(State.Type.SUCCESS))
            .build();
        executionRepository.save(execA);

        // Execution B does NOT exist in the repository, but a file is stored under its path
        URI execBFilePath = URI.create(
            "/" + nsB.replace(".", "/") + "/flow-b/executions/" + execBId + "/tasks/task1/tr1/output.txt"
        );
        URI execBFileUri = storageInterface.put(
            MAIN_TENANT, nsB, execBFilePath,
            new ByteArrayInputStream("sensitive-data".getBytes(StandardCharsets.UTF_8))
        );

        // When - request preview for execution A but supply a path belonging to execution B
        String encodedPath = URLEncoder.encode(execBFileUri.toString(), StandardCharsets.UTF_8);

        // Then - the request must NOT serve the file directly; it must redirect to execution B.
        // Since execution B is not in the repository the redirect target returns 404.
        // Before the fix the return value of validateFile() was discarded, causing the file
        // content ("sensitive-data") to be returned with HTTP 200.
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                GET("/api/v1/main/executions/" + execAId + "/file/preview?path=" + encodedPath),
                String.class
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void shouldServeNamespaceFileWhenPathIsItsInternalStorageUri() throws Exception {
        // Given - an execution whose output points to a namespace file the way fileURI() returns it
        String ns = "io.kestra.test-nsfile-uri";
        Execution execution = saveSucceededExecution(ns);
        String csv = "id,total\n1,10\n";
        Namespace namespace = namespaceFactory.of(MAIN_TENANT, ns);
        namespace.putFile(Path.of("/orders.csv"), new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
        URI fileUri = namespace.get(Path.of("/orders.csv")).uri();
        String encodedPath = URLEncoder.encode(fileUri.toString(), StandardCharsets.UTF_8);
        String filesUrl = "/api/v1/main/executions/" + execution.getId() + "/file";

        // When
        FileMetas metas = client.toBlocking().retrieve(GET(filesUrl + "/metas?path=" + encodedPath), FileMetas.class);
        Map<String, Object> preview = client.toBlocking().retrieve(GET(filesUrl + "/preview?path=" + encodedPath), Argument.mapOf(String.class, Object.class));
        String content = client.toBlocking().retrieve(GET(filesUrl + "?path=" + encodedPath), String.class);

        // Then
        assertThat(fileUri.toString()).isEqualTo("kestra:///io/kestra/test-nsfile-uri/_files/orders.csv");
        assertThat(metas.getSize()).isEqualTo(csv.length());
        assertThat(preview).containsEntry("extension", "csv");
        assertThat(content).isEqualTo(csv);
    }

    @Test
    void shouldServeEachRevisionWhenPathIsTheUriOfThatRevision() throws Exception {
        // Given - a namespace file written twice, so its second revision is stored with a .v2 suffix
        String ns = "io.kestra.test-nsfile-revision";
        Execution execution = saveSucceededExecution(ns);
        Namespace namespace = namespaceFactory.of(MAIN_TENANT, ns);
        namespace.putFile(Path.of("/orders.csv"), new ByteArrayInputStream("first".getBytes(StandardCharsets.UTF_8)));
        URI firstUri = namespace.get(Path.of("/orders.csv")).uri();
        namespace.putFile(Path.of("/orders.csv"), new ByteArrayInputStream("second".getBytes(StandardCharsets.UTF_8)));
        URI secondUri = namespace.get(Path.of("/orders.csv")).uri();
        String filesUrl = "/api/v1/main/executions/" + execution.getId() + "/file?path=";

        // When
        String first = client.toBlocking().retrieve(GET(filesUrl + URLEncoder.encode(firstUri.toString(), StandardCharsets.UTF_8)), String.class);
        String second = client.toBlocking().retrieve(GET(filesUrl + URLEncoder.encode(secondUri.toString(), StandardCharsets.UTF_8)), String.class);

        String latestPath = URLEncoder.encode("nsfile:///orders.csv", StandardCharsets.UTF_8);
        String latest = client.toBlocking().retrieve(GET(filesUrl + latestPath), String.class);
        FileMetas latestMetas = client.toBlocking().retrieve(GET("/api/v1/main/executions/" + execution.getId() + "/file/metas?path=" + latestPath), FileMetas.class);

        // Then
        assertThat(secondUri.toString()).isEqualTo("kestra:///io/kestra/test-nsfile-revision/_files/orders.csv.v2");
        assertThat(first).isEqualTo("first");
        assertThat(second).isEqualTo("second");
        assertThat(latest).isEqualTo("second");
        assertThat(latestMetas.getSize()).isEqualTo("second".length());
    }

    @Test
    void shouldNotServeNamespaceFileWhenItWasDeleted() throws Exception {
        // Given - a deleted namespace file, whose revisions are kept in storage
        String ns = "io.kestra.test-nsfile-deleted";
        Execution execution = saveSucceededExecution(ns);
        Namespace namespace = namespaceFactory.of(MAIN_TENANT, ns);
        namespace.putFile(Path.of("/orders.csv"), new ByteArrayInputStream("id,total\n1,10\n".getBytes(StandardCharsets.UTF_8)));
        URI firstUri = namespace.get(Path.of("/orders.csv")).uri();
        namespace.putFile(Path.of("/orders.csv"), new ByteArrayInputStream("id,total\n2,20\n".getBytes(StandardCharsets.UTF_8)));
        URI secondUri = namespace.get(Path.of("/orders.csv")).uri();
        namespace.delete(Path.of("/orders.csv"));
        String filesUrl = "/api/v1/main/executions/" + execution.getId() + "/file";

        // When / Then
        List<URI> fileUris = List.of(
            firstUri,
            secondUri,
            URI.create("nsfile:///orders.csv"),
            URI.create("nsfile:///orders.csv.v2"),
            URI.create("nsfile:///orders.csv:")
        );
        for (URI fileUri : fileUris) {
            String encodedPath = URLEncoder.encode(fileUri.toString(), StandardCharsets.UTF_8);
            for (String endpoint : List.of("/metas", "/preview", "")) {
                assertThatThrownBy(() -> client.toBlocking().retrieve(GET(filesUrl + endpoint + "?path=" + encodedPath), String.class))
                    .as("%s%s", endpoint, fileUri)
                    .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode()));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            "kestra:///io/kestra/test-nsfile-other/_files/secret.txt",
            "kestra:///io/kestra/test-nsfile-own/_files/../../test-nsfile-other/_files/secret.txt"
        }
    )
    void shouldRejectFileWhenPathIsInAnotherNamespaceFiles(String path) throws Exception {
        // Given - the execution and its flow live in one namespace, the file in another
        Execution execution = saveSucceededExecution("io.kestra.test-nsfile-own");
        namespaceFactory.of(MAIN_TENANT, "io.kestra.test-nsfile-other")
            .putFile(Path.of("/secret.txt"), new ByteArrayInputStream("sensitive-data".getBytes(StandardCharsets.UTF_8)));
        String encodedPath = URLEncoder.encode(path, StandardCharsets.UTF_8);

        // When / Then
        assertThatThrownBy(() -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + execution.getId() + "/file?path=" + encodedPath), String.class))
            .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode()));
    }

    @Test
    void shouldRejectFileWhenPathOnlySharesTheStateStorePrefix() {
        Execution execution = saveSucceededExecution("io.kestra.test-state-own");
        String flowPath = "kestra:///io/kestra/test-state-own/" + Slugify.of(execution.getFlowId());

        for (String path : List.of("kestra:///io/kestra/test-state-own/states-prod/secret.txt", flowPath + "/states-prod/secret.txt")) {
            String encodedPath = URLEncoder.encode(path, StandardCharsets.UTF_8);
            assertThatThrownBy(() -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + execution.getId() + "/file?path=" + encodedPath), String.class))
                .as(path)
                .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode()));
        }
    }

    private Execution saveSucceededExecution(String namespace) {
        FlowWithSource flow = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(IdUtils.create(), namespace)));
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace(namespace)
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State().withState(State.Type.SUCCESS))
            .build();
        return executionRepository.save(execution);
    }

    @Test
    void shouldReturnNullAverageDurationWhenFlowHasNoStatistics() {
        // Given a flow that never ran
        String flowId = IdUtils.create();

        // When
        ExecutionController.ExecutionAverageDuration result = averageDuration(flowId);

        // Then
        assertThat(result.avgDurationMs()).isNull();
        assertThat(result.count()).isZero();
    }

    @Test
    void shouldWeightAverageDurationByExecutionCountWhenBucketsSpanSeveralDays() {
        // Given one execution today (5_000ms) and three much shorter ones a week ago (2_000ms in
        // total), the count-weighted average is 7_000/4 = 1_750ms. Averaging the two daily buckets'
        // own averages instead would skew the result toward the single slow execution.
        String flowId = IdUtils.create();
        Instant today = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        Instant lastWeek = today.minus(7, ChronoUnit.DAYS);
        executionStatisticsRepository.saveBatch(
            List.of(
                executionStatistic(flowId, today, 5_000),
                executionStatistic(flowId, lastWeek, 1_000),
                executionStatistic(flowId, lastWeek, 500),
                executionStatistic(flowId, lastWeek, 500)
            )
        );

        // When
        ExecutionController.ExecutionAverageDuration result = averageDuration(flowId);

        // Then
        assertThat(result.avgDurationMs()).isEqualTo(1_750L);
        assertThat(result.count()).isEqualTo(4L);
    }

    private ExecutionController.ExecutionAverageDuration averageDuration(String flowId) {
        return client.toBlocking().retrieve(
            GET("/api/v1/main/executions/namespaces/" + AVERAGE_DURATION_NS + "/flows/" + flowId + "/average-duration"),
            ExecutionController.ExecutionAverageDuration.class
        );
    }

    private ExecutionStatistic executionStatistic(String flowId, Instant bucket, long durationMs) {
        return new ExecutionStatistic(
            MAIN_TENANT,
            AVERAGE_DURATION_NS,
            flowId,
            bucket,
            State.Type.SUCCESS,
            1,
            durationMs,
            durationMs,
            durationMs,
            1,
            durationMs,
            durationMs,
            durationMs,
            IdUtils.create()
        );
    }
}
