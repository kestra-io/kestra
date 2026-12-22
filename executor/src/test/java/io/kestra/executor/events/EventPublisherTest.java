package io.kestra.executor.events;

import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.plugin.core.event.Emit;
import io.kestra.plugin.core.event.WaitForEvent;
import io.kestra.plugin.core.log.Log;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EventPublisherTest {
    @SuppressWarnings("unchecked")
    private final EventPublisher eventPublisher = new EventPublisher(
        mock(VNodeDispatchQueueInterface.class),
        new SchedulerConfiguration(16, Duration.ofSeconds(5), 100, Duration.ofMinutes(5))
    );

    private final Flow flow = Flow.builder()
        .tenantId("tenant")
        .namespace("company.sales")
        .id("create_order")
        .tasks(
            List.of(
                Emit.builder().id("emit").type(Emit.class.getName()).event(Emit.EventSpec.builder().type("sales.order.created").build()).build(),
                Log.builder().id("log").type(Log.class.getName()).message("Hello").build()
            )
        )
        .build();

    private final Execution execution = Execution.newExecution(flow, List.of());

    @Test
    void shouldStampPlatformFieldsWhenEmitSucceeded() {
        WorkerTaskResult result = result("emit", State.Type.SUCCESS);

        List<EmittedEvent> events = eventPublisher.toEmittedEvents(flow, execution, result);

        assertThat(events).hasSize(1);
        Event event = events.getFirst().event();
        assertThat(event.id()).isEqualTo("event-id");
        assertThat(event.type()).isEqualTo("sales.order.created");
        assertThat(event.subject()).isEqualTo("order-42");
        assertThat(event.source()).isEqualTo("/tenant/flows/company.sales/create_order");
        assertThat(event.tenantId()).isEqualTo("tenant");
        assertThat(event.namespace()).isEqualTo("company.sales");
        assertThat(event.time()).isNotNull();
        assertThat(event.data()).containsEntry("orderId", "42");
        assertThat(event.attachments()).containsEntry("invoice", URI.create("kestra:///_events/event-id/invoice.pdf"));
        assertThat(event.producer()).isEqualTo(new EventProducer("create_order", execution.getId(), "taskrun-id"));
        assertThat(event.causality()).isEqualTo(new EventCausality(execution.getId(), null, 1));
        assertThat(event.shareable()).isFalse();
        assertThat(event.dataschema()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldStampShareableFromEmitOutput() {
        WorkerTaskResult result = result("emit", State.Type.SUCCESS);
        ((Map<String, Object>) ((List<?>) result.getOutputs().get(Emit.Output.EVENTS)).getFirst()).put("shareable", true);

        Event event = eventPublisher.toEmittedEvents(flow, execution, result).getFirst().event();

        assertThat(event.shareable()).isTrue();
        assertThat(event.origin()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldStampDataschemaFromEmitOutput() {
        WorkerTaskResult result = result("emit", State.Type.SUCCESS);
        ((Map<String, Object>) ((List<?>) result.getOutputs().get(Emit.Output.EVENTS)).getFirst()).put("dataschema", "kestra:event-schema:sales.order.created:2");

        Event event = eventPublisher.toEmittedEvents(flow, execution, result).getFirst().event();

        assertThat(event.dataschema()).isEqualTo(URI.create("kestra:event-schema:sales.order.created:2"));
        assertThat(event.toVariables()).containsEntry("dataschema", "kestra:event-schema:sales.order.created:2");
    }

    @Test
    void shouldPublishNothingWhenTaskRunFailed() {
        assertThat(eventPublisher.toEmittedEvents(flow, execution, result("emit", State.Type.FAILED))).isEmpty();
    }

    @Test
    void shouldPublishNothingWhenTaskRunIsNotTerminated() {
        assertThat(eventPublisher.toEmittedEvents(flow, execution, result("emit", State.Type.RUNNING))).isEmpty();
    }

    @Test
    void shouldPublishNothingWhenTaskIsNotEmit() {
        assertThat(eventPublisher.toEmittedEvents(flow, execution, result("log", State.Type.SUCCESS))).isEmpty();
    }

    @Test
    void shouldDropEventWhenTypeIsReserved() {
        WorkerTaskResult result = result("emit", State.Type.SUCCESS, EmittedEvent.WAITER_RELEASED);

        assertThat(eventPublisher.toEmittedEvents(flow, execution, result)).isEmpty();
    }

    @Test
    void shouldDropEventWhenSubjectExceedsLimit() {
        WorkerTaskResult result = result("emit", State.Type.SUCCESS, "sales.order.created", "x".repeat(251));

        assertThat(eventPublisher.toEmittedEvents(flow, execution, result)).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldRegisterAcceptedExternalTenantsWhenTaskWaits() throws Exception {
        VNodeDispatchQueueInterface<EmittedEvent> queue = mock(VNodeDispatchQueueInterface.class);
        EventPublisher publisher = new EventPublisher(queue, new SchedulerConfiguration(16, Duration.ofSeconds(5), 100, Duration.ofMinutes(5)));
        WaitForEvent.On on = WaitForEvent.On.builder()
            .types(List.of("sales.order.shipped"))
            .external(ExternalEvents.builder().tenants(List.of("partner_*")).build())
            .build();

        publisher.publishWaiterRegistered(execution, TaskRun.builder().id("taskrun-id").build(), WaitForEvent.builder().id("wait").on(on).build(), "order-1");

        ArgumentCaptor<EmittedEvent> captor = ArgumentCaptor.forClass(EmittedEvent.class);
        verify(queue).emit(captor.capture());
        assertThat(captor.getValue().event().data()).containsEntry("externalTenants", List.of("partner_*"));
    }

    private WorkerTaskResult result(String taskId, State.Type state) {
        return result(taskId, state, "sales.order.created");
    }

    private WorkerTaskResult result(String taskId, State.Type state, String type) {
        return result(taskId, state, type, "order-42");
    }

    private WorkerTaskResult result(String taskId, State.Type state, String type, String subject) {
        Map<String, Object> emitted = new HashMap<>();
        emitted.put("id", "event-id");
        emitted.put("type", type);
        emitted.put("subject", subject);
        emitted.put("data", Map.of("orderId", "42"));
        emitted.put("attachments", Map.of("invoice", "kestra:///_events/event-id/invoice.pdf"));
        emitted.put("correlationId", execution.getId());
        emitted.put("causationId", null);
        emitted.put("depth", 1);

        TaskRun taskRun = TaskRun.builder()
            .id("taskrun-id")
            .tenantId(execution.getTenantId())
            .namespace(execution.getNamespace())
            .flowId(execution.getFlowId())
            .executionId(execution.getId())
            .taskId(taskId)
            .state(new State().withState(state))
            .build();

        return new WorkerTaskResult(taskRun, Map.of(Emit.Output.EVENTS, List.of(emitted)));
    }
}
