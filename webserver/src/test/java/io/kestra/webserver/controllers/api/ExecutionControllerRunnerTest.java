package io.kestra.webserver.controllers.api;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.hamcrest.Matcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.event.Level;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.common.collect.ImmutableMap;

import io.kestra.core.events.Actor;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.events.CrudEventType;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.executor.command.Resume;
import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.FlakyTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.junit.annotations.LoadFlowsWithTenant;
import io.kestra.core.junit.assertions.Problems;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledExecution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowForExecution;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.State.Type;
import io.kestra.core.models.storage.FileMetas;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.models.triggers.AbstractTriggerForExecution;
import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.queues.*;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.runners.*;
import io.kestra.core.runners.ApprovalRequestHandler;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.flow.PausableTask;
import io.kestra.plugin.core.trigger.Webhook;
import io.kestra.plugin.core.trigger.WebhookResponse;
import io.kestra.webserver.controllers.api.ExecutionController.StateRequest;
import io.kestra.webserver.controllers.domain.IdWithNamespace;
import io.kestra.webserver.errors.ProblemDetail;
import io.kestra.webserver.errors.ProblemError;
import io.kestra.webserver.errors.ProblemTypes;
import io.kestra.webserver.models.api.ApiAsyncOperationResponse;
import io.kestra.webserver.responses.BulkResponse;
import io.kestra.webserver.responses.PagedResults;
import io.kestra.webserver.services.ActorResolver;
import io.kestra.webserver.services.DefaultActorResolver;
import io.kestra.webserver.tenants.TenantValidationFilter;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.type.Argument;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.*;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.ResponseClosedException;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.http.sse.Event;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.reactor.http.client.ReactorSseClient;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static io.micronaut.http.HttpRequest.*;
import static io.micronaut.http.HttpRequest.DELETE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.fail;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Slf4j
@KestraTest(startRunner = true)
@Property(name = LocalPath.ALLOWED_PATHS_CONFIG, value = "/tmp,/private,build/resources/test")
class ExecutionControllerRunnerTest {
    public static final String URL_LABEL_VALUE = "https://some-url.com";
    public static final String ENCODED_URL_LABEL_VALUE = URL_LABEL_VALUE.replace("/", URLEncoder.encode("/", StandardCharsets.UTF_8));
    private static final Actor ACTOR = new Actor("actor-id", "10.0.0.1", "impersonator-id");
    private static final Label AUDITED = new Label("audited", "true");

    @Inject
    protected BroadcastQueueInterface<FollowExecutionEvent> executionEventQueue;

    @Inject
    protected BroadcastQueueInterface<ExecutionKilled> killQueue;

    @Inject
    protected DispatchQueueInterface<ExecutionCommand> executionCommandQueue;

    @Inject
    FlowRepositoryInterface flowRepositoryInterface;

    @Inject
    ExecutionRepositoryInterface executionRepositoryInterface;

    @Inject
    SearchableDataRepositoryInterface searchableDataRepository;

    @Inject
    LogDataStoreInterface logRepository;

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    @Client("/")
    ReactorSseClient sseClient;

    @Inject
    private FlowInputOutput flowIO;

    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private NamespaceFactory namespaceFactory;

    @MockBean(TenantService.class)
    public TenantService getTenantService() {
        return mock(TenantService.class);
    }

    @Inject
    private TenantService tenantService;

    @MockBean
    @Replaces(ApprovalRequestHandler.NoopApprovalRequestHandler.class)
    ApprovalRequestHandler approvalRequestHandler() throws Exception {
        ApprovalRequestHandler mock = mock(ApprovalRequestHandler.class);
        when(mock.open(any(), any(), any(), any(), any())).thenReturn(new ApprovalRequestHandler.OpenedRequest(null, null));
        return mock;
    }

    @Inject
    ApprovalRequestHandler approvalRequestHandler;

    @MockBean(TenantValidationFilter.class)
    public TenantValidationFilter getTenantValidationFilter() {
        return mock(TenantValidationFilter.class);
    }

    @MockBean(DefaultActorResolver.class)
    public ActorResolver getActorResolver() {
        return () -> ACTOR;
    }

    @Inject
    private TaskOutputService taskOutputService;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private NotificationItemRepositoryInterface notificationItemRepository;

    public static final String TESTS_FLOW_NS = "io.kestra.tests";
    public static final String TENANT_ID = "main";

    public static Map<String, Object> inputs = ImmutableMap.<String, Object> builder()
        .put("failed", "NO")
        .put("string", "myString")
        .put("int", "42")
        .put("float", "42.42")
        .put("instant", "2019-10-06T18:27:49Z")
        .put("file", Objects.requireNonNull(InputsTest.class.getClassLoader().getResource("data/hello.txt")).getPath())
        .put("secret", "secret")
        .put("array", "[1, 2, 3]")
        .put("json1", "{}")
        .put("yaml1", """
            some: property
            alist:
            - of
            - values""")
        .build();

    @BeforeEach
    public void initMock() {
        when(tenantService.resolveTenant()).thenReturn(MAIN_TENANT);
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void scheduleDate() {
        // given
        ZonedDateTime now = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        String scheduleDate = URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(now), StandardCharsets.UTF_8);

        // when
        MutableHttpRequest<?> createRequest = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal?scheduleDate=" + scheduleDate, null)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        Execution execution = client.toBlocking().retrieve(createRequest, Execution.class);

        // then
        assertThat(execution.getScheduleDate()).isEqualTo(now.toInstant());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldRescheduleScheduledExecution() {
        ZonedDateTime farFuture = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusHours(1);
        String encoded = URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(farFuture), StandardCharsets.UTF_8);
        Execution scheduled = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal?scheduleDate=" + encoded, null).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        awaitExecution(scheduled.getId(), exec -> exec.getState().isCreated());

        ZonedDateTime soon = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(2);
        Execution rescheduled = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/main/executions/" + scheduled.getId() + "/actions/reschedule?scheduleDate="
                    + URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(soon), StandardCharsets.UTF_8),
                null
            ),
            Execution.class
        );

        assertThat(rescheduled.getScheduleDate()).isEqualTo(soon.toInstant());
        awaitExecution(scheduled.getId(), exec -> exec.getState().isSuccess());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldFailToRescheduleExecutionToThePast() {
        ZonedDateTime farFuture = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusHours(1);
        String encoded = URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(farFuture), StandardCharsets.UTF_8);
        Execution scheduled = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal?scheduleDate=" + encoded, null).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        String past = URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(ZonedDateTime.now().minusMinutes(1)), StandardCharsets.UTF_8);

        var invalid = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + scheduled.getId() + "/actions/reschedule?scheduleDate=" + past, null))
        );

        assertThat(invalid.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldFailToRescheduleExecutionWithoutScheduleDate() {
        Execution notScheduled = this.createExecution(MAIN_TENANT, TESTS_FLOW_NS, "minimal");
        this.executionRepositoryInterface.save(notScheduled);

        var conflict = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/main/executions/" + notScheduled.getId() + "/actions/reschedule?scheduleDate="
                        + URLEncoder.encode(DateTimeFormatter.ISO_ZONED_DATE_TIME.format(ZonedDateTime.now().plusHours(1)), StandardCharsets.UTF_8),
                    null
                )
            )
        );
        assertThat(conflict.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/invalid-draft-flow.yaml" })
    void executingInvalidDraftIsRejected() {
        // invalid-draft-flow is a draft saved with constraint violations (empty `tasks` violates @NotEmpty);
        // kind=PLAYGROUND so the request passes the playground-only draft gate and reaches validation
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/main/executions/" + TESTS_FLOW_NS + "/invalid-draft-flow?revision=1&kind=PLAYGROUND",
                    null
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode())
            .as("explicitly executing an invalid draft by revision is rejected as unprocessable")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse(""))
            .as("the rejection surfaces that the flow definition is invalid")
            .contains("flow definition is invalid");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-draft.yaml" })
    void executingDraftOnlyFlowWithoutRevisionIsRejected() {
        // webhook-draft has only draft revisions, so it cannot resolve to a published version
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/main/executions/" + TESTS_FLOW_NS + "/webhook-draft",
                    null
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode())
            .as("running a draft-only flow without a revision is rejected as unprocessable, not with a bare 404")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse(""))
            .as("the rejection explains that a published revision must be saved before executing without a revision")
            .contains("only has draft revisions");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-draft.yaml" })
    void executingDraftAsNonPlaygroundKindIsRejected() {
        // webhook-draft is a valid draft; executing its revision without kind=PLAYGROUND must be refused
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/main/executions/" + TESTS_FLOW_NS + "/webhook-draft?revision=1",
                    null
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode())
            .as("explicitly executing a draft revision outside the playground is rejected as unprocessable")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse(""))
            .as("the rejection explains that drafts are playground-only")
            .contains("playground");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-draft.yaml" })
    void executingDraftAsPlaygroundKindIsAccepted() {
        Execution execution = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/webhook-draft?revision=1&kind=PLAYGROUND",
                null
            ),
            Execution.class
        );

        assertThat(execution.getId()).isNotNull();
        assertThat(execution.getFlowRevision())
            .as("the playground execution runs against the draft revision that was requested")
            .isEqualTo(1);
        assertThat(execution.getKind()).isEqualTo(ExecutionKind.PLAYGROUND);
    }

    @Test
    void executingADeletedFlowRevisionIsRejected() {
        // Deletion appends a revision flagged deleted rather than a fixture (@LoadFlows cannot
        // express "deleted"), so build and delete the flow directly through the repository.
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TESTS_FLOW_NS);

        FlowWithSource created = flowRepositoryInterface.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        FlowWithSource deleted = flowRepositoryInterface.delete(created);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId + "?revision=" + deleted.getRevision(),
                    null
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode())
            .as("explicitly targeting the deleted revision is rejected as not found, same as a nonexistent flow")
            .isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    void executingAFlowDeletedWhileItsHeadWasADraftIsRejected() {
        // A flow that was published then edited into a draft, then deleted: the tombstone must
        // shadow the published revision beneath it, or the published revision resurfaces as
        // executable without a revision even though the flow was deleted.
        String flowId = IdUtils.create();
        String publishedSource = """
            id: %s
            namespace: %s
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: hello
            """.formatted(flowId, TESTS_FLOW_NS);
        String draftSource = """
            id: %s
            namespace: %s
            draft: true
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: wip
            """.formatted(flowId, TESTS_FLOW_NS);

        FlowWithSource published = flowRepositoryInterface.create(GenericFlow.fromYaml(MAIN_TENANT, publishedSource));
        FlowWithSource draft = flowRepositoryInterface.update(GenericFlow.fromYaml(MAIN_TENANT, draftSource), published);
        flowRepositoryInterface.delete(draft);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode())
            .as("the published revision beneath the deleted draft head must not resurface as executable")
            .isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldHaveAnUrlWhenCreated() {
        // ExecutionController.ExecutionResponse cannot be deserialized because it didn't have any default constructor.
        // adding it would mean updating the Execution itself, which is too annoying, so for the test we just deserialize to a Map.
        Map<?, ?> executionResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal", null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Map.class
        );

        assertThat(executionResult).isNotNull();
        assertThat(executionResult.get("url")).isEqualTo("http://localhost:8081/ui/main/executions/io.kestra.tests/minimal/" + executionResult.get("id"));
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" })
    void shouldPublishACreateEventWhenAnExecutionIsCreated() {
        ExecutionCrudEventListener.reset();

        Map<?, ?> executionResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal", null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Map.class
        );

        // audit-log feeders are built on this event: without it, creating an execution is never audited
        List<CrudEvent<Execution>> creations = ExecutionCrudEventListener.events().stream()
            .filter(event -> CrudEventType.CREATE.equals(event.getType()))
            .filter(event -> executionResult.get("id").equals(event.getModel().getId()))
            .toList();

        assertThat(creations).hasSize(1);
        assertThat(creations.getFirst().getRequest())
            .as("the event must carry the HTTP request so the execution can be attributed to its author")
            .isNotNull();
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldAttributeASetLabelsUpdateToTheRequestActor(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/labels".formatted(tenantId, execution.getId()), List.of(AUDITED)),
            Execution.class
        );

        CrudEvent<Execution> update = awaitEvent(CrudEventType.UPDATE, execution.getId(), it -> it.getLabels().contains(AUDITED));
        assertThat(update.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldAttributeABulkSetLabelsUpdateToTheRequestActor(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/labels/by-ids".formatted(tenantId),
                new ExecutionController.SetLabelsByIdsRequest(List.of(execution.getId()), List.of(AUDITED))
            ),
            ApiAsyncOperationResponse.class
        );

        CrudEvent<Execution> update = awaitEvent(CrudEventType.UPDATE, execution.getId(), it -> it.getLabels().contains(AUDITED));
        assertThat(update.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldAttributeAReplayToTheRequestActor(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        Execution replay = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/replay".formatted(tenantId, execution.getId()), null),
            Execution.class
        );

        CrudEvent<Execution> creation = awaitEvent(CrudEventType.CREATE, replay.getId(), _ -> true);
        CrudEvent<Execution> sourceUpdate = awaitEvent(CrudEventType.UPDATE, execution.getId(), it -> it.getLabels().contains(new Label(Label.REPLAYED, "true")));
        assertThat(creation.getActor()).isEqualTo(ACTOR);
        assertThat(sourceUpdate.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/pause-test.yaml" })
    void shouldAttributeKillingAPausedExecutionToTheRequestActor(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution paused = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/%s/executions/%s/actions/kill".formatted(tenantId, paused.getId())));

        CrudEvent<Execution> wakeUp = awaitEvent(CrudEventType.UPDATE, paused.getId(), it -> it.getState().getCurrent() == State.Type.RESTARTED);
        assertThat(wakeUp.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/approval-basic.yaml" })
    void shouldAttributeCancellingAnApprovalToTheRequestActor(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution paused = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("approval").getFirst().getId();

        client.toBlocking().exchange(HttpRequest.POST("/api/v1/%s/executions/%s/actions/cancel-approval?taskRunId=%s".formatted(tenantId, paused.getId(), taskRunId), null));

        CrudEvent<Execution> cancellation = awaitEvent(
            CrudEventType.UPDATE,
            paused.getId(),
            it -> it.getTaskRunList().stream().anyMatch(taskRun -> taskRunId.equals(taskRun.getId()) && taskRun.getState().getCurrent() == State.Type.CANCELLED)
        );
        assertThat(cancellation.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "triggerexecution")
    void triggerExecution() {
        String tenantId = "triggerexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = triggerExecutionInputsFlowExecution(tenantId, false);

        assertThat(result.getState().getHistories()).map(State.History::getState).contains(State.Type.CREATED);
        assertThat(result.getFlowId()).isEqualTo("inputs");
        assertThat(result.getInputs().get("float")).isEqualTo(42.42);
        assertThat(result.getInputs().get("file").toString()).startsWith("kestra:///io/kestra/tests/inputs/executions/");
        assertThat(result.getInputs().get("file").toString()).startsWith("kestra:///io/kestra/tests/inputs/executions/");
        assertThat(result.getInputs().containsKey("bool")).isTrue();
        assertThat(result.getInputs().get("bool")).isNull();
        assertThat(result.getLabels()).containsExactlyInAnyOrder(
            new Label("flow-label-1", "flow-label-1"),
            new Label("flow-label-2", "flow-label-2"),
            new Label("a", "label-1"),
            new Label("b", "label-2"),
            new Label("url", URL_LABEL_VALUE),
            new Label(Label.CORRELATION_ID, result.getId()),
            new Label(Label.FROM, "api")
        );

        var notFound = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest
                    .POST("/api/v1/%s/executions/foo/bar".formatted(tenantId), createExecutionInputsFlowBody())
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
                HttpResponse.class
            )
        );
        assertThat(notFound.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void flowLabelsGetsOverriddenByExecutionLabelsOnSameKey(String tenantId) {
        final String executionLabel = "existing:fromExecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/minimal?labels=".formatted(tenantId) + executionLabel + "&wait=true", null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        Execution execution = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/".formatted(tenantId) + result.getId()),
            Execution.class
        );

        assertThat(execution.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution.getId()),
            new Label(Label.FROM, "api"),
            new Label("existing", "fromExecution")
        );
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs-defaults-from-labels.yaml" }, tenantId = "inputdefaultsfromlabels")
    void shouldResolveInputDefaultsFromExecutionLabelsWhenCreatingExecution() {
        String tenantId = "inputdefaultsfromlabels";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution result = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/inputs-defaults-from-labels?labels=caller:me&wait=true".formatted(tenantId), null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        assertThat(result.getInputs().get("fromFlowLabel")).isEqualTo("kestra");
        assertThat(result.getInputs().get("fromExecutionLabel")).isEqualTo("me");
    }

    @Test
    @LoadFlows(value = { "flows/valids/flow-with-outputs.yml" }, tenantId = "flowwithoutputswaittrue")
    void shouldReturnOutputsWhenWaitIsTrue() {
        String tenantId = "flowwithoutputswaittrue";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution result = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/flow-with-outputs?wait=true".formatted(tenantId), null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(result.getOutputs()).isNotNull();
        assertThat(result.getOutputs().get("key")).isEqualTo("{\"value\":\"flow-with-outputs\"}");
    }

    @Test
    @LoadFlows(value = { "flows/valids/flow-with-outputs.yml" }, tenantId = "flowwithoutputswaitfalse")
    void shouldNotReturnOutputsWhenWaitIsFalse() {
        String tenantId = "flowwithoutputswaitfalse";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution result = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/flow-with-outputs?wait=false".formatted(tenantId), null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        assertThat(result.getOutputs()).isNull();
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs-small-files.yaml" }, tenantId = "triggerexecutioninputsmall")
    void triggerExecutionInputSmall() {
        String tenantId = "triggerexecutioninputsmall";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        File applicationFile = new File(
            Objects.requireNonNull(
                ExecutionControllerTest.class.getClassLoader().getResource("application-test.yml")
            ).getPath()
        );

        MultipartBody requestBody = MultipartBody.builder()
            .addPart("files", "f", MediaType.TEXT_PLAIN_TYPE, applicationFile)
            .build();

        Execution execution = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs-small-files", requestBody, true);

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat((String) executionOutputs(tenantId, execution.getId()).get("o")).startsWith("kestra://");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs-small-files.yaml" }, tenantId = "triggerexecutioninputzerobyte")
    void shouldTriggerExecutionWhenRequiredFileInputIsZeroBytes() {
        String tenantId = "triggerexecutioninputzerobyte";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        MultipartBody requestBody = MultipartBody.builder()
            .addPart("files", "f", MediaType.TEXT_PLAIN_TYPE, new byte[0])
            .build();

        Execution execution = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs-small-files", requestBody, true);

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs-small-files.yaml" }, tenantId = "triggerexecutioninputurifilenames")
    void shouldTriggerExecutionWhenFileInputNameNeedsUriEncoding() {
        String tenantId = "triggerexecutioninputurifilenames";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Map<String, String> fileNames = Map.of(
            "my report.csv", "my%20report.csv",
            "100%.csv", "100%25.csv",
            "[draft].csv", "%5Bdraft%5D.csv",
            "report.csv", "report.csv",
            "résultat.csv", "résultat.csv"
        );

        fileNames.forEach((fileName, encodedFileName) ->
        {
            MultipartBody requestBody = MultipartBody.builder()
                .addPart("f", fileName, MediaType.TEXT_PLAIN_TYPE, "content".getBytes(StandardCharsets.UTF_8))
                .build();

            Execution execution = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs-small-files", requestBody, true);

            assertThat(execution.getState().getCurrent()).as(fileName).isEqualTo(State.Type.SUCCESS);
            String input = (String) execution.getInputs().get("f");
            assertThat(input).as(fileName).endsWith("/" + encodedFileName);
            URI inputUri = URI.create(input);
            assertThat(inputUri.getPath()).as(fileName).endsWith("/" + fileName);
            assertThat(storageInterface.exists(tenantId, null, inputUri)).as(fileName).isTrue();
        });
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "invalidinputs")
    void invalidInputs() {
        String tenantId = "invalidinputs";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        MultipartBody.Builder builder = MultipartBody.builder()
            .addPart("validatedString", "B-failed");
        inputs.forEach((s, o) -> builder.addPart(s, o instanceof String str ? str : null));

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs", builder.build(), false)
        );

        String response = e.getResponse().getBody(String.class).orElseThrow();

        assertThat(response).contains("Invalid entity");
        assertThat(response).contains("Invalid value for input `validatedString`");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs-ion-file.yaml" }, tenantId = "ioninputfile")
    void shouldRejectFileUploadOnIonInput() {
        String tenantId = "ioninputfile";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        MultipartBody requestBody = MultipartBody.builder()
            .addPart("payload", "data.ion", MediaType.TEXT_PLAIN_TYPE, "{name:\"Ada\"}".getBytes(StandardCharsets.UTF_8))
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs-ion-file", requestBody, false)
        );

        String response = e.getResponse().getBody(String.class).orElseThrow();

        assertThat(response).contains("Invalid entity");
        assertThat(response).contains("Invalid value for input `payload`");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "triggerexecutionandwait")
    void triggerExecutionAndWait() {
        String tenantId = "triggerexecutionandwait";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = triggerExecutionInputsFlowExecution(tenantId, true);

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(result.getTaskRunList().size()).isEqualTo(13);

        var subExecutions = executionRepositoryInterface.findLoopSubExecutions(result.getTenantId(), result.getId(), null);
        assertThat(subExecutions).hasSize(3);
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "getexecution")
    void getExecution() {
        String tenantId = "getexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false);
        awaitExecution(result.getId());

        // Get the triggered execution by execution id
        Execution foundExecution = client.retrieve(
            GET("/api/v1/%s/executions/".formatted(tenantId) + result.getId()),
            Execution.class
        ).block();

        assertThat(foundExecution).isNotNull();
        assertThat(foundExecution.getId()).isEqualTo(result.getId());
        assertThat(foundExecution.getNamespace()).isEqualTo(result.getNamespace());
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows(value = { "flows/valids/minimal-bis.yaml" }, tenantId = "searchexecutionsbyflowid")
    void searchExecutionsByFlowId() throws TimeoutException {
        String tenantId = "searchexecutionsbyflowid";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        String namespace = "io.kestra.tests.minimal.bis";
        String flowId = "minimal-bis";

        PagedResults<Execution> executionsBefore = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions?namespace=" + namespace + "&flowId=" + flowId),
            Argument.of(PagedResults.class, Execution.class)
        );

        assertThat(executionsBefore.getTotal()).isEqualTo(0L);

        triggerExecutionExecution(tenantId, namespace, flowId, MultipartBody.builder().addPart("string", "myString").build(), false);

        // Wait for execution indexation
        Await.until(() -> executionRepositoryInterface.findByFlowId(tenantId, namespace, flowId, Pageable.from(1)).size() == 1, Duration.ofMillis(100), Duration.ofMillis(10));
        PagedResults<Execution> executionsAfter = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions?namespace=" + namespace + "&flowId=" + flowId),
            Argument.of(PagedResults.class, Execution.class)
        );

        assertThat(executionsAfter.getTotal()).isEqualTo(1L);
    }

    @Test
    void shouldSendStartEventBeforeLookupWhenFollowingUnknownExecution() {
        String tenantId = "followunknownexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        for (String endpoint : List.of("/follow", "/follow-dependencies")) {
            List<Event<ExecutionStatusEvent>> received = new CopyOnWriteArrayList<>();
            AtomicReference<Long> startedAfter = new AtomicReference<>();
            long begin = System.currentTimeMillis();

            assertThatThrownBy(
                () -> sseClient
                    .eventStream("/api/v1/%s/executions/does-not-exist%s".formatted(tenantId, endpoint), ExecutionStatusEvent.class)
                    .doOnNext(event ->
                    {
                        received.add(event);
                        startedAfter.compareAndSet(null, System.currentTimeMillis() - begin);
                    })
                    .collectList()
                    .block(Duration.ofSeconds(30))
            )
                .isInstanceOf(ResponseClosedException.class);

            assertThat(received).extracting(Event::getId).containsExactly("start");
            // the start event must not wait for the 10s lookup, otherwise the connection is only established once it ends
            assertThat(startedAfter.get()).isLessThan(5_000L);
        }
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "triggerexecutionandfollowexecution")
    void triggerExecutionAndFollowExecution() {
        String tenantId = "triggerexecutionandfollowexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = triggerExecutionInputsFlowExecution(tenantId, false);

        List<Event<Execution>> results = sseClient
            .eventStream("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/follow", Execution.class)
            .collectList()
            .block();

        assertThat(results).isNotNull();
        assertThat(results.size()).isGreaterThan(0);
        assertThat(results.getLast().getData().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(results.getFirst().getId()).isEqualTo("start");
        assertThat(results.getLast().getId()).isEqualTo("end");

        // check that a second call work: calling follow on an already terminated execution.
        results = sseClient
            .eventStream("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/follow", Execution.class)
            .collectList()
            .block();

        assertThat(results).isNotNull();
        assertThat(results.size()).isGreaterThan(0);
        assertThat(results.getLast().getData().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(results.getFirst().getId()).isEqualTo("start");
        assertThat(results.getLast().getId()).isEqualTo("end");
    }

    @Test
    @LoadFlows({ "flows/valids/loop-nested.yaml" })
    void evalTaskRunExpression() throws TimeoutException, QueueException {
        Execution execution = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "loop-nested", Duration.ofSeconds(60));

        ExecutionController.EvalResult result = this.evalTaskRunExpression(execution, "my simple string", 0);
        assertThat(result.getResult()).isEqualTo("my simple string");

        result = this.evalTaskRunExpression(execution, "{{ taskrun.id }}", 0);
        assertThat(result.getResult()).isEqualTo(execution.getTaskRunList().getFirst().getId());

        result = this.evalTaskRunExpression(execution, "{{ missing }}", 0);
        assertThat(result.getResult()).isNull();
        assertThat(result.getError()).contains("Unable to find `missing` used in the expression `{{ missing }}` at line 1");
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/loop-multiple.yaml" })
    void searchExecutionsShouldFilterLoopByTaskId() throws TimeoutException, QueueException {
        // Given a flow with two Loop tasks (loop1 + loop2), each producing 3 iterations
        Execution execution = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "loop-multiple");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // When searching LOOP-kind executions scoped to a single loop task's taskId
        PagedResults<Execution> loop1Results = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search?filters[parentId][EQUALS]=%s&filters[kind][EQUALS]=LOOP&filters[taskId][EQUALS]=loop1".formatted(TENANT_ID, execution.getId())),
            Argument.of(PagedResults.class, Execution.class)
        );
        PagedResults<Execution> loop2Results = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search?filters[parentId][EQUALS]=%s&filters[kind][EQUALS]=LOOP&filters[taskId][EQUALS]=loop2".formatted(TENANT_ID, execution.getId())),
            Argument.of(PagedResults.class, Execution.class)
        );

        // Then each loop task's iterations are returned in isolation from the other loop's
        assertThat(loop1Results.getTotal()).isEqualTo(3L);
        assertThat(loop1Results.getResults()).allMatch(e -> "loop1".equals(e.getLoopRun().taskId()));
        assertThat(loop2Results.getTotal()).isEqualTo(3L);
        assertThat(loop2Results.getResults()).allMatch(e -> "loop2".equals(e.getLoopRun().taskId()));
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/inputs.yaml",
            "flows/valids/encrypted-string.yaml" },
        tenantId = "evaltaskrunexpressionkeepencryptedvalues"
    )
    void evalTaskRunExpressionKeepEncryptedValues() throws TimeoutException, QueueException {
        String tenantId = "evaltaskrunexpressionkeepencryptedvalues";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "encrypted-string");

        ExecutionController.EvalResult result = this.evalTaskRunExpression(execution, "{{outputs.hello.value}}", 0);
        Map<String, Object> resultMap = null;
        try {
            resultMap = JacksonMapper.toMap(result.getResult());
        } catch (JsonProcessingException e) {
            throw new AssertionError("Evaluation result is not a map. Probably due to output decryption being performed while it shouldn't for such feature.");
        }
        assertThat(resultMap.get("type")).isEqualTo(EncryptedString.TYPE);
        assertThat(resultMap.get("value")).isNotNull();

        execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "inputs", null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));

        result = this.evalTaskRunExpression(execution, "{{inputs.secret}}", 0);
        try {
            resultMap = JacksonMapper.toMap(result.getResult());
        } catch (JsonProcessingException e) {
            throw new AssertionError("Evaluation result is not a map. Probably due to output decryption being performed while it shouldn't for such feature.");
        }
        assertThat(resultMap.get("value")).isNotEqualTo(inputs.get("secret"));
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-plugin.yaml" }, tenantId = "triggerencrypted")
    void triggerEncrypted() throws InterruptedException, InternalException {
        String tenantId = "triggerencrypted";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        CountDownLatch queueCount = new CountDownLatch(1);
        AtomicReference<String> executionId = new AtomicReference<>();
        executionEventQueue.addListener(execution ->
        {
            if (execution.flowId().equals("webhook-plugin") && execution.eventType() == ExecutionEventType.TERMINATED) {
                executionId.set(execution.executionId());
                queueCount.countDown();
            }
        });

        var response = client.toBlocking().exchange(
            PUT(
                "/api/v1/triggerencrypted/executions/webhook/io.kestra.tests/webhook-plugin/case1",
                "{\"test\": \"data\"}"
            ),
            String.class
        );

        assertThat((Object) response.getStatus()).isEqualTo(HttpStatus.OK);

        assertTrue(queueCount.await(10, TimeUnit.SECONDS));
        var execution = awaitExecution(executionId.get());

        // the output is automatically decrypted so the return has the decrypted value of the hello task output
        TaskRun returnTask = execution.findTaskRunsByTaskId("return").getFirst().toBuilder().tenantId(tenantId).build(); // API didn't include the tenantId in the response
        Map<String, Object> outputs = taskOutputService.getOutputs(returnTask);
        assertThat(Objects.requireNonNull(outputs).get("value")).isEqualTo("Hello World");

        // the output of a trigger is also decrypted automatically
        TaskRun outTask = execution.findTaskRunsByTaskId("out").getFirst().toBuilder().tenantId(tenantId).build(); // API didn't include the tenantId in the response
        outputs = taskOutputService.getOutputs(outTask);
        assertThat(((Map<String, String>) Objects.requireNonNull(outputs).get("values")).get("encrypted")).isEqualTo("super-secret");
    }

    @Test
    @LoadFlows(value = { "flows/valids/restart_with_inputs.yaml" }, tenantId = "restartexecutionfromunknowntaskid")
    void restartExecutionFromUnknownTaskId() throws TimeoutException, QueueException {
        String tenantId = "restartexecutionfromunknowntaskid";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        final String flowId = "restart_with_inputs";
        final String referenceTaskId = "unknownTaskId";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, flowId, null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/" + tenantId + "/executions/" + parentExecution.getId() + "/actions/replay?taskRunId=" + referenceTaskId, ImmutableMap.of()),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).isPresent()).isTrue();
        assertThat(e.getResponse().getBody(String.class).get()).contains("Task run id 'unknownTaskId' not found in execution");
    }

    @Test
    @LoadFlows(value = { "flows/valids/restart_with_inputs.yaml" }, tenantId = "restartexecutionwithnofailure")
    void restartExecutionWithNoFailure() throws TimeoutException, QueueException {
        String tenantId = "restartexecutionwithnofailure";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        final String flowId = "restart_with_inputs";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, flowId, null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/" + tenantId + "/executions/" + parentExecution.getId() + "/actions/restart", ImmutableMap.of()),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getResponse().getBody(String.class).isPresent()).isTrue();
        assertThat(e.getResponse().getBody(String.class).get()).contains("Cannot restart execution: current state is 'SUCCESS', expected terminated.");
    }

    @Test
    @LoadFlows(value = { "flows/valids/restart_with_inputs.yaml" }, tenantId = "restartexecutionfromtaskid")
    void restartExecutionFromTaskId() throws Exception {
        String tenantId = "restartexecutionfromtaskid";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        final String flowId = "restart_with_inputs";
        final String referenceTaskId = "instant";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, flowId, null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));

        Optional<Flow> flow = flowRepositoryInterface.findById(tenantId, TESTS_FLOW_NS, flowId);

        assertThat(flow.isPresent()).isTrue();

        // Run child execution starting from a specific task and wait until it finishes
        Thread.sleep(100);

        Execution createdChildExec = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/" + tenantId + "/executions/" + parentExecution.getId() + "/actions/replay?taskRunId="
                        + parentExecution.findTaskRunByTaskIdAndValue(referenceTaskId, List.of()).getId(),
                    ImmutableMap.of()
                ),
            Execution.class
        );
        assertThat(createdChildExec).isNotNull();

        Execution finishedChildExecution = runnerUtils.awaitChildExecution(
            flow.get(),
            parentExecution,
            Duration.ofSeconds(15)
        );

        assertThat(finishedChildExecution).isNotNull();
        assertThat(finishedChildExecution.getParentId()).isEqualTo(parentExecution.getId());
        assertThat(finishedChildExecution.getTaskRunList().size()).isEqualTo(5);
        assertThat(finishedChildExecution.getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();

        IntStream
            .range(0, 3)
            .mapToObj(value -> finishedChildExecution.getTaskRunList().get(value))
            .forEach(taskRun -> assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS));

        finishedChildExecution
            .getTaskRunList()
            .stream()
            .map(TaskRun::getState)
            .forEach(state -> assertThat(state.getCurrent()).isEqualTo(State.Type.SUCCESS));
    }

    @Test
    @LoadFlows({ "flows/valids/condition_with_input.yaml" })
    void replayExecutionWithNewInputs() throws Exception {
        final String flowId = "condition_with_input";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(
            TENANT_ID, TESTS_FLOW_NS, flowId, null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, Map.of("condition", "fail"))
        );

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(Type.FAILED);

        Optional<Flow> flow = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, flowId);

        assertThat(flow.isPresent()).isTrue();

        // Run child execution starting from a specific task and wait until it finishes
        Thread.sleep(100);

        MultipartBody multipartBody = MultipartBody.builder()
            .addPart("condition", "success")
            .build();

        Execution replay = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + parentExecution.getId() + "/actions/replay-with-inputs", multipartBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        assertThat(replay).isNotNull();

        Execution finishedChildExecution = runnerUtils.awaitChildExecution(
            flow.get(),
            parentExecution,
            Duration.ofSeconds(15)
        );

        assertThat(finishedChildExecution).isNotNull();
        assertThat(finishedChildExecution.getParentId()).isEqualTo(parentExecution.getId());
        assertThat(finishedChildExecution.getTaskRunList().size()).isEqualTo(2);

        finishedChildExecution
            .getTaskRunList()
            .stream()
            .map(TaskRun::getState)
            .forEach(state -> assertThat(state.getCurrent()).isIn(State.Type.SUCCESS, State.Type.SKIPPED));
    }

    @Test
    @LoadFlows({ "flows/valids/replay-output-overrides.yaml" })
    void shouldReadOverriddenOutputsWithoutRunningUpstreamTaskAgainWhenReplayingWithOverrides() throws Exception {
        Execution failed = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "replay-output-overrides");
        assertThat(failed.getState().getCurrent()).isEqualTo(Type.FAILED);

        replayWithOverrides(failed, "adjust", "fetch", Map.of("values", Map.of("code", "KR-0412", "region", "us")));
        Flow flow = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "replay-output-overrides").orElseThrow();
        Execution replay = runnerUtils.awaitChildExecution(flow, failed, Duration.ofSeconds(15));

        assertThat(replay.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        assertThat(replay.findTaskRunsByTaskId("fetch").getFirst().getAttempts()).isEqualTo(failed.findTaskRunsByTaskId("fetch").getFirst().getAttempts());
        assertThat(outputsOf(replay, "notify")).containsEntry("value", "KR-0412 in us");
        assertThat(outputsOf(failed, "fetch")).containsEntry("values", Map.of("code", "KR-0412 ", "region", "eu"));
        TaskRun reusedFetch = replay.findTaskRunsByTaskId("fetch").getFirst();
        Await.until(
            () -> logRepository.findByExecutionIdAndTaskId(TENANT_ID, replay.getId(), "fetch", Level.WARN).stream()
                .anyMatch(
                    log -> reusedFetch.getId().equals(log.getTaskRunId())
                        && log.getAttemptNumber() == reusedFetch.getAttempts().size() - 1
                        && log.getMessage().contains(failed.getId())
                ),
            Duration.ofMillis(100),
            Duration.ofSeconds(10)
        );
    }

    @Test
    @LoadFlows({ "flows/valids/replay-output-overrides.yaml" })
    void shouldRefuseOverrideOfTaskRunTheReplayRunsAgain() throws Exception {
        Execution failed = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "replay-output-overrides");

        var exception = assertThrows(HttpClientResponseException.class, () -> replayWithOverrides(failed, "fetch", "adjust", Map.of("value", "x")));

        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(exception.getResponse().getBody(String.class).orElse("")).contains("are not reused by the replay");
    }

    private void replayWithOverrides(Execution execution, String fromTaskId, String overriddenTaskId, Map<String, Object> outputs) {
        client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/main/executions/%s/actions/replay?taskRunId=%s".formatted(execution.getId(), execution.findTaskRunsByTaskId(fromTaskId).getFirst().getId()),
                Map.of("outputs", Map.of(execution.findTaskRunsByTaskId(overriddenTaskId).getFirst().getId(), outputs))
            ),
            Execution.class
        );
    }

    private Map<String, Object> outputsOf(Execution execution, String taskId) throws InternalException {
        return taskOutputService.getOutputs(execution.findTaskRunsByTaskId(taskId).getFirst().toBuilder().tenantId(TENANT_ID).build());
    }

    @Test
    void shouldIndexReplayedInputsUnderTheNewExecutionWhenReplayingWithInputs() throws Exception {
        // Given
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            inputs:
              - id: s_string
                type: STRING
                searchable: true
            tasks:
              - id: log
                type: io.kestra.plugin.core.log.Log
                message: "{{ inputs.s_string }}"
            """.formatted(flowId, TESTS_FLOW_NS);
        flowRepositoryInterface.create(GenericFlow.fromYaml(MAIN_TENANT, source));
        Execution original = runnerUtils.runOne(
            MAIN_TENANT, TESTS_FLOW_NS, flowId, null,
            (flow, execution) -> flowIO.readExecutionInputs(flow, execution, Map.of("s_string", "Cust-12"))
        );

        // When
        Execution replay = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/" + original.getId() + "/actions/replay-with-inputs",
                    MultipartBody.builder().addPart("s_string", "Replayed-1").build()
                )
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        // Then
        assertThat(searchableDataRepository.findById(MAIN_TENANT, original.getId(), "s_string"))
            .contains(new SearchableData(MAIN_TENANT, original.getId(), "s_string", "Cust-12"));
        assertThat(searchableDataRepository.findById(MAIN_TENANT, replay.getId(), "s_string"))
            .contains(new SearchableData(MAIN_TENANT, replay.getId(), "s_string", "Replayed-1"));
    }

    @Test
    @LoadFlows({ "flows/valids/condition_with_input.yaml" })
    void replayExecutionFromTaskIdWithInputs() throws Exception {
        final String flowId = "condition_with_input";
        final String referenceTaskId = "fail";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(
            TENANT_ID, TESTS_FLOW_NS, flowId, null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, Map.of("condition", "fail"))
        );

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(Type.FAILED);

        Optional<Flow> flow = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, flowId);

        assertThat(flow.isPresent()).isTrue();

        // Run child execution starting from a specific task and wait until it finishes
        Thread.sleep(100);

        MultipartBody multipartBody = MultipartBody.builder()
            .addPart("condition", "success")
            .build();

        Execution replay = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/" + parentExecution.getId() + "/actions/replay-with-inputs?taskRunId="
                        + parentExecution.findTaskRunByTaskIdAndValue(referenceTaskId, List.of()).getId(),
                    multipartBody
                )
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        assertThat(replay).isNotNull();

        Execution finishedChildExecution = runnerUtils.awaitChildExecution(
            flow.get(),
            parentExecution,
            Duration.ofSeconds(15)
        );

        assertThat(finishedChildExecution).isNotNull();
        assertThat(finishedChildExecution.getParentId()).isEqualTo(parentExecution.getId());
        assertThat(finishedChildExecution.getTaskRunList().size()).isEqualTo(2);
        assertThat(finishedChildExecution.getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();

        finishedChildExecution
            .getTaskRunList()
            .stream()
            .map(TaskRun::getState)
            .forEach(state -> assertThat(state.getCurrent()).isIn(State.Type.SUCCESS, State.Type.SKIPPED));
    }

    @Test
    void shouldEvaluateChecksAgainOnRestartAndReplay() throws TimeoutException {
        String tenantId = TENANT_ID;
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        String flowId = "restart-replay-checks";
        client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/%s/flows".formatted(tenantId), """
                    id: %s
                    namespace: io.kestra.tests.checks

                    inputs:
                      - id: size
                        type: INT
                        defaults: 200

                    checks:
                      - when: "{{ inputs.size <= 100 }}"
                        message: The size can't be more than 100
                        behavior: FAIL_EXECUTION

                    tasks:
                      - id: resize
                        type: io.kestra.plugin.core.log.Log
                        message: "Resizing to {{ inputs.size }}"
                    """.formatted(flowId)
            ).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );

        Execution failed = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/io.kestra.tests.checks/%s".formatted(tenantId, flowId), MultipartBody.builder().addPart("size", "200").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        Await.until(() -> executionRepositoryInterface.findById(tenantId, failed.getId()).map(e -> e.getState().isFailed()).orElse(false), Duration.ofMillis(100), Duration.ofSeconds(10));

        HttpClientResponseException restart = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.POST("/api/v1/%s/executions/%s/actions/restart".formatted(tenantId, failed.getId()), null), Execution.class)
        );
        assertEquals(HttpStatus.CONFLICT, restart.getStatus());
        assertThat(restart.getMessage()).contains("The size can't be more than 100");

        Execution replay = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/replay".formatted(tenantId, failed.getId()), null),
            Execution.class
        );
        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertTrue(replay.getTaskRunList() == null || replay.getTaskRunList().isEmpty());

        Execution replayWithValidInputs = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/replay-with-inputs".formatted(tenantId, failed.getId()), MultipartBody.builder().addPart("size", "50").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        Await.until(
            () -> executionRepositoryInterface.findById(tenantId, replayWithValidInputs.getId()).map(e -> e.getState().isSuccess()).orElse(false),
            Duration.ofMillis(100), Duration.ofSeconds(10)
        );
    }

    @Test
    void shouldSkipCreationOnlyChecksOnRestartAndSameInputReplay() throws TimeoutException {
        String tenantId = TENANT_ID;
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        String flowId = "creation-only-checks";
        client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/%s/flows".formatted(tenantId), """
                    id: %s
                    namespace: io.kestra.tests.checks

                    inputs:
                      - id: size
                        type: INT
                        defaults: 200

                    checks:
                      - when: "{{ inputs.size <= 100 }}"
                        message: The size can't be more than 100
                        behavior: FAIL_EXECUTION
                        evaluateOn: CREATION

                    tasks:
                      - id: resize
                        type: io.kestra.plugin.core.log.Log
                        message: "Resizing to {{ inputs.size }}"
                    """.formatted(flowId)
            ).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );

        Execution failed = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/io.kestra.tests.checks/%s".formatted(tenantId, flowId), MultipartBody.builder().addPart("size", "200").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        Await.until(() -> executionRepositoryInterface.findById(tenantId, failed.getId()).map(e -> e.getState().isFailed()).orElse(false), Duration.ofMillis(100), Duration.ofSeconds(10));

        Execution replaySameInputs = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/replay".formatted(tenantId, failed.getId()), null),
            Execution.class
        );
        Await.until(
            () -> executionRepositoryInterface.findById(tenantId, replaySameInputs.getId()).map(e -> e.getState().isSuccess()).orElse(false),
            Duration.ofMillis(100), Duration.ofSeconds(10)
        );

        Execution replayNewFailingInputs = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/replay-with-inputs".formatted(tenantId, failed.getId()), MultipartBody.builder().addPart("size", "300").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        assertThat(replayNewFailingInputs.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertTrue(replayNewFailingInputs.getTaskRunList() == null || replayNewFailingInputs.getTaskRunList().isEmpty());

        client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/%s/actions/restart".formatted(tenantId, failed.getId()), null),
            Execution.class
        );
        Await.until(
            () -> executionRepositoryInterface.findById(tenantId, failed.getId()).map(e -> e.getState().isSuccess()).orElse(false),
            Duration.ofMillis(100), Duration.ofSeconds(10)
        );
    }

    @Test
    void shouldReturnNotFoundWhenReplayWithInputsCalledOnUnknownExecution() {
        MultipartBody multipartBody = MultipartBody.builder()
            .addPart("condition", "success")
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/main/executions/notfound/actions/replay-with-inputs", multipartBody)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/replay-loop.yaml" })
    void restartExecutionFromTaskIdWithSequential() throws Exception {
        final String flowId = "replay-loop";
        final String referenceTaskId = "2_end";

        // Run execution until it ends
        Execution parentExecution = runnerUtils.runOne(
            TENANT_ID, TESTS_FLOW_NS, flowId, null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs)
        );

        Optional<Flow> flow = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, flowId);
        assertThat(flow.isPresent()).isTrue();

        // Replay from 2_end (which is in the parent execution's task run list)
        Thread.sleep(100);

        Execution createdChildExec = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/" + parentExecution.getId() + "/actions/replay?taskRunId=" + parentExecution.findTaskRunByTaskIdAndValue(referenceTaskId, List.of()).getId(),
                    ImmutableMap.of()
                ),
            Execution.class
        );

        assertThat(createdChildExec).isNotNull();

        // Wait for the replayed child execution to complete.
        // We filter by kind != LOOP to distinguish the replayed child from loop sub-executions.
        Execution restarted = runnerUtils.awaitFlowExecution(
            e -> parentExecution.getId().equals(e.getParentId())
                && e.getKind() != ExecutionKind.LOOP
                && e.getState().isTerminated(),
            TENANT_ID, TESTS_FLOW_NS, flowId,
            Duration.ofSeconds(30)
        );

        assertThat(restarted.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        // Parent history [CREATED, RUNNING, SUCCESS] + RESTARTED + RUNNING + SUCCESS = 6
        assertThat(restarted.getState().getHistories()).hasSize(6);
        assertThat(restarted.getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();
        assertThat(restarted.getTaskRunList()).hasSize(2);
        assertThat(restarted.getId()).isNotEqualTo(parentExecution.getId());

        // 1_each (Loop) is kept as SUCCESS and not re-run, so no new sub-executions are created for the restarted execution
        var subExecutions = executionRepositoryInterface.findLoopSubExecutions(restarted.getTenantId(), restarted.getId(), null);
        assertThat(subExecutions).hasSize(0);
    }

    @Test
    @LoadFlows({ "flows/valids/restart_last_failed.yaml" })
    void shouldRestartExecutionFromLastFailedWhenRestartSucceeds() throws TimeoutException, QueueException {
        final String flowId = "restart_last_failed";

        // Run execution until it ends
        Execution firstExecution = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, flowId, null, (BiFunction<FlowInterface, Execution, Map<String, Object>>) null);

        assertThat(firstExecution.getTaskRunList().get(2).getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(firstExecution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        // Update task's command to make second execution successful
        Optional<Flow> flow = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, flowId);
        assertThat(flow.isPresent()).isTrue();

        // Restart execution and wait until it finishes
        HttpResponse<Execution> restartedExec = client.toBlocking().exchange(
            HttpRequest
                .POST("/api/v1/main/executions/" + firstExecution.getId() + "/actions/restart", ImmutableMap.of()),
            Execution.class
        );

        assertThat(restartedExec.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(restartedExec.body()).isNotNull();
        assertThat(restartedExec.body().getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();

        Execution finishedRestartedExecution = runnerUtils.awaitExecution(
            execution -> execution.getTaskRunList().size() == 4 && execution.getState().isTerminated(),
            firstExecution.withTenantId(TENANT_ID), // the endpoint didn't return the tenantId
            Duration.ofSeconds(15)
        );

        assertThat(finishedRestartedExecution).isNotNull();
        assertThat(finishedRestartedExecution.getId()).isEqualTo(firstExecution.getId());
        assertThat(finishedRestartedExecution.getParentId()).isNull();
        assertThat(finishedRestartedExecution.getTaskRunList().size()).isEqualTo(4);
        assertThat(finishedRestartedExecution.getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();

        IntStream
            .range(0, 2)
            .mapToObj(value -> finishedRestartedExecution.getTaskRunList().get(value)).forEach(taskRun ->
            {
                assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

                assertThat(finishedRestartedExecution.getTaskRunList().get(2).getState().getHistories().stream().anyMatch(it -> it.getState() == Type.RESTARTED)).isTrue();
            });

        assertThat(finishedRestartedExecution.getTaskRunList().getFirst().getAttempts().size()).isEqualTo(1);
        assertThat(finishedRestartedExecution.getTaskRunList().get(1).getAttempts().size()).isEqualTo(1);
        assertThat(finishedRestartedExecution.getTaskRunList().get(2).getAttempts().size()).isEqualTo(2);
        assertThat(finishedRestartedExecution.getTaskRunList().get(3).getAttempts().size()).isEqualTo(1);

        finishedRestartedExecution
            .getTaskRunList()
            .stream()
            .map(TaskRun::getState)
            .forEach(state -> assertThat(state.getCurrent()).isEqualTo(State.Type.SUCCESS));
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "downloadinternalstoragefilefromexecution")
    void downloadInternalStorageFileFromExecution() throws TimeoutException, QueueException {
        String tenantId = "downloadinternalstoragefilefromexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "inputs", null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));
        assertThat(execution.getTaskRunList()).hasSize(13);

        String path = (String) execution.getInputs().get("file");

        String file = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file?path=" + path),
            String.class
        );

        assertThat(file).isEqualTo("hello");

        FileMetas metas = client.retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file/metas?path=" + path),
            FileMetas.class
        ).block();

        assertThat(metas).isNotNull();
        assertThat(metas.getSize()).isEqualTo(5L);

        String newExecutionId = IdUtils.create();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET(
                    "/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file?path=" + path.replace(
                        execution.getId(),
                        newExecutionId
                    )
                ),
                String.class
            )
        );

        // we redirect to good execution (that doesn't exist, so 404)
        assertThat(e.getStatus().getCode()).isEqualTo(404);
        assertThat(e.getMessage()).contains("execution id '" + newExecutionId + "'");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "previewinternalstoragefilefromexecution")
    void previewInternalStorageFileFromExecution() throws TimeoutException, QueueException {
        String tenantId = "previewinternalstoragefilefromexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution defaultExecution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "inputs", null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, inputs));
        assertThat(defaultExecution.getTaskRunList()).hasSize(13);

        String defaultPath = (String) defaultExecution.getInputs().get("file");

        String defaultFile = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + defaultExecution.getId() + "/file/preview?path=" + defaultPath),
            String.class
        );

        assertThat(defaultFile).contains("hello");

        Map<String, Object> latin1FileInputs = ImmutableMap.<String, Object> builder()
            .put("failed", "NO")
            .put("string", "myString")
            .put("int", "42")
            .put("float", "42.42")
            .put("instant", "2019-10-06T18:27:49Z")
            .put("file", Objects.requireNonNull(ExecutionControllerTest.class.getClassLoader().getResource("data/iso88591.txt")).getPath())
            .put("secret", "secret")
            .put("array", "[1, 2, 3]")
            .put("json1", "{}")
            .put("yaml1", "{}")
            .build();

        Execution latin1Execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "inputs", null, (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, latin1FileInputs));
        assertThat(latin1Execution.getTaskRunList()).hasSize(13);

        String latin1Path = (String) latin1Execution.getInputs().get("file");

        String latin1File = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + latin1Execution.getId() + "/file/preview?path=" + latin1Path + "&encoding=ISO-8859-1"),
            String.class
        );

        assertThat(latin1File).contains("Düsseldorf");

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                GET("/api/v1/" + tenantId + "/executions/" + latin1Execution.getId() + "/file/preview?path=" + latin1Path + "&encoding=foo"),
                String.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getMessage()).contains("using encoding 'foo'");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" }, tenantId = "previewlocalfilefromexecution")
    void previewLocalFileFromExecution() throws TimeoutException, QueueException, IOException {
        String tenantId = "previewlocalfilefromexecution";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        HashMap<String, Object> newInputs = new HashMap<>(InputsTest.inputs);
        URI file = createFile();
        newInputs.put("file", file);

        Execution execution = runnerUtils.runOne(
            tenantId,
            "io.kestra.tests",
            "inputs",
            null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, newInputs)
        );
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // get the metadata of the file
        FileMetas metas = client.retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file/metas?path=" + file),
            FileMetas.class
        ).block();
        assertThat(metas).isNotNull();
        assertThat(metas.getSize()).isEqualTo(11L);

        // preview the file
        Map<String, Object> preview = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file/preview?path=" + file),
            Map.class
        );
        assertThat(preview).isNotNull();
        assertThat(preview).containsEntry("extension", "txt");
        assertThat(preview).containsEntry("content", "Hello World");

        // download the file
        String content = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file?path=" + file),
            String.class
        );
        assertThat(content).isEqualTo("Hello World");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" })
    void previewNsFileFromExecution() throws TimeoutException, QueueException, IOException, URISyntaxException {
        String tenantId = MAIN_TENANT;
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        HashMap<String, Object> newInputs = new HashMap<>(InputsTest.inputs);
        createNsFile("io.kestra.tests", "Hello World");
        URI file = URI.create("nsfile:///file.txt");
        newInputs.put("file", file);

        Execution execution = runnerUtils.runOne(
            tenantId,
            "io.kestra.tests",
            "inputs",
            null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, newInputs)
        );
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // get the metadata of the file
        FileMetas metas = client.retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file/metas?path=" + file),
            FileMetas.class
        ).block();
        assertThat(metas).isNotNull();
        assertThat(metas.getSize()).isEqualTo(11L);

        // preview the file
        Map<String, Object> preview = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file/preview?path=" + file),
            Map.class
        );
        assertThat(preview).isNotNull();
        assertThat(preview).containsEntry("extension", "txt");
        assertThat(preview).containsEntry("content", "Hello World");

        // download the file
        String content = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/" + execution.getId() + "/file?path=" + file),
            String.class
        );
        assertThat(content).isEqualTo("Hello World");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" })
    void shouldServeNsFileOfAnotherNamespaceWhenAuthorityIsSet() throws TimeoutException, QueueException, IOException, URISyntaxException {
        when(tenantService.resolveTenant()).thenReturn(MAIN_TENANT);
        createNsFile("io.kestra.tests", "same path in the execution namespace");
        createNsFile("io.kestra.others", "other");
        URI file = URI.create("nsfile://io.kestra.others/file.txt");
        HashMap<String, Object> newInputs = new HashMap<>(InputsTest.inputs);
        newInputs.put("file", file);

        Execution execution = runnerUtils.runOne(
            MAIN_TENANT,
            "io.kestra.tests",
            "inputs",
            null,
            (flow, execution1) -> flowIO.readExecutionInputs(flow, execution1, newInputs)
        );
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        String path = URLEncoder.encode(file.toString(), StandardCharsets.UTF_8);
        String baseUri = "/api/v1/" + MAIN_TENANT + "/executions/" + execution.getId();
        FileMetas metas = client.toBlocking().retrieve(GET(baseUri + "/file/metas?path=" + path), FileMetas.class);
        assertThat(metas.getSize()).isEqualTo(5L);
        Map<String, Object> preview = client.toBlocking().retrieve(GET(baseUri + "/file/preview?path=" + path), Map.class);
        assertThat(preview).containsEntry("content", "other");
        String content = client.toBlocking().retrieve(GET(baseUri + "/file?path=" + path), String.class);
        assertThat(content).isEqualTo("other");
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/webhook.yaml" })
    void webhook() {
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();

        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key + "?name=john&age=12&age=13",
                    ImmutableMap.of("a", 1, "b", true)
                ),
            Execution.class
        );

        assertThat(((Map<String, Object>) execution.getTrigger().getVariables().get("body")).get("a")).isEqualTo(1);
        assertThat((Boolean) ((Map<String, Object>) execution.getTrigger().getVariables().get("body")).get("b")).isTrue();
        assertThat(((Map<String, Object>) execution.getTrigger().getVariables().get("parameters")).get("name")).isEqualTo(List.of("john"));
        assertThat(((Map<String, List<String>>) execution.getTrigger().getVariables().get("parameters")).get("age")).containsExactlyInAnyOrder("12", "13");
        assertThat(execution.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution.getId()),
            new Label(Label.FROM, "trigger"),
            new Label("flow-label-1", "flow-label-1"),
            new Label("flow-label-2", "flow-label-2")
        );

        execution = client.toBlocking().retrieve(
            HttpRequest
                .PUT(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key,
                    Collections.singletonList(ImmutableMap.of("a", 1, "b", true))
                ),
            Execution.class
        );

        assertThat(((List<Map<String, Object>>) execution.getTrigger().getVariables().get("body")).getFirst().get("a")).isEqualTo(1);
        assertThat((Boolean) ((List<Map<String, Object>>) execution.getTrigger().getVariables().get("body")).getFirst().get("b")).isTrue();

        execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key,
                    "bla"
                ),
            Execution.class
        );

        assertThat(execution.getTrigger().getVariables().get("body")).isEqualTo("bla");

        execution = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key),
            Execution.class
        );
        assertThat(execution.getTrigger().getVariables().get("body")).isNull();

        execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key,
                    "{\\\"a\\\":\\\"\\\",\\\"b\\\":{\\\"c\\\":{\\\"d\\\":{\\\"e\\\":\\\"\\\",\\\"f\\\":\\\"1\\\"}}}}"
                ),
            Execution.class
        );
        assertThat(execution.getTrigger().getVariables().get("body")).isEqualTo("{\\\"a\\\":\\\"\\\",\\\"b\\\":{\\\"c\\\":{\\\"d\\\":{\\\"e\\\":\\\"\\\",\\\"f\\\":\\\"1\\\"}}}}");

    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/webhook.yaml" })
    void shouldStorePartsWhenWebhookReceivesMultipartFormData() throws IOException {
        // Given — a binary file, containing byte sequences that are not valid UTF-8, and a plain form field
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();
        byte[] photo = binaryContent();

        MultipartBody body = MultipartBody.builder()
            .addPart("photo", "result.jpg", MediaType.IMAGE_JPEG_TYPE, photo)
            .addPart("note", "looks good")
            .build();

        // When
        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key, body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        // Then — the file part is stored under the execution byte-identical, and the other part is a form field
        Map<String, Object> variables = execution.getTrigger().getVariables();
        List<Map<String, Object>> parts = (List<Map<String, Object>>) variables.get("parts");

        assertThat(parts).hasSize(1);
        assertThat(parts.getFirst().get("name")).isEqualTo("photo");
        assertThat(parts.getFirst().get("filename")).isEqualTo("result.jpg");
        assertThat(parts.getFirst().get("contentType")).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(parts.getFirst().get("size")).isEqualTo(photo.length);

        URI uri = URI.create((String) parts.getFirst().get("uri"));
        assertThat(uri.getScheme()).isEqualTo("kestra");
        assertThat(uri.getPath()).contains("/executions/" + execution.getId() + "/").endsWith("/result.jpg");
        assertThat(storageInterface.get(TENANT_ID, TESTS_FLOW_NS, uri).readAllBytes()).isEqualTo(photo);

        assertThat((Map<String, List<String>>) variables.get("formFields")).containsExactly(entry("note", List.of("looks good")));
        assertThat(variables.get("body")).isNull();
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/webhook.yaml" })
    void shouldStoreEachPartSeparatelyWhenWebhookReceivesFilesOfTheSameName() throws IOException {
        // Given — two file parts sharing both their form field name and their filename
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();

        MultipartBody body = MultipartBody.builder()
            .addPart("photo", "result.jpg", MediaType.IMAGE_JPEG_TYPE, "first".getBytes(StandardCharsets.UTF_8))
            .addPart("photo", "result.jpg", MediaType.IMAGE_JPEG_TYPE, "second".getBytes(StandardCharsets.UTF_8))
            .build();

        // When
        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key, body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );

        // Then — neither part overwrote the other
        List<Map<String, Object>> parts = (List<Map<String, Object>>) execution.getTrigger().getVariables().get("parts");

        assertThat(parts).hasSize(2);
        List<String> contents = parts.stream()
            .map(part -> URI.create((String) part.get("uri")))
            .map(uri ->
            {
                try {
                    return new String(storageInterface.get(TENANT_ID, TESTS_FLOW_NS, uri).readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            })
            .toList();
        assertThat(contents).containsExactly("first", "second");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-with-condition.yaml" })
    void shouldNotKeepStoredPartsWhenWebhookConditionsAreNotMet() throws IOException {
        // Given — a webhook whose condition a multipart request cannot meet, as it has no body
        MultipartBody body = MultipartBody.builder()
            .addPart("photo", "result.jpg", MediaType.IMAGE_JPEG_TYPE, binaryContent())
            .build();

        // When
        var response = client.toBlocking().exchange(
            HttpRequest
                .POST("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-with-condition/webhookKey", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        // Then — no execution is created, and the part stored for it does not outlive the call
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());
        assertThat(
            storageInterface.allByPrefix(
                TENANT_ID,
                TESTS_FLOW_NS,
                URI.create("kestra:///io/kestra/tests/webhook-with-condition/executions/"),
                false
            )
        ).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/webhook.yaml" })
    void shouldExposeBase64EncodedBodyWhenWebhookReceivesBinaryBody() {
        // Given
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();
        byte[] content = binaryContent();

        // When
        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key, content)
                .contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE),
            Execution.class
        );

        // Then — the body reaches the flow byte-identical, base64-encoded rather than decoded as text
        Map<String, Object> variables = execution.getTrigger().getVariables();

        assertThat(Base64.getDecoder().decode((String) variables.get("body"))).isEqualTo(content);
        assertThat(variables.get("parts")).isNull();
    }

    @Test
    @LoadFlows({ "flows/valids/webhook-store-body.yaml" })
    void shouldStoreBodyWhenWebhookFetchTypeIsStore() throws IOException {
        // Given
        byte[] content = binaryContent();

        // When
        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-store-body/storeBodyKey", content)
                .contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE),
            Execution.class
        );

        // Then - the body is stored under the execution byte-identical, and nothing of it reaches the execution
        Map<String, Object> variables = execution.getTrigger().getVariables();

        URI uri = URI.create((String) variables.get("uri"));
        assertThat(uri.getScheme()).isEqualTo("kestra");
        assertThat(uri.getPath()).isEqualTo(
            "/io/kestra/tests/webhook-store-body/executions/" + execution.getId() + "/webhook/body"
        );
        assertThat(storageInterface.get(TENANT_ID, TESTS_FLOW_NS, uri).readAllBytes()).isEqualTo(content);
        assertThat(variables.get("body")).isNull();
    }

    @Test
    @LoadFlows({ "flows/valids/webhook-store-body.yaml" })
    void shouldNotStoreAnythingWhenWebhookFetchTypeIsStoreAndCallHasNoBody() {
        // When
        Execution execution = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-store-body/storeBodyKey"),
            Execution.class
        );

        // Then - a call without a body has nothing to store, so it gets no URI pointing at an empty file
        assertThat(execution.getTrigger().getVariables().get("uri")).isNull();
        assertThat(execution.getTrigger().getVariables().get("body")).isNull();
    }

    @Test
    @LoadFlows({ "flows/valids/webhook-no-body.yaml" })
    void shouldIgnoreBodyWhenWebhookFetchTypeIsNone() {
        // When - a body the flow declared it does not want
        Execution execution = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-no-body/noBodyKey",
                ImmutableMap.of("a", 1)
            ),
            Execution.class
        );

        // Then - the call still succeeds, and only what surrounds the body reaches the flow
        Map<String, Object> variables = execution.getTrigger().getVariables();

        assertThat(variables.get("body")).isNull();
        assertThat(variables.get("uri")).isNull();
        assertThat(variables.get("headers")).isNotNull();
    }

    /**
     * @return content that a UTF-8 round-trip would corrupt, so that a test asserting on it detects any decoding
     */
    private static byte[] binaryContent() {
        byte[] content = new byte[512];
        new Random(42).nextBytes(content);

        // Make sure the content is not valid UTF-8, whatever the random bytes are.
        content[0] = (byte) 0xC3;
        content[1] = (byte) 0x28;
        content[2] = (byte) 0xFF;

        return content;
    }

    @Test
    @LoadFlows({ "flows/valids/webhook.yaml" })
    void shouldPersistExecutionBeforeWebhookResponds() {
        // Given
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();

        // When — call the webhook and get the execution back
        Execution execution = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key,
                ImmutableMap.of("a", 1)
            ),
            Execution.class
        );

        // Then — the execution must already be in the repository by the time the response arrives,
        // no polling needed (AsyncOperationWaiter guarantees it)
        assertThat(executionRepositoryInterface.findById(TENANT_ID, execution.getId())).isPresent();
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-dynamic-key.yaml" })
    void webhookDynamicKey() {
        Execution execution = client.toBlocking().retrieve(
            GET(
                "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-dynamic-key/webhook-dynamic-key"
            ),
            Execution.class
        );

        assertThat(execution).isNotNull();
        assertThat(execution.getId()).isNotNull();
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-secret-key.yaml" })
    @EnabledIfEnvironmentVariable(named = "SECRET_WEBHOOK_KEY", matches = ".*")
    void webhookDynamicKeyFromASecret() {
        Execution execution = client.toBlocking().retrieve(
            GET(
                "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-secret-key/secretKey"
            ),
            Execution.class
        );

        assertThat(execution).isNotNull();
        assertThat(execution.getId()).isNotNull();
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-with-condition.yaml" })
    void webhookWithCondition() {
        record Hello(String hello) {
        }

        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-with-condition/webhookKey",
                    new Hello("world")
                ),
            Execution.class
        );

        assertThat(execution).isNotNull();
        assertThat(execution.getId()).isNotNull();

        // When the condition is not met, no execution is created and the webhook returns 204 (not 409).
        var response = client.toBlocking().exchange(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-with-condition/webhookKey",
                    new Hello("webhook")
                )
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());
        assertThat(response.body()).isNull();
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-inputs.yaml" })
    void webhookWithInputs() {
        record Hello(String hello) {
        }

        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-inputs/webhookKey",
                    new Hello("world")
                ),
            Execution.class
        );

        assertThat(execution).isNotNull();
        assertThat(execution.getId()).isNotNull();
    }

    @SuppressWarnings("DataFlowIssue")
    @Test
    @LoadFlows(value = { "flows/valids/webhook.yaml" })
    void getExecutionFlowForExecutionById() {
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();

        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook/" + key + "?name=john&age=12&age=13",
                    ImmutableMap.of("a", 1, "b", true)
                ),
            Execution.class
        );

        FlowForExecution result = client.toBlocking().retrieve(
            GET("/api/v1/main/executions/" + execution.getId() + "/flow"),
            FlowForExecution.class
        );

        assertThat(result.getId()).isEqualTo(execution.getFlowId());
        assertThat(result.getTriggers()).hasSize(1);
        assertThat((result.getTriggers().getFirst() instanceof AbstractTriggerForExecution)).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/webhook-wait.yaml" })
    void shouldWaitForWebhookAndReturnOutput() {
        Flow webhook = flowRepositoryInterface.findById(TENANT_ID, TESTS_FLOW_NS, "webhook-wait").orElseThrow();
        String key = ((Webhook) webhook.getTriggers().getFirst()).getKey();

        var execution = client.toBlocking().retrieve(
            HttpRequest
                .GET(
                    "/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-wait/" + key
                ),
            WebhookResponse.class
        );

        assertThat(execution.state().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.url().toString()).isEqualTo("http://localhost:8081/ui/main/executions/io.kestra.tests/webhook-wait/" + execution.id());
        assertThat(execution.outputs()).hasSize(1);
        assertThat(execution.outputs()).containsEntry("output", "output");
    }

    @Test
    @LoadFlows(value = { "flows/valids/webhook-failed.yaml" })
    void webhookFailed() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/webhook/" + TESTS_FLOW_NS + "/webhook-failed/webhook-failed"), Execution.class)
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.getCode());
        assertThat(e.getResponse().getBody(Execution.class).get().getState().getCurrent()).isEqualTo(Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    @SuppressWarnings("unchecked")
    void shouldReturnResumedExecutionWhenResumeExecutionSucceeds() throws QueueException, InternalException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        // resume the execution
        HttpResponse<?> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution is no more paused
        Execution execution = awaitExecution(pausedExecution.getId(), exec -> !exec.getState().isPaused());
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("pause").getFirst().toBuilder().tenantId(TENANT_ID).build()); // API didn't send back the tenant id
        assertThat((Map<String, Object>) outputs.get("resumed")).containsKey("on");
    }

    @Test
    @LoadFlows({ "flows/valids/resume-validate.yaml" })
    @SuppressWarnings("unchecked")
    void shouldValidateAndResumeExecutionWhenValidInputsProvided() throws QueueException, InternalException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "resume-validate");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        // validate inputs to resume a paused execution
        HttpResponse<?> resumeValidateResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume/validate", null)
        );
        assertThat(resumeValidateResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // resume the execution
        HttpResponse<?> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution is no more paused
        Execution execution = awaitExecution(pausedExecution.getId(), exec -> !exec.getState().isPaused());
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("pause").getFirst().toBuilder().tenantId(TENANT_ID).build()); // API didn't send back the tenant id
        assertThat((Map<String, Object>) outputs.get("resumed")).containsKey("on");
    }

    @Test
    @LoadFlows({ "flows/valids/resume-validate.yaml" })
    void shouldReturnConflictWhenValidatingResumeOfNonPausedExecution() throws QueueException, InternalException {
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "resume-validate");
        client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", null));
        awaitExecution(pausedExecution.getId(), exec -> !exec.getState().isPaused());

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume/validate", null)
            )
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/pause_on_resume.yaml" })
    void shouldResumeExecutionWithInputsWhenValidMultipartProvided() throws TimeoutException, QueueException, InternalException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause_on_resume");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        File applicationFile = new File(
            Objects.requireNonNull(
                ExecutionControllerTest.class.getClassLoader().getResource("application-test.yml")
            ).getPath()
        );

        MultipartBody multipartBody = MultipartBody.builder()
            .addPart("asked", "myString")
            .addPart("secret_pause", "secret_value")
            .addPart("files", "data", MediaType.TEXT_PLAIN_TYPE, applicationFile)
            .build();

        // resume the execution
        HttpResponse<?> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", multipartBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution is no more paused
        Execution execution = awaitExecution(pausedExecution.getId(), exec -> !exec.getState().isPaused());

        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("pause").getFirst().toBuilder().tenantId(TENANT_ID).build()); // API didn't send back the tenant id'
        Map<String, Object> inputs = (Map<String, Object>) outputs.get("inputs");
        Map<String, String> secretInputs = (Map<String, String>) inputs.get("secret_pause");
        assertThat(inputs.get("asked")).isEqualTo("myString");
        assertThat(secretInputs.get("type")).isEqualTo(EncryptedString.TYPE);
        assertThat(secretInputs.get("value")).isNotNull();
        assertThat((String) inputs.get("data")).startsWith("kestra://");
    }

    @SuppressWarnings("unchecked")
    @Test
    @LoadFlows({ "flows/valids/pause_on_resume.yaml" })
    void shouldReturnUnprocessableEntityWhenResumeExecutionCalledWithWrongInputs() throws TimeoutException, QueueException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause_on_resume");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        MultipartBody multipartBody = MultipartBody.builder()
            .addPart("wrong", "input")
            .build();

        // resume the execution
        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", multipartBody)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(Problems.detail(exception)).isEqualTo("Missing required input:asked");
    }

    private String reviewUri(Execution execution, String decision, String comment) {
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();
        return "/api/v1/main/executions/" + execution.getId() + "/actions/review?taskRunId=" + taskRunId + "&decision=" + decision;
    }

    private MutableHttpRequest<?> review(String uri, String comment) {
        if (comment == null) {
            return HttpRequest.POST(uri, null);
        }
        return HttpRequest.POST(uri, MultipartBody.builder().addPart("kestra_review_comment", comment).build()).contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRunOnApproveWhenReviewApproves() throws QueueException, InternalException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpResponse<?> response = client.toBlocking().exchange(review(reviewUri(paused, "APPROVE", "ok"), "ok"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().getCurrent() == Type.SUCCESS);
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst().toBuilder().tenantId(TENANT_ID).build());
        assertThat(outputs.get("decision")).isEqualTo("APPROVED");
        assertThat(outputs.get("comment")).isEqualTo("ok");
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRunOnDenyWhenReviewDenies() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "DENY", null), null));

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        assertThat(execution.findTaskRunsByTaskId("denied")).hasSize(1);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseSecondReviewAndKeepTheFirstDecision() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "APPROVE", null), null));
        awaitExecution(paused.getId(), exec -> exec.getState().getCurrent() == Type.SUCCESS);

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "DENY", null), null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        assertThat(execution.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldKeepTheFirstDecisionWhenTwoReviewCommandsRace() throws QueueException, InternalException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("approval").getFirst().getId();

        executionCommandQueue.emit(Resume.decide(paused, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.APPROVED, null), PausableTask.Resumed.now(), null));
        executionCommandQueue.emit(Resume.decide(paused, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, null), PausableTask.Resumed.now(), null));

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst().toBuilder().tenantId(TENANT_ID).build());
        boolean approved = "APPROVED".equals(outputs.get("decision"));
        assertThat(execution.getState().getCurrent()).isNotEqualTo(Type.FAILED);
        assertThat(execution.findTaskRunsByTaskId("approved")).hasSize(approved ? 1 : 0);
        assertThat(execution.findTaskRunsByTaskId("denied")).hasSize(approved ? 0 : 1);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldCancelTheApprovalWithoutRunningAnyBranch() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("approval").getFirst().getId();

        HttpResponse<?> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/cancel-approval?taskRunId=" + taskRunId, null)
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        assertThat(execution.getState().getCurrent()).isEqualTo(Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(Type.CANCELLED);
        assertThat(execution.findTaskRunsByTaskId("approved")).isEmpty();
        assertThat(execution.findTaskRunsByTaskId("denied")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void shouldRefuseToCancelATaskRunThatIsNotAnApproval() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");
        String taskRunId = paused.findTaskRunsByTaskId("pause").getFirst().getId();

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/cancel-approval?taskRunId=" + taskRunId, null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseForceRunAndBulkForceRunOfAnApproval() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpClientResponseException single = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/force-run", null))
        );
        assertThat(single.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());

        HttpClientResponseException bulk = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.POST("/api/v1/main/executions/force-run/by-ids", List.of(paused.getId())))
        );
        assertThat(bulk.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());

        assertThat(executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow().getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseChangingTheStatusOrTheTaskRunStateOfAnExecutionPausedOnAnApproval() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("approval").getFirst().getId();
        String base = "/api/v1/main/executions/" + paused.getId() + "/actions";

        HttpClientResponseException status = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST(base + "/change-status?status=SUCCESS", null))
        );
        HttpClientResponseException state = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST(base + "/state", new ExecutionController.StateRequest(taskRunId, Type.SUCCESS)))
        );

        assertThat(status.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(state.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow().getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldReturnNotFoundWhenReviewTargetsAnUnknownTaskRun() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/review?taskRunId=nope&decision=APPROVE", null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldReturnUnprocessableEntityWhenReviewTargetsAFinishedTaskThatIsNotAnApproval() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("notify").getFirst().getId();

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/review?taskRunId=" + taskRunId + "&decision=APPROVE", null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRejectAnExpiredDecisionFromTheApi() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "EXPIRED", null), null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-always.yaml" })
    void shouldReturnUnprocessableEntityWhenReviewMissesRequiredComment() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-comment-always");

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "APPROVE", null), null))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow().getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRejectAReviewCommentThatIsTooLong() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String comment = "x".repeat(ExecutionService.APPROVAL_COMMENT_MAX_LENGTH + 1);

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(review(reviewUri(paused, "APPROVE", comment), comment))
        );

        assertThat(exception.getStatus().getCode()).isEqualTo(422);
        assertThat(executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow().getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-always.yaml" })
    void shouldAcceptRequiredCommentSentAsMultipartPart() throws QueueException, InternalException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-comment-always");

        HttpResponse<?> response = client.toBlocking().exchange(review(reviewUri(paused, "APPROVE", "because"), "because"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst().toBuilder().tenantId(TENANT_ID).build());
        assertThat(outputs.get("comment")).isEqualTo("because");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldValidateReviewWithoutDeciding() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpResponse<?> response = client.toBlocking().exchange(review(reviewUri(paused, "APPROVE", "ok").replace("/actions/review", "/actions/review/validate"), "ok"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow();
        assertThat(execution.getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldAllowReviewToEveryoneInOss() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");
        String taskRunId = paused.findTaskRunsByTaskId("approval").getFirst().getId();

        Map<?, ?> response = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/executions/" + paused.getId() + "/actions/review/allowed?taskRunId=" + taskRunId),
            Map.class
        );

        assertThat(response.get("allowed")).isEqualTo(true);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldRefuseResumeAndBulkResumeOfAnApproval() throws QueueException {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        HttpClientResponseException single = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + paused.getId() + "/actions/resume", null))
        );
        assertThat(single.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());

        HttpClientResponseException bulk = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.POST("/api/v1/main/executions/resume/by-ids", List.of(paused.getId())))
        );
        assertThat(bulk.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());

        Execution execution = executionRepositoryInterface.findById(TENANT_ID, paused.getId()).orElseThrow();
        assertThat(execution.getState().isPaused()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/approval-kill-onwait.yaml" })
    void shouldRefuseToBulkResumeButBulkKillAPausingExecution() throws QueueException {
        Execution pausing = runnerUtils.runOneUntil(TENANT_ID, TESTS_FLOW_NS, "approval-kill-onwait", e -> e.getState().getCurrent() == State.Type.PAUSING);

        HttpClientResponseException resume = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.POST("/api/v1/main/executions/resume/by-ids", List.of(pausing.getId())))
        );
        assertThat(resume.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());

        HttpResponse<ApiAsyncOperationResponse> kill = client.toBlocking().exchange(DELETE("/api/v1/main/executions/kill/by-ids", List.of(pausing.getId())), ApiAsyncOperationResponse.class);
        assertThat(kill.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        awaitExecution(pausing.getId(), execution -> execution.getState().getCurrent() == State.Type.KILLED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenResumeExecutionsByIdsCalled() throws QueueException {
        Execution pausedExecution1 = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");
        Execution pausedExecution2 = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");

        assertThat(pausedExecution1.getState().isPaused()).isTrue();
        assertThat(pausedExecution2.getState().isPaused()).isTrue();

        // resume executions
        HttpResponse<ApiAsyncOperationResponse> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/main/executions/resume/by-ids",
                List.of(pausedExecution1.getId(), pausedExecution2.getId())
            ),
            ApiAsyncOperationResponse.class
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(resumeResponse.body().operationId()).isNotBlank();
        assertThat(resumeResponse.body().totalItems()).isEqualTo(2);

        // check that the executions are no more paused
        awaitExecution(pausedExecution1.getId(), exec -> !exec.getState().isPaused());
        awaitExecution(pausedExecution2.getId(), exec -> !exec.getState().isPaused());

        // attempt to resume no more paused executions
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/main/executions/resume/by-ids",
                    List.of(pausedExecution1.getId(), pausedExecution2.getId())
                )
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml", "flows/valids/pause-test.yaml" }, tenantId = "shouldbulkresumepausedandbreakpoint")
    void shouldResumePausedAndBreakpointExecutionsWhenBulkResumedTogether() throws QueueException {
        String tenantId = "shouldbulkresumepausedandbreakpoint";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution paused = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        Execution triggered = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false, "date");
        Execution suspended = awaitExecution(tenantId, triggered.getId(), exec -> exec.getState().isBreakpoint());

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/resume/by-ids", List.of(paused.getId(), suspended.getId())),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(2);
        awaitExecution(tenantId, paused.getId(), exec -> !exec.getState().isPaused());
        Execution resumed = awaitExecution(tenantId, suspended.getId(), exec -> exec.getState().isTerminated());
        assertThat(resumed.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows(value = { "flows/valids/pause-test.yaml" }, tenantId = "resumeexecutionbyquery")
    void shouldReturn202WhenResumeExecutionsByQueryCalled() throws QueueException {
        String tenantId = "resumeexecutionbyquery";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution pausedExecution1 = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        Execution pausedExecution2 = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");

        assertThat(pausedExecution1.getState().isPaused()).isTrue();
        assertThat(pausedExecution2.getState().isPaused()).isTrue();

        // resume executions
        HttpResponse<ApiAsyncOperationResponse> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/resume/by-query?filters[namespace][PREFIX]=" + TESTS_FLOW_NS, null),
            ApiAsyncOperationResponse.class
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(resumeResponse.body().totalItems()).isEqualTo(2);

        // check that the executions are no more paused
        awaitExecution(pausedExecution1.getId(), exec -> !exec.getState().isPaused());
        awaitExecution(pausedExecution2.getId(), exec -> !exec.getState().isPaused());

        // attempt to resume no more paused executions
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/" + tenantId + "/executions/resume/by-query?filters[namespace][PREFIX]=" + TESTS_FLOW_NS, null
                )
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/loop-pause-resume.yaml" })
    void shouldResumeLoopFromMainExecution() throws QueueException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "loop-pause-resume");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        // resume the execution two times as there are two iterations
        HttpResponse<?> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        awaitExecution(pausedExecution.getId(), exec -> exec.getState().isPaused());
        resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution is no more paused
        Execution execution = awaitExecution(pausedExecution.getId(), exec -> !exec.getState().isPaused());
    }

    @Test
    @LoadFlows({ "flows/valids/loop-pause-resume.yaml" })
    @SuppressWarnings("unchecked")
    void shouldResumeLoopFromSubExecution() throws QueueException, InternalException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "loop-pause-resume");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        // resume each loop sub-execution
        List<Execution> subExecutions = executionRepository.findLoopSubExecutions(pausedExecution.getTenantId(), pausedExecution.getId(), null);
        assertThat(subExecutions).hasSize(1);
        Execution iteration1 = subExecutions.getFirst();
        HttpResponse<?> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + iteration1.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        awaitExecution(pausedExecution.getId(), exec -> exec.getState().getHistories().stream().filter(h -> h.getState().isPaused()).count() == 2);

        subExecutions = executionRepository.findLoopSubExecutions(pausedExecution.getTenantId(), pausedExecution.getId(), null);
        assertThat(subExecutions).hasSize(2);
        Execution iteration2 = subExecutions.get(1);
        resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + iteration2.getId() + "/actions/resume", null)
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution terminates successfully
        awaitExecution(pausedExecution.getId(), exec -> exec.getState().isSuccess());
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturnUpdatedExecutionWhenUpdateExecutionStatusSucceeds(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // change status of execution
        HttpResponse<Execution> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/".formatted(tenantId) + execution.getId() + "/actions/change-status?status=WARNING",
                null
            ),
            Execution.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.body().getState().getCurrent()).isEqualTo(State.Type.WARNING);

        Execution changedStatus = runnerUtils.awaitExecution(
            e -> e.getId().equals(execution.getId()) && e.getState().getCurrent() == Type.WARNING,
            execution,
            Duration.ofSeconds(10)
        );
        assertThat(changedStatus.getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    @SuppressWarnings("unchecked")
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenUpdateExecutionsStatusByIdsCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution execution2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        assertThat(execution1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        PagedResults<Execution> executions = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search".formatted(tenantId)), Argument.of(PagedResults.class, Execution.class)
        );
        assertThat(executions.getTotal()).isEqualTo(2L);

        // change status of executions
        HttpResponse<ApiAsyncOperationResponse> changeStatus = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/change-status/by-ids?newStatus=WARNING".formatted(tenantId),
                List.of(execution1.getId(), execution2.getId())
            ),
            ApiAsyncOperationResponse.class
        );
        assertThat(changeStatus.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(changeStatus.body().operationId()).isNotBlank();
        assertThat(changeStatus.body().totalItems()).isEqualTo(2);

        executions = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/search".formatted(tenantId)), Argument.of(PagedResults.class, Execution.class)),
            it -> it.getResults().stream().allMatch(e -> ((Execution) e).getState().getCurrent().equals(State.Type.WARNING))
        );
        assertThat(executions.getResults().getFirst().getState().getCurrent()).isEqualTo(State.Type.WARNING);
        assertThat(executions.getResults().get(1).getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    @SuppressWarnings("unchecked")
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturn202WhenUpdateExecutionsStatusByQueryCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution execution2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        assertThat(execution1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        PagedResults<Execution> executions = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search".formatted(tenantId)), Argument.of(PagedResults.class, Execution.class)
        );
        assertThat(executions.getTotal()).isEqualTo(2L);

        // change status of executions
        HttpResponse<ApiAsyncOperationResponse> changeStatus = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/%s/executions/change-status/by-query?filters[namespace][PREFIX]=io.kestra.tests&newStatus=WARNING".formatted(tenantId), null),
            ApiAsyncOperationResponse.class
        );
        assertThat(changeStatus.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(changeStatus.body().totalItems()).isEqualTo(2);

        executions = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/search".formatted(tenantId)), Argument.of(PagedResults.class, Execution.class)),
            it -> it.getResults().stream().allMatch(e -> ((Execution) e).getState().getCurrent().equals(State.Type.WARNING))
        );
        assertThat(executions.getResults().getFirst().getState().getCurrent()).isEqualTo(State.Type.WARNING);
        assertThat(executions.getResults().get(1).getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/pause-test.yaml" })
    void shouldFailWhenUpdateExecutionStatusCalledOnKilledExecution(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution pausedExecution = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        HttpResponse<?> killResponse = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/%s/executions/%s/actions/kill".formatted(tenantId, pausedExecution.getId()))
        );
        assertThat(killResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution killedExecution = awaitExecution(pausedExecution.getId(), exec -> exec.getState().getCurrent().isKilled());
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/change-status?status=WARNING".formatted(tenantId, killedExecution.getId()),
                    List.of(killedExecution.getId())
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(Problems.detail(e)).isEqualTo("Cannot change execution state: execution must be terminated and not killed.");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/change-status/by-ids?newStatus=WARNING".formatted(tenantId),
                    List.of(killedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Optional<String> bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("execution not in a terminated state or is killed");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/change-status/by-query?newStatus=WARNING&filters[q][EQUALS]=%s".formatted(tenantId, killedExecution.getId()),
                    List.of(killedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("execution not in a terminated state or is killed");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/state".formatted(tenantId, killedExecution.getId()),
                    new StateRequest(killedExecution.getTaskRunList().getFirst().getId(), Type.WARNING)
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("Cannot change task run state: execution must be terminated and not killed.");
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturnReplayedExecutionWhenReplayExecutionSucceeds(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Flow flow = flowRepositoryInterface.findById(tenantId, TESTS_FLOW_NS, "minimal").orElseThrow();
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        assertThat(execution.getState().isTerminated()).isTrue();

        // replay execution
        HttpResponse<Execution> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/".formatted(tenantId) + execution.getId() + "/actions/replay",
                null
            ),
            Execution.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.body()).isNotNull();
        assertThat(response.body().getOriginalId()).isEqualTo(execution.getId());

        Execution replay = runnerUtils.awaitChildExecution(flow, execution, Duration.ofSeconds(10));
        assertThat(replay.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        assertThat(replay.getOriginalId()).isEqualTo(execution.getId());
        assertThat(replay.getLabels()).contains(new Label(Label.REPLAY, "true"));

        // load the original execution and check that it has the system.replayed label
        Execution original = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/%s/executions/".formatted(tenantId) + execution.getId()),
            Execution.class
        );
        assertThat(original.getLabels()).contains(new Label(Label.REPLAYED, "true"));
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenReplayExecutionsByIdsCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution execution2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        assertThat(execution1.getState().isTerminated()).isTrue();
        assertThat(execution2.getState().isTerminated()).isTrue();

        PagedResults<?> executions = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search".formatted(tenantId)), PagedResults.class
        );
        assertThat(executions.getTotal()).isEqualTo(2L);

        // replay executions
        HttpResponse<ApiAsyncOperationResponse> replayResponse = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/replay/by-ids".formatted(tenantId),
                List.of(execution1.getId(), execution2.getId())
            ),
            ApiAsyncOperationResponse.class
        );
        assertThat(replayResponse.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(replayResponse.body().operationId()).isNotBlank();
        assertThat(replayResponse.body().totalItems()).isEqualTo(2);

        executions = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/search".formatted(tenantId)), PagedResults.class),
            it -> it.getTotal() == 4L
        );
        assertThat(executions.getTotal()).isEqualTo(4L);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturn202WhenReplayExecutionsByQueryCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution execution2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        assertThat(execution1.getState().isTerminated()).isTrue();
        assertThat(execution2.getState().isTerminated()).isTrue();

        PagedResults<Execution> executions = client.toBlocking().retrieve(
            GET("/api/v1/%s/executions/search".formatted(tenantId)), PagedResults.class
        );
        assertThat(executions.getTotal()).isEqualTo(2L);

        // replay executions
        HttpResponse<ApiAsyncOperationResponse> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/%s/executions/replay/by-query?filters[namespace][PREFIX]=io.kestra.tests".formatted(tenantId), null),
            ApiAsyncOperationResponse.class
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(resumeResponse.body().totalItems()).isEqualTo(2);

        executions = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/search".formatted(tenantId)), Argument.of(PagedResults.class, Execution.class)),
            it -> it.getTotal() == 4L
        );
        assertThat(executions.getTotal()).isEqualTo(4L);
        assertThat(executions.getResults().stream().filter(e -> e.getLabels().contains(new Label(Label.REPLAY, "true"))).count()).isEqualTo(2);
        assertThat(executions.getResults().stream().filter(e -> e.getLabels().contains(new Label(Label.REPLAYED, "true"))).count()).isEqualTo(2);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldFindTheNewExecutionsByOperationIdWhenReplayExecutionsByIdsCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution execution2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        ApiAsyncOperationResponse operation = replayByIds(tenantId, List.of(execution1.getId(), execution2.getId()), false);

        PagedResults<Execution> replays = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(
                GET("/api/v1/%s/executions/search?filters[operationId][EQUALS]=%s".formatted(tenantId, operation.operationId())),
                Argument.of(PagedResults.class, Execution.class)
            ),
            it -> it.getTotal() == 2L
        );
        assertThat(replays.getResults()).extracting(Execution::getOriginalId).containsExactlyInAnyOrder(execution1.getId(), execution2.getId());
        assertThat(replays.getResults()).extracting(Execution::getId).doesNotContain(execution1.getId(), execution2.getId());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(
            () -> assertThat(notificationItemRepository.countUpToDateOperationOutcomesByOperationId(tenantId, operation.operationId()))
                .containsExactly(entry(NotificationItemOutcome.SUCCEEDED, 2L))
        );
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldCountABulkReplayAsFailedWhenAFlowCheckBlocksIt(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        client.toBlocking().retrieve(
            HttpRequest.PUT(
                "/api/v1/%s/flows/%s/minimal".formatted(tenantId, TESTS_FLOW_NS), """
                    id: minimal
                    namespace: %s

                    checks:
                      - when: "{{ false }}"
                        message: Never runs again
                        behavior: BLOCK_EXECUTION

                    tasks:
                      - id: date
                        type: io.kestra.plugin.core.debug.Return
                        format: "{{ taskrun.startDate }}"
                    """.formatted(TESTS_FLOW_NS)
            ).contentType(MediaType.APPLICATION_YAML_TYPE),
            Flow.class
        );

        ApiAsyncOperationResponse operation = replayByIds(tenantId, List.of(execution.getId()), true);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(
            () -> assertThat(notificationItemRepository.countUpToDateOperationOutcomesByOperationId(tenantId, operation.operationId()))
                .containsExactly(entry(NotificationItemOutcome.FAILED, 1L))
        );
    }

    private ApiAsyncOperationResponse replayByIds(String tenantId, List<String> executionIds, boolean latestRevision) {
        return client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/replay/by-ids?latestRevision=%s".formatted(tenantId, latestRevision), executionIds),
            ApiAsyncOperationResponse.class
        );
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void shouldKillPausedExecutionWhenKillExecutionCalled() throws QueueException {
        // Run execution until it is paused
        Execution pausedExecution = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        // kill the execution
        HttpResponse<?> killResponse = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/main/executions/" + pausedExecution.getId() + "/actions/kill")
        );
        assertThat(killResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution is killed
        Execution killedExecution = awaitExecution(pausedExecution.getId(), exec -> exec.getState().getCurrent().isKilled());
        assertThat(killedExecution.getTaskRunList()).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldReturnConflictWhenKillExecutionCalledOnTerminatedExecution() throws Exception {
        Execution execution = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "minimal");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.DELETE("/api/v1/main/executions/" + execution.getId() + "/actions/kill")
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/sleep-long.yml" })
    void shouldKillRunningExecutionWhenKillExecutionCalled() throws InterruptedException, QueueException {
        // listen to the execution queue
        AtomicReference<Execution> killedExecution = new AtomicReference<>();
        CountDownLatch killedLatch = new CountDownLatch(1);
        Flux<FollowExecutionEvent> receiveExecutions = TestsUtils.receive(executionEventQueue, e ->
        {
            if (e.getLeft().eventType() == ExecutionEventType.TERMINATED) {
                killedExecution.set(executionRepositoryInterface.findById(e.getLeft().tenantId(), e.getLeft().executionId()).orElseThrow());
                killedLatch.countDown();
            }
        });

        // listen to the executionkilled queue
        AtomicReference<String> executionKilledId = new AtomicReference<>();
        CountDownLatch executionKilledLatch = new CountDownLatch(1);
        killQueue.addListener(e ->
        {
            executionKilledId.set(((ExecutionKilledExecution) e).getExecutionId());
            executionKilledLatch.countDown();
        });

        // Run execution until it is paused
        Execution runningExecution = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep-long");
        assertThat(runningExecution.getState().isRunning()).isTrue();

        // kill the execution
        HttpResponse<?> killResponse = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/main/executions/" + runningExecution.getId() + "/actions/kill")
        );
        assertThat(killResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // check that the execution has been set to killing then killed
        assertTrue(killedLatch.await(10, TimeUnit.SECONDS));
        receiveExecutions.blockLast();
        assertThat(killedExecution.get().getId()).isEqualTo(runningExecution.getId());

        //check that an executionkilled message has been sent
        assertTrue(executionKilledLatch.await(10, TimeUnit.SECONDS));
        assertThat(executionKilledId.get()).isEqualTo(runningExecution.getId());

        // retrieve the execution from the API and check that the task has been set to killed
        Execution execution = awaitExecution(runningExecution.getId(), State.Type.KILLED);
        assertThat(execution.getTaskRunList().size()).isEqualTo(2);
        assertThat(execution.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);

        // check that afterExecutions has been run even if killed
        assertThat(execution.getTaskRunList().getLast().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/sleep-long-after-execution-flowable.yml" })
    void shouldRunFlowableAfterExecutionWhenExecutionIsKilled() throws QueueException {
        Execution runningExecution = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep-long-after-execution-flowable");
        assertThat(runningExecution.getState().isRunning()).isTrue();

        HttpResponse<?> killResponse = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/main/executions/" + runningExecution.getId() + "/actions/kill")
        );
        assertThat(killResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = awaitExecution(
            runningExecution.getId(), exec -> exec.getState().getCurrent() == State.Type.KILLED &&
                exec.findTaskRunsByTaskId("after-if").stream().anyMatch(taskRun -> taskRun.getState().isTerminated()) &&
                exec.findTaskRunsByTaskId("after-if-log").stream().anyMatch(taskRun -> taskRun.getState().isTerminated()) &&
                exec.findTaskRunsByTaskId("after-end").stream().anyMatch(taskRun -> taskRun.getState().isTerminated())
        );
        assertThat(execution.findTaskRunsByTaskId("sleep-long").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(execution.findTaskRunsByTaskId("after-if").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("after-if-log").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.findTaskRunsByTaskId("after-end").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "searchexecutions")
    void searchExecutions() {
        String tenantId = "searchexecutions";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        PagedResults<?> executions = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/search"), PagedResults.class
        );

        assertThat(executions.getTotal()).isEqualTo(0L);

        Execution execution = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false);
        awaitExecution(execution.getId(), exec -> exec.getState().getCurrent().isSuccess());

        // + is there to simulate that a space was added (this can be the case from UI autocompletion for eg.)
        executions = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/search?page=1&size=25&filters[labels][EQUALS][url]=" + ENCODED_URL_LABEL_VALUE), PagedResults.class
        );

        assertThat(executions.getTotal()).isEqualTo(1L);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/" + tenantId + "/executions/search?filters[startDate][EQUALS]=2024-01-07T18:43:11.248%2B01:00&filters[timeRange][EQUALS]=PT12H"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).isPresent()).isTrue();
        assertThat(e.getResponse().getBody(String.class).get()).contains("are mutually exclusive");

        executions = client.toBlocking().retrieve(
            GET("/api/v1/" + tenantId + "/executions/search?filters[timeRange][EQUALS]=PT12H"), PagedResults.class
        );

        assertThat(executions.getTotal()).isEqualTo(1L);

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/" + tenantId + "/executions/search?filters[timeRange][EQUALS]=P1Y"))
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/" + tenantId + "/executions/search?page=1&size=-1"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(GET("/api/v1/" + tenantId + "/executions/search?page=0"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void deleteExecution(String tenantId) throws QueueException, TimeoutException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        var response = client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/%s/executions/".formatted(tenantId) + result.getId()));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());

        var notFound = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/%s/executions/notfound".formatted(tenantId))));
        assertThat(notFound.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldCloseTheApprovalRequestWhenDeletingAPausedExecution() throws QueueException {
        clearInvocations(approvalRequestHandler);
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        var response = client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/executions/" + paused.getId()));

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());
        verify(approvalRequestHandler, times(1))
            .closed(argThat(execution -> execution.getId().equals(paused.getId())), any(), any(), eq(ApprovalRequestHandler.Resolution.CANCELLED), any(), eq(false));
    }

    @Test
    @LoadFlows({ "flows/valids/approval-basic.yaml" })
    void shouldCloseTheApprovalRequestWhenBulkDeletingAPausedExecution() throws QueueException {
        clearInvocations(approvalRequestHandler);
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-basic");

        BulkResponse response = client.toBlocking().retrieve(
            HttpRequest.DELETE("/api/v1/main/executions/by-ids?includeNonTerminated=true", List.of(paused.getId())),
            BulkResponse.class
        );

        assertThat(response.getCount()).isEqualTo(1);
        verify(approvalRequestHandler, times(1))
            .closed(argThat(execution -> execution.getId().equals(paused.getId())), any(), any(), eq(ApprovalRequestHandler.Resolution.CANCELLED), any(), eq(false));
    }

    @Test
    @LoadFlows({ "flows/valids/approval-comment-input.yaml" })
    void shouldKeepAnInputNamedCommentApartFromTheReviewerComment() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "approval-comment-input");

        var body = MultipartBody.builder().addPart("kestra_review_comment", "reviewer note").addPart("comment", "input value").build();
        HttpResponse<?> response = client.toBlocking().exchange(HttpRequest.POST(reviewUri(paused, "APPROVE", null), body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution execution = awaitExecution(paused.getId(), exec -> exec.getState().isTerminated());
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("approval").getFirst().toBuilder().tenantId(TENANT_ID).build());
        assertThat(outputs.get("comment")).isEqualTo("reviewer note");
        assertThat((Map<String, Object>) outputs.get("inputs")).containsEntry("comment", "input value");
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void deleteExecutionByIds(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        BulkResponse response = client.toBlocking().retrieve(
            HttpRequest.DELETE("/api/v1/%s/executions/by-ids".formatted(tenantId), List.of(result1.getId(), result2.getId(), result3.getId())),
            BulkResponse.class
        );
        assertThat(response.getCount()).isEqualTo(3);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void deleteExecutionByQuery(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        BulkResponse response = client.toBlocking().retrieve(
            HttpRequest.DELETE("/api/v1/%s/executions/by-query?filters[namespace][PREFIX]=".formatted(tenantId) + result1.getNamespace()),
            BulkResponse.class
        );
        assertThat(response.getCount()).isEqualTo(3);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void deleteExecutionByIdsAsync(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/%s/executions/by-ids?async=true".formatted(tenantId), List.of(result1.getId(), result2.getId(), result3.getId())),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(3);

        List.of(result1, result2, result3).forEach(execution -> awaitExecutionDeleted(tenantId, execution.getId()));
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldKeepTheActorOnDeleteEventsWhenDeletingAsync(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        ExecutionCrudEventListener.reset();

        client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/%s/executions/by-ids?async=true".formatted(tenantId), List.of(execution.getId())),
            ApiAsyncOperationResponse.class
        );

        // the purge runs on a background thread: the audit log still needs the caller
        CrudEvent<Execution> deletion = awaitEvent(CrudEventType.DELETE, execution.getId(), _ -> true);
        assertThat(deletion.getActor()).isEqualTo(ACTOR);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void deleteExecutionByQueryAsync(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/%s/executions/by-query?async=true&filters[namespace][PREFIX]=".formatted(tenantId) + result1.getNamespace()),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);

        List.of(result1, result2, result3).forEach(execution -> awaitExecutionDeleted(tenantId, execution.getId()));
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml", "flows/valids/pause-test.yaml" })
    void shouldDeleteNothingWhenByIdsIncludesANonTerminatedExecution(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution terminated = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution nonTerminated = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.DELETE("/api/v1/%s/executions/by-ids".formatted(tenantId), List.of(terminated.getId(), nonTerminated.getId()))
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());

        // validation is atomic: the non-terminated execution must not cause the terminated one to be deleted either
        client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + terminated.getId()), Execution.class);
        client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + nonTerminated.getId()), Execution.class);
    }

    private void awaitExecutionDeleted(String tenantId, String executionId) {
        await().atMost(Duration.ofSeconds(10)).until(() ->
        {
            try {
                client.toBlocking().exchange(HttpRequest.GET("/api/v1/%s/executions/".formatted(tenantId) + executionId));
                return false;
            } catch (HttpClientResponseException e) {
                return e.getStatus().getCode() == HttpStatus.NOT_FOUND.getCode();
            }
        });
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturnUpdatedExecutionWhenSetLabelsOnTerminatedExecutionSucceeds(String tenantId) throws QueueException, TimeoutException {
        // update labels on a terminated execution
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        HttpResponse<Execution> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels", List.of(new Label("existing", "updated"), new Label("newKey", "value"))),
            Execution.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.body()).isNotNull();

        awaitExecution(
            result.getId(),
            exec -> exec.getLabels().contains(new Label("existing", "updated")) && exec.getLabels().contains(new Label("newKey", "value"))
        );

        // update label on a not found execution
        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/%s/executions/notfound/actions/labels".formatted(tenantId), List.of(new Label("key", "value"))))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

        exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels", List.of(new Label(null, null))))
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenSetLabelsOnTerminatedByIdsCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/labels/by-ids".formatted(tenantId),
                new ExecutionController.SetLabelsByIdsRequest(List.of(result1.getId(), result2.getId(), result3.getId()), List.of(new Label("key", "value")))
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(3);

        // load one of the executions to check that labels have been correctly updated
        Execution execution = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + result1.getId()), Execution.class),
            it -> it.getLabels().contains(new Label("key", "value"))
        );
        assertThat(execution.getLabels()).hasSize(3);
        assertThat(execution.getLabels()).contains(new Label("key", "value"));
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "setlabelsonterminatedexecutionsbyquery")
    void shouldReturn202WhenSetLabelsOnTerminatedByQueryCalled() throws TimeoutException, QueueException {
        String tenantId = "setlabelsonterminatedexecutionsbyquery";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result1 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result2 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        Execution result3 = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/" + tenantId + "/executions/labels/by-query?filters[namespace][PREFIX]=" + result1.getNamespace(),
                List.of(new Label("key", "value"))
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);

        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/" + tenantId + "/executions/labels/by-query?filters[namespace][PREFIX]=" + result1.getNamespace(),
                    List.of(new Label(null, null))
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldUpdateExistingLabelsWhenSetLabelsOnTerminatedByIdsCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        final String statusLabelKey = "status";
        Execution resultWithLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal", null, null, null, Label.from(Map.of(statusLabelKey, "initial")));
        Execution resultWithDifferentLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal", null, null, null, Label.from(Map.of("foo", "bar")));
        Execution resultWithNoLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/labels/by-ids".formatted(tenantId),
                new ExecutionController.SetLabelsByIdsRequest(
                    List.of(resultWithLabel.getId(), resultWithNoLabel.getId(), resultWithDifferentLabel.getId()),
                    List.of(new Label(statusLabelKey, "done"))
                )
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);

        // check that the existing have been correctly updated
        Execution execution1 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution1.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution1.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done")
        );

        // check that the existing have been correctly added
        Execution execution2 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithNoLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution2.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution2.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done")
        );

        // check that the existing have been correctly added and the existing label kept as it was
        Execution execution3 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithDifferentLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution3.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution3.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done"),
            new Label("foo", "bar")
        );
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldUpdateExistingLabelsWhenSetLabelsOnTerminatedByQueryCalled(String tenantId) throws TimeoutException, QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        final String statusLabelKey = "status";
        Execution resultWithLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal", null, null, null, Label.from(Map.of(statusLabelKey, "initial")));
        Execution resultWithDifferentLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal", null, null, null, Label.from(Map.of("foo", "bar")));
        Execution resultWithNoLabel = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/%s/executions/labels/by-query?filters[namespace][PREFIX]=".formatted(tenantId) + resultWithLabel.getNamespace(),
                List.of(new Label(statusLabelKey, "done"))
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);

        var exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                HttpRequest.POST(
                    "/api/v1/%s/executions/labels/by-query?filters[namespace][PREFIX]=".formatted(tenantId) + resultWithLabel.getNamespace(),
                    List.of(new Label(null, null))
                )
            )
        );
        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());

        // check that the existing have been correctly updated
        Execution execution1 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution1.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution1.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done")
        );

        // check that the existing have been correctly added
        Execution execution2 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithNoLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution2.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution2.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done")
        );

        // check that the existing have been correctly added and the existing label kept as it was
        Execution execution3 = await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(GET("/api/v1/%s/executions/".formatted(tenantId) + resultWithDifferentLabel.getId()), Execution.class),
            it -> it.getLabels().contains(new Label(statusLabelKey, "done"))
        );
        assertThat(execution3.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, execution3.getId()),
            new Label("existing", "label"),
            new Label(statusLabelKey, "done"),
            new Label("foo", "bar")
        );
    }

    @Test
    @LoadFlows(
        { "flows/valids/sleep.yml",
            "flows/valids/minimal.yaml" }
    )
    void shouldReturnPausedExecutionWhenPauseExecutionSucceeds() throws QueueException, TimeoutException {
        Execution result = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");

        var pauseResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + result.getId() + "/actions/pause", null),
            Execution.class
        );
        assertThat(pauseResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(pauseResponse.body().getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        // resume it, it should then go to completion
        var resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/" + result.getId() + "/actions/resume", null),
            Execution.class
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        var notFound = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/notfound/actions/pause", null)));
        assertThat(notFound.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

        // pausing an already completed flow will result in errors
        Execution completed = runnerUtils.runOne(TENANT_ID, TESTS_FLOW_NS, "minimal");

        var notRunning = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + completed.getId() + "/actions/pause", null))
        );
        assertThat(notRunning.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    @LoadFlows({ "flows/valids/sleep.yml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenPauseExecutionsByIdsCalled() throws TimeoutException, QueueException {
        Execution result1 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");
        Execution result2 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");
        Execution result3 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/pause/by-ids", List.of(result1.getId(), result2.getId(), result3.getId())),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(3);

        // Verify consumer eventually pauses each execution
        for (Execution result : List.of(result1, result2, result3)) {
            awaitExecution(result.getId(), exec -> exec.getState().getCurrent() == State.Type.PAUSED);
        }
    }

    @Test
    @LoadFlows({ "flows/valids/sleep-short.yml" })
    // use a dedicated Flow to avoid clash with other tests
    void shouldReturn202WithTotalItemsMatchingCountWhenPauseExecutionsByQueryCalled() throws TimeoutException, QueueException {
        var flowId = "sleep-short";
        long start = System.currentTimeMillis();
        Execution result1 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, flowId);
        Execution result2 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, flowId);
        Execution result3 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, flowId);
        long afterExec = System.currentTimeMillis();
        HttpResponse<ApiAsyncOperationResponse> response = null;
        try {
            response = client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/executions/pause/by-query?filters[flowId][EQUALS]=" + flowId + "&filters[namespace][PREFIX]=" + result1.getNamespace(), null),
                ApiAsyncOperationResponse.class
            );
        } catch (HttpClientResponseException e) {
            long afterException = System.currentTimeMillis();
            String errorMessage = "Duration before executions -> %d <-> duration after the exception -> %d <-> Error while pausing execution, err: %s, response: %s";
            Optional<List<ProblemError>> errors = e.getResponse().getBody(ProblemDetail.class).map(ProblemDetail::errors);
            String formatedError = String.format(
                errorMessage, afterExec - start, afterException - start, e.getMessage(), errors.orElse(List.of())
            );
            log.error("Error while pausing execution, err: {}, response: {}", e.getMessage(), errors, e);
            fail(formatedError);
        }

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldRefuseSystemLabelsWhenUpdatingLabels(String tenantId) throws QueueException, TimeoutException {
        // update label on a terminated execution
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        var error = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels", List.of(new Label("system.label", "value"))),
                Execution.class
            )
        );

        assertThat(error.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/flow-concurrency-queue.yml",
            "flows/valids/minimal.yaml" },
        tenantId = "shouldunqueueexecutionaqueuedflow"
    )
    void shouldUnqueueExecutionAQueuedFlow() throws QueueException, TimeoutException {
        String tenantId = "shouldunqueueexecutionaqueuedflow";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        // run a first flow so the second is queued
        runnerUtils.runOneUntilRunning(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue");
        Execution result = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());

        var response = client.toBlocking().exchange(HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + result.getId() + "/actions/unqueue", null));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // waiting for the flow to complete successfully
        runnerUtils.awaitExecution(
            execution -> execution.getId().equals(result.getId()) && execution.getState().isSuccess(),
            result,
            Duration.ofSeconds(10)
        );

        var notFound = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/" + tenantId + "/executions/notfound/unqueue", null)));
        assertThat(notFound.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

        // pausing an already completed flow will result in errors
        Execution completed = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        var notRunning = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + completed.getId() + "/actions/unqueue", null))
        );
        assertThat(notRunning.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/flow-concurrency-queue.yml",
            "flows/valids/minimal.yaml" },
        tenantId = "shouldunqueueaqueuedflowtocancelledstate"
    )
    void shouldUnqueueAQueuedFlowToCancelledState() throws QueueException, TimeoutException {
        String tenantId = "shouldunqueueaqueuedflowtocancelledstate";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        // run a first flow so the second is queued
        runnerUtils.runOneUntilRunning(tenantId, "io.kestra.tests", "flow-concurrency-queue");
        Execution result1 = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());

        var cancelResponse = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + result1.getId() + "/actions/unqueue?state=CANCELLED", null)
        );
        assertThat(cancelResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        awaitExecution(result1.getId(), exec -> exec.getState().getCurrent() == State.Type.CANCELLED);

        Optional<Execution> cancelledExecution = executionRepositoryInterface.findById(tenantId, result1.getId());
        assertThat(cancelledExecution.isPresent()).isTrue();
        assertThat(cancelledExecution.get().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    @LoadFlows(value = { "flows/valids/flow-concurrency-queue.yml" }, tenantId = "shouldunqueueexecutionbyidsqueuedflows")
    void shouldReturn202WithOperationIdAndTotalItemsWhenUnqueueExecutionsByIdsCalled() throws TimeoutException, QueueException {
        String tenantId = "shouldunqueueexecutionbyidsqueuedflows";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        // run a first flow so the others are queued
        runnerUtils.runOneUntilRunning(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue");
        Execution result1 = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());
        Execution result2 = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());
        Execution result3 = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/unqueue/by-ids", List.of(result1.getId(), result2.getId(), result3.getId())),
            ApiAsyncOperationResponse.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(3);
    }

    @Test
    @LoadFlows(value = { "flows/valids/flow-concurrency-queue.yml" }, tenantId = "shouldforcerunexecutionaqueuedflow")
    void shouldForceRunExecutionAQueuedFlow() throws QueueException, TimeoutException {
        String tenantId = "shouldforcerunexecutionaqueuedflow";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        // run a first flow so the second is queued
        runnerUtils.runOneUntilRunning(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue");
        Execution result = runnerUtils.runOneUntil(tenantId, TESTS_FLOW_NS, "flow-concurrency-queue", exec -> exec.getState().isQueued());

        var response = client.toBlocking().exchange(HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + result.getId() + "/actions/force-run", null));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        awaitExecution(result.getId(), exec -> exec.getState().getCurrent() != State.Type.QUEUED);

        Optional<Execution> forcedRun = executionRepositoryInterface.findById(tenantId, result.getId());
        assertThat(forcedRun.isPresent()).isTrue();
        assertThat(forcedRun.get().getState().getCurrent()).isNotEqualTo(State.Type.QUEUED);

        // waiting for the flow to complete successfully
        runnerUtils.awaitExecution(
            execution -> execution.getId().equals(result.getId()) && execution.getState().isSuccess(),
            result,
            Duration.ofSeconds(10)
        );
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldFailToForceRunExecutionNotFoundOrTerminatedExecutions(String tenantId) throws QueueException, TimeoutException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        var notFound = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/%s/executions/notfound/force-run".formatted(tenantId), null))
        );
        assertThat(notFound.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

        // force run an already completed flow will result in errors
        Execution completed = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");

        var notRunning = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.POST("/api/v1/%s/executions/".formatted(tenantId) + completed.getId() + "/actions/force-run", null))
        );
        assertThat(notRunning.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldforcerunexecutionacreatedflow")
    void shouldForceRunExecutionACreatedFlow() throws QueueException {
        String tenantId = "shouldforcerunexecutionacreatedflow";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = this.createExecution(tenantId, TESTS_FLOW_NS, "minimal");
        this.executionRepositoryInterface.save(result);

        var response = client.toBlocking().exchange(HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + result.getId() + "/actions/force-run", null));
        awaitExecution(result.getId(), exec -> exec.getState().getCurrent() != Type.CREATED);

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        Optional<Execution> forcedRun = executionRepositoryInterface.findById(tenantId, result.getId());
        assertThat(forcedRun.isPresent()).isTrue();
        assertThat(forcedRun.get().getState().getCurrent()).isNotEqualTo(State.Type.CREATED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void shouldForceRunExecutionAPausedFlow() throws QueueException, TimeoutException {
        // Run execution until it is paused
        Execution result = runnerUtils.runOneUntilPaused(TENANT_ID, TESTS_FLOW_NS, "pause-test");

        var response = client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + result.getId() + "/actions/force-run", null));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        Execution forcedRun = runnerUtils.awaitExecution(
            e -> e.getId().equals(result.getId()) && e.getState().getCurrent() != Type.PAUSED,
            result,
            Duration.ofSeconds(10)
        );
        assertThat(forcedRun.getState().getCurrent()).isNotEqualTo(State.Type.PAUSED);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldResubmitSubmittedTaskRunAndCompleteExecution(String tenantId) throws QueueException, InternalException {
        ExecutionCrudEventListener.reset();
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = this.createExecution(tenantId, TESTS_FLOW_NS, "minimal");
        String executionId = execution.getId();
        TaskRun submittedTaskRun = TaskRun.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .executionId(executionId)
            .namespace(execution.getNamespace())
            .flowId(execution.getFlowId())
            .taskId("date")
            .attempts(List.of(TaskRunAttempt.builder().state(new State().withState(Type.FAILED)).build()))
            .state(new State().withState(Type.CREATED).withState(Type.SUBMITTED))
            .build();
        execution = execution.withState(State.Type.RUNNING).withTaskRunList(List.of(submittedTaskRun));
        this.executionRepositoryInterface.save(execution);

        HttpResponse<Execution> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + executionId + "/actions/resubmit?taskRunId=" + submittedTaskRun.getId(), null),
            Execution.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        CrudEvent<Execution> resubmitUpdate = awaitEvent(
            CrudEventType.UPDATE,
            executionId,
            it -> it.getTaskRunList().stream().anyMatch(tr -> submittedTaskRun.getId().equals(tr.getId()) && tr.getState().getCurrent() == Type.CREATED)
        );
        assertThat(resubmitUpdate.getActor()).isEqualTo(ACTOR);

        Execution completed = awaitExecution(executionId, exec -> exec.getState().getCurrent() == Type.SUCCESS);
        assertThat(completed.getTaskRunList()).hasSize(1);
        TaskRun completedTaskRun = completed.getTaskRunList().getFirst();
        assertThat(completedTaskRun.getState().getCurrent()).isEqualTo(Type.SUCCESS);
        assertThat(completedTaskRun.getAttempts()).hasSize(2);
        assertThat(completedTaskRun.getAttempts().getLast().getState().getCurrent()).isEqualTo(Type.SUCCESS);
        Map<String, Object> outputs = taskOutputService.getOutputs(completedTaskRun.toBuilder().tenantId(tenantId).build());
        assertThat(outputs).containsKey("value");
    }

    @Test
    @LoadFlows({ "flows/valids/sleep.yml" })
    void shouldForceRunExecutionARunningFlow() throws QueueException, TimeoutException {
        // Run execution until it is paused
        Execution result = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");

        var response = client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/executions/" + result.getId() + "/actions/force-run", null));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        Optional<Execution> forcedRun = executionRepositoryInterface.findById(TENANT_ID, result.getId());
        assertThat(forcedRun.isPresent()).isTrue();
        assertThat(forcedRun.get().getState().getCurrent()).isNotEqualTo(State.Type.CREATED);
    }

    @Test
    @LoadFlows({ "flows/valids/sleep.yml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenForceRunByIdsCalled() throws TimeoutException, QueueException {
        Execution result1 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");
        Execution result2 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");
        Execution result3 = runnerUtils.runOneUntilRunning(TENANT_ID, TESTS_FLOW_NS, "sleep");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/force-run/by-ids", List.of(result1.getId(), result2.getId(), result3.getId())),
            ApiAsyncOperationResponse.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(3);
    }

    @Test
    @LoadFlows({ "flows/runners/sleep_medium.yml" })
    void shouldReturn202WithTotalItemsMatchingCountWhenForceRunByQueryCalled() throws TimeoutException, QueueException {
        String namespace = "io.kestra.forcerun.tests";
        runnerUtils.runOneUntilRunning(TENANT_ID, namespace, "sleep_medium");
        runnerUtils.runOneUntilRunning(TENANT_ID, namespace, "sleep_medium");
        runnerUtils.runOneUntilRunning(TENANT_ID, namespace, "sleep_medium");

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/executions/force-run/by-query?filters[namespace][PREFIX]=" + namespace, null),
            ApiAsyncOperationResponse.class
        );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().totalItems()).isEqualTo(3);
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldEvalTaskRunExpressionPebbleExpression(Execution execution) {
        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().getFirst().getId(), "{{ taskrun.id }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getResult()).isNotNull();
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldMaskSensitiveFunctionsWhenEvalTaskRunExpressionPebbleExpression(Execution execution) {
        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().getFirst().getId(), "{{ secret('MY_SECRET') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getError()).isNull();
        assertThat(evalResult.getResult()).isEqualTo("******");

        evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().getFirst().getId(), "{{ secret('NON_EXISTING_KEY') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getError()).isEqualTo("io.pebbletemplates.pebble.error.PebbleException: Cannot find secret for key 'NON_EXISTING_KEY'. ({{ secret('NON_EXISTING_KEY') }}:1)");
        assertThat(evalResult.getResult()).isNull();

        evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().getFirst().getId(), "{{ http('https://dummyjson.com/todos') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getError()).contains("Function or Macro [http] does not exist");
        assertThat(evalResult.getResult()).isNull();

        evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().getFirst().getId(), "{{ render('{{s'~'ecret(\"MY_SECRET\")}}') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getError()).isNull();
        assertThat(evalResult.getResult()).isEqualTo("******");
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldNotReadFilesOfOtherExecutionsWhenEvalExpression(Execution execution) throws IOException {
        URI otherExecutionFile = storageInterface.put(
            MAIN_TENANT,
            "io.kestra.other",
            URI.create("/io/kestra/other/other-flow/executions/other-execution/tasks/task/taskrun/output.txt"),
            new ByteArrayInputStream("other-execution-content".getBytes(StandardCharsets.UTF_8))
        );

        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval", "{{ read('" + otherExecutionFile + "') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getResult()).isNull();
        assertThat(evalResult.getError())
            .contains("Function or Macro [read] does not exist")
            .doesNotContain("other-execution-content");

        evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval", "{{ render('{{ r'~'ead(\"" + otherExecutionFile + "\") }}') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getResult()).isNull();
        assertThat(evalResult.getError()).doesNotContain("other-execution-content");
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldEvalExpressionWithExecutionContext(Execution execution) {
        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval", "{{ execution.id }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getResult(), org.hamcrest.Matchers.is(execution.getId()));
        assertThat(evalResult.getError(), org.hamcrest.Matchers.nullValue());
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldEvalExpressionReturnErrorForInvalidExpression(Execution execution) {
        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval", "{{ invalid_variable }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getResult(), org.hamcrest.Matchers.nullValue());
        assertThat(evalResult.getError(), org.hamcrest.Matchers.notNullValue());
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void shouldMaskSensitiveFunctionsWhenEvalExpression(Execution execution) {
        ExecutionController.EvalResult evalResult = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/main/executions/" + execution.getId() + "/actions/eval", "{{ secret('MY_SECRET') }}")
                .contentType(MediaType.TEXT_PLAIN),
            ExecutionController.EvalResult.class
        );
        assertThat(evalResult.getError(), org.hamcrest.Matchers.nullValue());
        assertThat(evalResult.getResult(), org.hamcrest.Matchers.is("******"));
    }

    private ExecutionController.EvalResult evalTaskRunExpression(Execution execution, String expression, int index) {
        return client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/" + execution.getTenantId() + "/executions/" + execution.getId() + "/actions/eval/" + execution.getTaskRunList().get(index).getId(),
                    expression
                )
                .contentType(MediaType.TEXT_PLAIN_TYPE),
            Argument.of(ExecutionController.EvalResult.class)
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> executionOutputs(String tenantId, String executionId) {
        return client.toBlocking().retrieve(HttpRequest.GET("/api/v1/" + tenantId + "/outputs/executions/" + executionId), Map.class);
    }

    private Execution triggerExecutionExecution(String tenantId, String namespace, String flowId, MultipartBody requestBody, Boolean wait) {
        return triggerExecutionExecution(tenantId, namespace, flowId, requestBody, wait, null);
    }

    private Execution triggerExecutionExecution(String tenantId, String namespace, String flowId, MultipartBody requestBody, Boolean wait, String breakpoint) {
        return client.toBlocking().retrieve(
            HttpRequest
                .POST(
                    "/api/v1/" + tenantId + "/executions/" + namespace + "/" + flowId + "?labels=a:label-1&labels=b:label-2&labels=url:" + ENCODED_URL_LABEL_VALUE + (wait ? "&wait=true" : "")
                        + (breakpoint != null ? "&breakpoints=" + breakpoint : ""),
                    requestBody
                )
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        ).withTenantId(tenantId); // the endpoint didn't return the tenantId
    }

    private Execution triggerExecutionInputsFlowExecution(String tenantId, Boolean wait) {
        MultipartBody requestBody = createExecutionInputsFlowBody();

        return triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "inputs", requestBody, wait);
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

    private Execution createExecution(String tenantId, String namespace, String flowId) {
        Flow flow = flowRepositoryInterface.findById(tenantId, namespace, flowId).orElseThrow();
        return Execution.newExecution(flow, null);
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/minimal.yaml" })
    void shouldRemoveLabelsFromExecutionPreservingSystemLabels(String tenantId) throws QueueException, TimeoutException {
        // Run initial execution
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Execution executionWithLabels = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels", List.of(
                    new Label("flow-label-1", "flow-label-1"),
                    new Label("flow-label-2", "flow-label-2")
                )
            ),
            Execution.class
        );
        assertThat(executionWithLabels).isNotNull();

        Execution updated = awaitExecution(
            result.getId(),
            exec -> !exec.getLabels().contains(new Label("existing", "label"))
        );
        assertThat(updated.getLabels()).contains(new Label("flow-label-1", "flow-label-1"), new Label("flow-label-2", "flow-label-2"));

        // Update with only one custom label
        Execution executionWithOneLabel = client.toBlocking().retrieve(
            HttpRequest.POST(
                "/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels",
                List.of(new Label("flow-label-1", "flow-label-1"))
            ),
            Execution.class
        );
        assertThat(executionWithOneLabel).isNotNull();

        updated = awaitExecution(
            result.getId(),
            exec -> !exec.getLabels().contains(new Label("flow-label-2", "flow-label-2"))
        );
        assertThat(updated.getLabels()).contains(new Label("flow-label-1", "flow-label-1"));

        // Remove all custom labels
        Execution executionWithNoLabels = client.toBlocking().retrieve(
            HttpRequest.POST("/api/v1/%s/executions/".formatted(tenantId) + result.getId() + "/actions/labels", Collections.emptyList()),
            Execution.class
        );
        assertThat(executionWithNoLabels).isNotNull();

        updated = awaitExecution(
            result.getId(),
            exec -> !exec.getLabels().contains(new Label("flow-label-1", "flow-label-1"))
        );
        assertThat(updated.getLabels().stream().allMatch(l -> l.key().startsWith(Label.SYSTEM_PREFIX))).isTrue();
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldnotallowaddingsystemlabels")
    void shouldNotAllowAddingSystemLabels() throws QueueException, TimeoutException {
        String tenantId = "shouldnotallowaddingsystemlabels";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = runnerUtils.runOne(tenantId, TESTS_FLOW_NS, "minimal");
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        List<Label> systemLabels = List.of(new Label("system.key", "system-value"));
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + result.getId() + "/actions/labels", systemLabels),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getMessage()).contains("System labels can only be set by Kestra itself");
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldrestrictfromlabel")
    void shouldRestrictFromLabel() {
        String tenantId = "shouldrestrictfromlabel";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        // system.from=ui (sent by the UI) must be accepted and preserved
        Execution uiExecution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/%s/executions/io.kestra.tests/minimal?labels=system.from:ui&wait=true".formatted(tenantId), null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        assertThat(uiExecution.getLabels()).anyMatch(l -> l.key().equals(Label.FROM) && Label.FromLabel.UI.value.equals(l.value()));

        // system.from with any other value must be rejected
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().retrieve(
                HttpRequest
                    .POST("/api/v1/%s/executions/io.kestra.tests/minimal?labels=system.from:scheduler".formatted(tenantId), null)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
                Execution.class
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getMessage()).contains("System labels can only be set by Kestra itself");
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldsuspendatbreakpointthenresumewhenasked")
    void shouldSuspendAtBreakpointWhenTriggeredThenResumeWhenAsked() {
        String tenantId = "shouldsuspendatbreakpointthenresumewhenasked";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false, "date");
        Execution suspended = awaitExecution(execution.getId(), State.Type.BREAKPOINT);

        // the execution must have stopped exactly where we expect before it gets resumed
        assertThat(suspended.getTaskRunList()).hasSize(1);
        assertThat(suspended.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.BREAKPOINT);

        HttpResponse<Execution> resume = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + suspended.getId() + "/actions/resume-from-breakpoint", null),
            Execution.class
        );
        assertThat(resume.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(resume.body()).isNotNull();

        // wait for the exec to be terminated
        Execution terminated = runnerUtils.awaitExecution(
            it -> execution.getId().equals(it.getId()) && it.getState().isTerminated(),
            execution,
            Duration.ofSeconds(10)
        );
        assertThat(terminated.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(terminated.getTaskRunList()).hasSize(1);
        assertThat(terminated.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldresumebreakpointexecutionswhenbulkresumedbyids")
    void shouldResumeBreakpointExecutionsWhenBulkResumedByIds() {
        String tenantId = "shouldresumebreakpointexecutionswhenbulkresumedbyids";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution execution1 = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false, "date");
        Execution execution2 = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "minimal", null, false, "date");
        Execution suspended1 = awaitExecution(tenantId, execution1.getId(), exec -> exec.getState().isBreakpoint());
        Execution suspended2 = awaitExecution(tenantId, execution2.getId(), exec -> exec.getState().isBreakpoint());

        HttpResponse<ApiAsyncOperationResponse> resumeResponse = client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/" + tenantId + "/executions/resume/by-ids",
                List.of(execution1.getId(), execution2.getId())
            ),
            ApiAsyncOperationResponse.class
        );
        assertThat(resumeResponse.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(resumeResponse.body().operationId()).isNotBlank();
        assertThat(resumeResponse.body().totalItems()).isEqualTo(2);

        Execution terminated1 = runnerUtils.awaitExecution(
            it -> execution1.getId().equals(it.getId()) && it.getState().isTerminated(),
            suspended1,
            Duration.ofSeconds(30)
        );
        Execution terminated2 = runnerUtils.awaitExecution(
            it -> execution2.getId().equals(it.getId()) && it.getState().isTerminated(),
            suspended2,
            Duration.ofSeconds(30)
        );
        assertThat(terminated1.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(terminated2.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                HttpRequest.POST(
                    "/api/v1/" + tenantId + "/executions/resume/by-ids",
                    List.of(execution1.getId(), execution2.getId())
                )
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
    }

    @FlakyTest(description = "SSE event stream race: Thread.sleep workaround can miss 'end' events under CI load")
    @Test
    @LoadFlows(
        value = { "flows/valids/subflow-parent.yaml",
            "flows/valids/subflow-child.yaml",
            "flows/valids/subflow-grand-child.yaml" },
        tenantId = "triggerexecutionandfollowdependencies"
    )
    void triggerExecutionAndFollowDependencies() throws InterruptedException {
        String tenantId = "triggerexecutionandfollowdependencies";
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution result = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, "subflow-parent", null, true);

        // without this slight delay, the event stream may miss some 'end' events
        Thread.sleep(500);

        List<Event<ExecutionStatusEvent>> results = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + result.getId() + "/follow-dependencies?expandAll=true", ExecutionStatusEvent.class)
            .collectList()
            .block();

        assertThat(results).isNotNull();
        assertThat(results.size()).isGreaterThanOrEqualTo(5);
        assertThat(results.getFirst().getId()).isEqualTo("start");
        assertThat(results.getLast().getId()).isEqualTo("end-all");
        // check that we have 3 end events and 3 result in SUCCESS
        assertThat(results.stream().filter(event -> event.getId().equals("end"))).hasSize(3);
        assertThat(results.stream().filter(event -> event.getData().state() != null && event.getData().state().getCurrent().equals(State.Type.SUCCESS))).hasSize(3);

        // check that a second call work: calling follow on an already terminated execution.
        results = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + result.getId() + "/follow-dependencies?expandAll=true", ExecutionStatusEvent.class)
            .collectList()
            .block();

        assertThat(results).isNotNull();
        assertThat(results.size()).isGreaterThan(1);
        assertThat(results.getFirst().getId()).isEqualTo("start");
        assertThat(results.getLast().getId()).isEqualTo("end-all");
        // check that we have 3 end events and 3 results in SUCCESS
        assertThat(results.stream().filter(event -> event.getId().equals("end"))).hasSize(3);
        assertThat(results.stream().filter(event -> event.getData().state() != null && event.getData().state().getCurrent().equals(State.Type.SUCCESS))).hasSize(3);

        // check that a without expandAll it would return only the immediate dependencies.
        results = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + result.getId() + "/follow-dependencies", ExecutionStatusEvent.class)
            .collectList()
            .block();

        assertThat(results).isNotNull();
        assertThat(results.size()).isGreaterThan(1);
        assertThat(results.getFirst().getId()).isEqualTo("start");
        assertThat(results.getLast().getId()).isEqualTo("end-all");
        // check that we have 2 end events and 2 results in SUCCESS
        assertThat(results.stream().filter(event -> event.getId().equals("end"))).hasSize(2);
        assertThat(results.stream().filter(event -> event.getData().state() != null && event.getData().state().getCurrent().equals(State.Type.SUCCESS))).hasSize(2);

    }

    @Test
    @LoadFlows(
        value = { "flows/valids/follow-dependencies-partial-parent.yaml",
            "flows/valids/follow-dependencies-partial-child.yaml" },
        tenantId = "followdependenciespartiallyterminated"
    )
    void shouldEndOnlyTerminatedDependenciesWhenFollowedExecutionIsStillRunning() {
        // Given: a parent whose subflow already succeeded while the parent itself is still paused,
        // so the dependency graph is only partially terminated.
        String tenantId = "followdependenciespartiallyterminated";
        String parentFlowId = "follow-dependencies-partial-parent";
        String childFlowId = "follow-dependencies-partial-child";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution parent = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, parentFlowId, null, false);
        awaitExecution(tenantId, parent.getId(), execution -> execution.getState().isPaused());
        Execution child = awaitTerminatedExecutionOfFlow(tenantId, childFlowId);
        assertThat(child.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // When: following the dependencies of the still-paused parent. Only the pre-scan of
        // already-existing executions is asserted here, so no assertion depends on a queue delivery:
        // it runs before the queue subscription, hence the first event of each flow is its verdict.
        List<Event<ExecutionStatusEvent>> events = new CopyOnWriteArrayList<>();
        Disposable subscription = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + parent.getId() + "/follow-dependencies?expandAll=true", ExecutionStatusEvent.class)
            .subscribe(events::add);

        try {
            await()
                .atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(250))
                .untilAsserted(() ->
                {
                    assertThat(eventsForFlow(events, childFlowId)).isNotEmpty();
                    assertThat(eventsForFlow(events, parentFlowId)).isNotEmpty();
                });

            // Then: the terminated child is ended while the still-paused parent only progresses.
            assertThat(eventsForFlow(events, childFlowId).getFirst().getId()).isEqualTo("end");
            assertThat(eventsForFlow(events, parentFlowId).getFirst().getId()).isEqualTo("progress");
            // the stream stays open: the parent is still a pending dependency
            assertThat(events).extracting(Event::getId).doesNotContain("end-all");
        } finally {
            subscription.dispose();
        }

        // When: the parent is resumed, the whole graph terminates.
        HttpResponse<?> resume = client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/" + tenantId + "/executions/" + parent.getId() + "/actions/resume", null)
        );
        assertThat(resume.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        awaitExecution(tenantId, parent.getId(), execution -> execution.getState().isTerminated());

        // Then: a stream opened on the terminated graph is ended by the pre-scan alone, so it
        // completes on its own and every dependency is ended exactly once.
        List<Event<ExecutionStatusEvent>> terminatedEvents = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + parent.getId() + "/follow-dependencies?expandAll=true", ExecutionStatusEvent.class)
            .collectList()
            .block(Duration.ofSeconds(30));

        assertThat(terminatedEvents).isNotNull();
        assertThat(eventsForFlow(terminatedEvents, childFlowId)).extracting(Event::getId).containsExactly("end");
        assertThat(eventsForFlow(terminatedEvents, parentFlowId)).extracting(Event::getId).containsExactly("end");
        assertThat(terminatedEvents.getLast().getId()).isEqualTo("end-all");
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/follow-dependencies-loop-parent.yaml",
            "flows/valids/follow-dependencies-partial-child.yaml" },
        tenantId = "followdependenciesloopiterations"
    )
    void shouldIgnoreLoopIterationsWhenFollowingDependencies() {
        // Given: a parent that is paused after its subflow and all its Loop iterations terminated.
        // The iterations share the parent's flow and correlation id but are not the parent.
        String tenantId = "followdependenciesloopiterations";
        String parentFlowId = "follow-dependencies-loop-parent";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution parent = triggerExecutionExecution(tenantId, TESTS_FLOW_NS, parentFlowId, null, false);
        awaitExecution(tenantId, parent.getId(), execution -> execution.getState().isPaused());

        // When: following the dependencies of the still-paused parent
        List<Event<ExecutionStatusEvent>> events = new CopyOnWriteArrayList<>();
        Disposable subscription = sseClient
            .eventStream("/api/v1/" + tenantId + "/executions/" + parent.getId() + "/follow-dependencies?expandAll=true", ExecutionStatusEvent.class)
            .subscribe(events::add);

        try {
            await()
                .atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(250))
                .untilAsserted(() -> assertThat(eventsForFlow(events, parentFlowId)).isNotEmpty());

            // Then: only the parent reports for its flow, and the stream stays open since it is still paused.
            assertThat(eventsForFlow(events, parentFlowId)).extracting(event -> event.getData().executionId()).containsOnly(parent.getId());
            assertThat(eventsForFlow(events, parentFlowId).getFirst().getId()).isEqualTo("progress");
            assertThat(events).extracting(Event::getId).doesNotContain("end-all");
        } finally {
            subscription.dispose();
        }
    }

    private static List<Event<ExecutionStatusEvent>> eventsForFlow(List<Event<ExecutionStatusEvent>> events, String flowId) {
        return events.stream().filter(event -> flowId.equals(event.getData().flowId())).toList();
    }

    @Test
    @LoadFlows({ "flows/valids/logs.yaml" })
    void shouldReturnBadRequestWhenRestartByIdsCalledOnInvalidExecutions() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/logs",
                null
            ),
            Execution.class
        );

        // EXECUTION RUNNING STATE
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/main/executions/restart/by-ids",
                    List.of(execution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);

        Execution successful = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/logs?wait=true",
                null
            ),
            Execution.class
        );
        assertThat(successful.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // EXECUTION SUCCESS STATE
        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/main/executions/restart/by-ids",
                    List.of(successful.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);

        // EXECUTION NOT FOUND
        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/main/executions/restart/by-ids",
                    List.of("NotExists")
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/failed-first.yaml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenRestartExecutionsByIdsCalled() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/failed-first",
                null
            ),
            Execution.class
        );

        awaitExecution(execution.getId());

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            POST(
                "/api/v1/main/executions/restart/by-ids",
                List.of(execution.getId())
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/failed-first.yaml" })
    void shouldReturn202WhenRestartExecutionsByIdsCalledWithLatestRevision() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/failed-first",
                null
            ),
            Execution.class
        );

        awaitExecution(execution.getId());

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            POST(
                "/api/v1/main/executions/restart/by-ids?latestRevision=true",
                List.of(execution.getId())
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/failed-first.yaml" })
    void shouldReturn202WhenRestartExecutionsByQueryCalledWithLatestRevision() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/failed-first",
                null
            ),
            Execution.class
        );

        awaitExecution(execution.getId());

        HttpResponse<ApiAsyncOperationResponse> response = client.toBlocking().exchange(
            POST(
                "/api/v1/main/executions/restart/by-query?filters[q][EQUALS]=%s&latestRevision=true".formatted(execution.getId()),
                List.of()
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body().operationId()).isNotBlank();
        assertThat(response.body().totalItems()).isEqualTo(1);
    }

    @Test
    void shouldRestartOnLatestPublishedRevisionWhenLatestRevisionIsDraft() {
        String flowId = IdUtils.create();
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: fail
                type: io.kestra.plugin.core.execution.Fail
                errorMessage: %s
            """;
        client.toBlocking().retrieve(POST("/api/v1/main/flows", source.formatted(flowId, TESTS_FLOW_NS, "published")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        Execution execution = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        awaitExecution(execution.getId());
        client.toBlocking().retrieve(
            PUT("/api/v1/main/flows/" + TESTS_FLOW_NS + "/" + flowId + "?draft=true", source.formatted(flowId, TESTS_FLOW_NS, "unpublished")).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );

        client.toBlocking().exchange(
            POST("/api/v1/main/executions/restart/by-ids?latestRevision=true", List.of(execution.getId())),
            ApiAsyncOperationResponse.class
        );

        Execution restarted = await().atMost(Duration.ofSeconds(10)).until(
            () -> executionRepositoryInterface.findByFlowId(MAIN_TENANT, TESTS_FLOW_NS, flowId, Pageable.from(1, 10)).stream()
                .filter(it -> !it.getId().equals(execution.getId()))
                .findFirst(),
            Optional::isPresent
        ).orElseThrow();
        assertThat(restarted.getFlowRevision()).isEqualTo(1);
    }

    @Test
    void shouldNotRunAgainAnExecutionOfADeletedFlow() {
        String flowId = IdUtils.create();
        client.toBlocking().retrieve(
            POST(
                "/api/v1/main/flows",
                """
                    id: %s
                    namespace: %s
                    tasks:
                      - id: fail
                        type: io.kestra.plugin.core.execution.Fail
                    """.formatted(flowId, TESTS_FLOW_NS)
            ).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );
        Execution execution = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        String taskRunId = awaitExecution(execution.getId()).getTaskRunList().getFirst().getId();
        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/flows/" + TESTS_FLOW_NS + "/" + flowId));

        for (String query : List.of("", "?revision=1")) {
            HttpClientResponseException exception = assertThrows(
                HttpClientResponseException.class,
                () -> client.toBlocking().exchange(POST("/api/v1/main/executions/" + execution.getId() + "/actions/restart" + query, null), Execution.class)
            );
            assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        }

        HttpClientResponseException stateException = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/state", new ExecutionController.StateRequest(taskRunId, State.Type.SUCCESS)), Execution.class
            )
        );
        assertThat(stateException.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

        // a bulk restart is accepted, then refused by the executor
        client.toBlocking().exchange(POST("/api/v1/main/executions/restart/by-ids", List.of(execution.getId())), ApiAsyncOperationResponse.class);
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(
            () -> executionRepositoryInterface.findById(MAIN_TENANT, execution.getId()).orElseThrow().getState().getHistories().stream()
                .noneMatch(history -> history.getState() == State.Type.RESTARTED)
        );
    }

    @Test
    void shouldNotRunAgainAnExecutionOfADisabledFlowUnlessAnEnabledRevisionIsRequested() {
        String flowId = IdUtils.create();
        client.toBlocking().retrieve(
            POST(
                "/api/v1/main/flows",
                """
                    id: %s
                    namespace: %s
                    tasks:
                      - id: fail
                        type: io.kestra.plugin.core.execution.Fail
                    """.formatted(flowId, TESTS_FLOW_NS)
            ).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );
        Execution execution = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        String taskRunId = awaitExecution(execution.getId()).getTaskRunList().getFirst().getId();
        client.toBlocking().exchange(POST("/api/v1/main/flows/disable/by-ids", List.of(new IdWithNamespace(TESTS_FLOW_NS, flowId))));

        HttpClientResponseException restartException = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(POST("/api/v1/main/executions/" + execution.getId() + "/actions/restart", null), Execution.class)
        );
        assertThat(restartException.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());

        HttpClientResponseException stateException = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/" + execution.getId() + "/actions/state", new ExecutionController.StateRequest(taskRunId, State.Type.SUCCESS)), Execution.class
            )
        );
        assertThat(stateException.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());

        client.toBlocking().exchange(POST("/api/v1/main/executions/" + execution.getId() + "/actions/restart?revision=1", null), Execution.class);
        Execution restarted = await().atMost(Duration.ofSeconds(10)).until(
            () -> executionRepositoryInterface.findByFlowId(MAIN_TENANT, TESTS_FLOW_NS, flowId, Pageable.from(1, 10)).stream()
                .filter(it -> !it.getId().equals(execution.getId()))
                .findFirst(),
            Optional::isPresent
        ).orElseThrow();
        assertThat(restarted.getFlowRevision()).isEqualTo(1);
    }

    @Test
    void shouldRestartOnAnOldRevisionOfALiveFlowUnlessThatRevisionWasDeleted() {
        String flowId = IdUtils.create();
        String flowUri = "/api/v1/main/flows/" + TESTS_FLOW_NS + "/" + flowId;
        String source = """
            id: %s
            namespace: %s
            tasks:
              - id: fail
                type: io.kestra.plugin.core.execution.Fail
                errorMessage: %s
            """;
        client.toBlocking().retrieve(POST("/api/v1/main/flows", source.formatted(flowId, TESTS_FLOW_NS, "first")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        client.toBlocking().retrieve(PUT(flowUri, source.formatted(flowId, TESTS_FLOW_NS, "second")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        client.toBlocking().retrieve(PUT(flowUri, source.formatted(flowId, TESTS_FLOW_NS, "third")).contentType(MediaType.APPLICATION_YAML), FlowWithSource.class);
        Execution execution = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        assertThat(execution.getFlowRevision()).isEqualTo(3);
        awaitExecution(execution.getId());
        client.toBlocking().exchange(HttpRequest.DELETE(flowUri + "/revisions?revisions=2"));
        String restartUri = "/api/v1/main/executions/" + execution.getId() + "/actions/restart?revision=";

        HttpClientResponseException exception = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(POST(restartUri + 2, null), Execution.class)
        );
        client.toBlocking().exchange(POST(restartUri + 1, null), Execution.class);

        assertThat(exception.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        Execution restarted = await().atMost(Duration.ofSeconds(10)).until(
            () -> executionRepositoryInterface.findByFlowId(MAIN_TENANT, TESTS_FLOW_NS, flowId, Pageable.from(1, 10)).stream()
                .filter(it -> !it.getId().equals(execution.getId()))
                .findFirst(),
            Optional::isPresent
        ).orElseThrow();
        assertThat(restarted.getFlowRevision()).isEqualTo(1);
    }

    @Test
    void shouldRefuseToReplayExecutionsByIdsWhenFlowIsDisabled() {
        String flowId = IdUtils.create();
        client.toBlocking().retrieve(
            POST(
                "/api/v1/main/flows",
                """
                    id: %s
                    namespace: %s
                    tasks:
                      - id: log
                        type: io.kestra.plugin.core.log.Log
                        message: hello
                    """.formatted(flowId, TESTS_FLOW_NS)
            ).contentType(MediaType.APPLICATION_YAML),
            FlowWithSource.class
        );
        Execution execution = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        awaitExecution(execution.getId());
        client.toBlocking().exchange(POST("/api/v1/main/flows/disable/by-ids", List.of(new IdWithNamespace(TESTS_FLOW_NS, flowId))));

        assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(
                POST("/api/v1/main/executions/replay/by-ids", List.of(execution.getId())),
                ApiAsyncOperationResponse.class
            )
        );
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(3)).until(
            () -> executionRepositoryInterface.findByFlowId(MAIN_TENANT, TESTS_FLOW_NS, flowId, Pageable.from(1, 10)).size() == 1
        );
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/pause-test.yaml" })
    void shouldReturnConflictWhenRestartExecutionCalledOnPausedExecution(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution pausedExecution = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/restart".formatted(tenantId, pausedExecution.getId()),
                    List.of(pausedExecution.getId())
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("Cannot restart execution: current state is 'PAUSED', expected terminated.");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/restart/by-ids".formatted(tenantId),
                    List.of(pausedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Optional<String> bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be restarted, current state is 'PAUSED'");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/restart/by-query?filters[q][EQUALS]=%s".formatted(tenantId, pausedExecution.getId()),
                    List.of(pausedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be restarted, current state is 'PAUSED'");
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/pause-test.yaml" })
    void shouldReturnConflictWhenRestartExecutionCalledOnKilledExecution(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution pausedExecution = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        HttpResponse<?> killResponse = client.toBlocking().exchange(
            HttpRequest.DELETE("/api/v1/%s/executions/%s/actions/kill".formatted(tenantId, pausedExecution.getId()))
        );
        assertThat(killResponse.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        Execution killedExecution = awaitExecution(pausedExecution.getId(), exec -> exec.getState().getCurrent().isKilled());
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/restart".formatted(tenantId, killedExecution.getId()),
                    List.of(killedExecution.getId())
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("Cannot restart execution: current state is 'KILLED', expected terminated.");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/restart/by-ids".formatted(tenantId),
                    List.of(killedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Optional<String> bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be restarted, current state is 'KILLED'");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/restart/by-query?filters[q][EQUALS]=%s".formatted(tenantId, killedExecution.getId()),
                    List.of(killedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be restarted, current state is 'KILLED'");
    }

    @Test
    @LoadFlowsWithTenant({ "flows/valids/pause-test.yaml" })
    void shouldReturnConflictWhenReplayCalledOnPausedExecution(String tenantId) throws QueueException {
        when(tenantService.resolveTenant()).thenReturn(tenantId);
        Execution pausedExecution = runnerUtils.runOneUntilPaused(tenantId, TESTS_FLOW_NS, "pause-test");
        assertThat(pausedExecution.getState().isPaused()).isTrue();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/replay".formatted(tenantId, pausedExecution.getId()),
                    Map.of()
                ),
                Execution.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("Cannot replay execution: current state is 'PAUSED', expected terminated.");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/replay/by-ids".formatted(tenantId),
                    List.of(pausedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Optional<String> bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be replayed, current state is 'PAUSED'");

        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/replay/by-query?filters[q][EQUALS]=%s".formatted(tenantId, pausedExecution.getId()),
                    List.of(pausedExecution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        bulkErrorResponse = e.getResponse().getBody(String.class);
        assertThat(bulkErrorResponse).isPresent();
        assertThat(bulkErrorResponse.get()).contains("must be terminated to be replayed, current state is 'PAUSED'");
    }

    @Test
    @LoadFlows(value = { "flows/valids/minimal.yaml" }, tenantId = "shouldreplayplaygroundatbreakpoint")
    void shouldReplayOnlyPlaygroundExecutionWhenSuspendedAtBreakpoint() {
        String tenantId = "shouldreplayplaygroundatbreakpoint";
        when(tenantService.resolveTenant()).thenReturn(tenantId);

        Execution playground = triggerSuspendedExecution(tenantId, "&kind=PLAYGROUND");
        Execution playgroundReplay = client.toBlocking().retrieve(
            POST(
                "/api/v1/%s/executions/%s/actions/replay?taskRunId=%s".formatted(tenantId, playground.getId(), playground.getTaskRunList().getFirst().getId()),
                ImmutableMap.of()
            ),
            Execution.class
        );
        assertThat(playgroundReplay.getId()).isNotEqualTo(playground.getId());

        Execution regular = triggerSuspendedExecution(tenantId, "");
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                POST(
                    "/api/v1/%s/executions/%s/actions/replay?taskRunId=%s".formatted(tenantId, regular.getId(), regular.getTaskRunList().getFirst().getId()),
                    ImmutableMap.of()
                ),
                Execution.class
            )
        );
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getMessage()).contains("Cannot replay execution: current state is 'BREAKPOINT', expected terminated.");
    }

    @Test
    void shouldReplayANormalExecutionInThePlaygroundOnANewerDraftRevision() {
        String flowId = IdUtils.create();
        FlowWithSource published = flowRepositoryInterface.create(GenericFlow.fromYaml(MAIN_TENANT, threeStepsFlow(flowId, false, "v1")));
        Execution source = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        Execution finished = awaitExecution(source.getId(), State.Type.SUCCESS);
        FlowWithSource draft = flowRepositoryInterface.update(GenericFlow.fromYaml(MAIN_TENANT, threeStepsFlow(flowId, true, "v2")), published);

        Execution replay = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/%s/actions/replay?taskRunId=%s&revision=%d&breakpoints=third&kind=PLAYGROUND"
                    .formatted(finished.getId(), finished.findTaskRunsByTaskId("second").getFirst().getId(), draft.getRevision()),
                null
            ),
            Execution.class
        );
        Execution suspended = awaitExecution(replay.getId(), State.Type.BREAKPOINT);

        assertThat(suspended.getKind()).isEqualTo(ExecutionKind.PLAYGROUND);
        assertThat(suspended.getFlowRevision()).isEqualTo(draft.getRevision());
        assertThat(suspended.findTaskRunsByTaskId("first").getFirst().getState().getStartDate())
            .as("the task before the replayed one is reused, not run again")
            .isEqualTo(finished.findTaskRunsByTaskId("first").getFirst().getState().getStartDate());
        assertThat(suspended.findTaskRunsByTaskId("second").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(suspended.findTaskRunsByTaskId("third").getFirst().getState().getCurrent()).isEqualTo(State.Type.BREAKPOINT);
        assertThat(client.toBlocking().retrieve(GET("/api/v1/main/executions/" + finished.getId()), Execution.class).getLabels())
            .as("reusing a production execution in the playground does not mark it as replayed")
            .doesNotContain(new Label(Label.REPLAYED, "true"));
    }

    @Test
    void shouldRejectAReplayOfANormalExecutionOnADraftUnlessItIsAPlaygroundOne() {
        String flowId = IdUtils.create();
        FlowWithSource published = flowRepositoryInterface.create(GenericFlow.fromYaml(MAIN_TENANT, threeStepsFlow(flowId, false, "v1")));
        Execution source = client.toBlocking().retrieve(POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/" + flowId, null), Execution.class);
        Execution finished = awaitExecution(source.getId(), State.Type.SUCCESS);
        FlowWithSource draft = flowRepositoryInterface.update(GenericFlow.fromYaml(MAIN_TENANT, threeStepsFlow(flowId, true, "v2")), published);
        String replayUri = "/api/v1/main/executions/%s/actions/replay?taskRunId=%s&revision=%d"
            .formatted(finished.getId(), finished.findTaskRunsByTaskId("second").getFirst().getId(), draft.getRevision());

        HttpClientResponseException asNormal = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(POST(replayUri, null), Execution.class)
        );
        HttpClientResponseException asTest = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(POST(replayUri + "&kind=TEST", null), Execution.class)
        );

        assertThat(asNormal.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(asNormal.getResponse().getBody(String.class).orElse("")).contains("Draft revisions can only be executed as playground executions.");
        assertThat(asTest.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(asTest.getResponse().getBody(String.class).orElse("")).contains("only a PLAYGROUND replay may change the kind");
    }

    private static String threeStepsFlow(String flowId, boolean draft, String secondFormat) {
        return """
            id: %s
            namespace: %s
            draft: %s
            tasks:
              - id: first
                type: io.kestra.plugin.core.debug.Return
                format: "{{ execution.id }}"
              - id: second
                type: io.kestra.plugin.core.debug.Return
                format: %s
              - id: third
                type: io.kestra.plugin.core.debug.Return
                format: done
            """.formatted(flowId, TESTS_FLOW_NS, draft, secondFormat);
    }

    private Execution triggerSuspendedExecution(String tenantId, String extraQuery) {
        Execution execution = client.toBlocking().retrieve(
            HttpRequest
                .POST("/api/v1/" + tenantId + "/executions/" + TESTS_FLOW_NS + "/minimal?breakpoints=date" + extraQuery, null)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
            Execution.class
        );
        return awaitExecution(execution.getId(), State.Type.BREAKPOINT);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldReturnBadRequestWhenKillByIdsCalledOnInvalidExecutions() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/minimal",
                null
            ),
            Execution.class
        );

        awaitExecution(execution.getId());

        // EXECUTION TERMINATED STATE
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                DELETE(
                    "/api/v1/main/executions/kill/by-ids",
                    List.of(execution.getId())
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);

        // EXECUTION NOT FOUND
        e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(
                DELETE(
                    "/api/v1/main/executions/kill/by-ids",
                    List.of("NotExists")
                ),
                MutableHttpResponse.class
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        Problems.assertProblem(e, ProblemTypes.BULK_VALIDATION_FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/sleep-long.yml" })
    void shouldReturn202WithOperationIdAndTotalItemsWhenKillExecutionsByIdsCalled() {
        Execution execution = client.toBlocking().retrieve(
            POST(
                "/api/v1/main/executions/" + TESTS_FLOW_NS + "/sleep-long",
                null
            ),
            Execution.class
        );

        awaitExecution(execution.getId(), exec -> exec.getState().isRunning());

        HttpResponse<ApiAsyncOperationResponse> result = client.toBlocking().exchange(
            DELETE(
                "/api/v1/main/executions/kill/by-ids",
                List.of(execution.getId())
            ),
            ApiAsyncOperationResponse.class
        );

        assertThat(result.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(result.body().operationId()).isNotBlank();
        assertThat(result.body().totalItems()).isEqualTo(1);
    }

    @Test
    @LoadFlows("flows/valids/webhook-outputs.yaml")
    void webhookWithOutputs() {
        HttpResponse<Map<String, Object>> response = client.toBlocking().exchange(
            GET(
                "/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS + "/webhook-outputs/webhook-outputs"
            ),
            Argument.mapOf(String.class, Object.class)
        );

        assertThat(response.getStatus().getCode()).isEqualTo(202);
        Map<String, Object> outputs = response.getBody().orElseThrow();
        assertThat(outputs).hasFieldOrPropertyWithValue("status", "ok");
        assertThat(outputs).containsKey("executionId");
    }

    @Test
    @LoadFlows("flows/valids/webhook-response.yaml")
    void webhookWithCustomResponse() {
        HttpResponse<String> response = client.toBlocking().exchange(
            GET(
                "/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS +
                    "/webhook-response/webhook-response?challenge=verified&token=kestra"
            ),
            String.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.getContentType()).contains(MediaType.TEXT_PLAIN_TYPE);
        assertThat(response.getHeaders().get("X-Webhook-Token")).isEqualTo("kestra");
        assertThat(response.body()).isEqualTo("verified");
    }

    @Test
    @LoadFlows("flows/valids/webhook-response.yaml")
    void shouldSandboxWebhookResponseWhenFlowSetsItsOwnContentSecurityPolicy() {
        HttpResponse<String> response = client.toBlocking().exchange(
            GET(
                "/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS +
                    "/webhook-response/webhook-response?challenge=verified&token=kestra"
            ),
            String.class
        );

        assertThat(response.getHeaders().getAll("Content-Security-Policy")).containsExactly("sandbox");
        assertThat(response.getHeaders().getAll("Connection")).doesNotContain("Content-Security-Policy");
    }

    @Test
    @LoadFlows("flows/valids/webhook-response.yaml")
    void webhookCustomResponseDoesNotRenderRequestDataTwice() {
        HttpResponse<String> response = client.toBlocking().exchange(
            GET(
                "/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS +
                    "/webhook-response/webhook-response?challenge=%7B%7B%20trigger.parameters.token%5B0%5D%20%7D%7D&token=kestra"
            ),
            String.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.ACCEPTED.getCode());
        assertThat(response.body()).isEqualTo("{{ trigger.parameters.token[0] }}");
    }

    @Test
    @LoadFlows("flows/valids/webhook-plaintext.yaml")
    void webhookWithPlainTextResponseContentType() {
        HttpResponse<String> response = client.toBlocking().exchange(
            GET("/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS + "/webhook-plaintext/webhook-plaintext"),
            String.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(200);
        assertThat(response.getContentType().orElseThrow().toString()).isEqualTo("text/plain");
        assertThat(response.body()).isEqualTo("{\"response\":\"hello-world\"}");
    }

    @Test
    @LoadFlows("flows/valids/webhook-plaintext.yaml")
    void webhookWithPlainTextValidationToken() {
        HttpResponse<String> response = client.toBlocking().exchange(
            GET("/api/v1/main/executions/webhook/" + ExecutionControllerTest.TESTS_FLOW_NS + "/webhook-plaintext/webhook-plaintext?validationToken=abc123"),
            String.class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(200);
        assertThat(response.getContentType().orElseThrow().toString()).isEqualTo("text/plain");
        assertThat(response.body()).isEqualTo("{\"response\":\"abc123\"}");
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void exportExecutions(Execution execution) {
        HttpResponse<byte[]> response = client.toBlocking().exchange(
            HttpRequest.GET("/api/v1/main/executions/export/by-query/csv"),
            byte[].class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getHeaders().get("Content-Disposition")).contains("attachment; filename=executions.csv");
        String csv = new String(response.body());
        assertThat(csv).contains(execution.getId());
        assertThat(csv).doesNotContain("tenantId");
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" })
    void commaInSingleLabelsValue() {
        String encodedCommaWithinLabel = URLEncoder.encode("project:foo,bar", StandardCharsets.UTF_8);

        MutableHttpRequest<Object> deleteRequest = HttpRequest
            .DELETE("/api/v1/main/executions/by-query?filters[labels][EQUALS][project]=foo,bar");
        assertDoesNotThrow(() -> client.toBlocking().retrieve(deleteRequest, PagedResults.class));

        MutableHttpRequest<List<Object>> restartRequest = HttpRequest
            .POST("/api/v1/main/executions/restart/by-query?filters[labels][EQUALS][project]=foo,bar", List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(restartRequest, ApiAsyncOperationResponse.class));

        MutableHttpRequest<List<Object>> resumeRequest = HttpRequest
            .POST("/api/v1/main/executions/resume/by-query?filters[labels][EQUALS][project]=foo,bar", List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(resumeRequest, ApiAsyncOperationResponse.class));

        MutableHttpRequest<List<Object>> replayRequest = HttpRequest
            .POST("/api/v1/main/executions/replay/by-query?filters[labels][EQUALS][project]=foo,bar", List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(replayRequest, ApiAsyncOperationResponse.class));

        MutableHttpRequest<List<Object>> labelsRequest = HttpRequest
            .POST("/api/v1/main/executions/labels/by-query?filters[labels][EQUALS][project]=foo,bar", List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(labelsRequest, ApiAsyncOperationResponse.class));

        MutableHttpRequest<List<Object>> killRequest = HttpRequest
            .DELETE("/api/v1/main/executions/kill/by-query?filters[labels][EQUALS][project]=foo,bar", List.of());
        assertDoesNotThrow(() -> client.toBlocking().retrieve(killRequest, ApiAsyncOperationResponse.class));

        MutableHttpRequest<MultipartBody> createRequest = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/inputs?labels=" + encodedCommaWithinLabel, createExecutionInputsFlowBody())
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        assertThat(client.toBlocking().retrieve(createRequest, Execution.class).getLabels()).contains(new Label("project", "foo,bar"));

        MutableHttpRequest<Object> searchRequest = HttpRequest
            .GET("/api/v1/main/executions/search?filters[labels][EQUALS][project]=foo,bar");
        await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(searchRequest, PagedResults.class).getTotal(),
            it -> it == 1L
        );

        MutableHttpRequest<Object> searchRequest_triggerExecution = HttpRequest
            .GET("/api/v1/main/executions/search?filters[triggerExecutionId][EQUALS]=test");
        assertThat(client.toBlocking().retrieve(searchRequest_triggerExecution, PagedResults.class).getTotal()).isEqualTo(0L);
    }

    @Test
    @LoadFlows(value = { "flows/valids/inputs.yaml" })
    void commaInOneOfMultiLabels() {
        String encodedCommaWithinLabel = URLEncoder.encode("project:foo,bar", StandardCharsets.UTF_8);
        String encodedRegularLabel = URLEncoder.encode("status:test", StandardCharsets.UTF_8);

        MutableHttpRequest<MultipartBody> createRequest = HttpRequest
            .POST("/api/v1/main/executions/" + TESTS_FLOW_NS + "/inputs?labels=" + encodedCommaWithinLabel + "&labels=" + encodedRegularLabel, createExecutionInputsFlowBody())
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE);
        assertThat(client.toBlocking().retrieve(createRequest, Execution.class).getLabels()).contains(new Label("project", "foo,bar"), new Label("status", "test"));

        MutableHttpRequest<Object> searchRequest = HttpRequest
            .GET("/api/v1/main/executions/search?filters[labels][EQUALS][project]=foo,bar" + "&filters[labels][EQUALS][status]=test");
        await().atMost(Duration.ofSeconds(10)).until(
            () -> client.toBlocking().retrieve(searchRequest, PagedResults.class).getTotal(),
            it -> it == 1L
        );

    }

    private List<Label> getExecutionNonSystemLabels(List<Label> labels) {
        return labels == null ? List.of()
            : labels.stream()
                .filter(l -> !l.key().startsWith(Label.SYSTEM_PREFIX))
                .collect(Collectors.toList());
    }

    private List<Label> getExecutionSystemLabels(List<Label> allLabelsFromExecution) {
        return allLabelsFromExecution.stream()
            .filter(label -> label.key().startsWith(Label.SYSTEM_PREFIX))
            .collect(Collectors.toList());
    }

    private void assertLabelCounts(List<Label> allLabels, int expectedCustomCount, Matcher<Integer> expectedSystemMatcher) {
        List<Label> customLabels = getExecutionNonSystemLabels(allLabels);
        List<Label> systemLabels = getExecutionSystemLabels(allLabels);
        assertThat(customLabels).as("Custom label count").hasSize(expectedCustomCount);
        assertThat("System label count", systemLabels, hasSize(expectedSystemMatcher));
    }

    private URI createFile() throws IOException {
        File tempFile = File.createTempFile("file", ".txt");
        Files.write(tempFile.toPath(), "Hello World".getBytes());
        return tempFile.toPath().toUri();
    }

    private void createNsFile(String namespace, String content) throws IOException, URISyntaxException {
        namespaceFactory.of(MAIN_TENANT, namespace).putFile(Path.of("/file.txt"), new ByteArrayInputStream(content.getBytes()));
    }

    private Execution awaitExecution(String executionId) {
        return await()
            .atMost(Duration.ofSeconds(10))
            .with().pollDelay(Duration.ofMillis(100)).pollInterval(Duration.ofMillis(250))
            .until(
                () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + executionId), Execution.class),
                execution -> execution.getState().isTerminated()
            );
    }

    private Execution awaitExecution(String executionId, State.Type state) {
        return await()
            .atMost(Duration.ofSeconds(10))
            .with().pollDelay(Duration.ofMillis(100)).pollInterval(Duration.ofMillis(250))
            .until(
                () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + executionId), Execution.class),
                execution -> execution.getState().getCurrent() == state
            );
    }

    private Execution awaitExecution(String executionId, Predicate<Execution> predicate) {
        return await()
            .atMost(Duration.ofSeconds(10))
            .with().pollDelay(Duration.ofMillis(100)).pollInterval(Duration.ofMillis(250))
            .until(
                () -> client.toBlocking().retrieve(GET("/api/v1/main/executions/" + executionId), Execution.class),
                predicate
            );
    }

    /** Repository-based variant so it works for any tenant, unlike the {@code /api/v1/main} ones above. */
    private Execution awaitExecution(String tenantId, String executionId, Predicate<Execution> predicate) {
        return await()
            .atMost(Duration.ofSeconds(30))
            .with().pollDelay(Duration.ofMillis(100)).pollInterval(Duration.ofMillis(250))
            .until(
                () -> executionRepositoryInterface.findById(tenantId, executionId).orElse(null),
                execution -> execution != null && predicate.test(execution)
            );
    }

    private Execution awaitTerminatedExecutionOfFlow(String tenantId, String flowId) {
        return await()
            .atMost(Duration.ofSeconds(30))
            .with().pollDelay(Duration.ofMillis(100)).pollInterval(Duration.ofMillis(250))
            .until(
                () -> executionRepositoryInterface.findByFlowId(tenantId, TESTS_FLOW_NS, flowId, Pageable.UNPAGED)
                    .stream()
                    .findFirst()
                    .orElse(null),
                execution -> execution != null && execution.getState().isTerminated()
            );
    }

    private static CrudEvent<Execution> awaitEvent(CrudEventType type, String executionId, Predicate<Execution> matching) {
        return await().atMost(Duration.ofSeconds(10)).until(
            () -> ExecutionCrudEventListener.events().stream()
                .filter(event -> type.equals(event.getType()) && executionId.equals(subject(event).getId()) && matching.test(subject(event)))
                .findFirst(),
            Optional::isPresent
        ).orElseThrow();
    }

    // a DELETE event carries the deleted execution as its previous model
    private static Execution subject(CrudEvent<Execution> event) {
        return event.getModel() != null ? event.getModel() : event.getPreviousModel();
    }

    /**
     * Records the execution {@link CrudEvent}s published by the controller, the same way the audit-log
     * feeders consume them.
     */
    @Singleton
    public static class ExecutionCrudEventListener implements ApplicationEventListener<CrudEvent<Execution>> {
        private static final List<CrudEvent<Execution>> EVENTS = new CopyOnWriteArrayList<>();

        @Override
        public void onApplicationEvent(CrudEvent<Execution> event) {
            // generics are erased, so events for other models reach this listener too
            if (event.getModel() instanceof Execution || event.getPreviousModel() instanceof Execution) {
                EVENTS.add(event);
            }
        }

        static void reset() {
            EVENTS.clear();
        }

        static List<CrudEvent<Execution>> events() {
            return List.copyOf(EVENTS);
        }
    }
}
