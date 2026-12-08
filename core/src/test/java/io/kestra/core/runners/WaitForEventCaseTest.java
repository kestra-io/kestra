package io.kestra.core.runners;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.TaskOutputService;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@KestraTest(startRunner = true, startScheduler = true)
class WaitForEventCaseTest {

    private static final String NAMESPACE = "io.kestra.tests.events";
    private static final Duration NEGATIVE_WAIT = Duration.ofSeconds(3);
    private static final Duration MAX_WAIT = Duration.ofSeconds(15);

    @Inject
    private TestRunnerUtils runnerUtils;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowService flowService;

    @Inject
    private TaskOutputService taskOutputService;

    @Inject
    @Named("cached")
    private WaiterStateStore cachedWaiterStateStore;

    @Inject
    private WaiterStateStore waiterStateStore;

    @Test
    @LoadFlows(value = { "flows/valids/event-request-reply.yaml", "flows/valids/event-responder.yaml" }, tenantId = "wait-reply")
    void shouldResumeWhenReplyArrives() throws Exception {
        Execution execution = runnerUtils.runOne("wait-reply", NAMESPACE, "event-request-reply");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        Map<String, Object> event = receivedEvent(execution);
        assertThat(event.get("type")).isEqualTo("test.reply.sent");
        assertThat(event.get("subject")).isEqualTo(execution.getId());
        assertThat(event.get("data")).isEqualTo(Map.of("answer", 42));
    }

    @Test
    @LoadFlows(value = { "flows/valids/event-responder-slow-children.yaml", "flows/valids/event-responder.yaml" }, tenantId = "wait-children")
    void shouldCompleteWithoutPausingWhenReplyArrivesDuringChildren() throws Exception {
        Execution execution = runnerUtils.runOne("wait-children", NAMESPACE, "event-responder-slow-children");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(receivedEvent(execution).get("type")).isEqualTo("test.reply.sent");
        assertThat(waitTaskRun(execution).getState().getHistories()).noneMatch(history -> history.getState() == State.Type.PAUSED);
    }

    @Test
    @LoadFlows(value = "flows/valids/event-wait-failon.yaml", tenantId = "wait-failon")
    void shouldFailWhenFailOnArrives() throws Exception {
        Execution execution = runnerUtils.runOne("wait-failon", NAMESPACE, "event-wait-failon");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        TaskRun wait = waitTaskRun(execution);
        assertThat(wait.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        Map<String, Object> outputs = taskOutputService.getOutputs(wait);
        assertThat(outputs.get("failed")).isEqualTo(true);
        assertThat(receivedEvent(execution).get("type")).isEqualTo("test.reply.rejected");
    }

    @Test
    @LoadFlows(value = "flows/valids/event-wait-timeout.yaml", tenantId = "wait-timeout")
    void shouldFailOnTimeoutWhenNoReply() throws Exception {
        Execution execution = runnerUtils.runOne("wait-timeout", NAMESPACE, "event-wait-timeout", MAX_WAIT);

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        TaskRun wait = waitTaskRun(execution);
        assertThat(wait.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(wait.getState().getHistories()).anyMatch(history -> history.getState() == State.Type.PAUSED);
        assertThat(taskOutputService.getOutputs(wait).get("event")).isNull();
    }

    @Test
    @LoadFlows(value = "flows/valids/event-wait-timeout.yaml", tenantId = "wait-timeout-store")
    void shouldRemoveWaiterWhenTimedOut() throws Exception {
        Execution paused = runnerUtils.runOneUntilPaused("wait-timeout-store", NAMESPACE, "event-wait-timeout");
        String subject = paused.getId();
        await().atMost(MAX_WAIT).until(() -> !cachedWaiterStateStore.find(subject).isEmpty());
        assertThat(waiterStateStore.find(subject)).hasSize(1);

        Execution failed = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), paused, MAX_WAIT);

        assertThat(failed.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        await().atMost(MAX_WAIT).until(() -> cachedWaiterStateStore.find(subject).isEmpty());
        assertThat(waiterStateStore.find(subject)).isEmpty();
    }

    @Test
    @LoadFlows(value = { "flows/valids/event-request-reply.yaml", "flows/valids/event-reply.yaml" }, tenantId = "wait-tenant-a")
    void shouldNotResumeFromOtherTenant() throws Exception {
        FlowWithSource otherReply = flowService.create(GenericFlow.fromYaml("wait-tenant-b", fixture("event-reply.yaml")));
        try {
            Execution paused = runnerUtils.runOneUntilPaused("wait-tenant-a", NAMESPACE, "event-request-reply");
            String subject = paused.getId();
            await().atMost(MAX_WAIT).until(() -> !cachedWaiterStateStore.find(subject).isEmpty());

            Execution otherTenantReply = runnerUtils.runOne(
                "wait-tenant-b", NAMESPACE, "event-reply", null, (flow, execution) -> Map.of("subject", subject)
            );
            assertThat(otherTenantReply.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

            await().during(NEGATIVE_WAIT).atMost(NEGATIVE_WAIT.plusSeconds(1)).until(
                () -> executionRepository.findById("wait-tenant-a", subject).orElseThrow().getState().getCurrent() == State.Type.PAUSED
            );

            runnerUtils.runOne("wait-tenant-a", NAMESPACE, "event-reply", null, (flow, execution) -> Map.of("subject", subject));
            Execution resumed = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), paused, MAX_WAIT);
            assertThat(resumed.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        } finally {
            flowService.delete(otherReply);
        }
    }

    private String fixture(String name) throws IOException {
        try (InputStream stream = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("flows/valids/" + name))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static TaskRun waitTaskRun(Execution execution) {
        return execution.findTaskRunsByTaskId("wait").getFirst();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> receivedEvent(Execution execution) throws Exception {
        return (Map<String, Object>) taskOutputService.getOutputs(waitTaskRun(execution)).get("event");
    }
}
