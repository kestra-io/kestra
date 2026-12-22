package io.kestra.scheduler;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.lock.LockService;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.SchedulerClock;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.server.Service;
import io.kestra.core.server.ServiceInstance;
import io.kestra.core.server.ServiceLivenessStore;
import io.kestra.core.server.ServiceStateChangeEvent;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.FlowGovernanceNotifier;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.services.MaintenanceService;
import io.kestra.core.utils.Disposable;
import io.kestra.core.utils.ExecutorsUtils;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.vnodes.VNodeController;
import io.kestra.core.vnodes.VNodes;
import io.kestra.core.vnodes.VNodesAssignmentEvent;
import io.kestra.core.vnodes.internals.DefaultVNodesAssigner;
import io.kestra.scheduler.events.CachedWaiterStateStore;
import io.kestra.scheduler.events.EventRouter;
import io.kestra.scheduler.internals.DefaultSchedulableTriggerFetcher;
import io.kestra.scheduler.internals.SchedulableEvaluator;
import io.kestra.scheduler.pubsub.TriggerKillPublisher;
import io.kestra.scheduler.pubsub.TriggerWorkerJobPublisher;
import io.kestra.scheduler.stores.CachedFlowMetaStore;
import io.kestra.scheduler.stores.CachedTriggerStateStore;
import io.kestra.scheduler.stores.FlowMetaStore;
import io.kestra.scheduler.utils.CollectorTriggerExecutionPublisher;
import io.kestra.scheduler.utils.InMemoryFlowMetaStore;
import io.kestra.scheduler.utils.InMemoryTriggerEventQueue;
import io.kestra.scheduler.utils.InMemoryTriggerStateStore;
import io.kestra.scheduler.utils.InMemoryVNodesAssignmentChannel;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

@MicronautTest
class DefaultSchedulerTest {

    private static final SchedulerConfiguration SCHEDULER_CONFIGURATION = new SchedulerConfiguration(16, Duration.ofSeconds(5), 100, Duration.ofMinutes(5));

    // The injected publisher would run ServiceLivenessManager on this thread, where its state write
    // contends with the heartbeat for the whole 30s H2 lock timeout; no assertion reads those events.
    private static final ApplicationEventPublisher<ServiceStateChangeEvent> NOOP_EVENT_PUBLISHER = event ->
    {
    };

    @Inject
    MetricRegistry metricRegistry;

    @Inject
    RunContextFactory runContextFactory;

    @Inject
    ConditionService conditionService;

    @Inject
    FlowParsingService flowParsingService;

    @Inject
    SchedulableEvaluator schedulableEvaluator;

    @Inject
    TriggerWorkerJobPublisher triggerWorkerJobPublisher;

    @Inject
    ExecutorsUtils executorsUtils;

    @Inject
    private LockService lockService;

    // Stores
    private TriggerStateStore triggerStateStore;
    private InMemoryServiceLivenessStore serviceLivenessStore;
    private FlowMetaStore flowMetaStore;

    // Queues
    private TriggerEventQueue triggerEventQueue;

    // Others
    private InMemoryVNodesAssignmentChannel vNodesAssignmentChannel;
    private DefaultVNodesAssigner vNodesAssigner;
    private VNodeController vNodeController;
    private TriggerSchedulingLoopFactory triggerSchedulingLoopFactory;
    private CollectorTriggerExecutionPublisher triggerExecutionPublisher;
    private TestingMaintenanceService maintenanceService;
    private FlowGovernanceNotifier flowGovernanceNotifier;
    private EventRouter eventRouter;
    private WaiterStateStore waiterStateStore;

    @BeforeEach
    void beforeEach() {
        // Stores
        this.triggerStateStore = new CachedTriggerStateStore(new InMemoryTriggerStateStore(), SCHEDULER_CONFIGURATION);
        this.flowMetaStore = new CachedFlowMetaStore(new InMemoryFlowMetaStore(1, List.of()), SCHEDULER_CONFIGURATION);
        this.serviceLivenessStore = new InMemoryServiceLivenessStore();

        // Queues
        this.triggerEventQueue = new InMemoryTriggerEventQueue(SCHEDULER_CONFIGURATION.vnodes());

        // Others
        this.vNodesAssignmentChannel = new InMemoryVNodesAssignmentChannel();
        this.vNodesAssigner = new DefaultVNodesAssigner(this.vNodesAssignmentChannel);
        this.vNodesAssigner.start();

        this.vNodeController = createVNodeController();
        this.triggerExecutionPublisher = new CollectorTriggerExecutionPublisher();
        this.triggerSchedulingLoopFactory = new TriggerSchedulingLoopFactory(newTriggerScheduler(), newTriggerEventHandler(), metricRegistry);
        this.maintenanceService = new TestingMaintenanceService();
        this.flowGovernanceNotifier = new FlowGovernanceNotifier();
        this.eventRouter = Mockito.mock(EventRouter.class);
        this.waiterStateStore = Mockito.mock(WaiterStateStore.class);
    }

    @AfterEach
    void afterEach() throws IOException {
        this.vNodeController.close();
        this.triggerEventQueue.close();
        this.vNodesAssigner.stop();
    }

    @Test
    void shouldThrowIllegalStateExceptionWhenAlreadyStarted() {
        // GIVEN
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            scheduler.start(2);

            // WHEN - THEN
            assertThatThrownBy(() -> scheduler.start(2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Service already started");
        }
    }

    @Test
    void shouldGetVNodesAssignmentsWhenStartedAndVNodesAreRebalanced() {
        // GIVEN
        DefaultScheduler scheduler1 = createDefaultScheduler();
        DefaultScheduler scheduler2 = createDefaultScheduler();

        scheduler1.start(2);
        scheduler2.start(2);

        serviceLivenessStore.put(scheduler1);
        serviceLivenessStore.put(scheduler2);

        // WHEN - on vNodes re-balancing
        vNodeController.checkServicesAndRebalanceVNodes(); // manually rebalance vNodes

        // THEN
        assertThat(scheduler1.currentVNodesAssignment()).isNotEmpty();
        assertThat(scheduler2.currentVNodesAssignment()).isNotEmpty();

        // THEN
        assertThat(scheduler1.isActive()).isTrue();
        assertThat(scheduler2.isActive()).isTrue();

        // WHEN - on stop
        scheduler1.stop();
        scheduler2.stop();

        // THEN
        assertThat(scheduler1.currentVNodesAssignment()).isEmpty();
        assertThat(scheduler2.currentVNodesAssignment()).isEmpty();

        assertThat(scheduler1.isActive()).isFalse();
        assertThat(scheduler2.isActive()).isFalse();
    }

    @Test
    void shouldSubscribeEventRouterToEveryOwnedVNodeWhenVNodesAreRebalanced() {
        try (DefaultScheduler scheduler1 = createDefaultScheduler(); DefaultScheduler scheduler2 = createDefaultScheduler(Mockito.mock(EventRouter.class))) {
            scheduler1.start(2);
            serviceLivenessStore.put(scheduler1);
            vNodeController.checkServicesAndRebalanceVNodes();
            Set<Integer> allVNodes = scheduler1.currentVNodesAssignment();

            scheduler2.start(2);
            serviceLivenessStore.put(scheduler2);
            vNodeController.checkServicesAndRebalanceVNodes();

            InOrder inOrder = Mockito.inOrder(eventRouter);
            inOrder.verify(eventRouter).onVNodesAssigned(allVNodes);
            inOrder.verify(eventRouter).onVNodesRevoked();
            inOrder.verify(eventRouter).onVNodesAssigned(scheduler1.currentVNodesAssignment());
            assertThat(scheduler1.currentVNodesAssignment()).isNotEmpty().isNotEqualTo(allVNodes);
        }
    }

    @Test
    void shouldInitWaiterStoreBeforeRoutingEventsWhenVNodesAreAssigned() {
        try (DefaultScheduler scheduler = createDefaultScheduler()) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);

            vNodeController.checkServicesAndRebalanceVNodes();

            InOrder inOrder = Mockito.inOrder(waiterStateStore, eventRouter);
            inOrder.verify(waiterStateStore).init(scheduler.currentVNodesAssignment());
            inOrder.verify(eventRouter).onVNodesAssigned(scheduler.currentVNodesAssignment());
        }
    }

    @Test
    void shouldReloadWaitersSavedMeanwhileWhenVNodesComeBackAfterARevocation() {
        WaiterStateStore delegate = Mockito.mock(WaiterStateStore.class);
        CachedWaiterStateStore cachedWaiterStateStore = new CachedWaiterStateStore(delegate, SCHEDULER_CONFIGURATION);
        this.waiterStateStore = cachedWaiterStateStore;
        try (DefaultScheduler scheduler = createDefaultScheduler()) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);
            vNodeController.checkServicesAndRebalanceVNodes();

            EventWaiter waiter = new EventWaiter(
                "main", "io.kestra.tests", "flow", IdUtils.create(), IdUtils.create(), "order-1",
                List.of("order.paid"), List.of(), List.of(), VNodes.computeVNode(SCHEDULER_CONFIGURATION.vnodes(), "order-1")
            );
            Mockito.when(delegate.findAllForVNodes(Mockito.anySet())).thenReturn(List.of(waiter));

            Set<Integer> allVNodes = scheduler.currentVNodesAssignment();
            vNodesAssignmentChannel.send(new VNodesAssignmentEvent.VNodesAssignmentRequest(
                Instant.now(), vNodesAssignmentChannel.serviceType(), "another-controller", Instant.now(), Set.of()
            ));
            Instant epoch = Instant.now().plusSeconds(1);
            vNodesAssignmentChannel.send(new VNodesAssignmentEvent.VNodesAssignmentRequest(
                Instant.now(), vNodesAssignmentChannel.serviceType(), "another-controller", epoch, Set.of(scheduler.getId())
            ));
            vNodesAssignmentChannel.send(new VNodesAssignmentEvent.VNodesAssignmentRelease(
                Instant.now(), vNodesAssignmentChannel.serviceType(), "another-controller", epoch, Map.of(scheduler.getId(), allVNodes)
            ));

            assertThat(cachedWaiterStateStore.find("order-1")).containsExactly(waiter);
        }
    }

    @Test
    void shouldStartSchedulingLoopsWhenEventRouterFailsToStart() {
        Mockito.doThrow(new IllegalStateException("repository unavailable")).when(eventRouter).onVNodesAssigned(Mockito.anySet());
        try (DefaultScheduler scheduler = createDefaultScheduler()) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);

            vNodeController.checkServicesAndRebalanceVNodes();

            assertThat(scheduler.currentVNodesAssignment()).isNotEmpty();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(
                () -> assertThat(scheduler.schedulingLoops()).isNotEmpty().allMatch(TriggerSchedulingLoop::isRunning)
            );
        }
    }

    @Test
    void shouldBeInMaintenanceStateWhenStartingInMaintenanceMode() {
        // GIVEN
        maintenanceService.setMaintenanceMode(true);
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            // WHEN
            scheduler.start(2);

            // THEN
            assertThat(scheduler.getState()).isEqualTo(Service.ServiceState.MAINTENANCE);
        }
    }

    @Test
    void shouldNotStartSchedulingLoopAfterRebalanceGivenMaintenanceModeTrue() {
        // GIVEN
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            // WHEN
            scheduler.start(2);
            maintenanceService.setMaintenanceMode(true); // switch to maintenance mode

            serviceLivenessStore.put(scheduler);
            vNodeController.checkServicesAndRebalanceVNodes(); // manually rebalance vNodes

            // THEN
            List<TriggerSchedulingLoop> schedulingLoops = scheduler.schedulingLoops();
            assertThat(schedulingLoops.size()).isEqualTo(2);
            assertThat(schedulingLoops).allMatch(Predicate.not(TriggerSchedulingLoop::isRunning));
        }
    }

    @Test
    void shouldStopAndRestartSchedulingLoopWhenEnteringAndExitingMaintenanceMode() {
        // GIVEN
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);
            vNodeController.checkServicesAndRebalanceVNodes();

            // WHEN — enter maintenance
            maintenanceService.setMaintenanceMode(true);

            // THEN — loops stop asynchronously, poll until they're all stopped
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            {
                assertThat(scheduler.schedulingLoops().size()).isEqualTo(2);
                assertThat(scheduler.schedulingLoops()).allMatch(Predicate.not(TriggerSchedulingLoop::isRunning));
            });

            // WHEN — exit maintenance
            maintenanceService.setMaintenanceMode(false);

            // THEN — loops restart asynchronously, poll until they're all running
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            {
                assertThat(scheduler.schedulingLoops().size()).isEqualTo(2);
                assertThat(scheduler.schedulingLoops()).allMatch(TriggerSchedulingLoop::isRunning);
            });
        }
    }

    @Test
    void shouldRestoreVNodesAssignmentsOnSchedulingLoopsWhenExitingMaintenanceMode() {
        // GIVEN
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);
            vNodeController.checkServicesAndRebalanceVNodes();

            // WHEN
            maintenanceService.setMaintenanceMode(true);
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            {
                assertThat(scheduler.schedulingLoops()).hasSize(2);
                assertThat(scheduler.schedulingLoops()).allMatch(Predicate.not(TriggerSchedulingLoop::isRunning));
            });
            maintenanceService.setMaintenanceMode(false);
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            {
                assertThat(scheduler.schedulingLoops()).hasSize(2);
                assertThat(scheduler.schedulingLoops()).allMatch(TriggerSchedulingLoop::isRunning);
            });

            // THEN
            Set<Integer> loopAssignments = scheduler.schedulingLoops()
                .stream()
                .flatMap(loop -> loop.assignments().stream())
                .collect(Collectors.toSet());
            assertThat(loopAssignments).isNotEmpty();
            assertThat(loopAssignments).isEqualTo(scheduler.currentVNodesAssignment());
        }
    }

    @Test
    void shouldAssignAllVNodesToSchedulingLoopsWhenMaxThreadsIsGreaterThanAssignedVNodes() {
        // GIVEN
        try (
            DefaultScheduler scheduler1 = createDefaultScheduler();
            DefaultScheduler scheduler2 = createDefaultScheduler();
            DefaultScheduler scheduler3 = createDefaultScheduler();
        ) {
            scheduler1.start(8);
            scheduler2.start(8);
            scheduler3.start(8);
            serviceLivenessStore.put(scheduler1);
            serviceLivenessStore.put(scheduler2);
            serviceLivenessStore.put(scheduler3);

            // WHEN
            vNodeController.checkServicesAndRebalanceVNodes();

            // THEN
            List.of(scheduler1, scheduler2, scheduler3).forEach(scheduler ->
            {
                Set<Integer> loopAssignments = scheduler.schedulingLoops()
                    .stream()
                    .flatMap(loop -> loop.assignments().stream())
                    .collect(Collectors.toSet());
                assertThat(loopAssignments).isEqualTo(scheduler.currentVNodesAssignment());
            });
        }
    }

    @Test
    void shouldApplyGovernanceChangeOnSchedulingLoopsWhenGovernanceChanged() {
        // GIVEN
        TriggerScheduler triggerScheduler = Mockito.spy(newTriggerScheduler());
        this.triggerSchedulingLoopFactory = new TriggerSchedulingLoopFactory(triggerScheduler, newTriggerEventHandler(), metricRegistry);
        try (DefaultScheduler scheduler = createDefaultScheduler();) {
            scheduler.start(2);
            serviceLivenessStore.put(scheduler);
            vNodeController.checkServicesAndRebalanceVNodes();

            // WHEN - THEN
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            {
                flowGovernanceNotifier.notifyChangedAll();
                Mockito.verify(triggerScheduler, Mockito.timeout(500).atLeastOnce())
                    .onGovernanceChanged(Mockito.any(), Mockito.anySet(), Mockito.any());
            });
        }
    }

    private TriggerScheduler newTriggerScheduler() {
        return new TriggerScheduler(
            triggerStateStore,
            flowMetaStore,
            metricRegistry,
            runContextFactory,
            conditionService,
            flowParsingService,
            schedulableEvaluator,
            new DefaultSchedulableTriggerFetcher(runContextFactory, triggerStateStore, flowMetaStore, flowParsingService),
            triggerWorkerJobPublisher,
            new TriggerKillPublisher(Mockito.mock(BroadcastQueueInterface.class)),
            triggerExecutionPublisher,
            SCHEDULER_CONFIGURATION
        );
    }

    DefaultScheduler createDefaultScheduler() {
        return createDefaultScheduler(eventRouter);
    }

    DefaultScheduler createDefaultScheduler(EventRouter eventRouter) {
        return new DefaultScheduler(
            triggerSchedulingLoopFactory,
            vNodesAssigner,
            executorsUtils,
            NOOP_EVENT_PUBLISHER,
            triggerEventQueue,
            triggerStateStore,
            waiterStateStore,
            metricRegistry,
            maintenanceService,
            flowGovernanceNotifier,
            eventRouter,
            SchedulerClock.getClock()
        );
    }

    VNodeController createVNodeController() {
        return new VNodeController(
            lockService,
            serviceLivenessStore,
            vNodesAssignmentChannel,
            SCHEDULER_CONFIGURATION.vnodes(),
            SCHEDULER_CONFIGURATION.vnodesRebalanceTimeout()
        );
    }

    TriggerEventHandler newTriggerEventHandler() {
        return new TriggerEventHandler(
            triggerStateStore,
            flowMetaStore,
            triggerExecutionPublisher,
            runContextFactory,
            conditionService,
            new TriggerKillPublisher(Mockito.mock(BroadcastQueueInterface.class)),
            Mockito.mock(AsyncOperationService.class),
            Fixtures.passThroughFlowParsingService()
        );
    }

    public static class TestingMaintenanceService implements MaintenanceService {

        private final AtomicBoolean maintenanceMode = new AtomicBoolean(false);
        private final AtomicReference<MaintenanceListener> listener = new AtomicReference<>();

        @Override
        public boolean isInMaintenanceMode() {
            return maintenanceMode.get();
        }

        @Override
        public Disposable listen(MaintenanceListener listener) {
            this.listener.set(listener);
            return Disposable.of(() -> this.listener.set(null)); // NOOP for test.
        }

        public void setMaintenanceMode(boolean maintenanceMode) {
            this.maintenanceMode.set(maintenanceMode);
            Optional.ofNullable(listener.get()).ifPresent(listener ->
            {
                if (maintenanceMode) {
                    listener.onMaintenanceModeEnter();
                } else {
                    listener.onMaintenanceModeExit();
                }
            });
        }
    }

    /**
     * An in-memory implementation of {@link ServiceLivenessStore}.
     * <p>
     * Stores {@link ServiceInstance} objects in a concurrent map keyed by their ID.
     * Provides simple filtering by {@link Service.ServiceState}.
     * </p>
     * This class is for testing-purpose only.
     */
    public static class InMemoryServiceLivenessStore implements ServiceLivenessStore {

        private final Map<String, ServiceInstance> instances = new ConcurrentHashMap<>();

        /**
         * Adds or updates a {@link Service} in the store.
         *
         * @param service the instance to add or update.
         */
        public void put(Service service) {
            put(
                new ServiceInstance(
                    service.getId(),
                    service.getType(),
                    service.getState(),
                    null,
                    Instant.now(),
                    Instant.now(),
                    List.of(),
                    null,
                    Map.of(),
                    service.getMetrics()
                )
            );
        }

        /**
         * Adds or updates a {@link ServiceInstance} in the store.
         *
         * @param instance the instance to add or update.
         */
        public void put(ServiceInstance instance) {
            Objects.requireNonNull(instance, "instance must not be null");
            instances.put(instance.uid(), instance);
        }

        /**
         * Removes a {@link ServiceInstance} from the store.
         *
         * @param instanceId the ID of the instance to remove.
         * @return {@code true} if removed, {@code false} if not found.
         */
        public boolean remove(String instanceId) {
            return instances.remove(instanceId) != null;
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public List<ServiceInstance> findAllInstancesInStates(Set<Service.ServiceState> states) {
            if (states == null || states.isEmpty()) {
                return Collections.emptyList();
            }
            return instances.values().stream()
                .filter(i -> states.contains(i.state()))
                .collect(Collectors.toList());
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public List<ServiceInstance> findAllInstancesInState(Service.ServiceState state) {
            return findAllInstancesInStates(Set.of(state));
        }
    }
}