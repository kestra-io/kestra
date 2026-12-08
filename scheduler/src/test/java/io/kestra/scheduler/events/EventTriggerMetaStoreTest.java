package io.kestra.scheduler.events;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowParsingService;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.trigger.Event;
import io.kestra.plugin.core.trigger.Schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EventTriggerMetaStoreTest {

    private static final String TENANT = "tenant";
    private static final String NAMESPACE = "company.shipping";
    private static final String TYPE = "sales.order.created";

    private FlowRepositoryInterface flowRepository;
    private FlowParsingService flowParsingService;
    private EventTriggerMetaStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        flowRepository = Mockito.mock(FlowRepositoryInterface.class);
        BroadcastQueueInterface<FlowInterface> flowQueue = Mockito.mock(BroadcastQueueInterface.class);
        QueueSubscriber<FlowInterface> subscriber = Mockito.mock(QueueSubscriber.class);
        when(flowQueue.subscriber()).thenReturn(subscriber);
        when(subscriber.subscribe(any())).thenReturn(subscriber);
        flowParsingService = Mockito.mock(FlowParsingService.class);
        store = new EventTriggerMetaStore(flowRepository, flowParsingService, flowQueue);
    }

    @Test
    void shouldStoreOnlyEventTriggersWhenLoaded() {
        Schedule schedule = Schedule.builder().id("schedule").type(Schedule.class.getName()).cron("0 * * * *").build();
        when(flowRepository.findAllWithSourceForExecutionForAllTenants()).thenReturn(List.of(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false), schedule)));

        store.start();

        assertThat(store.findByType(TENANT, TYPE))
            .singleElement()
            .satisfies(meta ->
            {
                assertThat(meta.tenantId()).isEqualTo(TENANT);
                assertThat(meta.namespace()).isEqualTo(NAMESPACE);
                assertThat(meta.flowId()).isEqualTo("ship");
                assertThat(meta.flowRevision()).isEqualTo(1);
                assertThat(meta.triggerId()).isEqualTo("on_order");
                assertThat(meta.types()).containsExactly(TYPE);
            });
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldCloseFlowSubscriberAndAllowRetryWhenLoadingFails() {
        BroadcastQueueInterface<FlowInterface> flowQueue = Mockito.mock(BroadcastQueueInterface.class);
        QueueSubscriber<FlowInterface> first = Mockito.mock(QueueSubscriber.class);
        QueueSubscriber<FlowInterface> second = Mockito.mock(QueueSubscriber.class);
        when(flowQueue.subscriber()).thenReturn(first, second);
        when(first.subscribe(any())).thenReturn(first);
        when(second.subscribe(any())).thenReturn(second);
        when(flowRepository.findAllWithSourceForExecutionForAllTenants())
            .thenThrow(new IllegalStateException("repository unavailable"))
            .thenReturn(List.of(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false))));
        EventTriggerMetaStore retried = new EventTriggerMetaStore(flowRepository, flowParsingService, flowQueue);

        assertThatThrownBy(retried::start).isInstanceOf(IllegalStateException.class);
        verify(first).close();

        retried.start();

        assertThat(retried.findByType(TENANT, TYPE)).hasSize(1);
        verify(second, never()).close();
    }

    @Test
    void shouldDropTriggerWhenFlowDisabled() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        store.onFlowEvent(flow(TENANT, "ship", 2, true, eventTrigger("on_order", false)));

        assertThat(store.findByType(TENANT, TYPE)).isEmpty();
    }

    @Test
    void shouldDropTriggerWhenTriggerDisabled() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        store.onFlowEvent(flow(TENANT, "ship", 2, false, eventTrigger("on_order", true)));

        assertThat(store.findByType(TENANT, TYPE)).isEmpty();
    }

    @Test
    void shouldDropTriggerWhenFlowDeleted() {
        FlowWithSource flow = flow(TENANT, "ship", 1, false, eventTrigger("on_order", false));
        startWith(flow);

        store.onFlowEvent(flow.toDeleted());

        assertThat(store.findByType(TENANT, TYPE)).isEmpty();
    }

    @Test
    void shouldReplaceTriggerWhenNewRevisionRemovesTrigger() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false), eventTrigger("on_other", false)));

        store.onFlowEvent(flow(TENANT, "ship", 2, false, eventTrigger("on_other", false)));

        assertThat(store.findByType(TENANT, TYPE))
            .singleElement()
            .satisfies(meta ->
            {
                assertThat(meta.triggerId()).isEqualTo("on_other");
                assertThat(meta.flowRevision()).isEqualTo(2);
            });
    }

    @Test
    void shouldIgnoreOlderRevisionWhenDeliveredAfterNewerOne() {
        startWith(flow(TENANT, "ship", 2, false, eventTrigger("on_order", false)));

        store.onFlowEvent(flow(TENANT, "ship", 1, true, eventTrigger("on_order", false)));

        assertThat(store.findByType(TENANT, TYPE)).singleElement().extracting(EventTriggerMeta::flowRevision).isEqualTo(2);
    }

    @Test
    void shouldKeepTriggerWhenDraftRevisionIsSaved() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        store.onFlowEvent(flow(TENANT, "ship", 2, false).toBuilder().draft(true).build());

        assertThat(store.findByType(TENANT, TYPE)).singleElement().extracting(EventTriggerMeta::flowRevision).isEqualTo(1);
    }

    @Test
    void shouldStoreParsedFlowWhenGenericFlowIsDelivered() throws FlowProcessingException {
        startWith();
        GenericFlow delivered = genericFlow(1);
        when(flowParsingService.parse(delivered, false)).thenReturn(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        store.onFlowEvent(delivered);

        assertThat(store.findByType(TENANT, TYPE)).singleElement().extracting(EventTriggerMeta::triggerId).isEqualTo("on_order");
    }

    @Test
    void shouldDropTriggersWhenGenericFlowFailsToParse() throws FlowProcessingException {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));
        GenericFlow delivered = genericFlow(2);
        when(flowParsingService.parse(delivered, false)).thenThrow(new IllegalStateException("invalid flow"));

        store.onFlowEvent(delivered);

        assertThat(store.findByType(TENANT, TYPE)).isEmpty();
    }

    @Test
    void shouldDropTriggersWhenGenericFlowParsesToNull() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        store.onFlowEvent(genericFlow(2));

        assertThat(store.findByType(TENANT, TYPE)).isEmpty();
    }

    @Test
    void shouldKeepAuthoredTriggersWithoutApplyingGovernanceWhenLoaded() throws FlowProcessingException {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        assertThat(store.findByType(TENANT, TYPE)).singleElement().extracting(EventTriggerMeta::triggerId).isEqualTo("on_order");
        verify(flowParsingService, never()).parseForRuntime(any());
    }

    @Test
    void shouldNotFindTriggersFromOtherTenant() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        assertThat(store.findByType("other", TYPE)).isEmpty();
    }

    @Test
    void shouldNotFindTriggersWhenTypeDoesNotMatch() {
        startWith(flow(TENANT, "ship", 1, false, eventTrigger("on_order", false)));

        assertThat(store.findByType(TENANT, "sales.order.deleted")).isEmpty();
    }

    private void startWith(FlowWithSource... flows) {
        when(flowRepository.findAllWithSourceForExecutionForAllTenants()).thenReturn(List.of(flows));
        store.start();
    }

    private static GenericFlow genericFlow(int revision) {
        return GenericFlow.builder()
            .tenantId(TENANT)
            .namespace(NAMESPACE)
            .id("ship")
            .revision(revision)
            .build();
    }

    private static Event eventTrigger(String id, boolean disabled) {
        return Event.builder()
            .id(id)
            .type(Event.class.getName())
            .disabled(disabled)
            .on(Event.On.builder().types(List.of(TYPE)).build())
            .build();
    }

    private static FlowWithSource flow(String tenantId, String flowId, int revision, boolean disabled, AbstractTrigger... triggers) {
        return FlowWithSource.builder()
            .tenantId(tenantId)
            .namespace(NAMESPACE)
            .id(flowId)
            .revision(revision)
            .disabled(disabled)
            .tasks(List.of(Return.builder().id("return").type(Return.class.getName()).build()))
            .triggers(List.of(triggers))
            .build();
    }
}
