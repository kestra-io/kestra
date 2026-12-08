package io.kestra.core.runners;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.IdUtils;

import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@KestraTest(startRunner = true, startScheduler = true)
class EventTriggerTest {

    private static final String NAMESPACE = "io.kestra.tests.events";
    private static final Duration NEGATIVE_WAIT = Duration.ofSeconds(3);

    @Inject
    private TestRunnerUtils runnerUtils;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowService flowService;

    @Inject
    private TaskOutputService taskOutputService;

    @Test
    @LoadFlows(value = { "flows/valids/event-producer.yaml", "flows/valids/event-consumer.yaml" }, tenantId = "event-start")
    void shouldStartConsumerWithEventWhenProducerEmits() throws Exception {
        String tenantId = "event-start";
        Execution producer = runnerUtils.runOne(tenantId, NAMESPACE, "event-producer");
        assertThat(producer.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        String eventId = emittedEventId(producer);

        Execution consumer = awaitTerminated(tenantId, "event-consumer");

        assertThat(consumer.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(consumer.getId()).isEqualTo(IdUtils.from(IdUtils.fromParts(eventId, tenantId, NAMESPACE, "event-consumer", "on-orders")));
        Map<String, Object> event = triggerEvent(consumer);
        assertThat(event.get("id")).isEqualTo(eventId);
        assertThat(event.get("type")).isEqualTo("test.order.created");
        assertThat(event.get("subject")).isEqualTo("order-1");
        assertThat(event.get("data")).isEqualTo(Map.of("rows", 42));
        assertThat(event.get("correlationId")).isEqualTo(IdUtils.from(IdUtils.fromParts(producer.getId(), "correlation")));
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/event-producer.yaml", "flows/valids/event-consumer.yaml", "flows/valids/event-consumer-filtered.yaml" },
        tenantId = "event-when"
    )
    void shouldNotStartConsumerWhenTriggerConditionOnEventIsFalse() throws Exception {
        String tenantId = "event-when";
        runnerUtils.runOne(tenantId, NAMESPACE, "event-producer");

        awaitTerminated(tenantId, "event-consumer");
        assertNoExecution(tenantId, "event-consumer-filtered");
    }

    @Test
    @LoadFlows(value = { "flows/valids/event-producer.yaml", "flows/valids/event-consumer.yaml" }, tenantId = "event-a")
    void shouldNotStartConsumerInOtherTenant() throws Exception {
        FlowWithSource otherProducer = flowService.create(GenericFlow.fromYaml("event-b", fixture("event-producer.yaml")));
        FlowWithSource otherConsumer = flowService.create(GenericFlow.fromYaml("event-b", fixture("event-consumer.yaml")));
        try {
            runnerUtils.runOne("event-b", NAMESPACE, "event-producer");
            awaitTerminated("event-b", "event-consumer");

            runnerUtils.runOne("event-a", NAMESPACE, "event-producer");
            awaitTerminated("event-a", "event-consumer");

            await().during(NEGATIVE_WAIT).atMost(NEGATIVE_WAIT.plusSeconds(1)).until(
                () -> executionRepository.findByFlowId("event-b", NAMESPACE, "event-consumer", Pageable.UNPAGED).size() == 1
            );
        } finally {
            flowService.delete(otherConsumer);
            flowService.delete(otherProducer);
        }
    }

    @Test
    @LoadFlows(value = { "flows/valids/event-producer-foreach.yaml", "flows/valids/event-consumer.yaml" }, tenantId = "event-foreach")
    void shouldStartOneConsumerPerIterationWhenEmitInForEach() throws Exception {
        String tenantId = "event-foreach";
        Execution producer = runnerUtils.runOne(tenantId, NAMESPACE, "event-producer-foreach");
        assertThat(producer.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        List<Execution> consumers = runnerUtils.awaitFlowExecutionNumber(3, tenantId, NAMESPACE, "event-consumer");

        assertThat(consumers).allSatisfy(consumer -> assertThat(consumer.getState().getCurrent()).isEqualTo(State.Type.SUCCESS));
        assertThat(consumers.stream().map(consumer -> triggerEvent(consumer).get("id")).distinct()).hasSize(3);
        assertThat(consumers.stream().map(consumer -> triggerEvent(consumer).get("subject"))).containsExactlyInAnyOrder("a", "b", "c");
    }

    @Test
    @LoadFlows(
        value = { "flows/valids/event-producer.yaml", "flows/valids/event-consumer.yaml", "flows/valids/event-consumer-chained.yaml" },
        tenantId = "event-chain"
    )
    void shouldPropagateCorrelationWhenConsumerEmitsAgain() throws Exception {
        String tenantId = "event-chain";
        Execution producer = runnerUtils.runOne(tenantId, NAMESPACE, "event-producer");

        Execution chained = awaitTerminated(tenantId, "event-consumer-chained");
        Execution consumer = awaitTerminated(tenantId, "event-consumer");

        assertThat(chained.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        Map<String, Object> event = triggerEvent(chained);
        assertThat(event.get("type")).isEqualTo("test.shipment.created");
        assertThat(event.get("subject")).isEqualTo("order-1");
        assertThat(event.get("correlationId")).isEqualTo(IdUtils.from(IdUtils.fromParts(producer.getId(), "correlation")));
        assertThat(event.get("id")).isEqualTo(emittedEventId(consumer));
        assertThat(consumer.getMetadata().getExecutionDepth()).isEqualTo(1);
        assertThat(chained.getMetadata().getExecutionDepth()).isEqualTo(2);
    }

    private String fixture(String name) throws IOException {
        try (InputStream stream = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("flows/valids/" + name))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Execution awaitTerminated(String tenantId, String flowId) {
        return runnerUtils.awaitFlowExecution(e -> e.getState().getCurrent().isTerminated(), tenantId, NAMESPACE, flowId);
    }

    private String emittedEventId(Execution execution) throws Exception {
        Map<String, Object> outputs = taskOutputService.getOutputs(execution.findTaskRunsByTaskId("emit").getFirst());
        return (String) ((List<?>) outputs.get("ids")).getFirst();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> triggerEvent(Execution execution) {
        return (Map<String, Object>) execution.getTrigger().getVariables().get("event");
    }

    private void assertNoExecution(String tenantId, String flowId) {
        await().during(NEGATIVE_WAIT).atMost(NEGATIVE_WAIT.plusSeconds(1)).until(
            () -> executionRepository.findByFlowId(tenantId, NAMESPACE, flowId, Pageable.UNPAGED).isEmpty()
        );
    }
}
