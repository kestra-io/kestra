package io.kestra.scheduler.events;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.server.Service.ServiceState;
import io.kestra.scheduler.DefaultScheduler;

import io.micronaut.context.BeanProvider;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WaiterMonitorTest {

    private static final Set<Integer> VNODES = Set.of(0, 1);
    private static final Instant START = Instant.parse("2026-12-07T10:00:00Z");

    private ExecutionRepositoryInterface executionRepository;
    private WaiterStateStore waiterStateStore;
    private DefaultScheduler scheduler;
    private Clock clock;
    private WaiterMonitor monitor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void beforeEach() {
        executionRepository = mock(ExecutionRepositoryInterface.class);
        waiterStateStore = mock(WaiterStateStore.class);
        when(waiterStateStore.findAllForVNodes(VNODES)).thenReturn(List.of(waiter()));
        scheduler = mock(DefaultScheduler.class);
        when(scheduler.getState()).thenReturn(ServiceState.RUNNING);
        when(scheduler.currentVNodesAssignment()).thenReturn(VNODES);
        BeanProvider<DefaultScheduler> schedulerProvider = mock(BeanProvider.class);
        when(schedulerProvider.get()).thenReturn(scheduler);
        clock = mock(Clock.class);
        when(clock.instant()).thenReturn(START);
        monitor = new WaiterMonitor(executionRepository, waiterStateStore, schedulerProvider, clock);
    }

    @Test
    void shouldDeleteWaiterWhenExecutionTerminated() {
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1")).thenReturn(Optional.of(execution(State.Type.KILLED)));

        monitor.run();

        verify(waiterStateStore).delete("taskrun-1");
    }

    @Test
    void shouldKeepWaiterWhenExecutionAbsentOnce() {
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1")).thenReturn(Optional.empty());

        monitor.run();

        verify(waiterStateStore, never()).delete(any());
    }

    @Test
    void shouldDeleteWaiterWhenExecutionAbsentForGracePeriod() {
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1")).thenReturn(Optional.empty());
        monitor.run();
        tickAt(START.plus(WaiterMonitor.ABSENCE_GRACE_PERIOD).minusSeconds(1));
        verify(waiterStateStore, never()).delete(any());

        tickAt(START.plus(WaiterMonitor.ABSENCE_GRACE_PERIOD));

        verify(waiterStateStore).delete("taskrun-1");
    }

    @Test
    void shouldRestartGracePeriodWhenAbsentExecutionIsFound() {
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1"))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(execution(State.Type.PAUSED)))
            .thenReturn(Optional.empty());
        monitor.run();
        tickAt(START.plus(Duration.ofMinutes(5)));

        tickAt(START.plus(WaiterMonitor.ABSENCE_GRACE_PERIOD));

        verify(waiterStateStore, never()).delete(any());
    }

    @Test
    void shouldKeepWaiterWhenExecutionPaused() {
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1")).thenReturn(Optional.of(execution(State.Type.PAUSED)));

        monitor.run();

        verify(waiterStateStore, never()).delete(any());
    }

    @Test
    void shouldLookUpExecutionOnceWhenItHasSeveralWaiters() {
        EventWaiter other = new EventWaiter("tenant", "company.shipping", "ship", "execution-1", "taskrun-2", "order-2", List.of("sales.order.*"), List.of(), List.of(), 1);
        when(waiterStateStore.findAllForVNodes(VNODES)).thenReturn(List.of(waiter(), other));
        when(executionRepository.findByIdWithoutAcl("tenant", "execution-1")).thenReturn(Optional.of(execution(State.Type.KILLED)));

        monitor.run();

        verify(executionRepository, times(1)).findByIdWithoutAcl("tenant", "execution-1");
        verify(waiterStateStore).delete("taskrun-1");
        verify(waiterStateStore).delete("taskrun-2");
    }

    @Test
    void shouldSkipMonitoringWhenSchedulerNotRunning() {
        when(scheduler.getState()).thenReturn(ServiceState.TERMINATING);

        monitor.run();

        verify(waiterStateStore, never()).findAllForVNodes(any());
    }

    private void tickAt(Instant instant) {
        when(clock.instant()).thenReturn(instant);
        monitor.run();
    }

    private static EventWaiter waiter() {
        return new EventWaiter("tenant", "company.shipping", "ship", "execution-1", "taskrun-1", "order-1", List.of("sales.order.*"), List.of(), List.of(), 0);
    }

    private static Execution execution(State.Type current) {
        return Execution.builder()
            .id("execution-1")
            .tenantId("tenant")
            .state(State.of(current, List.of(new State.History(current, Instant.now()))))
            .build();
    }
}
