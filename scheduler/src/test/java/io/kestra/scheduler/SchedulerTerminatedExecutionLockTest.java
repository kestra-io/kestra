package io.kestra.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.devskiller.friendly_id.FriendlyId;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.Trigger;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowListeners;
import io.kestra.core.runners.SchedulerTriggerStateInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.jdbc.runner.JdbcScheduler;
import io.kestra.plugin.core.trigger.Schedule;

import jakarta.inject.Inject;
import lombok.SneakyThrows;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

/**
 * Reproduces a Schedule trigger that stays locked by an execution that already terminated (support ticket #1531,
 * kestra-ee#7551). The Executor reports the termination once; when that signal is lost the trigger keeps the id
 * of the terminated execution and is skipped on every evaluation, while the execution itself stays visible.
 * The Scheduler's execution monitor must release that lock once the execution has been terminated for longer
 * than {@code kestra.scheduler.terminated-execution-lock-timeout}.
 */
class SchedulerTerminatedExecutionLockTest extends AbstractSchedulerTest {
    @Inject
    protected FlowListeners flowListenersService;

    @Inject
    protected SchedulerTriggerStateInterface triggerState;

    @Inject
    protected FlowRepositoryInterface flowRepository;

    @Inject
    protected ExecutionRepositoryInterface executionRepository;

    @Test
    void shouldResumeScheduleWhenLockingExecutionIsTerminated() throws Exception {
        // Given a trigger locked by an execution that terminated two hours ago
        // When the scheduler runs past the first execution monitor pass (30s initial delay, then every 10s)
        LockedTriggerRun run = runSchedulerWithTriggerLockedByTerminatedExecution(Duration.ofSeconds(90));

        // Then the lock of the terminated execution is released and the overdue schedule fires
        assertThat(run.resumed())
            .as(
                "trigger is still locked by terminated execution '%s' (executionId=%s, nextExecutionDate=%s)",
                run.terminatedExecutionId(), run.trigger().getExecutionId(), run.trigger().getNextExecutionDate()
            )
            .isTrue();
    }

    private record LockedTriggerRun(boolean resumed, String terminatedExecutionId, Trigger trigger) {}

    private LockedTriggerRun runSchedulerWithTriggerLockedByTerminatedExecution(Duration wait) throws Exception {
        // A 2-hour schedule, as in the customer's report
        String tenantId = FriendlyId.createFriendlyId();
        String triggerId = "mn";
        Schedule schedule = Schedule.builder()
            .id(triggerId)
            .type(Schedule.class.getName())
            .cron("0 */2 * * *")
            .build();
        FlowWithSource flow = createFlow(tenantId, List.of(schedule));
        flowRepository.create(GenericFlow.of(flow));
        FlowListeners flowListenersServiceSpy = spy(this.flowListenersService);
        doReturn(List.of(flow)).when(flowListenersServiceSpy).flows();

        // The execution of the last schedule, which ran to SUCCESS and is still in the repository
        ZonedDateTime hour = ZonedDateTime.now().truncatedTo(ChronoUnit.HOURS);
        ZonedDateTime overdueScheduleDate = hour.minusHours(hour.getHour() % 2);
        ZonedDateTime lastScheduleDate = overdueScheduleDate.minusHours(2);
        Instant lockedAt = lastScheduleDate.toInstant().plusSeconds(1);
        Execution terminated = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(State.of(State.Type.SUCCESS, List.of(
                new State.History(State.Type.CREATED, lockedAt),
                new State.History(State.Type.RUNNING, lockedAt),
                new State.History(State.Type.SUCCESS, lockedAt.plusSeconds(60))
            )))
            .trigger(ExecutionTrigger.builder().id(triggerId).type(Schedule.class.getName()).build())
            .build();
        executionRepository.save(terminated);

        // The trigger still locked by it, the termination having never released the lock
        triggerState.create(
            Trigger.builder()
                .tenantId(tenantId)
                .namespace(flow.getNamespace())
                .flowId(flow.getId())
                .triggerId(triggerId)
                .date(lastScheduleDate)
                .nextExecutionDate(overdueScheduleDate)
                .executionId(terminated.getId())
                .updatedDate(lockedAt)
                .build()
        );

        CountDownLatch nextExecution = new CountDownLatch(1);
        try (AbstractScheduler scheduler = scheduler(flowListenersServiceSpy)) {
            Flux<Execution> receive = TestsUtils.receive(executionQueue, either -> {
                Execution execution = either.getLeft();
                if (execution.getFlowId().equals(flow.getId()) && !execution.getId().equals(terminated.getId())) {
                    nextExecution.countDown();
                }
            });

            scheduler.run();
            boolean resumed = nextExecution.await(wait.toSeconds(), TimeUnit.SECONDS);
            receive.blockLast();

            Trigger current = triggerState.findLast(Trigger.of(flow, schedule)).orElseThrow();
            return new LockedTriggerRun(resumed, terminated.getId(), current);
        }
    }

    private AbstractScheduler scheduler(FlowListeners flowListenersServiceSpy) {
        return new JdbcScheduler(applicationContext, flowListenersServiceSpy) {
            @SneakyThrows
            @Override
            public void close() {
                super.close();
                flowListenersServiceSpy.close();
            }
        };
    }
}
