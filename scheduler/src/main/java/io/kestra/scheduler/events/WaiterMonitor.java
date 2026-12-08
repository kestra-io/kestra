package io.kestra.scheduler.events;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.scheduler.DefaultScheduler;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Deletes the event waiters of the vNodes assigned to this scheduler whose execution is terminated, or has not been
 * found for {@link #ABSENCE_GRACE_PERIOD}, covering the paths that end a WaitForEvent task run without publishing a
 * release. The grace period covers execution repositories filled asynchronously, where a running execution can
 * be briefly unreadable.
 */
@Singleton
@Slf4j
@Requires(property = "kestra.server-type", pattern = "(SCHEDULER|STANDALONE)")
public class WaiterMonitor implements Runnable {

    static final Duration ABSENCE_GRACE_PERIOD = Duration.ofMinutes(10);

    private final ExecutionRepositoryInterface executionRepository;
    private final WaiterStateStore waiterStateStore;
    private final BeanProvider<DefaultScheduler> defaultSchedulerProvider;
    private final Clock clock;
    // task run id -> first run its execution was not found; only accessed from the scheduled run
    private final Map<String, Instant> firstAbsentAt = new HashMap<>();

    @Inject
    public WaiterMonitor(ExecutionRepositoryInterface executionRepository,
        @Named("cached") WaiterStateStore waiterStateStore,
        BeanProvider<DefaultScheduler> defaultSchedulerProvider) {
        this(executionRepository, waiterStateStore, defaultSchedulerProvider, Clock.systemUTC());
    }

    @VisibleForTesting
    WaiterMonitor(ExecutionRepositoryInterface executionRepository,
        WaiterStateStore waiterStateStore,
        BeanProvider<DefaultScheduler> defaultSchedulerProvider,
        Clock clock) {
        this.executionRepository = Objects.requireNonNull(executionRepository);
        this.waiterStateStore = Objects.requireNonNull(waiterStateStore);
        this.defaultSchedulerProvider = Objects.requireNonNull(defaultSchedulerProvider);
        this.clock = Objects.requireNonNull(clock);
    }

    @Scheduled(fixedDelay = "PT5M", initialDelay = "PT5M")
    @Override
    public void run() {
        try {
            DefaultScheduler scheduler = defaultSchedulerProvider.get();
            if (!scheduler.getState().isRunning()) {
                log.debug("Scheduler is not running (state={}). Skip event waiter monitoring.", scheduler.getState());
                firstAbsentAt.clear();
                return;
            }
            List<EventWaiter> waiters = waiterStateStore.findAllForVNodes(scheduler.currentVNodesAssignment());
            Set<String> taskRunIds = waiters.stream().map(EventWaiter::taskRunId).collect(Collectors.toSet());
            firstAbsentAt.keySet().retainAll(taskRunIds);
            Instant now = clock.instant();
            waiters.stream()
                .collect(Collectors.groupingBy(waiter -> new ExecutionKey(waiter.tenantId(), waiter.executionId())))
                .forEach((execution, executionWaiters) -> deleteIfOrphaned(execution, executionWaiters, now));
        } catch (Exception e) {
            log.error("Unexpected error while monitoring event waiters.", e);
        }
    }

    private void deleteIfOrphaned(ExecutionKey key, List<EventWaiter> waiters, Instant now) {
        Optional<Execution> execution;
        try {
            execution = executionRepository.findByIdWithoutAcl(key.tenantId(), key.executionId());
        } catch (Exception e) {
            log.error("Unable to check the event waiters of execution '{}'.", key.executionId(), e);
            return;
        }
        waiters.forEach(waiter -> deleteIfOrphaned(waiter, execution, now));
    }

    private void deleteIfOrphaned(EventWaiter waiter, Optional<Execution> execution, Instant now) {
        try {
            if (execution.isPresent()) {
                firstAbsentAt.remove(waiter.taskRunId());
                if (execution.get().getState().isTerminated()) {
                    log.debug("Deleting the event waiter of task run '{}': execution '{}' is terminated.", waiter.taskRunId(), waiter.executionId());
                    waiterStateStore.delete(waiter.taskRunId());
                }
                return;
            }
            Instant absentSince = firstAbsentAt.computeIfAbsent(waiter.taskRunId(), key -> now);
            if (!now.isBefore(absentSince.plus(ABSENCE_GRACE_PERIOD))) {
                log.debug("Deleting the event waiter of task run '{}': execution '{}' was not found since {}.", waiter.taskRunId(), waiter.executionId(), absentSince);
                waiterStateStore.delete(waiter.taskRunId());
                firstAbsentAt.remove(waiter.taskRunId());
            }
        } catch (Exception e) {
            log.error("Unable to check the event waiter of task run '{}' of execution '{}'.", waiter.taskRunId(), waiter.executionId(), e);
        }
    }

    private record ExecutionKey(String tenantId, String executionId) {
    }
}
