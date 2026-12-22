package io.kestra.scheduler.events;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.kestra.core.events.DeliverEvent;
import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventCausality;
import io.kestra.core.events.EventProducer;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.EventShareResolver;
import io.kestra.core.events.NoEventShareResolver;
import io.kestra.core.events.SharedDelivery;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.vnodes.VNodes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventRouterWaiterTest {

    private static final SchedulerConfiguration CONFIGURATION = new SchedulerConfiguration(16, Duration.ofSeconds(5), 100, Duration.ofMinutes(5));
    private static final String SUBJECT = "order-1";
    private static final String CREATED = "sales.order.created";
    private static final String CANCELLED = "sales.order.cancelled";

    private WaiterStateStore delegate;
    private WaiterStateStore waiterStateStore;
    private DispatchQueueInterface<ExecutionCommand> executionCommandQueue;
    private NamespaceService namespaceService;
    private EventRouter router;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void beforeEach() {
        delegate = mock(WaiterStateStore.class);
        when(delegate.findAllForVNodes(any())).thenReturn(List.of());
        waiterStateStore = new CachedWaiterStateStore(delegate, CONFIGURATION);
        waiterStateStore.init(IntStream.range(0, CONFIGURATION.vnodes()).boxed().collect(Collectors.toSet()));
        executionCommandQueue = mock(DispatchQueueInterface.class);
        namespaceService = mock(NamespaceService.class);
        when(namespaceService.isAllowedNamespace(any(), any(), any(), any())).thenReturn(true);
        router = new EventRouter(
            mock(EventTriggerMetaStore.class),
            mock(EventMatcher.class),
            mock(VNodeDispatchQueueInterface.class),
            executionCommandQueue,
            mock(RunContextFactory.class),
            mock(FlowParsingService.class),
            namespaceService,
            new NoEventShareResolver(),
            new ExecutionDepthConfiguration(100),
            waiterStateStore
        );
    }

    @Test
    void shouldDeliverOnlyToWaitersAcceptingTheSourceTenantWhenEventIsShared() throws QueueException {
        EventShareResolver resolver = mock(EventShareResolver.class);
        when(resolver.resolve(any())).thenReturn(List.of(new SharedDelivery("share-1", "finance", "finance.inbound", Map.of())));
        EventRouter sharingRouter = new EventRouter(
            mock(EventTriggerMetaStore.class),
            mock(EventMatcher.class),
            mock(VNodeDispatchQueueInterface.class),
            executionCommandQueue,
            mock(RunContextFactory.class),
            mock(FlowParsingService.class),
            namespaceService,
            resolver,
            new ExecutionDepthConfiguration(100),
            waiterStateStore
        );
        waiterStateStore.save(waiter("no-external", "finance", List.of()));
        waiterStateStore.save(waiter("other-tenant", "finance", List.of("partner_*")));
        waiterStateStore.save(waiter("accepting", "finance", List.of("tenant")));
        Event event = event(CREATED, "tenant");
        Event shareable = new Event(
            event.id(), event.type(), event.source(), event.subject(), event.time(), event.tenantId(), event.namespace(), event.data(),
            event.dataschema(), event.attachments(), event.producer(), event.causality(), true, null
        );

        sharingRouter.route(shareable);

        DeliverEvent delivery = singleDelivery();
        assertThat(delivery.tenantId()).isEqualTo("finance");
        assertThat(delivery.taskRunId()).isEqualTo("accepting");
        assertThat(delivery.event()).containsEntry("source", "/finance/shares/share-1");
    }

    @Test
    void shouldSaveWaiterWhenRegistrationRouted() throws QueueException {
        EventWaiter waiter = waiter("taskrun-1", "tenant");

        router.route(registration(waiter));

        assertThat(waiterStateStore.find(SUBJECT)).containsExactly(waiter);
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldDeliverAndKeepWaiterWhenMatchingEventRouted() throws QueueException {
        waiterStateStore.save(waiter("taskrun-1", "tenant"));

        router.route(event(CREATED, "tenant"));

        DeliverEvent delivery = singleDelivery();
        assertThat(delivery.tenantId()).isEqualTo("tenant");
        assertThat(delivery.namespace()).isEqualTo("company.shipping");
        assertThat(delivery.flowId()).isEqualTo("ship");
        assertThat(delivery.executionId()).isEqualTo("execution-1");
        assertThat(delivery.taskRunId()).isEqualTo("taskrun-1");
        assertThat(delivery.failed()).isFalse();
        assertThat(delivery.eventId()).isNotNull();
        assertThat(delivery.event()).containsEntry("id", "event-id").containsEntry("type", CREATED).containsEntry("data", Map.of("rows", 3));
        assertThat(waiterStateStore.find(SUBJECT)).extracting(EventWaiter::taskRunId).containsExactly("taskrun-1");
        verify(delegate, never()).delete(any());
    }

    @Test
    void shouldNotDeliverWhenProducerNamespaceDoesNotAllowWaiterNamespace() throws QueueException {
        EventWaiter waiter = waiter("taskrun-1", "tenant");
        waiterStateStore.save(waiter);
        when(namespaceService.isAllowedNamespace("tenant", "company.sales", "tenant", "company.shipping")).thenReturn(false);

        router.route(event(CREATED, "tenant"));

        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
        assertThat(waiterStateStore.find(SUBJECT)).containsExactly(waiter);
    }

    @Test
    void shouldDeliverFailedWhenFailOnTypeRouted() throws QueueException {
        waiterStateStore.save(waiter("taskrun-1", "tenant"));

        router.route(event(CANCELLED, "tenant"));

        assertThat(singleDelivery().failed()).isTrue();
    }

    @Test
    void shouldNotDeliverToWaiterOfOtherTenant() throws QueueException {
        EventWaiter waiter = waiter("taskrun-1", "other");
        waiterStateStore.save(waiter);

        router.route(event(CREATED, "tenant"));

        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
        assertThat(waiterStateStore.find(SUBJECT)).containsExactly(waiter);
    }

    @Test
    void shouldDeleteWaiterWhenReleaseRouted() throws QueueException {
        waiterStateStore.save(waiter("taskrun-1", "tenant"));

        router.route(release("taskrun-1", "taskrun-1"));

        assertThat(waiterStateStore.find(SUBJECT)).isEmpty();
        verify(executionCommandQueue, never()).emit(any(ExecutionCommand.class));
    }

    @Test
    void shouldKeepWaiterWhenReleaseIsNotSentByTheWaitingTaskRun() {
        EventWaiter waiter = waiter("taskrun-1", "tenant");
        waiterStateStore.save(waiter);

        router.route(release("taskrun-1", "another-taskrun"));

        assertThat(waiterStateStore.find(SUBJECT)).containsExactly(waiter);
    }

    @Test
    void shouldIgnoreRegistrationWhenWaiterTenantIsNotTheEventTenant() {
        router.route(event(EmittedEvent.WAITER_REGISTERED, "tenant", JacksonMapper.toMap(waiter("taskrun-1", "other")), "taskrun-1"));

        assertThat(waiterStateStore.find(SUBJECT)).isEmpty();
        verify(delegate, never()).save(any());
    }

    @Test
    void shouldDeliverAgainWhenEventRedeliveredBeforeRelease() throws QueueException {
        waiterStateStore.save(waiter("taskrun-1", "tenant"));

        router.route(event(CREATED, "tenant"));
        router.route(event(CREATED, "tenant"));

        verify(executionCommandQueue, times(2)).emit(argThat((ExecutionCommand command) -> command instanceof DeliverEvent delivery && "taskrun-1".equals(delivery.taskRunId())));
    }

    @Test
    void shouldThrowSoTheEventIsRedeliveredWhenDeliveryCannotBeSent() throws QueueException {
        EventWaiter waiter = waiter("taskrun-1", "tenant");
        waiterStateStore.save(waiter);
        doThrow(new QueueException("queue unavailable")).when(executionCommandQueue).emit(any(ExecutionCommand.class));

        assertThatThrownBy(() -> router.route(event(CREATED, "tenant")))
            .isInstanceOf(KestraRuntimeException.class)
            .hasCauseInstanceOf(QueueException.class);
        assertThat(waiterStateStore.find(SUBJECT)).containsExactly(waiter);
    }

    @Test
    void shouldThrowSoTheRegistrationIsRedeliveredWhenWaiterCannotBeSaved() {
        EventWaiter waiter = waiter("taskrun-1", "tenant");
        doThrow(new IllegalStateException("database unavailable")).when(delegate).save(waiter);

        assertThatThrownBy(() -> router.route(registration(waiter))).hasMessage("database unavailable");
        assertThat(waiterStateStore.find(SUBJECT)).isEmpty();
    }

    private DeliverEvent singleDelivery() throws QueueException {
        ArgumentCaptor<ExecutionCommand> captor = ArgumentCaptor.forClass(ExecutionCommand.class);
        verify(executionCommandQueue).emit(captor.capture());
        return (DeliverEvent) captor.getValue();
    }

    private static EventWaiter waiter(String taskRunId, String tenantId) {
        return waiter(taskRunId, tenantId, List.of());
    }

    private static EventWaiter waiter(String taskRunId, String tenantId, List<String> externalTenants) {
        return new EventWaiter(
            tenantId,
            "company.shipping",
            "ship",
            "execution-1",
            taskRunId,
            SUBJECT,
            List.of("sales.order.*"),
            List.of(CANCELLED),
            externalTenants,
            VNodes.computeVNode(CONFIGURATION.vnodes(), SUBJECT)
        );
    }

    private static Event registration(EventWaiter waiter) {
        return event(EmittedEvent.WAITER_REGISTERED, waiter.tenantId(), JacksonMapper.toMap(waiter), waiter.taskRunId());
    }

    private static Event release(String waitingTaskRunId, String producerTaskRunId) {
        return event(EmittedEvent.WAITER_RELEASED, "tenant", Map.of("taskRunId", waitingTaskRunId), producerTaskRunId);
    }

    private static Event event(String type, String tenantId) {
        return event(type, tenantId, Map.of("rows", 3), "taskrun-id");
    }

    private static Event event(String type, String tenantId, Map<String, Object> data, String producerTaskRunId) {
        return new Event(
            "event-id",
            type,
            "/tenant/flows/company.sales/producer",
            SUBJECT,
            Instant.parse("2026-12-07T10:00:00Z"),
            tenantId,
            "company.sales",
            data,
            null,
            Map.of(),
            new EventProducer("producer", "execution-id", producerTaskRunId),
            new EventCausality("correlation-id", null, 0),
            false,
            null
        );
    }
}
