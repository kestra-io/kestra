package io.kestra.scheduler;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.runners.Scheduler;
import io.kestra.core.scheduler.SchedulerClock;
import io.kestra.core.scheduler.queue.TriggerEventQueue;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.server.AbstractService;
import io.kestra.core.server.ServiceStateChangeEvent;
import io.kestra.core.server.ServiceType;
import io.kestra.core.services.FlowGovernanceNotifier;
import io.kestra.core.services.MaintenanceService;
import io.kestra.core.utils.Disposable;
import io.kestra.core.utils.ExecutorsUtils;
import io.kestra.core.vnodes.VNodesAssigner;
import io.kestra.scheduler.events.EventRouter;

import io.micronaut.context.annotation.Primary;
import io.micronaut.context.event.ApplicationEventPublisher;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Default {@link Scheduler} implementation.
 */
@Slf4j
@Singleton
@Primary
public class DefaultScheduler extends AbstractService implements Scheduler {

    private static final String EXECUTOR_NAME = "scheduler-scheduling-loop";

    private final ExecutorsUtils executorsUtils;
    private final TriggerSchedulingLoopFactory schedulerEventLoopFactory;

    private ExecutorService executorService;
    private int maxThreads;
    // Thread-safe: mutated by the vNodes rebalance listener thread and iterated from doStop().
    private final List<TriggerSchedulingLoop> schedulingLoops = new CopyOnWriteArrayList<>();
    private final VNodesAssigner vNodesAssigner;
    private final Clock clock;

    // Queues
    private final TriggerEventQueue triggerEventQueue;

    // Stores
    private final TriggerStateStore triggerStateStore;
    private final WaiterStateStore waiterStateStore;

    // Services
    private final MetricRegistry metricRegistry;

    private final MaintenanceService maintenanceService;
    private final FlowGovernanceNotifier flowGovernanceNotifier;
    private final EventRouter eventRouter;

    // Consumers
    // Thread-safe: mutated by the vNodes rebalance listener thread and iterated from doStop().
    private final List<Disposable> consumerDisposables = new CopyOnWriteArrayList<>();

    private Disposable maintenanceListener;
    private Disposable governanceListener;

    // Published as an immutable snapshot: written by the vNodes-assignment consumer and by the
    // teardown, while the scheduler endpoint and the trigger monitor read it from their own threads.
    private volatile Set<Integer> currentVNodesAssignment = Set.of();

    private Disposable rebalanceDisposable;

    @Inject
    public DefaultScheduler(final TriggerSchedulingLoopFactory schedulerEventLoopFactory,
        final VNodesAssigner vNodesAssigner,
        final ExecutorsUtils executorsUtils,
        final ApplicationEventPublisher<ServiceStateChangeEvent> eventPublisher,
        final TriggerEventQueue triggerEventQueue,
        @Named("cached") final TriggerStateStore triggerStateStore,
        @Named("cached") final WaiterStateStore waiterStateStore,
        final MetricRegistry metricRegistry,
        final MaintenanceService maintenanceService,
        final FlowGovernanceNotifier flowGovernanceNotifier,
        final EventRouter eventRouter) {
        this(
            schedulerEventLoopFactory,
            vNodesAssigner,
            executorsUtils,
            eventPublisher,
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

    @VisibleForTesting
    public DefaultScheduler(final TriggerSchedulingLoopFactory schedulerEventLoopFactory,
        final VNodesAssigner vNodesAssigner,
        final ExecutorsUtils executorsUtils,
        final ApplicationEventPublisher<ServiceStateChangeEvent> eventPublisher,
        final TriggerEventQueue triggerEventQueue,
        final TriggerStateStore triggerStateStore,
        final WaiterStateStore waiterStateStore,
        final MetricRegistry metricRegistry,
        final MaintenanceService maintenanceService,
        final FlowGovernanceNotifier flowGovernanceNotifier,
        final EventRouter eventRouter,
        final Clock clock) {
        super(ServiceType.SCHEDULER, eventPublisher);
        this.schedulerEventLoopFactory = schedulerEventLoopFactory;
        this.executorsUtils = executorsUtils;
        this.vNodesAssigner = vNodesAssigner;
        this.triggerEventQueue = triggerEventQueue;
        this.triggerStateStore = triggerStateStore;
        this.waiterStateStore = waiterStateStore;
        this.metricRegistry = metricRegistry;
        this.maintenanceService = maintenanceService;
        this.flowGovernanceNotifier = flowGovernanceNotifier;
        this.eventRouter = eventRouter;
        this.clock = clock;
        this.setState(ServiceState.CREATED);
    }

    /**
     * Gets the {@link Clock} attached to this scheduler.
     *
     * @return the {@link Clock}
     */
    public Clock clock() {
        return this.clock;
    }

    /**
     * Gets the set of vNodes currently assigned to this scheduler.
     *
     * @return the vNodes.
     */
    public Set<Integer> currentVNodesAssignment() {
        return this.currentVNodesAssignment;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void start(int maxThreads) {
        guardedStart(() -> doStart(maxThreads), () ->
        {
            setState(maintenanceService.isInMaintenanceMode() ? ServiceState.MAINTENANCE : ServiceState.RUNNING);
            log.info("Scheduler started with {} thread(s) [timezone={}]", maxThreads, SchedulerClock.getClock().getZone());
        });
    }

    private void doStart(int maxThreads) {
        this.maxThreads = maxThreads;
        this.metricRegistry.gauge(MetricRegistry.METRIC_SCHEDULER_EVENTLOOP_THREAD_MAX, MetricRegistry.METRIC_SCHEDULER_EVENTLOOP_THREAD_MAX_DESCRIPTION, maxThreads);

        // Create the scheduling loops
        this.executorService = executorsUtils.maxCachedThreadPool(maxThreads, EXECUTOR_NAME);

        final AtomicInteger metricAssignedVNodesCount = this.metricRegistry.gauge(
            MetricRegistry.METRIC_SCHEDULER_ASSIGNED_VNODES_COUNT,
            MetricRegistry.METRIC_SCHEDULER_ASSIGNED_VNODES_COUNT_DESCRIPTION, new AtomicInteger(0)
        );

        try {
            eventRouter.startEventTriggerMetaStore();
        } catch (RuntimeException e) {
            log.error("Unable to load the event triggers of the flows, the load is retried at the next vNode assignment.", e);
        }

        // Subscribe to trigger vNodes assignment/revocation
        this.rebalanceDisposable = vNodesAssigner.subscribe(this.getId(), new VNodesAssigner.VNodeAssignmentListener() {
            @Override
            public void onVNodesRevoked() {
                if (!getState().isRunning()) {
                    return; // scheduler is either terminating or already terminated.
                }

                metricAssignedVNodesCount.set(0);

                try {
                    eventRouter.onVNodesRevoked();
                    waiterStateStore.init(Set.of());
                } catch (RuntimeException e) {
                    log.error("Unable to stop routing events for the revoked vNodes.", e);
                }

                // Stop the WorkerTriggerResult/TriggerEvent Queues consumption
                stopAllConsumers();

                // Stop all scheduling loops
                stopAllSchedulingLoop(true);
            }

            @Override
            public void onVNodesAssigned(Set<Integer> vNodes) {
                if (!getState().isRunning()) {
                    return; // scheduler is either terminating or already terminated.
                }

                metricAssignedVNodesCount.set(vNodes.size());

                // (Re)initialize trigger state store for assigned VNodes
                triggerStateStore.init(vNodes);

                currentVNodesAssignment = Stream.concat(currentVNodesAssignment.stream(), vNodes.stream())
                    .collect(Collectors.toUnmodifiableSet());

                // Create and assign the scheduling-loops even in maintenance mode, so that exiting
                // maintenance only has to resubmit them.
                assignVNodesToSchedulingLoops();

                // Restart scheduling only if not in maintenance mode
                if (!maintenanceService.isInMaintenanceMode()) {
                    startScheduling(false);
                }

                try {
                    waiterStateStore.init(currentVNodesAssignment);
                    eventRouter.onVNodesAssigned(currentVNodesAssignment);
                } catch (RuntimeException e) {
                    log.error("Unable to start routing events for vNodes {}, events will not start flows nor resume waiting tasks until the next assignment.", currentVNodesAssignment, e);
                }
            }
        });

        maintenanceListener = maintenanceService.listen(new MaintenanceService.MaintenanceListener() {
            @Override
            public void onMaintenanceModeEnter() {
                if (!getState().isRunning()) {
                    return; // scheduler is either terminating or already terminated.
                }

                // vNode assignments may change during maintenance mode (e.g., a scheduler leaves or joins the cluster).
                // it's therefore more reliable to just stop scheduling in a similar way to vNodes revokation.
                stopAllConsumers();
                stopAllSchedulingLoop(false);
                setState(ServiceState.MAINTENANCE);
            }

            @Override
            public void onMaintenanceModeExit() {
                if (!getState().isRunning()) {
                    return; // scheduler is either terminating or already terminated.
                }

                // restart scheduling, restoring the vNode assignments revoked when entering maintenance
                startScheduling(true);
                setState(ServiceState.RUNNING);
            }
        });

        governanceListener = flowGovernanceNotifier.listen(inScope -> schedulingLoops.forEach(schedulingLoop -> schedulingLoop.onGovernanceChanged(inScope)));

    }

    /**
     * (Re)creates the {@link TriggerSchedulingLoop} for the currently assigned vNodes and distributes
     * those vNodes across them.
     */
    private void assignVNodesToSchedulingLoops() {
        final Set<Integer> vNodes = currentVNodesAssignment;
        if (vNodes.isEmpty()) {
            return; // nothing to assign
        }

        final int numSchedulingLoop = Math.min(maxThreads, vNodes.size());
        for (int i = schedulingLoops.size(); i < numSchedulingLoop; i++) {
            schedulingLoops.add(schedulerEventLoopFactory.create(i, clock));
        }

        schedulingLoops.forEach(schedulingLoop ->
        {
            Set<Integer> assignments = vNodes.stream()
                .filter(vNodeId -> vNodeId % schedulingLoops.size() == schedulingLoop.id())
                .collect(Collectors.toSet());
            schedulingLoop.setAssignments(assignments);
        });
    }

    /**
     * Starts, or restarts, the scheduling.
     *
     * @param reassignVNodes whether the vNodes must be redistributed across the scheduling-loops first.
     */
    private void startScheduling(boolean reassignVNodes) {
        if (reassignVNodes) {
            assignVNodesToSchedulingLoops();
        }

        if (schedulingLoops.isEmpty()) {
            return; // nothing to start
        }

        // (Re)start the Queues consumption
        startTriggerEventConsumers();

        // (Re)submit all scheduling loops
        schedulingLoops.forEach(schedulingLoop ->
        {
            // Reset lifecycle latches so a reused loop can be started again (e.g. exiting maintenance).
            schedulingLoop.prepareForStart();
            executorService.execute(schedulingLoop);
        });

        // Wait until all loops have effectively started before returning. Otherwise a subsequent
        // stop() (e.g. entering maintenance mode) could race loop startup: stop() would be a no-op
        // on a not-yet-running loop, which would then start and keep running indefinitely.
        schedulingLoops.forEach(schedulingLoop -> schedulingLoop.awaitStarted(Duration.ofSeconds(5)));
    }

    private void stopAllSchedulingLoop(boolean clearAssignment) {
        if (schedulingLoops.isEmpty()) {
            return; // quick path
        }

        List<CompletableFuture<Void>> pausable = schedulingLoops.stream()
            .filter(TriggerSchedulingLoop::isRunning)
            .map(schedulingLoop -> schedulingLoop.doOnEndLoop(() ->
            {
                // Pause the scheduling loop
                schedulingLoop.pause();

                // Ensure all the trigger events for this scheduling loop are processed
                schedulingLoop.processTriggerEvents();

                // Revoke all vNodes assignment
                schedulingLoop.setAssignments(Set.of());
            })).toList();

        // Wait for all scheduling loop to be effectively paused
        if (!pausable.isEmpty()) {
            CompletableFuture.allOf(pausable.toArray(new CompletableFuture<?>[0])).join();
        }

        // Stop and remove all scheduling loop
        schedulingLoops.forEach(TriggerSchedulingLoop::stop);

        if (clearAssignment) {
            // Clear local assignments
            schedulingLoops.clear();
            currentVNodesAssignment = Set.of();
        }
    }

    private void stopAllConsumers() {
        consumerDisposables.forEach(Disposable::dispose);
    }

    private void startTriggerEventConsumers() {
        Map<Integer, TriggerSchedulingLoop> schedulingLoopByVNode = getSchedulingLoopByVNode();

        consumerDisposables.add(triggerEventQueue.subscribe(currentVNodesAssignment, (vNode, events) ->
        {
            // Get the scheduling-loop for the event vNode.
            TriggerSchedulingLoop schedulingLoop = schedulingLoopByVNode.get(vNode);
            if (schedulingLoop != null) {
                // Push the events to the scheduling-loop
                CompletableFuture<Void> future = schedulingLoop.addTriggerEvents(vNode, events);

                // Wait for the completion to guarantee that when this method returns, all events are processed.
                future.join();
            } else {
                log.error("Received trigger events for a non assigned vNode [{}]. Event skipped.", vNode);
            }
        }));
    }

    /**
     * Convenience method to get all {@link TriggerSchedulingLoop} keyed by vNodes.
     *
     * @return the scheduling-loop keyed by vNode.
     */
    private Map<Integer, TriggerSchedulingLoop> getSchedulingLoopByVNode() {
        return schedulingLoops.stream()
            .flatMap(
                schedulingLoop -> schedulingLoop.assignments()
                    .stream()
                    .map(vNodeAssignment -> Map.entry(vNodeAssignment, schedulingLoop))
            )
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected ServiceState doStop() {
        // Dispose the listeners first: their isRunning() guards are check-then-act, so a callback
        // that passed its guard just before we transitioned to TERMINATING could otherwise
        // recreate consumers or resubmit scheduling loops concurrently with the teardown below.
        if (this.maintenanceListener != null) {
            this.maintenanceListener.dispose();
        }
        if (this.governanceListener != null) {
            this.governanceListener.dispose();
        }
        if (rebalanceDisposable != null) {
            rebalanceDisposable.dispose();
        }

        // Stop all queues consumption
        stopAllConsumers();
        eventRouter.close();

        // Stop all scheduling loops
        stopAllSchedulingLoop(true);

        if (this.executorService == null) {
            // the startup was aborted before the executor was created — nothing left to stop
            return ServiceState.TERMINATED_GRACEFULLY;
        }

        // Initiate graceful shutdown
        this.executorService.shutdown();

        // Wait for all TriggerSchedulingLoop to terminate
        boolean terminated;
        try {
            terminated = this.executorService.awaitTermination(30, TimeUnit.SECONDS);
            if (!terminated) {
                log.warn("Forcing scheduler shutdown...");
                executorService.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executorService.shutdownNow();
            terminated = false;
            log.warn("Interrupted while stopping scheduler. Forced shutdown initiated.");
        }

        if (!terminated) {
            log.warn("Scheduler still has pending loops after shutdown. Forced termination completed.");
        }
        return terminated ? ServiceState.TERMINATED_GRACEFULLY : ServiceState.TERMINATED_FORCED;
    }

    @VisibleForTesting
    List<TriggerSchedulingLoop> schedulingLoops() {
        return schedulingLoops;
    }

    /** {@inheritDoc} **/
    @Override
    public boolean isActive() {
        return !currentVNodesAssignment.isEmpty();
    }
}
