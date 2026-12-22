package io.kestra.scheduler.events;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventOrigin;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.EventShareResolver;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.events.NoEventShareResolver;
import io.kestra.core.events.SharedDelivery;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.executor.command.Create;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.Label;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.scheduler.model.Blocker;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@KestraTest
class EventRouterTest {

    private static final String TYPE = "sales.order.created";

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private EventMatcher realEventMatcher;

    private EventTriggerMetaStore eventTriggerMetaStore;
    private EventMatcher eventMatcher;
    private FlowParsingService flowParsingService;
    private NamespaceService namespaceService;
    private EventShareResolver eventShareResolver;
    private DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private EventRouter router;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void beforeEach() {
        eventTriggerMetaStore = mock(EventTriggerMetaStore.class);
        eventMatcher = mock(EventMatcher.class);
        flowParsingService = mock(
            FlowParsingService.class, invocation -> "parseForRuntime".equals(invocation.getMethod().getName())
                ? ProcessedFlow.of((FlowWithSource) invocation.getArgument(0))
                : Mockito.RETURNS_DEFAULTS.answer(invocation)
        );
        executionCommandQueue = mock(DispatchQueueInterface.class);
        namespaceService = mock(NamespaceService.class);
        when(namespaceService.isAllowedNamespace(any(), any(), any(), any())).thenReturn(true);
        eventShareResolver = mock(EventShareResolver.class);
        when(eventShareResolver.resolve(any())).thenReturn(List.of(new SharedDelivery("share-1", "finance", "finance.inbound", Map.of())));
        router = new EventRouter(
            eventTriggerMetaStore, eventMatcher, mock(VNodeDispatchQueueInterface.class), executionCommandQueue, runContextFactory, flowParsingService, namespaceService,
            eventShareResolver, new ExecutionDepthConfiguration(3), mock(WaiterStateStore.class)
        );
    }

    @Test
    void shouldSendCreateWithDeterministicIdWhenTriggerMatches() throws QueueException {
        EventTriggerMeta meta = meta("ship");
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta));
        when(eventMatcher.matches(meta, event(TYPE))).thenReturn(true);

        router.route(event(TYPE));

        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        Create create = (Create) captor.getValue();
        assertThat(create.executionId()).isEqualTo(IdUtils.from(IdUtils.fromParts("event-id", "tenant", "company.shipping", "ship", "on_order")));
        assertThat(create.flowRevision()).isEqualTo(3);
        assertThat(create.executionDepth()).isEqualTo(2);
        assertThat(create.labels()).containsExactly(new Label("order", "order-1"), new Label(Label.FROM, Label.FromLabel.TRIGGER.value), new Label(Label.EVENT_TYPE, TYPE));
        assertThat(create.trigger().getId()).isEqualTo("on_order");
        assertThat(create.trigger().getVariables().get("event"))
            .asInstanceOf(InstanceOfAssertFactories.MAP)
            .containsEntry("id", "event-id")
            .containsEntry("correlationId", "correlation-id")
            .containsEntry("data", Map.of("rows", 3));
    }

    @Test
    void shouldNotStartFlowWhenProducerNamespaceDoesNotAllowConsumerNamespace() throws QueueException {
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta("ship")));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        when(namespaceService.isAllowedNamespace("tenant", "company.sales", "tenant", "company.shipping")).thenReturn(false);

        router.route(event(TYPE));

        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldThrowSoTheEventIsRedeliveredWhenCreateCannotBeSent() throws QueueException {
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta("failing")));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        doThrow(new QueueException("queue unavailable")).when(executionCommandQueue).emit(any(ExecutionCommand.class));

        assertThatThrownBy(() -> router.route(event(TYPE)))
            .isInstanceOf(KestraRuntimeException.class)
            .hasCauseInstanceOf(QueueException.class);
    }

    @Test
    void shouldStillStartOtherTriggersWhenOneConditionFailsToRender() throws QueueException {
        EventTriggerMeta failing = meta("failing", "{{ trigger.event.data.missing.field }}");
        EventTriggerMeta filtered = meta("filtered", "{{ trigger.event.data.rows > 10 }}");
        EventTriggerMeta working = meta("working", "{{ trigger.event.data.rows > 0 and flow.id == 'working' }}");
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(failing, filtered, working));
        EventRouter routerWithMatcher = new EventRouter(
            eventTriggerMetaStore, realEventMatcher, mock(VNodeDispatchQueueInterface.class), executionCommandQueue, runContextFactory, flowParsingService, namespaceService,
            new NoEventShareResolver(), new ExecutionDepthConfiguration(100), mock(WaiterStateStore.class)
        );

        routerWithMatcher.route(event(TYPE));

        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        assertThat(((Create) captor.getValue()).flowId()).isEqualTo("working");
    }

    @Test
    void shouldApplyGovernanceOnEveryEventWhenPolicyChanges() throws Exception {
        EventTriggerMeta meta = meta("ship");
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        when(flowParsingService.parseForRuntime(meta.flow()))
            .thenThrow(new FlowBlockedException(Blocker.Reason.POLICY, "Blocked by governance policy", List.of(), null))
            .thenReturn(ProcessedFlow.of(meta.flow()));

        router.route(event(TYPE));
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));

        router.route(event(TYPE));
        verify(executionCommandQueue).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldStartWithTheGovernedTriggerWhenGovernanceRewritesTheFlow() throws Exception {
        EventTriggerMeta meta = meta("ship");
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        io.kestra.plugin.core.trigger.Event governed = trigger(null, false, List.of(new Label("team", "sales")));
        when(flowParsingService.parseForRuntime(meta.flow())).thenReturn(ProcessedFlow.of(meta.flow().toBuilder().triggers(List.of(governed)).build()));

        router.route(event(TYPE));

        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        assertThat(((Create) captor.getValue()).labels()).containsExactly(new Label("team", "sales"), new Label(Label.FROM, Label.FromLabel.TRIGGER.value), new Label(Label.EVENT_TYPE, TYPE));
    }

    @Test
    void shouldSkipTriggerWhenGovernanceDisablesIt() throws Exception {
        EventTriggerMeta meta = meta("ship");
        when(eventTriggerMetaStore.findByType("tenant", TYPE)).thenReturn(List.of(meta));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        io.kestra.plugin.core.trigger.Event disabled = trigger(null, true, List.of());
        when(flowParsingService.parseForRuntime(meta.flow())).thenReturn(ProcessedFlow.of(meta.flow().toBuilder().triggers(List.of(disabled)).build()));

        router.route(event(TYPE));

        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldStartTargetTenantFlowWhenShareableEventIsShared() throws QueueException {
        Event event = shareableEvent(2);
        when(eventTriggerMetaStore.findByType("finance", TYPE)).thenReturn(List.of(meta("finance", "finance.inbound", "book")));
        when(eventMatcher.matches(any(), any())).thenReturn(true);

        router.route(event);

        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        Create create = (Create) captor.getValue();
        String deliveredId = IdUtils.from(IdUtils.fromParts("share-1", "event-id"));
        assertThat(create.tenantId()).isEqualTo("finance");
        assertThat(create.executionDepth()).isEqualTo(3);
        assertThat(create.trigger().getVariables().get("event"))
            .asInstanceOf(InstanceOfAssertFactories.MAP)
            .containsEntry("id", deliveredId)
            .containsEntry("source", "/finance/shares/share-1")
            .containsEntry("namespace", "finance.inbound")
            .containsEntry("subject", "order-1")
            .containsEntry("correlationId", "correlation-id");
    }

    @Test
    void shouldStartOnlyFlowsAcceptingTheSourceTenantWhenEventIsShared() throws QueueException {
        when(eventTriggerMetaStore.findByType("finance", TYPE)).thenReturn(
            List.of(
                meta("finance", "finance.inbound", "no_external", null),
                meta("finance", "finance.inbound", "other_tenant", ExternalEvents.builder().tenants(List.of("partner_*")).build()),
                meta("finance", "finance.inbound", "accepting", ExternalEvents.builder().tenants(List.of("partner_*", "ten*")).build())
            )
        );
        when(eventMatcher.matches(any(), any())).thenReturn(true);

        router.route(shareableEvent(1));

        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        assertThat(((Create) captor.getValue()).flowId()).isEqualTo("accepting");
    }

    @Test
    void shouldNotStartFlowWhenGovernanceRemovesTheExternalBlock() throws Exception {
        EventTriggerMeta meta = meta("finance", "finance.inbound", "book");
        when(eventTriggerMetaStore.findByType("finance", TYPE)).thenReturn(List.of(meta));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        when(flowParsingService.parseForRuntime(meta.flow()))
            .thenReturn(ProcessedFlow.of(meta.flow().toBuilder().triggers(List.of(trigger(null, false, List.of()))).build()));

        router.route(shareableEvent(1));

        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldNotAskResolverWhenEventIsNotShareable() throws QueueException {
        router.route(event(TYPE));

        verify(eventShareResolver, never()).resolve(any());
    }

    @Test
    void shouldNotAskResolverWhenEventCameThroughAShare() throws QueueException {
        Event event = shareableEvent(1);
        Event shared = new Event(
            event.id(), event.type(), event.source(), event.subject(), event.time(), event.tenantId(), event.namespace(), event.data(),
            event.dataschema(), event.attachments(), event.producer(), event.causality(), true, new EventOrigin("share-0", "elsewhere")
        );

        router.route(shared);

        verify(eventShareResolver, never()).resolve(any());
    }

    @Test
    void shouldDropSharedDeliveryWhenDepthExceedsMax() throws QueueException {
        when(eventTriggerMetaStore.findByType("finance", TYPE)).thenReturn(List.of(meta("finance", "finance.inbound", "book")));
        when(eventMatcher.matches(any(), any())).thenReturn(true);

        router.route(shareableEvent(3));

        verify(eventTriggerMetaStore, never()).findByType("finance", TYPE);
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldApplyAllowedNamespacesWithLandingNamespaceAsProducer() throws QueueException {
        when(eventTriggerMetaStore.findByType("finance", TYPE)).thenReturn(List.of(meta("finance", "finance.books", "book")));
        when(eventMatcher.matches(any(), any())).thenReturn(true);
        when(namespaceService.isAllowedNamespace("finance", "finance.inbound", "finance", "finance.books")).thenReturn(false);

        router.route(shareableEvent(1));

        verify(namespaceService).isAllowedNamespace("finance", "finance.inbound", "finance", "finance.books");
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldNotStartAnyFlowWhenEventIsInternal() throws QueueException {
        router.route(event(EmittedEvent.WAITER_REGISTERED));

        verify(eventTriggerMetaStore, never()).findByType(any(), any());
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    private static EventTriggerMeta meta(String flowId) {
        return meta(flowId, null);
    }

    private static EventTriggerMeta meta(String tenantId, String namespace, String flowId) {
        return meta(tenantId, namespace, flowId, ExternalEvents.builder().tenants(List.of("tenant")).build());
    }

    private static EventTriggerMeta meta(String tenantId, String namespace, String flowId, ExternalEvents external) {
        io.kestra.plugin.core.trigger.Event trigger = trigger(null, false, List.of(), external);
        FlowWithSource flow = FlowWithSource.builder().tenantId(tenantId).namespace(namespace).id(flowId).revision(1).triggers(List.of(trigger)).build();
        return new EventTriggerMeta(tenantId, namespace, flowId, 1, "on_order", List.of("sales.order.*"), null, flow, trigger);
    }

    private static EventTriggerMeta meta(String flowId, String when) {
        io.kestra.plugin.core.trigger.Event trigger = trigger(when, false, List.of(new Label("order", "{{ trigger.event.subject }}")));
        FlowWithSource flow = FlowWithSource.builder().tenantId("tenant").namespace("company.shipping").id(flowId).revision(3).triggers(List.of(trigger)).build();
        return new EventTriggerMeta("tenant", "company.shipping", flowId, 3, "on_order", List.of("sales.order.*"), when, flow, trigger);
    }

    private static io.kestra.plugin.core.trigger.Event trigger(String when, boolean disabled, List<Label> labels) {
        return trigger(when, disabled, labels, null);
    }

    private static io.kestra.plugin.core.trigger.Event trigger(String when, boolean disabled, List<Label> labels, ExternalEvents external) {
        return io.kestra.plugin.core.trigger.Event.builder()
            .id("on_order")
            .type(io.kestra.plugin.core.trigger.Event.class.getName())
            .labels(labels)
            .on(io.kestra.plugin.core.trigger.Event.On.builder().types(List.of("sales.order.*")).external(external).build())
            .when(when)
            .disabled(disabled)
            .build();
    }

    private static Event shareableEvent(int depth) {
        return new Event(
            "event-id",
            TYPE,
            "/tenant/flows/company.sales/producer",
            "order-1",
            Instant.parse("2026-12-07T10:00:00Z"),
            "tenant",
            "company.sales",
            Map.of("rows", 3),
            null,
            Map.of(),
            new EventProducer("producer", "execution-id", "taskrun-id"),
            new EventCausality("correlation-id", null, depth),
            true,
            null
        );
    }

    private static Event event(String type) {
        return new Event(
            "event-id",
            type,
            "/tenant/flows/company.sales/producer",
            "order-1",
            Instant.parse("2026-12-07T10:00:00Z"),
            "tenant",
            "company.sales",
            Map.of("rows", 3),
            null,
            Map.of(),
            new EventProducer("producer", "execution-id", "taskrun-id"),
            new EventCausality("correlation-id", null, 2),
            false,
            null
        );
    }
}
