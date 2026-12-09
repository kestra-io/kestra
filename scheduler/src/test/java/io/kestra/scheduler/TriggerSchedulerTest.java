package io.kestra.scheduler;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;
import org.slf4j.LoggerFactory;

import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledTrigger;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.triggers.*;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.SchedulerClock;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.scheduler.events.SetDisableTrigger;
import io.kestra.core.scheduler.events.TriggerFlowRevisionUpdated;
import io.kestra.core.scheduler.events.TriggerUpdated;
import io.kestra.core.scheduler.model.Blocker;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.FlowParsingService;
import io.kestra.scheduler.internals.DefaultSchedulableTriggerFetcher;
import io.kestra.scheduler.internals.NextEvaluationDate;
import io.kestra.scheduler.internals.SchedulableEvaluator;
import io.kestra.scheduler.pubsub.TriggerKillPublisher;
import io.kestra.scheduler.pubsub.TriggerWorkerJobPublisher;
import io.kestra.scheduler.utils.CollectorTriggerExecutionPublisher;
import io.kestra.scheduler.utils.CollectorTriggerExecutionPublisher.PublishedExecution;
import io.kestra.scheduler.utils.InMemoryFlowMetaStore;
import io.kestra.scheduler.utils.InMemoryTriggerStateStore;

import io.micrometer.core.instrument.Timer;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

@MicronautTest
class TriggerSchedulerTest {

    private static final Set<Integer> NODES_ASSIGNMENTS = Set.of(0);
    private static final String TEST_TZ = "Europe/Paris";
    // UTC+14: no 11:00 or 13:00 UTC tick is an 11:00 or 13:00 tick there.
    private static final ZoneId FAR_ZONE = ZoneId.of("Pacific/Kiritimati");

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

    private Clock initialSchedulerClock;
    private InMemoryTriggerStateStore triggerStateStore;
    private CollectorTriggerExecutionPublisher triggerExecutionPublisher;
    private BroadcastQueueInterface<ExecutionKilled> executionKilledQueue;

    @BeforeEach
    void beforeEach() {
        ZonedDateTime roundedHour = ZonedDateTime.now().withMinute(0).withSecond(0).withNano(0);
        initialSchedulerClock = Clock.fixed(roundedHour.toInstant(), ZoneId.systemDefault());
        SchedulerClock.setClock(initialSchedulerClock);
        triggerStateStore = new InMemoryTriggerStateStore();
        triggerExecutionPublisher = new CollectorTriggerExecutionPublisher();
        executionKilledQueue = Mockito.mock(BroadcastQueueInterface.class);
    }

    @AfterEach
    void restoreSchedulerClock() {
        // SchedulerClock is a JVM-wide static: without a restore, the last fixed clock set by a
        // test here leaks into every later test class of the fork, whose trigger dates are then
        // computed against a frozen past instant.
        SchedulerClock.setClock(Clock.systemDefaultZone());
    }

    @Test
    void shouldCreateMissingTriggerStateOnStart() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        // endregion [GIVEN]

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();
        assertThat(state.isLocked()).isFalse();
        assertThat(state.getEvaluatedAt()).isNull();
    }

    @Test
    void shouldRecomputeNextEvaluationDateWhenGovernedDefinitionChangedGivenGovernanceChange() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(governedTimezone));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        governedTimezone.set(FAR_ZONE.getId());

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(state.getNextEvaluationDate().atZone(FAR_ZONE).getHour()).isIn(11, 13);
    }

    @Test
    void shouldKeepPendingBackfillSlotWhenGovernedDefinitionChangedGivenGovernanceChange() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(governedTimezone));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        ZonedDateTime pendingSlot = SchedulerClock.now().withZoneSameInstant(ZoneOffset.UTC).minusDays(2).withHour(11).withMinute(0).withSecond(0).withNano(0);
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        triggerStateStore.save(
            state
                .backfill(SchedulerClock.getClock(), Backfill.builder().start(pendingSlot.minusDays(1)).end(SchedulerClock.now().minusHours(1)).build())
                .updateForNextEvaluationDate(SchedulerClock.getClock(), pendingSlot)
        );
        governedTimezone.set(FAR_ZONE.getId());

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        TriggerState updated = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(updated.getNextEvaluationDate()).isEqualTo(pendingSlot.toInstant());
        assertThat(updated.getBackfill()).isNotNull();
    }

    @Test
    void shouldNotSaveStateWhenGovernedDefinitionIsUnchangedGivenGovernanceChange() {
        // GIVEN
        triggerStateStore = Mockito.spy(triggerStateStore);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(new AtomicReference<>("UTC")));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        Mockito.clearInvocations(triggerStateStore);

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        Mockito.verify(triggerStateStore, Mockito.never()).save(Mockito.any());
    }

    @Test
    void shouldNotSaveStateOfFlowOutOfScopeGivenGovernanceChange() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        triggerStateStore = Mockito.spy(triggerStateStore);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(governedTimezone));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        governedTimezone.set(FAR_ZONE.getId());
        Mockito.clearInvocations(triggerStateStore);

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> false);

        // THEN
        Mockito.verify(triggerStateStore, Mockito.never()).save(Mockito.any());
    }

    @Test
    void shouldApplyEventCreatedBeforeGovernanceChangeWhenHandledAfterIt() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        FlowParsingService governance = governedScheduleIn(governedTimezone);
        InMemoryFlowMetaStore flowMetaStore = new InMemoryFlowMetaStore(1, List.of(Fixtures.defaultFlow()));
        TriggerScheduler scheduler = newTriggerScheduler(flowMetaStore, triggerWorkerJobPublisher, governance);
        TriggerEventHandler handler = new TriggerEventHandler(
            triggerStateStore,
            flowMetaStore,
            triggerExecutionPublisher,
            runContextFactory,
            conditionService,
            new TriggerKillPublisher(executionKilledQueue),
            new AsyncOperationService(Mockito.mock(BroadcastQueueInterface.class)),
            governance
        );
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SetDisableTrigger inFlight = new SetDisableTrigger(Fixtures.triggerId(), true);
        governedTimezone.set(FAR_ZONE.getId());
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // WHEN
        handler.handle(SchedulerClock.getClock(), 0, inFlight);

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow().isDisabled()).isTrue();
    }

    @Test
    void shouldKillRunningRealtimeTriggerWhenGovernedDefinitionChangedGivenGovernanceChange() throws Exception {
        // GIVEN
        AtomicReference<String> governedValue = new AtomicReference<>("a");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(realtimeFlow("a")), governedRealtimeWith(governedValue));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        TriggerState running = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime")).orElseThrow();
        governedValue.set("b");

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        ArgumentCaptor<ExecutionKilled> killed = ArgumentCaptor.forClass(ExecutionKilled.class);
        Mockito.verify(executionKilledQueue).emit(killed.capture());
        assertThat(killed.getValue()).isInstanceOfSatisfying(
            ExecutionKilledTrigger.class,
            kill -> assertThat(kill.getDispatchEpoch()).isEqualTo(running.getDispatchEpoch())
        );
    }

    @Test
    void shouldRecomputeNextEvaluationDateOnStartWhenGovernedDefinitionChangedWhileStopped() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(governedTimezone));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        governedTimezone.set(FAR_ZONE.getId());

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(state.getNextEvaluationDate().atZone(FAR_ZONE).getHour()).isIn(11, 13);
    }

    @Test
    void shouldNotReplayMissedSchedulesOnStartWhenGovernedDefinitionChangedGivenRecoverNone() {
        // GIVEN
        AtomicReference<String> governedTimezone = new AtomicReference<>("UTC");
        FlowParsingService governance = Fixtures.governedAs(
            () -> builder -> builder.cron("0 11,13 * * *").timezone(governedTimezone.get()).recoverMissedSchedules(RecoverMissedSchedules.NONE).build()
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governance);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        Instant threeDaysAgo = SchedulerClock.now().toInstant().minus(Duration.ofDays(3));
        TriggerState stale = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        triggerStateStore.save(stale.evaluatedAt(SchedulerClock.getClock(), threeDaysAgo).updateForNextEvaluationDate(SchedulerClock.getClock(), threeDaysAgo));
        governedTimezone.set(FAR_ZONE.getId());

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isAfterOrEqualTo(SchedulerClock.now().toInstant());
    }

    @Test
    void shouldRecordGovernedDefinitionWhenStateHasNoRecordedDefinitionGivenGovernanceChange() {
        // GIVEN
        triggerStateStore = Mockito.spy(triggerStateStore);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(new AtomicReference<>("UTC")));
        triggerStateStore.save(TriggerState.of(Fixtures.triggerId(), TriggerType.SCHEDULE, null, 0));
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);
        Mockito.clearInvocations(triggerStateStore);

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        Mockito.verify(triggerStateStore, Mockito.never()).save(Mockito.any());
    }

    @Test
    void shouldRecordGovernedDefinitionOnStartGivenStateWrittenBeforeDefinitionsWereRecorded() {
        // GIVEN
        triggerStateStore.save(TriggerState.of(Fixtures.triggerId(), TriggerType.SCHEDULE, null, 0));
        triggerStateStore = Mockito.spy(triggerStateStore);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.defaultFlow()), governedScheduleIn(new AtomicReference<>("UTC")));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        Mockito.clearInvocations(triggerStateStore);

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        Mockito.verify(triggerStateStore, Mockito.never()).save(Mockito.any());
    }

    @Test
    void shouldInitializeOtherTriggersOnStartWhenOneTriggerFails() {
        // GIVEN
        FlowWithSource defaultFlow = Fixtures.defaultFlow();
        AbstractTrigger failing = defaultFlow.getTriggers().getFirst();
        AbstractTrigger healthy = Fixtures.defaultFlow(builder -> builder.id("healthy").build()).getTriggers().getFirst();
        FlowWithSource flow = defaultFlow.toBuilder().triggers(List.of(failing, healthy)).build();
        triggerStateStore.save(TriggerState.of(Fixtures.triggerId(), TriggerType.SCHEDULE, null, 0));
        triggerStateStore = Mockito.spy(triggerStateStore);
        Mockito.doThrow(new IllegalStateException("The store is unavailable."))
            .when(triggerStateStore).save(Mockito.argThat(state -> state != null && failing.getId().equals(state.getTriggerId())));
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId(healthy.getId()))).isPresent();
    }

    @Test
    void shouldKillRunningRealtimeTriggerOnStartWhenGovernedDefinitionChangedWhileStopped() throws Exception {
        // GIVEN
        AtomicReference<String> governedValue = new AtomicReference<>("a");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(realtimeFlow("a")), governedRealtimeWith(governedValue));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        TriggerState running = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime")).orElseThrow();
        governedValue.set("b");

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        ArgumentCaptor<ExecutionKilled> killed = ArgumentCaptor.forClass(ExecutionKilled.class);
        Mockito.verify(executionKilledQueue).emit(killed.capture());
        assertThat(killed.getValue()).isInstanceOfSatisfying(ExecutionKilledTrigger.class, kill ->
        {
            assertThat(kill.getTriggerId()).isEqualTo("realtime");
            assertThat(kill.getDispatchEpoch()).isEqualTo(running.getDispatchEpoch());
        });
    }

    @Test
    void shouldNotKillRunningRealtimeTriggerOnStartWhenGovernedDefinitionIsUnchanged() {
        // GIVEN
        TriggerScheduler scheduler = newTriggerScheduler(List.of(realtimeFlow("a")), governedRealtimeWith(new AtomicReference<>("a")));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        Mockito.verifyNoInteractions(executionKilledQueue);
    }

    @Test
    void shouldKillRunningRealtimeTriggerWhenFlowBlockedGivenGovernanceChange() throws Exception {
        // GIVEN
        AtomicBoolean blocked = new AtomicBoolean(false);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(realtimeFlow("a")), governedRealtimeBlockedWhen(blocked));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        TriggerState running = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime")).orElseThrow();
        blocked.set(true);

        // WHEN
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        ArgumentCaptor<ExecutionKilled> killed = ArgumentCaptor.forClass(ExecutionKilled.class);
        Mockito.verify(executionKilledQueue).emit(killed.capture());
        assertThat(killed.getValue()).isInstanceOfSatisfying(
            ExecutionKilledTrigger.class,
            kill -> assertThat(kill.getDispatchEpoch()).isEqualTo(running.getDispatchEpoch())
        );
    }

    @Test
    void shouldRecomputeNextPollOnStartWhenGovernedIntervalShortenedWhileStopped() {
        // GIVEN
        AtomicReference<Duration> governedInterval = new AtomicReference<>(Duration.ofHours(1));
        TriggerScheduler scheduler = newTriggerScheduler(List.of(pollingFlow(Duration.ofHours(1))), governedPollingEvery(governedInterval));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        governedInterval.set(Duration.ofMinutes(1));

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("polling")).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().plusMinutes(1).toInstant());
    }

    @Test
    void shouldRecordEvaluationLoopDurationWhenClockStepsBackDuringCycle() {
        // GIVEN
        TriggerScheduler scheduler = newTriggerScheduler(List.of(Fixtures.flowWithSchedulePT15M(TEST_TZ)));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        Timer timer = metricRegistry.timer(MetricRegistry.METRIC_SCHEDULER_EVALUATION_LOOP_DURATION, MetricRegistry.METRIC_SCHEDULER_EVALUATION_LOOP_DURATION_DESCRIPTION);
        long countBefore = timer.count();
        Instant scheduledTime = SchedulerClock.now().toInstant();
        SchedulerClock.offset(Duration.ofSeconds(-1));

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), scheduledTime, NODES_ASSIGNMENTS);

        // THEN
        assertThat(timer.count()).isEqualTo(countBefore + 1);
    }

    @Test
    void shouldSucceedScheduleScheduleTriggerGivenValidTimeZone() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]
        // WHEN
        SchedulerClock.offset(Duration.ofMinutes(15));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();

        assertThat(state.isLocked()).isTrue();
        assertThat(state.getEvaluatedAt()).isEqualTo(SchedulerClock.now().toInstant());
        assertThat(state.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().plusMinutes(15).toInstant());

        // Check that an execution was created
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);

        PublishedExecution execution = triggerExecutionPublisher.executions().getFirst();
        assertThat(execution.evaluation().scheduleDate()).isEqualTo(SchedulerClock.now().toInstant());
        assertThat(execution.triggerId().getTenantId()).isEqualTo(flow.getTenantId());
        assertThat(execution.triggerId().getNamespace()).isEqualTo(flow.getNamespace());
        assertThat(execution.triggerId().getFlowId()).isEqualTo(flow.getId());

        // The locking execution id is persisted on the trigger state (allowConcurrent defaults to false).
        assertThat(state.getExecutionId()).isEqualTo(execution.evaluation().executionId());
    }

    @Test
    void shouldSucceedSchedulePollingTrigger() {
        // region [GIVEN]

        FlowWithSource flow = Fixtures.flowWithTrigger(
            TestPollingTrigger.builder()
                .id("polling")
                .type(TestPollingTrigger.class.getName())
                .interval(Duration.ofMinutes(30))
                .build()
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("polling")).orElse(null);
        assertThat(state).isNotNull();

        assertThat(state.isLocked()).isTrue();
        assertThat(state.getEvaluatedAt()).isEqualTo(SchedulerClock.now().toInstant());
        assertThat(state.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().plusMinutes(30).toInstant());
    }

    @Test
    void shouldNotFailWhenSchedulingPollingTriggerGivenTooLargeInterval() {
        // region [GIVEN]

        FlowWithSource flow = Fixtures.flowWithTrigger(
            TestPollingTrigger.builder()
                .id("polling")
                .type(TestPollingTrigger.class.getName())
                .interval(Duration.parse("PT99999999898989981M"))
                .build()
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("polling")).orElse(null);
        assertThat(state).isNotNull();

        assertThat(state.isLocked()).isFalse();
        assertThat(state.getEvaluatedAt()).isEqualTo(SchedulerClock.now().toInstant());
        assertThat(state.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().toInstant());
    }

    @Test
    void shouldSucceedScheduleRealTimeTriggerGivenValidTimeZone() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithTrigger(
            TestRealTimeTrigger.builder()
                .id("realtime")
                .type(TestRealTimeTrigger.class.getName())
                .build()
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime")).orElse(null);
        assertThat(state).isNotNull();

        assertThat(state.isLocked()).isTrue();
        assertThat(state.getEvaluatedAt()).isEqualTo(SchedulerClock.now().toInstant());
        assertThat(state.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().toInstant());
    }

    @Test
    void shouldNotLockTriggerWhenWorkerJobIsNotDispatched() throws Exception {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithTrigger(
            TestRealTimeTrigger.builder()
                .id("realtime")
                .type(TestRealTimeTrigger.class.getName())
                .build()
        );
        TriggerWorkerJobPublisher publisher = Mockito.mock(TriggerWorkerJobPublisher.class);
        Mockito.when(publisher.send(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(false);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow), publisher);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN — the trigger must stay unlocked so it is retried at its next evaluation date
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime")).orElse(null);
        assertThat(state).isNotNull();
        assertThat(state.isLocked()).isFalse();
        assertThat(state.getLastTriggeredDate()).isNull();
    }

    @Test
    void shouldSucceedScheduleScheduleOnDateTriggerGivenValidTimeZone() {
        // region [GIVEN]
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-10-31T00:00:00Z"), ZoneId.systemDefault()));
        FlowWithSource flow = Fixtures.flowWithScheduleOnDate(
            TEST_TZ, List.of(
                ZonedDateTime.parse("2025-11-02T00:00:00Z"),
                ZonedDateTime.parse("2025-11-04T00:00:00Z")
            )
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-01T00:00:00Z"), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - still not on first date => no execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);

        // WHEN - move forward to the first date
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-02T00:00:00Z"), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - on first date => execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        completeExecution(); // Simulate execution completed
        triggerExecutionPublisher.clear();

        // WHEN - move forward another date
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-03T00:00:00Z"), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - still not on second date => no execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);

        // WHEN - move forward to the second date
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-04T00:00:00Z"), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - on second date => execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        completeExecution(); // Simulate execution completed
        triggerExecutionPublisher.clear();

        // WHEN - move forward to the next date
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-05T00:00:00Z"), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - no execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
        triggerExecutionPublisher.clear();
    }

    @Test
    void shouldSucceedScheduleConditionalScheduleTriggerGivenValidTimeZone() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.defaultFlow(
            builder -> builder
                // execute the workflow only if that day is the first Monday of the month.
                .cron("0 0 * * *")
                .when("{{isDayWeekInMonth(trigger.date, 'MONDAY', 'FIRST')}}")
                .build()
        );
        // Start scheduler at some arbitrary date (e.g., 2025-11-01, which is a Saturday)
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-01T00:00:00Z"), ZoneId.of("UTC")));

        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN - move forward 1 day (to Sunday)
        SchedulerClock.offset(Duration.ofDays(1));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - still not Monday => no execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);

        // WHEN - move forward to first Monday (2025-11-03)
        SchedulerClock.setClock(Clock.fixed(Instant.parse("2025-11-03T00:00:00Z"), ZoneId.of("UTC")));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN - first Monday of the month => should fire execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
    }

    @Test
    void shouldStoreNextConditionMatchingDateOnFirstEvaluationWhenConditionFails() {
        // GIVEN clock fixed on a Friday at 10:00, a */1 min cron + DayWeek=SUNDAY condition
        ZonedDateTime friday = java.time.LocalDateTime.of(2024, 1, 5, 10, 0)
            .atZone(ZoneId.systemDefault());
        SchedulerClock.setClock(Clock.fixed(friday.toInstant(), ZoneId.systemDefault()));

        FlowWithSource flow = Fixtures.flowWithEveryMinuteScheduleOnDayWeek(
            ZoneId.systemDefault().getId(), DayOfWeek.SUNDAY
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // WHEN the first cron tick fires (1 minute later)
        SchedulerClock.offset(Duration.ofMinutes(1));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN the condition failed (Friday ≠ Sunday) and the persisted nextEvaluationDate is on a Sunday
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        ZonedDateTime nextZoned = state.getNextEvaluationDate().atZone(ZoneId.systemDefault());
        assertThat(nextZoned.getDayOfWeek())
            .as("nextEvaluationDate should fall on a SUNDAY, but was %s", nextZoned)
            .isEqualTo(DayOfWeek.SUNDAY);
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldRecoverMissingScheduleGivenALL() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder
                .recoverMissedSchedules(RecoverMissedSchedules.ALL)
                .build()
        );
        // Create an initial state with a prior evaluation date
        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now().minusMinutes(15))
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(initialState);

        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        SchedulerClock.offset(Duration.ofMinutes(55)); // Move clock forward (4 missed scheduled)
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // [WHEN]
        // Simulate multiple 'onSchedule'
        IntStream.rangeClosed(0, 4).forEach(i ->
        {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

            // Assertions on TriggerState
            TriggerState currentTriggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
            assertThat(currentTriggerState).isNotNull();

            // [1-4 Calls] onSchedule
            if (i < 4) {
                assertThat(currentTriggerState.isLocked()).isTrue();
                assertThat(currentTriggerState.getUpdatedAt()).isEqualTo(SchedulerClock.now().toInstant());
                assertThat(currentTriggerState.getNextEvaluationDate()).isEqualTo(initialSchedulerClock.instant().plus(Duration.ofMinutes(15L * (i + 1))));

                // Check an execution was created
                assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);

                PublishedExecution execution = triggerExecutionPublisher.executions().getFirst();
                assertThat(execution.evaluation().scheduleDate()).isEqualTo(SchedulerClock.now().toInstant());
                assertThat(execution.triggerId().getTenantId()).isEqualTo(flow.getTenantId());
                assertThat(execution.triggerId().getNamespace()).isEqualTo(flow.getNamespace());
                assertThat(execution.triggerId().getFlowId()).isEqualTo(flow.getId());

                // Simulate execution completed
                completeExecution();

                triggerExecutionPublisher.clear();
            }
            // [5 Call] onSchedule
            else {
                assertThat(currentTriggerState.isLocked()).isFalse();

                // Check no execution was created
                assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
            }
            SchedulerClock.offset(Duration.ofSeconds(1));
        });
    }

    @Test
    void shouldRecoverMissingScheduleGivenLAST() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder
                .recoverMissedSchedules(RecoverMissedSchedules.LAST)
                .build()
        );
        // Create an initial state with a prior evaluation date
        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now().minusMinutes(15))
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(initialState);

        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        SchedulerClock.offset(Duration.ofMinutes(55)); // Move clock forward (4 missed scheduled)
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // [WHEN]
        final ZonedDateTime expectedNextEvaluationNDate = ZonedDateTime.now(Clock.offset(initialSchedulerClock, Duration.ofHours(1)));
        // Simulate multiple 'onSchedule'
        IntStream.rangeClosed(0, 1).forEach(i ->
        {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

            // Assertions on TriggerState
            TriggerState currentTriggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
            assertThat(currentTriggerState).isNotNull();

            // [1st Call] onSchedule
            if (i == 0) {
                assertThat(currentTriggerState.isLocked()).isTrue();
                assertThat(currentTriggerState.getEvaluatedAt()).isEqualTo(expectedNextEvaluationNDate.minusMinutes(15).toInstant());
                assertThat(currentTriggerState.getUpdatedAt()).isEqualTo(SchedulerClock.now().toInstant());
                assertThat(currentTriggerState.getNextEvaluationDate()).isEqualTo(expectedNextEvaluationNDate.toInstant());

                // Assert NO Execution
                assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);

                PublishedExecution execution = triggerExecutionPublisher.executions().getFirst();
                assertThat(execution.evaluation().scheduleDate()).isEqualTo(SchedulerClock.now().toInstant());
                assertThat(execution.triggerId().getTenantId()).isEqualTo(flow.getTenantId());
                assertThat(execution.triggerId().getNamespace()).isEqualTo(flow.getNamespace());
                assertThat(execution.triggerId().getFlowId()).isEqualTo(flow.getId());

                // Simulate execution completed
                completeExecution();

                triggerExecutionPublisher.executions().clear();
            }
            // [2nd Call] onSchedule
            else {
                assertThat(currentTriggerState.getNextEvaluationDate()).isEqualTo(expectedNextEvaluationNDate.toInstant());
                assertThat(currentTriggerState.isLocked()).isFalse();

                // Assert NO execution
                assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
            }
            SchedulerClock.offset(Duration.ofSeconds(1));
        });
    }

    @Test
    void shouldRecoverOnlyLastMissedScheduleWhenNeverEvaluatedGivenLAST() {
        // GIVEN
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder
                .recoverMissedSchedules(RecoverMissedSchedules.LAST)
                .build()
        );
        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(initialState);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        SchedulerClock.offset(Duration.ofMinutes(55));

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        ZonedDateTime lastMissedDate = ZonedDateTime.now(Clock.offset(initialSchedulerClock, Duration.ofMinutes(45)));
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()))
            .get()
            .extracting(TriggerState::getEvaluatedAt)
            .isEqualTo(lastMissedDate.toInstant());
    }

    @ParameterizedTest
    @CsvSource({"LAST, 1", "NONE, 0", "ALL, 8"})
    void shouldRecoverMissedSchedulesAsConfiguredWhenTriggerIsReEnabledInFlowSource(RecoverMissedSchedules recoverMissedSchedules, int expectedExecutions) {
        // GIVEN a schedule that missed 8 dates while its flow source kept it disabled
        InMemoryFlowMetaStore flowMetaStore = flowMetaStoreWithScheduleDisabledInSource(recoverMissedSchedules);
        TriggerScheduler scheduler = newTriggerScheduler(flowMetaStore, triggerWorkerJobPublisher);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(125));

        // WHEN `disabled: true` is removed from the flow source
        flowMetaStore.add(scheduleFlow(recoverMissedSchedules, false, 2));
        newTriggerEventHandler(flowMetaStore).handle(SchedulerClock.getClock(), 0, new TriggerUpdated(Fixtures.triggerId(), 2));

        // THEN
        assertThat(runSchedulingLoop(scheduler, 10)).hasSize(expectedExecutions);
    }

    @Test
    void shouldRecoverOnlyLastMissedScheduleWhenTriggerIsReEnabledInFlowSourceBeforeItsEventIsHandled() {
        // GIVEN a schedule that missed 8 dates while its flow source kept it disabled
        InMemoryFlowMetaStore flowMetaStore = flowMetaStoreWithScheduleDisabledInSource(RecoverMissedSchedules.LAST);
        TriggerScheduler scheduler = newTriggerScheduler(flowMetaStore, triggerWorkerJobPublisher);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(125));

        // WHEN `disabled: true` is removed from the flow source and the scheduling loop runs before the trigger event
        flowMetaStore.add(scheduleFlow(RecoverMissedSchedules.LAST, false, 2));
        List<PublishedExecution> executions = new ArrayList<>(runSchedulingLoop(scheduler, 2));
        newTriggerEventHandler(flowMetaStore).handle(SchedulerClock.getClock(), 0, new TriggerUpdated(Fixtures.triggerId(), 2));
        executions.addAll(runSchedulingLoop(scheduler, 10));

        // THEN
        assertThat(executions).hasSize(1);
    }

    @Test
    void shouldRecoverOnlyLastMissedScheduleWhenTriggerIsReEnabledInFlowSourceWithAnotherCron() {
        // GIVEN a schedule that missed 8 dates while its flow source kept it disabled
        InMemoryFlowMetaStore flowMetaStore = flowMetaStoreWithScheduleDisabledInSource(RecoverMissedSchedules.LAST);
        TriggerScheduler scheduler = newTriggerScheduler(flowMetaStore, triggerWorkerJobPublisher);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(125));

        // WHEN the same save removes `disabled: true` and changes the cron
        flowMetaStore.add(
            Fixtures.flowWithSchedulePT15M(
                TEST_TZ, builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.LAST).cron("*/10 * * * *").build()
            ).toBuilder().revision(2).build()
        );
        newTriggerEventHandler(flowMetaStore).handle(SchedulerClock.getClock(), 0, new TriggerUpdated(Fixtures.triggerId(), 2));

        // THEN
        assertThat(runSchedulingLoop(scheduler, 10)).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"LAST, 1", "NONE, 0", "ALL, 8"})
    void shouldRecoverMissedSchedulesAsConfiguredWhenFlowIsReEnabled(RecoverMissedSchedules recoverMissedSchedules, int expectedExecutions) {
        // GIVEN a schedule that missed 8 dates while its flow was disabled
        triggerStateStore.save(
            TriggerState
                .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
                .flowRevision(SchedulerClock.getClock(), 1)
                .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now())
                .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now().plusMinutes(15))
        );
        InMemoryFlowMetaStore flowMetaStore = new InMemoryFlowMetaStore(
            1, List.of(scheduleFlow(recoverMissedSchedules, false, 1).toBuilder().disabled(true).build())
        );
        TriggerScheduler scheduler = newTriggerScheduler(flowMetaStore, triggerWorkerJobPublisher);
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(20));
        assertThat(runSchedulingLoop(scheduler, 1)).isEmpty();
        SchedulerClock.offset(Duration.ofMinutes(105));

        // WHEN the flow is enabled again
        flowMetaStore.add(scheduleFlow(recoverMissedSchedules, false, 2));
        newTriggerEventHandler(flowMetaStore).handle(SchedulerClock.getClock(), 0, new TriggerFlowRevisionUpdated(Fixtures.triggerId(), 2));

        // THEN
        assertThat(runSchedulingLoop(scheduler, 10)).hasSize(expectedExecutions);
    }

    @ParameterizedTest
    @CsvSource({"LAST, 1", "NONE, 0", "ALL, 8"})
    void shouldRecoverMissedSchedulesAsConfiguredWhenGovernanceNoLongerDisablesTheTrigger(RecoverMissedSchedules recoverMissedSchedules, int expectedExecutions) {
        // GIVEN a schedule that missed 8 dates while a governance policy kept it disabled
        AtomicBoolean disabledByGovernance = new AtomicBoolean(false);
        FlowParsingService governance = Fixtures.governedAs(
            () -> builder -> builder.recoverMissedSchedules(recoverMissedSchedules).disabled(disabledByGovernance.get()).build()
        );
        triggerStateStore.save(
            TriggerState
                .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
                .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now())
                .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now().plusMinutes(15))
        );
        TriggerScheduler scheduler = newTriggerScheduler(
            List.of(Fixtures.defaultFlow(builder -> builder.recoverMissedSchedules(recoverMissedSchedules).build())), governance
        );
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        disabledByGovernance.set(true);
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);
        SchedulerClock.offset(Duration.ofMinutes(20));
        assertThat(runSchedulingLoop(scheduler, 1)).isEmpty();
        SchedulerClock.offset(Duration.ofMinutes(105));

        // WHEN the policy no longer disables the trigger
        disabledByGovernance.set(false);
        scheduler.onGovernanceChanged(SchedulerClock.getClock(), NODES_ASSIGNMENTS, flow -> true);

        // THEN
        assertThat(runSchedulingLoop(scheduler, 10)).hasSize(expectedExecutions);
    }

    private TriggerEventHandler newTriggerEventHandler(InMemoryFlowMetaStore flowMetaStore) {
        return new TriggerEventHandler(
            triggerStateStore,
            flowMetaStore,
            triggerExecutionPublisher,
            runContextFactory,
            conditionService,
            new TriggerKillPublisher(executionKilledQueue),
            new AsyncOperationService(Mockito.mock(BroadcastQueueInterface.class)),
            flowParsingService
        );
    }

    private InMemoryFlowMetaStore flowMetaStoreWithScheduleDisabledInSource(RecoverMissedSchedules recoverMissedSchedules) {
        triggerStateStore.save(
            TriggerState
                .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
                .flowRevision(SchedulerClock.getClock(), 1)
                .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now())
                .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now().plusMinutes(15))
                .sourceDisabled(SchedulerClock.getClock(), true)
        );
        return new InMemoryFlowMetaStore(1, List.of(scheduleFlow(recoverMissedSchedules, true, 1)));
    }

    private static FlowWithSource scheduleFlow(RecoverMissedSchedules recoverMissedSchedules, boolean disabled, int revision) {
        return Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder.recoverMissedSchedules(recoverMissedSchedules).disabled(disabled).build()
        ).toBuilder().revision(revision).build();
    }

    private List<PublishedExecution> runSchedulingLoop(TriggerScheduler scheduler, int iterations) {
        List<PublishedExecution> executions = new ArrayList<>();
        IntStream.range(0, iterations).forEach(i ->
        {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
            executions.addAll(triggerExecutionPublisher.executions());
            triggerExecutionPublisher.executions().clear();
            completeExecution();
            SchedulerClock.offset(Duration.ofSeconds(1));
        });
        return executions;
    }

    @Test
    void shouldRecoverMissingScheduleGivenNONE() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder
                .recoverMissedSchedules(RecoverMissedSchedules.NONE)
                .build()
        );
        // Create an initial state with a prior evaluation date
        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now().minusMinutes(15))
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(initialState);

        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        SchedulerClock.offset(Duration.ofMinutes(55)); // Move clock forward (4 missed scheduled)
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // [WHEN]

        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [WHEN]

        // [THEN]
        final ZonedDateTime expectedNextEvaluationNDate = ZonedDateTime.now(Clock.offset(initialSchedulerClock, Duration.ofHours(1)));
        // Assert TriggerState
        TriggerState currentTriggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(currentTriggerState).isNotNull();

        assertThat(currentTriggerState.getEvaluatedAt()).isEqualTo(initialState.getEvaluatedAt());
        assertThat(currentTriggerState.getNextEvaluationDate()).isEqualTo(expectedNextEvaluationNDate.toInstant());
        assertThat(currentTriggerState.isLocked()).isFalse();

        // Assert NO execution
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
        // endregion [THEN]
    }

    @Test
    void shouldNotScheduleScheduleTriggerGivenWhenFalse() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.defaultFlow(builder -> builder.when("false").build());
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // WHEN
        SchedulerClock.offset(Duration.ofMinutes(15));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();
        assertThat(state.isLocked()).isFalse();
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldScheduleScheduleTriggerGivenWhenTruthyExpression() {
        // region [GIVEN]
        // '{{ flow.id }}' renders to the flow ID, a non-empty string — truthy
        FlowWithSource flow = Fixtures.defaultFlow(builder -> builder.when("{{ flow.id }}").build());
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        // endregion [GIVEN]

        // WHEN
        SchedulerClock.offset(Duration.ofMinutes(15));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        assertThat(triggerExecutionPublisher.executions().getFirst().triggerId().getFlowId()).isEqualTo(Fixtures.TEST_FLOW_ID);
    }

    @ParameterizedTest
    @MethodSource("flowsWithFailingWhenExpression")
    void shouldSendOneFailedExecutionPerScheduledDateWhenWhenExpressionFailsToRender(Function<ZonedDateTime, FlowWithSource> flowStartingAt) {
        ZonedDateTime start = SchedulerClock.now();
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flowStartingAt.apply(start)));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        SchedulerClock.offset(Duration.ofMinutes(15).plusSeconds(20));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(1));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.offset(Duration.ofMinutes(14));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        assertThat(triggerExecutionPublisher.executions())
            .extracting(execution -> execution.evaluation().stateType(), execution -> execution.evaluation().scheduleDate())
            .containsExactly(
                tuple(State.Type.FAILED, start.plusMinutes(15).toInstant()),
                tuple(State.Type.FAILED, start.plusMinutes(30).toInstant())
            );
        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow().isDisabled()).isFalse();
    }

    static Stream<Named<Function<ZonedDateTime, FlowWithSource>>> flowsWithFailingWhenExpression() {
        String failingWhen = "{{ invalid-pebble-expression() }}";
        return Stream.of(
            Named.of("Schedule", start -> Fixtures.defaultFlow(builder -> builder.when(failingWhen).build())),
            Named.of("ScheduleOnDates", start -> Fixtures.flowWithScheduleOnDate(
                TEST_TZ,
                List.of(start.plusMinutes(15), start.plusMinutes(30), start.plusMinutes(45)),
                builder -> builder.when(failingWhen).build()
            ))
        );
    }

    @Test
    void shouldSendFailedExecutionAndKeepPollingTriggerEnabledWhenWhenExpressionFailsToRender() {
        FlowWithSource flow = Fixtures.flowWithTrigger(
            TestPollingTrigger.builder()
                .id("polling")
                .type(TestPollingTrigger.class.getName())
                .interval(Duration.ofMinutes(30))
                .when("{{ invalid-pebble-expression() }}")
                .build()
        );
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("polling")).orElseThrow().isDisabled()).isFalse();
        assertThat(triggerExecutionPublisher.executions())
            .extracting(execution -> execution.evaluation().stateType())
            .containsExactly(State.Type.FAILED);
    }

    @Test
    void shouldNotScheduleScheduleTriggerWithDisabledTrue() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based
        // endregion [GIVEN]

        // WHEN
        TriggerState initialState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        triggerStateStore.save(
            initialState
                .locked(SchedulerClock.getClock(), false)
                .disabled(SchedulerClock.getClock(), true)
        );

        SchedulerClock.offset(Duration.ofMinutes(15));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();

        assertThat(state.isLocked()).isFalse();
        assertThat(state.getUpdatedAt()).isEqualTo(initialState.getUpdatedAt());

        // Check NO execution was created
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldDeleteOrphanTriggerStateOnScheduleGivenSoftDeletedFlow() {
        // region [GIVEN]
        FlowWithSource deletedFlow = Fixtures.flowWithSchedulePT15M(TEST_TZ).toDeleted();

        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(initialState);

        TriggerScheduler scheduler = newTriggerScheduler(List.of(deletedFlow));
        // endregion [GIVEN]

        // WHEN
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNull();
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldNotDispatchRealtimeTriggerOfDeletedFlowAfterWorkerLost() throws Exception {
        // region [GIVEN] — the flow of a realtime trigger was deleted, and its state was released
        // (unlocked, no worker) after the worker holding it was lost, e.g. across a restart
        FlowWithSource deletedFlow = Fixtures.flowWithTrigger(
            TestRealTimeTrigger.builder()
                .id("realtime")
                .type(TestRealTimeTrigger.class.getName())
                .build()
        ).toDeleted();
        TriggerState releasedState = TriggerState
            .of(Fixtures.triggerId("realtime"), TriggerType.REALTIME, null, 0)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(releasedState);

        TriggerWorkerJobPublisher publisher = Mockito.mock(TriggerWorkerJobPublisher.class);
        Mockito.when(publisher.send(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(true);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(deletedFlow), publisher);
        // endregion [GIVEN]

        // WHEN — the scheduler runs its next cycle
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN — no worker job is dispatched for the deleted flow, and its stale state is removed
        Mockito.verify(publisher, Mockito.never()).send(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId("realtime"))).isEmpty();
    }

    @Test
    void shouldScheduleScheduleTriggerWithBackfill() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ);

        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // Trigger an initial execution
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        TriggerState triggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(triggerState).isNotNull();
        assertThat(triggerState.getNextEvaluationDate()).isEqualTo(SchedulerClock.now().plusMinutes(15).toInstant());

        // endregion [GIVEN]

        // [WHEN]

        // Setup Backfill
        ZonedDateTime backfillStart = SchedulerClock.now().minus(Duration.ofHours(1));
        triggerStateStore.save(
            triggerState
                .locked(SchedulerClock.getClock(), false)
                .updateForNextEvaluationDate(SchedulerClock.getClock(), backfillStart)
                .backfill(SchedulerClock.getClock(), Backfill.builder().start(backfillStart).currentDate(backfillStart).build())
        );

        // Simulate multiple 'onSchedule'
        IntStream.rangeClosed(0, 4).forEach(i ->
        {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

            // Assertions on TriggerState
            TriggerState currentTriggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
            assertThat(currentTriggerState).isNotNull();
            assertThat(currentTriggerState.isLocked()).isTrue();
            assertThat(currentTriggerState.getUpdatedAt()).isEqualTo(SchedulerClock.now().toInstant());
            assertThat(currentTriggerState.getNextEvaluationDate()).isEqualTo(backfillStart.plus(Duration.ofMinutes(15L * (i + 1))).toInstant());

            // Check an execution was created
            assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);

            PublishedExecution execution = triggerExecutionPublisher.executions().getFirst();
            assertThat(execution.evaluation().scheduleDate()).isEqualTo(SchedulerClock.now().toInstant());
            assertThat(execution.triggerId().getTenantId()).isEqualTo(flow.getTenantId());
            assertThat(execution.triggerId().getNamespace()).isEqualTo(flow.getNamespace());
            assertThat(execution.triggerId().getFlowId()).isEqualTo(flow.getId());

            // Simulate execution completed
            completeExecution();

            triggerExecutionPublisher.executions().clear();

            // [1-4 Calls] onSchedule
            if (i < 4) {
                assertThat(currentTriggerState.getBackfill()).isNotNull();
            }
            // [5 Call] onSchedule
            else {
                assertThat(currentTriggerState.getBackfill()).isNull();
            }
            SchedulerClock.offset(Duration.ofSeconds(1));
        });

        // endregion [WHEN]
    }

    @ParameterizedTest
    @EnumSource(value = RecoverMissedSchedules.class, names = {"LAST", "NONE"})
    void shouldKeepRunningBackfillOnStartGivenRecoverMissedSchedules(RecoverMissedSchedules recoverMissedSchedules) {
        // GIVEN: a backfill in progress, whose cursor is before the last regular tick
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(
            TEST_TZ, builder -> builder.recoverMissedSchedules(recoverMissedSchedules).build()
        );
        ZonedDateTime backfillStart = SchedulerClock.now().minusHours(2);
        ZonedDateTime backfillCursor = backfillStart.plusMinutes(15);
        TriggerState backfillState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now().plusMinutes(15))
            .backfill(SchedulerClock.getClock(), Backfill.builder().start(backfillStart).end(SchedulerClock.now().minusHours(1)).build())
            .evaluatedAt(SchedulerClock.getClock(), backfillStart)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), backfillCursor);
        triggerStateStore.save(backfillState);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        SchedulerClock.offset(Duration.ofMinutes(5));

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isEqualTo(backfillCursor.toInstant());
        assertThat(state.getBackfill()).isEqualTo(backfillState.getBackfill());
    }

    @Test
    void shouldNotScheduleExecutionWhenBackfillIsPausedGivenScheduleOnDatesTrigger() {
        assertNoExecutionScheduledWhileBackfillIsPaused(
            Fixtures.flowWithScheduleOnDate(
                TEST_TZ,
                List.of(
                    SchedulerClock.now().minusHours(2),
                    SchedulerClock.now().minusHours(1),
                    SchedulerClock.now().plusHours(1)
                )
            )
        );
    }

    @Test
    void shouldNotScheduleExecutionWhenBackfillIsPausedGivenScheduleTrigger() {
        assertNoExecutionScheduledWhileBackfillIsPaused(Fixtures.flowWithSchedulePT15M(TEST_TZ));
    }

    private void assertNoExecutionScheduledWhileBackfillIsPaused(FlowWithSource flow) {
        // region [GIVEN]
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        ZonedDateTime backfillStart = SchedulerClock.now().minus(Duration.ofHours(2));
        TriggerState triggerState = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        triggerStateStore.save(
            triggerState
                .updateForNextEvaluationDate(SchedulerClock.getClock(), backfillStart)
                .backfill(SchedulerClock.getClock(), Backfill.builder().start(backfillStart).currentDate(backfillStart).paused(true).build())
        );
        // endregion [GIVEN]

        // WHEN
        for (int i = 0; i < 5; i++) {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
            completeExecution();
            SchedulerClock.offset(Duration.ofSeconds(1));
        }

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow();
        assertThat(state.getBackfill().getCurrentDate()).isEqualTo(backfillStart);
    }

    @Test
    void shouldCreateExecutionAtBackfillStartWhenStartIsACronTick() {
        // GIVEN: same create order as TriggerEventHandler.onCreateBackfill (seed, then nextEvaluationDate)
        Clock clock = Clock.fixed(Instant.parse("2024-06-15T13:00:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        FlowWithSource flow = Fixtures.defaultFlow(b -> b.cron("* * * * *").timezone("UTC").build());
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        scheduler.onStart(clock, clock.instant(), NODES_ASSIGNMENTS);

        ZonedDateTime start = ZonedDateTime.parse("2024-06-15T12:00:00Z");
        ZonedDateTime end = ZonedDateTime.parse("2024-06-15T12:05:00Z");
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow()
            .locked(clock, false)
            .backfill(clock, Backfill.builder().start(start).end(end).build());
        ConditionContext conditionContext = conditionService.conditionContext(
            runContextFactory.of(flow, flow.getTriggers().getFirst()), flow, null);
        ZonedDateTime next = NextEvaluationDate.get(
            clock, flow.getTriggers().getFirst(), state.context(), conditionContext);
        triggerStateStore.save(state.updateForNextEvaluationDate(clock, next));

        // WHEN
        scheduler.onSchedule(clock, clock.instant(), NODES_ASSIGNMENTS);

        // THEN: the first backfilled execution is the start tick, not start+1 minute
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        PublishedExecution execution = triggerExecutionPublisher.executions().getFirst();
        assertThat(execution.evaluation().trigger()).isNotNull();
        assertThat(ZonedDateTime.parse((String) execution.evaluation().trigger().getVariables().get("date")).toInstant())
            .isEqualTo(start.toInstant());
    }

    @Test
    void shouldDisableScheduleTriggerWhenCronHasNoValidCalendarDate() {
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ, builder -> builder.cron("0 0 30 2 *").build());
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        TriggerState existing = TriggerState.of(flow, flow.getTriggers().getFirst(), 0)
            .updateForNextEvaluationDate(SchedulerClock.getClock(), SchedulerClock.now());
        triggerStateStore.save(existing);
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);

        try {
            scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        } finally {
            rootLogger.detachAppender(appender);
        }

        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();
        assertThat(state.isDisabled()).isTrue();
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
        assertThat(appender.list)
            .filteredOn(event -> Level.WARN.equals(event.getLevel()))
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.contains("Disabled: the trigger configuration is invalid"));

        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        assertThat(triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElseThrow().isDisabled()).isTrue();
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldDisableUnsatisfiableScheduleOnStart() {
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M(TEST_TZ, builder -> builder.cron("0 0 30 2 *").build());
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));

        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNotNull();
        assertThat(state.isDisabled()).isTrue();
    }

    @Test
    void shouldFailInitMissingScheduleTriggerGivenInvalidTimeZone() {
        // region [GIVEN]
        FlowWithSource flow = Fixtures.flowWithSchedulePT15M("Asia/Delhi");
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        // endregion [GIVEN]

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS); // vNode are 0-based

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).orElse(null);
        assertThat(state).isNull();
    }

    @Test
    void shouldNotFireFutureDateEarlyWhenRecoveringLastMissedScheduleOnDates() {
        // region [GIVEN]
        ZonedDateTime futureDate = SchedulerClock.now().plusDays(4);
        FlowWithSource flow = Fixtures.flowWithScheduleOnDate(
            TEST_TZ, List.of(futureDate), builder -> builder
                .recoverMissedSchedules(RecoverMissedSchedules.LAST)
                .build()
        );
        TriggerState initialState = TriggerState
            .of(Fixtures.triggerId(), TriggerType.SCHEDULE, List.of(), 0)
            .evaluatedAt(SchedulerClock.getClock(), SchedulerClock.now().minusDays(2))
            .updateForNextEvaluationDate(SchedulerClock.getClock(), futureDate);
        triggerStateStore.save(initialState);
        TriggerScheduler scheduler = newTriggerScheduler(List.of(flow));
        // endregion [GIVEN]

        // WHEN
        scheduler.onStart(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);
        SchedulerClock.setClock(Clock.fixed(Instant.now().plusSeconds(1), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);

        // WHEN
        SchedulerClock.setClock(Clock.fixed(futureDate.toInstant(), ZoneId.systemDefault()));
        scheduler.onSchedule(SchedulerClock.getClock(), SchedulerClock.now().toInstant(), NODES_ASSIGNMENTS);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
    }

    private void completeExecution() {
        triggerStateStore.findByIdWithoutAcl(Fixtures.triggerId()).ifPresent(state ->
        {
            TriggerState newState = state
                .updateOnExecutionTerminated(SchedulerClock.getClock(), State.Type.SUCCESS)
                .locked(SchedulerClock.getClock(), false);
            triggerStateStore.save(newState);
        });
    }

    private TriggerScheduler newTriggerScheduler(List<FlowWithSource> flows) {
        return newTriggerScheduler(flows, triggerWorkerJobPublisher);
    }

    private TriggerScheduler newTriggerScheduler(List<FlowWithSource> flows, TriggerWorkerJobPublisher workerJobPublisher) {
        return newTriggerScheduler(new InMemoryFlowMetaStore(1, flows), workerJobPublisher);
    }

    private TriggerScheduler newTriggerScheduler(InMemoryFlowMetaStore flowMetaStore, TriggerWorkerJobPublisher workerJobPublisher) {
        return newTriggerScheduler(flowMetaStore, workerJobPublisher, flowParsingService);
    }

    private TriggerScheduler newTriggerScheduler(List<FlowWithSource> flows, FlowParsingService flowParsingService) {
        return newTriggerScheduler(new InMemoryFlowMetaStore(1, flows), triggerWorkerJobPublisher, flowParsingService);
    }

    private TriggerScheduler newTriggerScheduler(InMemoryFlowMetaStore flowMetaStore, TriggerWorkerJobPublisher workerJobPublisher, FlowParsingService flowParsingService) {
        return new TriggerScheduler(
            triggerStateStore,
            flowMetaStore,
            metricRegistry,
            runContextFactory,
            conditionService,
            flowParsingService,
            schedulableEvaluator,
            new DefaultSchedulableTriggerFetcher(runContextFactory, triggerStateStore, flowMetaStore, flowParsingService),
            workerJobPublisher,
            new TriggerKillPublisher(executionKilledQueue),
            triggerExecutionPublisher,
            new SchedulerConfiguration(1, Duration.ZERO, 100, Duration.ofMinutes(5))
        );
    }

    private static FlowParsingService governedRealtimeWith(AtomicReference<String> value) {
        return Mockito.mock(
            FlowParsingService.class, invocation -> "parseForRuntime".equals(invocation.getMethod().getName())
                ? ProcessedFlow.of(realtimeFlow(value.get()))
                : Mockito.RETURNS_DEFAULTS.answer(invocation)
        );
    }

    private static FlowParsingService governedRealtimeBlockedWhen(AtomicBoolean blocked) {
        return Mockito.mock(
            FlowParsingService.class, invocation ->
            {
                if (!"parseForRuntime".equals(invocation.getMethod().getName())) {
                    return Mockito.RETURNS_DEFAULTS.answer(invocation);
                }
                if (blocked.get()) {
                    throw new FlowBlockedException(Blocker.Reason.POLICY, "Realtime trigger is not allowed by policy", List.of("deny-realtime"), null);
                }
                return ProcessedFlow.of(realtimeFlow("a"));
            }
        );
    }

    private static FlowParsingService governedPollingEvery(AtomicReference<Duration> interval) {
        return Mockito.mock(
            FlowParsingService.class, invocation -> "parseForRuntime".equals(invocation.getMethod().getName())
                ? ProcessedFlow.of(pollingFlow(interval.get()))
                : Mockito.RETURNS_DEFAULTS.answer(invocation)
        );
    }

    private static FlowWithSource pollingFlow(Duration interval) {
        return Fixtures.flowWithTrigger(
            TestPollingTrigger.builder()
                .id("polling")
                .type(TestPollingTrigger.class.getName())
                .interval(interval)
                .build()
        );
    }

    private static FlowWithSource realtimeFlow(String value) {
        return Fixtures.flowWithTrigger(
            TestRealTimeTrigger.builder()
                .id("realtime")
                .type(TestRealTimeTrigger.class.getName())
                .value(Property.ofValue(value))
                .build()
        );
    }

    private static FlowParsingService governedScheduleIn(AtomicReference<String> timezone) {
        return Fixtures.governedAs(() -> builder -> builder.cron("0 11,13 * * *").timezone(timezone.get()).build());
    }

    @Plugin(internal = true)
    @SuperBuilder
    @NoArgsConstructor
    @AllArgsConstructor
    @Getter
    public static class TestPollingTrigger extends AbstractTrigger implements PollingTriggerInterface {

        private Duration interval;

        private Property<String> value;

        @Override
        public Optional<TriggerEvaluationResult> eval(ConditionContext conditionContext, TriggerContext context) {
            return Optional.of(TriggerService.generateEvaluationResult(this, conditionContext, Map.of()));
        }
    }

    @Plugin(internal = true)
    @SuperBuilder
    @NoArgsConstructor
    @AllArgsConstructor
    @Getter
    public static class TestRealTimeTrigger extends AbstractTrigger implements RealtimeTriggerInterface {

        private Property<String> value;

        @Override
        public Publisher<TriggerEvaluationResult> eval(ConditionContext conditionContext, TriggerContext context) {
            return Mono.just(TriggerService.generateRealtimeEvaluationResult(this, conditionContext, null));
        }
    }
}