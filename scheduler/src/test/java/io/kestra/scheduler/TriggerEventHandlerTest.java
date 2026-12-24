package io.kestra.scheduler;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import io.kestra.core.async.AsyncOperationProcessedEvent;
import io.kestra.core.async.AsyncOperationService;
import io.kestra.core.events.EventId;
import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledTrigger;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.Backfill;
import io.kestra.core.models.triggers.RecoverMissedSchedules;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.ProcessedFlow;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.SchedulerClock;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.scheduler.events.CreateBackfillTrigger;
import io.kestra.core.scheduler.events.DeleteBackfillTrigger;
import io.kestra.core.scheduler.events.ResetTrigger;
import io.kestra.core.scheduler.events.SetDisableTrigger;
import io.kestra.core.scheduler.events.SetPauseBackfillTrigger;
import io.kestra.core.scheduler.events.TriggerCreated;
import io.kestra.core.scheduler.events.TriggerDeleted;
import io.kestra.core.scheduler.events.TriggerEvaluated;
import io.kestra.core.scheduler.events.TriggerExecutionDeleted;
import io.kestra.core.scheduler.events.TriggerExecutionTerminated;
import io.kestra.core.scheduler.events.TriggerFlowRevisionUpdated;
import io.kestra.core.scheduler.events.TriggerReceived;
import io.kestra.core.scheduler.events.TriggerUpdated;
import io.kestra.core.scheduler.events.TriggerWorkerLost;
import io.kestra.core.scheduler.model.Blocker;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.trigger.Schedule;
import io.kestra.plugin.core.trigger.Webhook;
import io.kestra.scheduler.pubsub.TriggerKillPublisher;
import io.kestra.scheduler.stores.CachedFlowMetaStore;
import io.kestra.scheduler.stores.FlowMetaStore;
import io.kestra.scheduler.utils.CollectorTriggerExecutionPublisher;
import io.kestra.scheduler.utils.InMemoryFlowMetaStore;
import io.kestra.scheduler.utils.InMemoryTriggerStateStore;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;

@MicronautTest
class TriggerEventHandlerTest {

    private static final Clock CLOCK = SchedulerClock.getClock();
    private static final int TEST_VNODE = 1;
    private static final int TEST_VNODE_COUNT = 1;

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private ConditionService conditionService;

    private TriggerEventHandler handler;

    private TriggerId triggerId;
    private TriggerState triggerState;

    private InMemoryTriggerStateStore triggerStateStore;
    private CollectorTriggerExecutionPublisher triggerExecutionPublisher;
    private BroadcastQueueInterface<ExecutionKilled> executionKilledQueue;
    private BroadcastQueueInterface<AsyncOperationProcessedEvent> asyncOperationProcessedEventQueue;

    @BeforeEach
    void setUp() {
        triggerExecutionPublisher = new CollectorTriggerExecutionPublisher();
        triggerStateStore = new InMemoryTriggerStateStore();
        triggerId = Fixtures.triggerId();
        triggerState = TriggerState.of(triggerId, TriggerType.SCHEDULE, null, 0);
        executionKilledQueue = Mockito.mock(BroadcastQueueInterface.class);
        asyncOperationProcessedEventQueue = Mockito.mock(BroadcastQueueInterface.class);
    }

    @AfterEach
    void tearDown() {
        SchedulerClock.setClock(Clock.systemDefaultZone());
    }

    TriggerEventHandler newTriggerEventHandler(List<FlowWithSource> flows) {
        return newTriggerEventHandler(new InMemoryFlowMetaStore(TEST_VNODE_COUNT, flows));
    }

    TriggerEventHandler newTriggerEventHandler(FlowMetaStore flowMetaStore) {
        return newTriggerEventHandler(flowMetaStore, Fixtures.passThroughFlowParsingService());
    }

    TriggerEventHandler newTriggerEventHandler(List<FlowWithSource> flows, FlowParsingService flowParsingService) {
        return newTriggerEventHandler(new InMemoryFlowMetaStore(TEST_VNODE_COUNT, flows), flowParsingService);
    }

    TriggerEventHandler newTriggerEventHandler(FlowMetaStore flowMetaStore, FlowParsingService flowParsingService) {
        return new TriggerEventHandler(
            triggerStateStore,
            flowMetaStore,
            triggerExecutionPublisher,
            runContextFactory,
            conditionService,
            new TriggerKillPublisher(executionKilledQueue),
            new AsyncOperationService(asyncOperationProcessedEventQueue),
            flowParsingService
        );
    }

    @Test
    void shouldCreateTriggerWithNextEvaluationDateGivenTriggerCreatedEventWhenFlowDoesExist() {
        // GIVEN
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerCreated event = new TriggerCreated(triggerId, 1);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> saved = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(saved).isPresent();
        assertThat(TriggerId.of(saved.get())).isEqualTo(triggerId);
        assertThat(saved.get().getLastEventId()).isNotNull();
        assertThat(saved.get().getNextEvaluationDate()).isNotNull();
    }

    @Test
    void shouldComputeNextEvaluationDateFromGovernedTriggerGivenTriggerCreatedEvent() {
        // GIVEN a stored schedule without timezone (server default UTC) that a policy sets to Europe/Berlin
        Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:57:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        handler = newTriggerEventHandler(List.of(withRevision(storedElevenAndOneSchedule(), 1)), governedWithTimezone("Europe/Berlin"));

        // WHEN
        handler.handle(clock, TEST_VNODE, new TriggerCreated(triggerId, 1));

        // THEN the first evaluation is 11:00 Berlin, not 11:00 UTC (12:00 Berlin, which is not a cron tick there)
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isEqualTo(Instant.parse("2026-11-20T10:00:00Z"));
    }

    @Test
    void shouldComputeNextEvaluationDateFromGovernedTriggerGivenTriggerUpdatedEvent() {
        // GIVEN a governed schedule whose flow is saved again
        Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:57:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        handler = newTriggerEventHandler(
            List.of(withRevision(storedElevenAndOneSchedule(), 1), withRevision(storedElevenAndOneSchedule(), 2)),
            governedWithTimezone("Europe/Berlin")
        );
        handler.handle(clock, TEST_VNODE, new TriggerCreated(triggerId, 1));

        // WHEN
        handler.handle(clock, TEST_VNODE, new TriggerUpdated(triggerId, 2));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getFlowRevision()).isEqualTo(2);
        assertThat(state.getNextEvaluationDate()).isEqualTo(Instant.parse("2026-11-20T10:00:00Z"));
    }

    @Test
    void shouldComputeNextEvaluationDateFromStoredTriggerWhenGovernedParseIsBlocked() throws Exception {
        // GIVEN governance rejects the flow: the state is still created, the evaluation loop owns the block
        Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:57:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        FlowParsingService blocking = Mockito.mock(FlowParsingService.class);
        Mockito.when(blocking.parseForRuntime(Mockito.any()))
            .thenThrow(new FlowBlockedException(Blocker.Reason.POLICY, "Blocked by governance policy", List.of("deny"), null));
        handler = newTriggerEventHandler(List.of(withRevision(storedElevenAndOneSchedule(), 1)), blocking);

        // WHEN
        handler.handle(clock, TEST_VNODE, new TriggerCreated(triggerId, 1));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isEqualTo(Instant.parse("2026-11-20T11:00:00Z"));
    }

    @Test
    void shouldKeepAuthoredSourceDisabledWhenGovernanceDisablesTrigger() {
        // GIVEN
        Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:57:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        handler = newTriggerEventHandler(
            List.of(withRevision(storedElevenAndOneSchedule(), 1), withRevision(storedElevenAndOneSchedule(), 2)),
            governedAs(b -> b.cron("0 11,13 * * *").timezone("UTC").disabled(true).build())
        );

        // WHEN
        handler.handle(clock, TEST_VNODE, new TriggerCreated(triggerId, 1));
        boolean createdSourceDisabled = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow().isSourceDisabled();
        handler.handle(clock, TEST_VNODE, new TriggerUpdated(triggerId, 2));

        // THEN
        assertThat(createdSourceDisabled).isFalse();
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow().isSourceDisabled()).isFalse();
    }

    @Test
    void shouldCreateStateFromStoredTriggerWhenGovernanceRemovesTrigger() {
        // GIVEN
        Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:57:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        FlowParsingService removingTriggers = Mockito.mock(
            FlowParsingService.class, invocation -> "parseForRuntime".equals(invocation.getMethod().getName())
                ? ProcessedFlow.of(((FlowWithSource) invocation.getArgument(0)).toBuilder().triggers(null).build())
                : Mockito.RETURNS_DEFAULTS.answer(invocation)
        );
        handler = newTriggerEventHandler(List.of(withRevision(storedElevenAndOneSchedule(), 1)), removingTriggers);

        // WHEN
        handler.handle(clock, TEST_VNODE, new TriggerCreated(triggerId, 1));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getNextEvaluationDate()).isEqualTo(Instant.parse("2026-11-20T11:00:00Z"));
    }

    private static FlowWithSource storedElevenAndOneSchedule() {
        return Fixtures.defaultFlow(b -> b.cron("0 11,13 * * *").timezone("UTC").build());
    }

    private static FlowParsingService governedWithTimezone(String timezone) {
        return governedAs(b -> b.cron("0 11,13 * * *").timezone(timezone).build());
    }

    private static FlowParsingService governedAs(Function<Schedule.ScheduleBuilder<?, ?>, Schedule> governed) {
        return Mockito.mock(
            FlowParsingService.class, invocation -> "parseForRuntime".equals(invocation.getMethod().getName())
                ? ProcessedFlow.of(withRevision(Fixtures.defaultFlow(governed), ((FlowWithSource) invocation.getArgument(0)).getRevision()))
                : Mockito.RETURNS_DEFAULTS.answer(invocation)
        );
    }

    @Test
    void shouldCreateUnscheduledTriggerWithoutNextEvaluationDateGivenTriggerCreatedEvent() {
        // GIVEN
        handler = newTriggerEventHandler(List.of(Fixtures.flowWithTrigger(
            Webhook.builder().id(triggerId.getTriggerId()).type(Webhook.class.getName()).key("a-key").build()
        )));
        TriggerCreated event = new TriggerCreated(triggerId, 0);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        TriggerState saved = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(saved.getType()).isEqualTo(TriggerType.UNSCHEDULED);
        assertThat(saved.getNextEvaluationDate()).isNull();
    }

    @Test
    void shouldNotCreateTriggerGivenTriggerCreatedEventWhenFlowDoesNotExist() {
        // GIVEN
        handler = newTriggerEventHandler(List.of());
        TriggerCreated event = new TriggerCreated(triggerId, 1);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> saved = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(saved).isEmpty();
    }

    @Test
    void shouldDeleteTriggerGivenTriggerDeletedEventWhenHandled() throws QueueException {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of());
        TriggerDeleted event = new TriggerDeleted(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isEmpty();
        Mockito.verify(executionKilledQueue, Mockito.never()).emit(Mockito.any(ExecutionKilled.class));
    }

    @Test
    void shouldSendKillGivenTriggerDeletedEventForRealTimeTriggerWhenHandled() throws QueueException {
        // GIVEN
        triggerStateStore.save(TriggerState.of(triggerId, TriggerType.REALTIME, null, 0));
        handler = newTriggerEventHandler(List.of());
        TriggerDeleted event = new TriggerDeleted(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isEmpty();
        Mockito.verify(executionKilledQueue, Mockito.only()).emit(Mockito.any(ExecutionKilled.class));
    }

    @Test
    void shouldKeepTriggerStateWhenTriggerDeletedComesFromOlderRevision() {
        // GIVEN T removed in r4 then re-added in r5, with r5's events consumed first
        handler = newTriggerEventHandler(List.of(withRevision(Fixtures.defaultFlow(), 5)));
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 5));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerDeleted(triggerId, 4));

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isPresent();
    }

    @Test
    void shouldDeleteTriggerStateWhenTriggerDeletedComesFromNewerRevision() {
        // GIVEN
        handler = newTriggerEventHandler(List.of(withRevision(Fixtures.defaultFlow(), 4)));
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerDeleted(triggerId, 5));

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isEmpty();
    }

    @Test
    void shouldIgnoreTriggerUpdatedWhenItComesFromOlderRevision() {
        // GIVEN T modified in both r4 and r5, with r5's update consumed first
        handler = newTriggerEventHandler(
            List.of(
                withRevision(Fixtures.defaultFlow(), 3),
                withRevision(Fixtures.defaultFlow(build -> build.stopAfter(List.of(State.Type.FAILED)).build()), 4),
                withRevision(Fixtures.defaultFlow(build -> build.stopAfter(List.of(State.Type.SUCCESS)).build()), 5)
            )
        );
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 3));
        handler.handle(CLOCK, TEST_VNODE, new TriggerUpdated(triggerId, 5));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerUpdated(triggerId, 4));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getStopAfter()).isEqualTo(List.of(State.Type.SUCCESS));
        assertThat(state.getFlowRevision()).isEqualTo(5);
    }

    @Test
    void shouldApplyTriggerUpdatedWhenStateRevisionIsAboveLatestFlowRevision() {
        // GIVEN a state restored from a backup of a flow that was renumbered on restore
        triggerStateStore.save(triggerState.flowRevision(CLOCK, 12));
        handler = newTriggerEventHandler(
            List.of(
                withRevision(Fixtures.defaultFlow(), 1),
                withRevision(Fixtures.defaultFlow(build -> build.stopAfter(List.of(State.Type.SUCCESS)).build()), 2)
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerUpdated(triggerId, 2));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getStopAfter()).isEqualTo(List.of(State.Type.SUCCESS));
        assertThat(state.getFlowRevision()).isEqualTo(2);
    }

    @Test
    void shouldKeepTriggerStateWhenTriggerCreatedComesFromOlderRevision() {
        // GIVEN
        handler = newTriggerEventHandler(List.of(withRevision(Fixtures.defaultFlow(), 4), withRevision(Fixtures.defaultFlow(), 5)));
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 5));
        EventId applied = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow().getLastEventId();

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getLastEventId()).isEqualTo(applied);
        assertThat(state.getFlowRevision()).isEqualTo(5);
    }

    @Test
    void shouldKeepTriggerStateWhenTriggerCreatedIsReplayedAtSameRevision() throws QueueException {
        FlowWithSource flow = withRevision(
            Fixtures.flowWithTrigger(
                TriggerSchedulerTest.TestRealTimeTrigger.builder()
                    .id(triggerId.getTriggerId())
                    .type(TriggerSchedulerTest.TestRealTimeTrigger.class.getName())
                    .build()
            ),
            1
        );
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .flowRevision(CLOCK, 1)
            .nextDispatchEpoch(CLOCK)
            .locked(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of(flow));

        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 1));

        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.isLocked()).isTrue();
        assertThat(state.getDispatchEpoch()).isEqualTo(realtimeState.getDispatchEpoch());
        Mockito.verify(executionKilledQueue, Mockito.never()).emit(Mockito.any(ExecutionKilled.class));
    }

    @Test
    void shouldKillExistingRealtimeTriggerWhenTriggerCreatedReplacesOlderRevision() throws QueueException {
        FlowWithSource flow = withRevision(
            Fixtures.flowWithTrigger(
                TriggerSchedulerTest.TestRealTimeTrigger.builder()
                    .id(triggerId.getTriggerId())
                    .type(TriggerSchedulerTest.TestRealTimeTrigger.class.getName())
                    .build()
            ),
            2
        );
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .flowRevision(CLOCK, 1)
            .nextDispatchEpoch(CLOCK)
            .locked(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of(flow));

        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 2));

        Mockito.verify(executionKilledQueue).emit(Mockito.any(ExecutionKilledTrigger.class));
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getFlowRevision()).isEqualTo(2);
        assertThat(state.isLocked()).isFalse();
    }

    @Test
    void shouldCreateTriggerStateWhenFlowCacheIsBehindTheEventRevision() {
        // GIVEN the scheduler cache still holds r3, which has no T, when T is added in r4
        InMemoryFlowMetaStore delegate = new InMemoryFlowMetaStore(
            TEST_VNODE_COUNT,
            List.of(withRevision(Fixtures.flowWithTrigger(Webhook.builder().id("other").type(Webhook.class.getName()).key("a-key").build()), 3))
        );
        CachedFlowMetaStore flowMetaStore = new CachedFlowMetaStore(delegate, new SchedulerConfiguration(TEST_VNODE_COUNT, Duration.ofSeconds(5), 100, Duration.ofMinutes(5)));
        flowMetaStore.init(Set.of(0));
        delegate.add(withRevision(Fixtures.defaultFlow(), 4));
        handler = newTriggerEventHandler(flowMetaStore);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow().getFlowRevision()).isEqualTo(4);
    }

    @Test
    void shouldRefreshFlowCacheWhenTriggerIsDeleted() {
        // GIVEN the scheduler cache holds r3 when the flow is deleted in r4
        FlowWithSource flow = withRevision(Fixtures.defaultFlow(), 3);
        InMemoryFlowMetaStore delegate = new InMemoryFlowMetaStore(TEST_VNODE_COUNT, List.of(flow));
        CachedFlowMetaStore flowMetaStore = new CachedFlowMetaStore(delegate, new SchedulerConfiguration(TEST_VNODE_COUNT, Duration.ofSeconds(5), 100, Duration.ofMinutes(5)));
        flowMetaStore.init(Set.of(0));
        delegate.add(flow.toBuilder().revision(4).deleted(true).build());
        handler = newTriggerEventHandler(flowMetaStore);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerDeleted(triggerId, 4));

        // THEN scheduler startup no longer sees the deleted flow
        assertThat(flowMetaStore.findAllForVNodes(Set.of(0)).isEmpty()).isTrue();
    }

    @Test
    void shouldNotCreateTriggerStateWhenLatestRevisionNoLongerHasTheTrigger() {
        // GIVEN T added in r4 then removed in r5, with r5's delete consumed first
        handler = newTriggerEventHandler(
            List.of(
                withRevision(Fixtures.defaultFlow(), 4),
                withRevision(Fixtures.flowWithTrigger(Webhook.builder().id("other").type(Webhook.class.getName()).key("a-key").build()), 5)
            )
        );
        handler.handle(CLOCK, TEST_VNODE, new TriggerDeleted(triggerId, 5));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isEmpty();
    }

    @Test
    void shouldNotCreateTriggerStateWhenFlowWasDeletedSince() {
        // GIVEN T added in r4 then the flow deleted in r5, whose delete marker keeps the triggers
        FlowWithSource flow = withRevision(Fixtures.defaultFlow(), 4);
        handler = newTriggerEventHandler(List.of(flow, flow.toBuilder().revision(5).deleted(true).build()));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // THEN
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isEmpty();
    }

    @Test
    void shouldCreateTriggerStateFromLatestRevisionWhenTriggerCreatedIsLate() {
        // GIVEN T added in r4 then modified in r5, whose update found no state and was dropped
        handler = newTriggerEventHandler(
            List.of(
                withRevision(Fixtures.defaultFlow(build -> build.stopAfter(List.of(State.Type.FAILED)).build()), 4),
                withRevision(Fixtures.defaultFlow(build -> build.stopAfter(List.of(State.Type.SUCCESS)).build()), 5)
            )
        );
        handler.handle(CLOCK, TEST_VNODE, new TriggerUpdated(triggerId, 5));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new TriggerCreated(triggerId, 4));

        // THEN
        TriggerState state = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(state.getStopAfter()).isEqualTo(List.of(State.Type.SUCCESS));
        assertThat(state.getFlowRevision()).isEqualTo(5);
    }

    @Test
    void shouldUpdateTriggerGivenExistingFlowWhenTriggerUpdated() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(
            List.of(
                Fixtures.defaultFlow(
                    build -> build.stopAfter(List.of(State.Type.FAILED)).build()
                )
            )
        );
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getStopAfter()).isEqualTo(List.of(State.Type.FAILED));
        assertThat(updated.get().getUpdatedAt()).isAfter(triggerState.getUpdatedAt());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
        assertThat(updated.get().getNextEvaluationDate()).isNotNull();
    }

    @Test
    void shouldKeepDisabledWhenTriggerDefinitionUpdated() {
        // GIVEN a trigger disabled at runtime, from the UI, whose definition does not declare `disabled`
        triggerStateStore.save(triggerState.disabled(CLOCK, true));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isTrue();
    }

    @Test
    void shouldMirrorTheDefinitionFlagWhenTriggerUpdated() {
        // GIVEN a trigger disabled at runtime, from the UI, that is then also disabled in the flow
        triggerStateStore.save(triggerState.disabled(CLOCK, true));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(build -> build.disabled(true).build())));
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN the definition lands in its own field, leaving the runtime disable untouched
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isSourceDisabled()).isTrue();
        assertThat(updated.get().isDisabled()).isTrue();
    }

    @Test
    void shouldClearTheDefinitionFlagWhenTriggerEnabledInDefinition() {
        // GIVEN a trigger whose stored state still mirrors a `disabled: true` the flow no longer declares
        triggerStateStore.save(triggerState.sourceDisabled(CLOCK, true));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isSourceDisabled()).isFalse();
    }

    @Test
    void shouldNotDisableStateWhenCreatedTriggerIsDisabledInDefinition() {
        // GIVEN
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(build -> build.disabled(true).build())));
        TriggerCreated event = new TriggerCreated(triggerId, 1);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN the definition keeps the trigger off on its own, so the runtime flag stays clear
        Optional<TriggerState> created = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(created).isPresent();
        assertThat(created.get().isDisabled()).isFalse();
        assertThat(created.get().isSourceDisabled()).isTrue();
    }

    @Test
    void shouldRecomputeNextEvaluationDateWhenTriggerUpdated() {
        // GIVEN
        ZonedDateTime staleNextEvaluationDate = SchedulerClock.now().minusMinutes(30);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(CLOCK, staleNextEvaluationDate));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getNextEvaluationDate()).isAfter(staleNextEvaluationDate.toInstant());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldNotMutateTriggerStateWhenFlowRevisionUpdated() {
        // GIVEN
        ZonedDateTime initialNextEvaluationDate = SchedulerClock.now().plusMinutes(5);
        TriggerState initial = triggerState.updateForNextEvaluationDate(CLOCK, initialNextEvaluationDate);
        triggerStateStore.save(initial);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerFlowRevisionUpdated event = new TriggerFlowRevisionUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> after = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(after).isPresent();
        assertThat(after.get().getNextEvaluationDate()).isEqualTo(initialNextEvaluationDate.toInstant());
        assertThat(after.get().getUpdatedAt()).isEqualTo(initial.getUpdatedAt());
        assertThat(after.get().getLastEventId()).isEqualTo(initial.getLastEventId());
    }

    @Test
    void shouldResetTriggerGivenExistingStateWhenResetEventHandled() {
        // GIVEN
        triggerStateStore.save(triggerState.locked(Clock.systemDefaultZone(), true));
        handler = newTriggerEventHandler(List.of());
        ResetTrigger event = new ResetTrigger(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getUpdatedAt()).isAfter(triggerState.getUpdatedAt());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldResetTriggerAndRecomputeNextEvaluationDateWhenFlowExists() {
        // GIVEN
        triggerStateStore.save(
            triggerState
                .locked(Clock.systemDefaultZone(), true)
                .updateForNextEvaluationDate(CLOCK, SchedulerClock.now().minusMinutes(15))
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        ResetTrigger event = new ResetTrigger(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isAfter(Instant.now().minusSeconds(1));
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldDisableTriggerGivenDisableEventWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of());
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isTrue();
        assertThat(updated.get().getUpdatedAt()).isAfter(triggerState.getUpdatedAt());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldUpdateNextEvaluationDateWhenReEnablingTrigger() {
        // GIVEN
        ZonedDateTime initialNextEvaluationDate = SchedulerClock.now().minusMinutes(30);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(CLOCK, initialNextEvaluationDate).disabled(CLOCK, true));

        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getUpdatedAt()).isAfter(triggerState.getUpdatedAt());
        assertThat(updated.get().getNextEvaluationDate()).isAfter(initialNextEvaluationDate.toInstant());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldSkipMissedSchedulesWhenReEnablingTriggerPreviouslyEvaluated() {
        // GIVEN: a trigger evaluated 45 minutes before being disabled, re-enabled without any recovery behavior
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusMinutes(45);
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .updateForNextEvaluationDate(CLOCK, evaluatedAt.plusMinutes(15))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        Instant beforeHandler = Instant.now();
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the next evaluation date is in the future, no missed schedule is replayed
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isAfter(beforeHandler);
    }

    @Test
    void shouldAdvanceEvaluatedAtWhenReEnablingTriggerWithoutRecovery() {
        // GIVEN: a trigger evaluated 45 minutes before being disabled
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusMinutes(45);
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .updateForNextEvaluationDate(CLOCK, evaluatedAt.plusMinutes(15))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: evaluatedAt is advanced so the startup recovery cannot resurrect the skipped schedules
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getEvaluatedAt()).isAfter(evaluatedAt.toInstant());
        assertThat(updated.get().getEvaluatedAt()).isBeforeOrEqualTo(Instant.now());
    }

    @Test
    void shouldKeepPastNextEvaluationDateWhenReEnablingTriggerWithRecoverTrueAndNoConfiguration() {
        // GIVEN: a trigger without any recoverMissedSchedules configuration (plugin default is ALL)
        ZonedDateTime initialNextEvaluationDate = SchedulerClock.now().minusMinutes(30);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(CLOCK, initialNextEvaluationDate).disabled(CLOCK, true));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the frozen past next evaluation date is kept so every missed schedule replays
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(initialNextEvaluationDate.toInstant());
    }

    @Test
    void shouldSetNextEvaluationDateToLastMissedScheduleWhenReEnablingTriggerWithRecoverTrueAndConfiguredLast() {
        // GIVEN: a trigger configured with recoverMissedSchedules: LAST, evaluated 45 minutes before being disabled
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusMinutes(45);
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .updateForNextEvaluationDate(CLOCK, evaluatedAt.plusMinutes(15))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.LAST).build())));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        Instant beforeHandler = Instant.now();
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the next evaluation date is the last missed cron tick, in the past but within the last period
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isBefore(Instant.now());
        assertThat(updated.get().getNextEvaluationDate()).isAfter(beforeHandler.minusSeconds(15 * 60 + 1));
    }

    @Test
    void shouldSkipMissedSchedulesWhenReEnablingTriggerWithRecoverTrueAndConfiguredNone() {
        // GIVEN: a trigger configured with recoverMissedSchedules: NONE, evaluated 45 minutes before being disabled
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusMinutes(45);
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .updateForNextEvaluationDate(CLOCK, evaluatedAt.plusMinutes(15))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.NONE).build())));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        Instant beforeHandler = Instant.now();
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the configured NONE applies, missed schedules are skipped
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isAfter(beforeHandler);
    }

    @Test
    void shouldKeepBackfillWhenReEnablingTriggerWithRecoverTrueAndConfiguredLast() {
        // GIVEN: a trigger disabled in the middle of a backfill, configured with recoverMissedSchedules: LAST
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusDays(2);
        Backfill backfill = Backfill.builder()
            .start(SchedulerClock.now().minusDays(3))
            .end(SchedulerClock.now().minusDays(1))
            .currentDate(evaluatedAt)
            .paused(false)
            .build();
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .backfill(CLOCK, backfill)
                .updateForNextEvaluationDate(CLOCK, evaluatedAt.plusMinutes(15))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.LAST).build())));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the backfill resumes untouched
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getBackfill()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(evaluatedAt.plusMinutes(15).toInstant());
    }

    @Test
    void shouldResumeBackfillFromPendingDateWhenReEnablingTriggerWithoutRecovery() {
        // GIVEN: a trigger disabled in the middle of a backfill, whose pending date is also the backfill's current date
        ZonedDateTime evaluatedAt = SchedulerClock.now().minusDays(2);
        ZonedDateTime pendingDate = evaluatedAt.plusMinutes(15);
        Backfill backfill = Backfill.builder()
            .start(SchedulerClock.now().minusDays(3))
            .end(SchedulerClock.now().minusDays(1))
            .currentDate(evaluatedAt)
            .paused(false)
            .build();
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, evaluatedAt)
                .backfill(CLOCK, backfill)
                .updateForNextEvaluationDate(CLOCK, pendingDate)
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(pendingDate.toInstant());
        assertThat(updated.get().getBackfill().getCurrentDate().toInstant()).isEqualTo(pendingDate.toInstant());
    }

    @Test
    void shouldSkipMissedSchedulesWhenReEnablingNeverEvaluatedTriggerWithRecoverTrueAndConfiguredLast() {
        // GIVEN: a trigger never evaluated (e.g. created disabled), configured with recoverMissedSchedules: LAST
        triggerStateStore.save(
            triggerState
                .updateForNextEvaluationDate(CLOCK, SchedulerClock.now().minusMinutes(30))
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.LAST).build())));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        Instant beforeHandler = Instant.now();
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: there is no missed schedule to recover, the next evaluation date is in the future
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isAfter(beforeHandler);
    }

    @Test
    void shouldKeepNextEvaluationDateWhenReEnablingScheduleOnDatesWithRecoverTrueAndConfiguredLastAndNoPastDate() {
        // GIVEN
        ZonedDateTime futureDate = SchedulerClock.now().plusDays(4);
        triggerStateStore.save(
            triggerState
                .evaluatedAt(CLOCK, SchedulerClock.now().minusDays(2))
                .updateForNextEvaluationDate(CLOCK, futureDate)
                .disabled(CLOCK, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.flowWithScheduleOnDate(
            "UTC", List.of(futureDate), builder -> builder.recoverMissedSchedules(RecoverMissedSchedules.LAST).build()
        )));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(futureDate.toInstant());
    }

    @Test
    void shouldIgnoreRecoverMissedSchedulesWhenDisablingTrigger() {
        // GIVEN
        ZonedDateTime initialNextEvaluationDate = SchedulerClock.now().plusMinutes(5);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(CLOCK, initialNextEvaluationDate));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isTrue();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(initialNextEvaluationDate.toInstant());
    }

    @Test
    void shouldPauseBackfillGivenBackfillExistsWhenPauseBackfillEventHandled() {
        // GIVEN
        Backfill backfill = Backfill.builder()
            .start(ZonedDateTime.now(CLOCK))
            .end(ZonedDateTime.now(CLOCK))
            .paused(false)
            .build();
        triggerStateStore.save(triggerState.backfill(CLOCK, backfill));
        handler = newTriggerEventHandler(List.of());
        SetPauseBackfillTrigger event = new SetPauseBackfillTrigger(triggerId, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated)
            .get()
            .extracting(t -> t.getBackfill().getPaused())
            .isEqualTo(true);
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldResumeBackfillGivenBackfillExistsWhenPauseBackfillEventHandled() {
        // GIVEN
        Backfill backfill = Backfill.builder()
            .start(ZonedDateTime.now(CLOCK))
            .end(ZonedDateTime.now(CLOCK))
            .paused(true)
            .build();
        triggerStateStore.save(triggerState.backfill(CLOCK, backfill));
        handler = newTriggerEventHandler(List.of());
        SetPauseBackfillTrigger event = new SetPauseBackfillTrigger(triggerId, false);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated)
            .get()
            .extracting(t -> t.getBackfill().getPaused())
            .isEqualTo(false);
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldPreserveCurrentDateGivenAdvancedBackfillWhenPaused() {
        // GIVEN: a backfill that has progressed past its start date
        ZonedDateTime start = ZonedDateTime.now(CLOCK).minusDays(10);
        ZonedDateTime end = ZonedDateTime.now(CLOCK);
        ZonedDateTime advanced = start.plusDays(4);
        Backfill backfill = Backfill.builder()
            .start(start)
            .end(end)
            .currentDate(advanced)
            .paused(false)
            .build();
        triggerStateStore.save(triggerState.backfill(CLOCK, backfill));
        handler = newTriggerEventHandler(List.of());
        SetPauseBackfillTrigger event = new SetPauseBackfillTrigger(triggerId, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: currentDate is preserved (progress bar must not reset)
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).get()
            .extracting(t -> t.getBackfill().getCurrentDate())
            .isEqualTo(advanced);
    }

    @Test
    void shouldCompleteTriggerGivenTriggerCompletedEventWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, IdUtils.create(), State.Type.SUCCESS);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldExecuteTriggerGivenFlowAndExecutionWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerEvaluated event = new TriggerEvaluated(
            triggerId, new TriggerEvaluationResult(
                IdUtils.create(),
                State.Type.CREATED,
                null,
                null,
                null,
                null,
                null
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
    }

    @Test
    void shouldPersistExecutionIdGivenNonConcurrentTriggerWhenEvaluated() {
        // GIVEN — default flow's Schedule trigger is non-concurrent (allowConcurrent=false by default)
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        String executionId = IdUtils.create();
        TriggerEvaluated event = new TriggerEvaluated(
            triggerId, new TriggerEvaluationResult(
                executionId,
                State.Type.CREATED,
                null,
                null,
                null,
                null,
                null
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getExecutionId()).isEqualTo(executionId);
    }

    @Test
    void shouldNotPersistExecutionIdGivenConcurrentTriggerWhenEvaluated() {
        // GIVEN — a flow whose trigger explicitly allows concurrent executions
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(
            List.of(Fixtures.defaultFlow(build -> build.allowConcurrent(true).build()))
        );
        TriggerEvaluated event = new TriggerEvaluated(
            triggerId, new TriggerEvaluationResult(
                IdUtils.create(),
                State.Type.CREATED,
                null,
                null,
                null,
                null,
                null
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getExecutionId()).isNull();
    }

    @Test
    void shouldClearExecutionIdGivenExecutionTerminatedWhenHandled() {
        // GIVEN — a locked trigger that already holds a locking execution id
        triggerStateStore.save(triggerState.locked(CLOCK, true).executionId(CLOCK, "exec-123"));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, "exec-123", State.Type.SUCCESS);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getExecutionId()).isNull();
    }

    @Test
    void shouldUnlockTriggerWhenLockingExecutionTerminationHasOlderEventId() {
        // GIVEN
        EventId lastAppliedEventId = new EventId(new UUID(2L, 0L));
        triggerStateStore.save(
            triggerState
                .locked(CLOCK, true)
                .executionId(CLOCK, "exec-123")
                .lastEventId(CLOCK, lastAppliedEventId)
        );
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(
            triggerId, "exec-123", State.Type.SUCCESS, 0L, Instant.now(), new EventId(new UUID(1L, 0L))
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getExecutionId()).isNull();
        assertThat(updated.get().getLastEventId()).isEqualTo(lastAppliedEventId);
    }

    @Test
    void shouldKeepTriggerLockedWhenTerminatedExecutionIsNotTheLockingOne() {
        // GIVEN
        triggerStateStore.save(triggerState.locked(CLOCK, true).executionId(CLOCK, "exec-new"));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, "exec-old", State.Type.SUCCESS);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getExecutionId()).isEqualTo("exec-new");
    }

    @Test
    void shouldUnlockTriggerWithoutEnablingItWhenLockingExecutionIsDeleted() {
        // GIVEN
        triggerStateStore.save(triggerState.locked(CLOCK, true).executionId(CLOCK, "exec-123").disabled(CLOCK, true));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionDeleted event = new TriggerExecutionDeleted(triggerId, "exec-123");

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getExecutionId()).isNull();
        assertThat(updated.get().isDisabled()).isTrue();
    }

    @Test
    void shouldKeepTriggerLockedWhenDeletedExecutionIsNotTheLockingOne() {
        // GIVEN
        triggerStateStore.save(triggerState.locked(CLOCK, true).executionId(CLOCK, "exec-new"));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionDeleted event = new TriggerExecutionDeleted(triggerId, "exec-old");

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getExecutionId()).isEqualTo("exec-new");
    }

    @Test
    void shouldKeepTriggerLockedWhenDeletedExecutionAlreadyTerminated() {
        // GIVEN
        triggerStateStore.save(triggerState.locked(CLOCK, true));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionDeleted event = new TriggerExecutionDeleted(triggerId, "exec-123");

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
    }

    @Test
    void shouldKillRunningRealtimeTriggerWhenUpdated() throws QueueException {
        // GIVEN — a realtime trigger running on a worker (locked) whose definition changed
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .nextDispatchEpoch(CLOCK)
            .locked(CLOCK, true);
        triggerStateStore.save(realtimeState);
        FlowWithSource flow = Fixtures.flowWithTrigger(
            TriggerSchedulerTest.TestRealTimeTrigger.builder()
                .id(triggerId.getTriggerId())
                .type(TriggerSchedulerTest.TestRealTimeTrigger.class.getName())
                .build()
        );
        handler = newTriggerEventHandler(List.of(flow));
        TriggerUpdated event = new TriggerUpdated(triggerId, flow.getRevision());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the running instance is killed so the new definition is applied on resubmission
        ArgumentCaptor<ExecutionKilled> killed = ArgumentCaptor.forClass(ExecutionKilled.class);
        Mockito.verify(executionKilledQueue).emit(killed.capture());
        assertThat(killed.getValue()).isInstanceOf(ExecutionKilledTrigger.class);
        assertThat(((ExecutionKilledTrigger) killed.getValue()).getTriggerId()).isEqualTo(triggerId.getTriggerId());
        // fenced to the running dispatch, so a worker that has not registered it yet can still apply it
        assertThat(((ExecutionKilledTrigger) killed.getValue()).getDispatchEpoch()).isEqualTo(realtimeState.getDispatchEpoch());
        // EXECUTED is the only state forwarded to the workers
        assertThat(killed.getValue().getState()).isEqualTo(ExecutionKilled.State.EXECUTED);
    }

    @Test
    void shouldKillRunningRealtimeTriggerWhenDisabled() throws QueueException {
        // GIVEN — a realtime trigger running on a worker (locked)
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .locked(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the running instance is killed and the state disabled
        Mockito.verify(executionKilledQueue).emit(Mockito.any(ExecutionKilledTrigger.class));
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isTrue();
    }

    @Test
    void shouldNotKillRealtimeTriggerWhenReEnabled() throws QueueException {
        // GIVEN — a disabled realtime trigger
        TriggerState realtimeState = TriggerState.of(triggerId, TriggerType.REALTIME, null, 0).disabled(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Mockito.verifyNoInteractions(executionKilledQueue);
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
    }

    @Test
    void shouldUnlockTriggerWhenWorkerLost() {
        // GIVEN — a realtime trigger held by the worker that was lost
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-1");
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        TriggerWorkerLost event = new TriggerWorkerLost(triggerId, "worker-1", realtimeState.getDispatchEpoch());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the trigger is released so the scheduler can resubmit it
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getWorkerId()).isNull();
    }

    @Test
    void shouldIgnoreWorkerLostWhenTriggerHeldByAnotherWorker() {
        // GIVEN — the trigger was already re-assigned to another worker
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-2");
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        TriggerWorkerLost event = new TriggerWorkerLost(triggerId, "worker-1", realtimeState.getDispatchEpoch());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getWorkerId()).isEqualTo("worker-2");
    }

    @Test
    void shouldKillRealtimeTriggerWhenReceivedWhileDisabled() throws QueueException {
        // GIVEN — a realtime trigger disabled while its worker job was still queued
        TriggerState realtimeState = TriggerState.of(triggerId, TriggerType.REALTIME, null, 0).disabled(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        TriggerReceived event = new TriggerReceived(triggerId, "worker-1");

        // WHEN — a worker reports holding the disabled trigger
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the instance is killed
        Mockito.verify(executionKilledQueue).emit(Mockito.any(ExecutionKilledTrigger.class));
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getWorkerId()).isEqualTo("worker-1");
    }

    @Test
    void shouldKillRealtimeTriggerWhenReceivedWhileDisabledInDefinition() throws QueueException {
        // GIVEN — a realtime trigger disabled in the flow while its worker job was still queued
        triggerStateStore.save(TriggerState.of(triggerId, TriggerType.REALTIME, null, 0));
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(build -> build.disabled(true).build())));
        TriggerReceived event = new TriggerReceived(triggerId, "worker-1");

        // WHEN — a worker reports holding it
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the instance is killed, as it is for a trigger disabled from the UI
        Mockito.verify(executionKilledQueue).emit(Mockito.any(ExecutionKilledTrigger.class));
    }

    @Test
    void shouldKillTriggerWhenReceivedGivenMissingState() throws QueueException {
        // GIVEN — the trigger was deleted while its worker job was still queued
        handler = newTriggerEventHandler(List.of());
        TriggerReceived event = new TriggerReceived(triggerId, "worker-1");

        // WHEN — a worker reports holding the deleted trigger
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the instance is killed
        Mockito.verify(executionKilledQueue).emit(Mockito.any(ExecutionKilledTrigger.class));
    }

    @Test
    void shouldKeepRealtimeTriggerLockedWhenTerminatedExecutionIsNotFailed() {
        // GIVEN — a realtime trigger locked because it is running on a worker
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .locked(CLOCK, true);
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, "exec-123", State.Type.SUCCESS);

        // WHEN — an execution emitted by the running trigger terminates
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the event is ignored and the trigger stays locked
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getLastEventId()).isNull();
    }

    @Test
    void shouldUnlockRealtimeTriggerWhenTerminatedExecutionIsFailed() {
        // GIVEN — a locked realtime trigger whose creation failed on the worker
        TriggerState realtimeState = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-1");
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, "exec-123", State.Type.FAILED);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the FAILED creation execution unlocks the trigger so it can be resubmitted
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getWorkerId()).isNull();
    }

    @Test
    void shouldIgnoreExecutionTerminatedGivenUnscheduledTrigger() {
        // GIVEN — the state of a trigger the scheduler does not evaluate, such as an MCP tool trigger
        triggerStateStore.save(TriggerState.of(triggerId, TriggerType.UNSCHEDULED, List.of(State.Type.FAILED), 0));
        handler = newTriggerEventHandler(List.of());
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, "exec-123", State.Type.FAILED);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the state is left untouched, so stopAfter cannot disable it
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertThat(updated.get().getLastEventId()).isNull();
    }

    @Test
    void shouldIgnoreStaleRealtimeTerminationWhenDispatchEpochSuperseded() {
        // GIVEN — a realtime trigger on its second dispatch, running on worker-2
        TriggerState firstDispatch = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .nextDispatchEpoch(CLOCK);
        TriggerState realtimeState = firstDispatch
            .nextDispatchEpoch(CLOCK)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-2");
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        // a FAILED termination left over from the first dispatch
        TriggerExecutionTerminated event = new TriggerExecutionTerminated(triggerId, null, State.Type.FAILED, firstDispatch.getDispatchEpoch());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the current instance keeps its lock
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getWorkerId()).isEqualTo("worker-2");
    }

    @Test
    void shouldIgnoreStaleWorkerLostWhenDispatchEpochSuperseded() {
        // GIVEN — a realtime trigger re-dispatched to the same worker
        TriggerState firstDispatch = TriggerState
            .of(triggerId, TriggerType.REALTIME, null, 0)
            .nextDispatchEpoch(CLOCK);
        TriggerState realtimeState = firstDispatch
            .nextDispatchEpoch(CLOCK)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-1");
        triggerStateStore.save(realtimeState);
        handler = newTriggerEventHandler(List.of());
        // a worker-loss notice from the first dispatch on the same worker
        TriggerWorkerLost event = new TriggerWorkerLost(triggerId, "worker-1", firstDispatch.getDispatchEpoch());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the current instance keeps its lock
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
        assertThat(updated.get().getWorkerId()).isEqualTo("worker-1");
    }

    @Test
    void shouldExecuteFailedTriggerGivenFlowAndFailedEvaluationWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerEvaluated event = new TriggerEvaluated(
            triggerId, new TriggerEvaluationResult(
                IdUtils.create(),
                State.Type.FAILED,
                null,
                null,
                null,
                null,
                null
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(1);
        assertThat(triggerExecutionPublisher.executions().getFirst().evaluation().stateType()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldNotPublishExecutionGivenNullEvaluationWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerEvaluated event = new TriggerEvaluated(triggerId, null);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        assertThat(triggerExecutionPublisher.executions().size()).isEqualTo(0);
    }

    @Test
    void shouldUnlockTriggerWhenEvaluatedWithoutExecution() {
        // GIVEN — a polling trigger locked at submission whose evaluation matched nothing
        TriggerState pollingState = TriggerState
            .of(triggerId, TriggerType.POLLING, null, 0)
            .locked(CLOCK, true)
            .workerId(CLOCK, "worker-1");
        triggerStateStore.save(pollingState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerEvaluated event = new TriggerEvaluated(triggerId, null);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the lock is released so the trigger is eligible for the next evaluation
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isFalse();
        assertThat(updated.get().getWorkerId()).isNull();
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldKeepTriggerLockedWhenEvaluatedWithExecution() {
        // GIVEN — a polling trigger locked at submission whose evaluation created an execution
        TriggerState pollingState = TriggerState
            .of(triggerId, TriggerType.POLLING, null, 0)
            .locked(CLOCK, true);
        triggerStateStore.save(pollingState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerEvaluated event = new TriggerEvaluated(
            triggerId, new TriggerEvaluationResult(
                IdUtils.create(),
                State.Type.CREATED,
                null,
                null,
                null,
                null,
                null
            )
        );

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN — the lock is held until the created execution terminates
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isLocked()).isTrue();
    }

    @Test
    void shouldBackfillTriggerGivenValidFlowAndTriggerWhenHandled() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        ZonedDateTime backfillStart = ZonedDateTime.now(CLOCK).minusDays(1);
        ZonedDateTime backfillEnd = ZonedDateTime.now(CLOCK).plusDays(1);
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(backfillStart, backfillEnd, null, null));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getBackfill()).isNotNull();
        assertThat(updated.get().getBackfill().getStart()).isEqualTo(backfillStart);
        assertThat(updated.get().getBackfill().getEnd()).isEqualTo(backfillEnd);
        assertThat(updated.get().getNextEvaluationDate()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isAfterOrEqualTo(backfillStart.toInstant());
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldIncludeStartOccurrenceWhenBackfillCreatedOnACronTick() {
        // GIVEN: every-minute cron, backfill start is itself a cron occurrence
        Clock clock = Clock.fixed(Instant.parse("2024-06-15T12:00:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(b -> b.cron("* * * * *").timezone("UTC").build())));
        ZonedDateTime start = ZonedDateTime.parse("2024-06-15T12:00:00Z");
        ZonedDateTime end = ZonedDateTime.parse("2024-06-15T12:05:00Z");
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(start, end, null, null));

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN: first evaluation is AT start, not the next minute
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getBackfill()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(start.toInstant());
        assertThat(updated.get().getBackfill().getCurrentDate()).isEqualTo(start);
    }

    @Test
    void shouldSkipToNextOccurrenceWhenBackfillStartIsNotACronTick() {
        // GIVEN: start sits between minute ticks
        Clock clock = Clock.fixed(Instant.parse("2024-06-15T12:00:30Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(b -> b.cron("* * * * *").timezone("UTC").build())));
        ZonedDateTime start = ZonedDateTime.parse("2024-06-15T12:00:30Z");
        ZonedDateTime end = ZonedDateTime.parse("2024-06-15T12:05:00Z");
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(start, end, null, null));

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN: 12:00 is before start, so first evaluation is 12:01
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getBackfill()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(Instant.parse("2024-06-15T12:01:00Z"));
    }

    @Test
    void shouldKeepBackfillWhenStartEqualsEndOnACronTick() {
        // GIVEN: a single-tick range [12:00, 12:00]
        Clock clock = Clock.fixed(Instant.parse("2024-06-15T12:00:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(b -> b.cron("* * * * *").timezone("UTC").build())));
        ZonedDateTime startAndEnd = ZonedDateTime.parse("2024-06-15T12:00:00Z");
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(startAndEnd, startAndEnd, null, null));

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN: the occurrence at start/end is scheduled, backfill is not cleared
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().getBackfill()).isNotNull();
        assertThat(updated.get().getNextEvaluationDate()).isEqualTo(startAndEnd.toInstant());
    }

    @Test
    void shouldClearBackfillWhenBackfillRangeIsAlreadyComplete() {
        // GIVEN: start == end between cron ticks, so the next tick is after end
        Clock clock = Clock.fixed(Instant.parse("2024-06-15T10:07:00Z"), ZoneOffset.UTC);
        SchedulerClock.setClock(clock);
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow(b -> b.timezone("UTC").build())));
        ZonedDateTime now = ZonedDateTime.now(clock);
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(now, now, null, null));

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        // Backfill is cleared because the next evaluation date is after the backfill end
        assertThat(updated.get().getBackfill()).isNull();
        assertThat(updated.get().getNextEvaluationDate()).isNotNull();
        assertThat(updated.get().getLastEventId()).isEqualTo(event.eventId());
    }

    @Test
    void shouldLogWarningGivenFlowNotFoundWhenBackfillHandled() {
        // GIVEN
        handler = newTriggerEventHandler(List.of());
        triggerStateStore.save(triggerState);
        CreateBackfillTrigger event = new CreateBackfillTrigger(triggerId, new CreateBackfillTrigger.Backfill(ZonedDateTime.now(CLOCK), ZonedDateTime.now(CLOCK), null, null));

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        // no exception expected, handled gracefully
        assertThat(triggerStateStore.findByIdWithoutAcl(triggerId)).isPresent();
    }

    @Test
    void shouldNotUpdateGivenTriggerEventTwice() {
        // GIVEN
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        TriggerUpdated event = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        // WHEN (first)
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        TriggerState updated;

        updated = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(updated.getLastEventId()).isEqualTo(event.eventId());
        Instant updatedAt = updated.getUpdatedAt();
        assertThat(updatedAt).isAfter(triggerState.getUpdatedAt());

        // WHEN (second)
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        updated = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(updated.getLastEventId()).isEqualTo(event.eventId());
        assertThat(updated.getUpdatedAt()).isEqualTo(updatedAt); // not updated
    }

    @Test
    void shouldNotUpdateGivenOldTriggerEvent() {
        // GIVEN
        TriggerUpdated event1 = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());
        TriggerUpdated event2 = new TriggerUpdated(triggerId, Fixtures.defaultFlow().getRevision());

        TriggerState state = triggerState.lastEventId(CLOCK, event2.eventId());
        triggerStateStore.save(state);
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));

        // WHEN (first)
        handler.handle(CLOCK, TEST_VNODE, event1);

        // THEN
        TriggerState updated;

        updated = triggerStateStore.findByIdWithoutAcl(triggerId).orElseThrow();
        assertThat(updated.getLastEventId()).isEqualTo(event2.eventId());
        assertThat(updated.getUpdatedAt()).isEqualTo(state.getUpdatedAt()); // not updated
    }

    @Test
    void shouldDeleteBackfillAndResetNextEvaluationDateWhenDeleteBackfillEventHandled() {
        // GIVEN
        Backfill backfill = Backfill.builder()
            .start(SchedulerClock.now())
            .end(SchedulerClock.now())
            .paused(false)
            .build();
        ZonedDateTime previousNextEvaluationDate = SchedulerClock.now().minusMinutes(1);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(CLOCK, previousNextEvaluationDate).backfill(CLOCK, backfill));
        handler = newTriggerEventHandler(List.of());
        DeleteBackfillTrigger event = new DeleteBackfillTrigger(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).get().extracting(TriggerState::getBackfill).isNull();
        assertThat(updated).get().extracting(TriggerState::getNextEvaluationDate).isEqualTo(previousNextEvaluationDate.toInstant());
        assertThat(updated).get().extracting(TriggerState::getLastEventId).isEqualTo(event.eventId());
    }

    @Test
    void shouldRestoreLiveNextEvaluationDateWhenDeleteBackfillEventHandledAfterPause() {
        // GIVEN
        ZonedDateTime liveNextEvaluationDate = SchedulerClock.now().plusHours(1);
        Backfill backfill = Backfill.builder()
            .start(SchedulerClock.now().minusDays(7))
            .end(SchedulerClock.now().minusDays(6))
            .paused(false)
            .build();
        // the backfill has progressed, so the next evaluation date now points inside the backfill window
        triggerStateStore.save(
            triggerState
                .updateForNextEvaluationDate(CLOCK, liveNextEvaluationDate)
                .backfill(CLOCK, backfill)
                .updateForNextEvaluationDate(CLOCK, backfill.getStart().plusHours(8))
        );
        handler = newTriggerEventHandler(List.of());

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, new SetPauseBackfillTrigger(triggerId, true));
        DeleteBackfillTrigger event = new DeleteBackfillTrigger(triggerId);
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).get().extracting(TriggerState::getBackfill).isNull();
        assertThat(updated).get().extracting(TriggerState::getNextEvaluationDate).isEqualTo(liveNextEvaluationDate.toInstant());
        assertThat(updated).get().extracting(TriggerState::getLastEventId).isEqualTo(event.eventId());
    }

    @Test
    void shouldRejectCreateBackfillWhenBackfillAlreadyRunning() {
        // GIVEN
        ZonedDateTime liveNextEvaluationDate = SchedulerClock.now().plusHours(1);
        Backfill running = Backfill.builder()
            .start(SchedulerClock.now().minusDays(7))
            .end(SchedulerClock.now().minusDays(6))
            .paused(false)
            .build();
        // the running backfill has progressed, so the next evaluation date now points inside its window
        triggerStateStore.save(
            triggerState
                .updateForNextEvaluationDate(CLOCK, liveNextEvaluationDate)
                .backfill(CLOCK, running)
                .updateForNextEvaluationDate(CLOCK, running.getStart().plusHours(8))
        );
        handler = newTriggerEventHandler(List.of(Fixtures.defaultFlow()));
        CreateBackfillTrigger event = new CreateBackfillTrigger(
            triggerId,
            new CreateBackfillTrigger.Backfill(SchedulerClock.now().minusDays(3), SchedulerClock.now().minusDays(2), null, null)
        );

        // WHEN / THEN
        assertThatThrownBy(() -> handler.handle(CLOCK, TEST_VNODE, event))
            .isInstanceOf(ConflictException.class);

        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).get().extracting(s -> s.getBackfill().getPreviousNextExecutionDate()).isEqualTo(liveNextEvaluationDate);
    }

    @Test
    void shouldClearNextEvaluationDateWhenDeleteBackfillEventHandledGivenTriggerNeverEvaluated() {
        // GIVEN
        Backfill backfill = Backfill.builder()
            .start(SchedulerClock.now().minusDays(1))
            .end(SchedulerClock.now())
            .paused(false)
            .build();
        // a trigger backfilled before its first evaluation has no next-evaluation date to restore
        triggerStateStore.save(triggerState.backfill(CLOCK, backfill));
        handler = newTriggerEventHandler(List.of());
        DeleteBackfillTrigger event = new DeleteBackfillTrigger(triggerId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).get().extracting(TriggerState::getBackfill).isNull();
        assertThat(updated).get().extracting(TriggerState::getNextEvaluationDate).isNull();
        assertThat(updated).get().extracting(TriggerState::getLastEventId).isEqualTo(event.eventId());
    }

    // Fixed clock on Wednesday 2024-01-03 at 10:00 in the system default zone.
    // With cron "*/1 * * * *" + DayWeek=SUNDAY condition, the next matching tick is the next
    // Sunday 00:00 in the Schedule's timezone (system default). The exact instant depends on
    // the system zone, so the tests assert on day-of-week rather than a hard-coded instant.
    private static final ZonedDateTime FIXED_WEDNESDAY = LocalDateTime.of(2024, 1, 3, 10, 0)
        .atZone(ZoneId.systemDefault());

    private Clock fixWedClock() {
        Clock fixed = Clock.fixed(FIXED_WEDNESDAY.toInstant(), ZoneId.systemDefault());
        SchedulerClock.setClock(fixed);
        return fixed;
    }

    private void assertMatchesNextSunday(TriggerState state) {
        assertThat(state.getNextEvaluationDate()).isNotNull();
        ZonedDateTime nextZoned = state.getNextEvaluationDate().atZone(ZoneId.systemDefault());
        assertThat(nextZoned.getDayOfWeek())
            .as("nextEvaluationDate should fall on a SUNDAY in the schedule's timezone, but was %s", nextZoned)
            .isEqualTo(DayOfWeek.SUNDAY);
        assertThat(nextZoned).isAfter(FIXED_WEDNESDAY);
    }

    @Test
    void shouldComputeNextEvaluationDateRespectingConditionsWhenTriggerCreated() {
        // GIVEN a brand-new trigger (evaluatedAt=null) with DayWeek=SUNDAY condition, clock on Friday
        Clock clock = fixWedClock();
        handler = newTriggerEventHandler(List.of(Fixtures.flowWithEveryMinuteScheduleOnDayWeek(ZoneId.systemDefault().getId(), DayOfWeek.SUNDAY)));
        TriggerCreated event = new TriggerCreated(triggerId, 0);

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN persisted nextEvaluationDate falls on SUNDAY, not the next raw cron tick
        Optional<TriggerState> saved = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(saved).isPresent();
        assertMatchesNextSunday(saved.get());
    }

    @Test
    void shouldRecomputeNextEvaluationDateRespectingConditionsWhenTriggerUpdated() {
        // GIVEN a trigger evaluated once before the update event fires
        Clock clock = fixWedClock();
        triggerStateStore.save(
            triggerState
                .evaluatedAt(clock, FIXED_WEDNESDAY)
                .updateForNextEvaluationDate(clock, FIXED_WEDNESDAY.plusMinutes(1))
        );
        FlowWithSource flow = Fixtures.flowWithEveryMinuteScheduleOnDayWeek(ZoneId.systemDefault().getId(), DayOfWeek.SUNDAY);
        handler = newTriggerEventHandler(List.of(flow));
        TriggerUpdated event = new TriggerUpdated(triggerId, flow.getRevision());

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertMatchesNextSunday(updated.get());
    }

    @Test
    void shouldRecomputeNextEvaluationDateRespectingConditionsWhenTriggerReset() {
        // GIVEN
        Clock clock = fixWedClock();
        triggerStateStore.save(
            triggerState
                .evaluatedAt(clock, FIXED_WEDNESDAY)
                .updateForNextEvaluationDate(clock, FIXED_WEDNESDAY.plusMinutes(1))
        );
        handler = newTriggerEventHandler(List.of(Fixtures.flowWithEveryMinuteScheduleOnDayWeek(ZoneId.systemDefault().getId(), DayOfWeek.SUNDAY)));
        ResetTrigger event = new ResetTrigger(triggerId);

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertMatchesNextSunday(updated.get());
    }

    @Test
    void shouldRecomputeNextEvaluationDateRespectingConditionsWhenTriggerReEnabled() {
        // GIVEN a trigger evaluated once before being disabled and re-enabled
        Clock clock = fixWedClock();
        triggerStateStore.save(
            triggerState
                .evaluatedAt(clock, FIXED_WEDNESDAY)
                .updateForNextEvaluationDate(clock, FIXED_WEDNESDAY.plusMinutes(1))
                .disabled(clock, true)
        );
        handler = newTriggerEventHandler(List.of(Fixtures.flowWithEveryMinuteScheduleOnDayWeek(ZoneId.systemDefault().getId(), DayOfWeek.SUNDAY)));
        SetDisableTrigger event = new SetDisableTrigger(triggerId, false);

        // WHEN
        handler.handle(clock, TEST_VNODE, event);

        // THEN
        Optional<TriggerState> updated = triggerStateStore.findByIdWithoutAcl(triggerId);
        assertThat(updated).isPresent();
        assertThat(updated.get().isDisabled()).isFalse();
        assertMatchesNextSunday(updated.get());
    }

    @Test
    void shouldEmitSucceededProcessedEventWhenCommandCarriesOperationId() throws QueueException {
        // GIVEN: a stored trigger state and a SetDisableTrigger carrying an operationId
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of());
        String operationId = IdUtils.create();
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true).withOperationId(operationId);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: a SUCCEEDED processed event is emitted on the async operation queue.
        ArgumentCaptor<AsyncOperationProcessedEvent> captor = ArgumentCaptor.forClass(AsyncOperationProcessedEvent.class);
        Mockito.verify(asyncOperationProcessedEventQueue).emit(captor.capture());
        AsyncOperationProcessedEvent emitted = captor.getValue();
        assertThat(emitted.operationId()).isEqualTo(operationId);
        assertThat(emitted.tenantId()).isEqualTo(triggerId.getTenantId());
        assertThat(emitted.itemId()).isEqualTo(event.uid());
        assertThat(emitted.outcome()).isEqualTo(AsyncOperationProcessedEvent.Outcome.SUCCEEDED);
        assertThat(emitted.error()).isNull();
    }

    @Test
    void shouldNotEmitProcessedEventWhenCommandHasNoOperationId() throws QueueException {
        // GIVEN: a stored trigger state and a SetDisableTrigger WITHOUT operationId
        triggerStateStore.save(triggerState);
        handler = newTriggerEventHandler(List.of());
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true);

        // WHEN
        handler.handle(CLOCK, TEST_VNODE, event);

        // THEN: the async operation queue is never touched.
        Mockito.verify(asyncOperationProcessedEventQueue, Mockito.never()).emit(Mockito.any(AsyncOperationProcessedEvent.class));
    }

    @Test
    void shouldEmitFailedProcessedEventWhenHandlerThrows() throws QueueException {
        // GIVEN: a TriggerStateStore that throws on findByIdWithoutAcl to force a RuntimeException inside doHandle
        TriggerStateStore failingStore = Mockito.mock(TriggerStateStore.class);
        Mockito.when(failingStore.findByIdWithoutAcl(Mockito.any())).thenThrow(new RuntimeException("boom"));
        handler = new TriggerEventHandler(
            failingStore,
            new InMemoryFlowMetaStore(TEST_VNODE_COUNT, List.of()),
            triggerExecutionPublisher,
            runContextFactory,
            conditionService,
            new TriggerKillPublisher(executionKilledQueue),
            new AsyncOperationService(asyncOperationProcessedEventQueue),
            Fixtures.passThroughFlowParsingService()
        );
        String operationId = IdUtils.create();
        SetDisableTrigger event = new SetDisableTrigger(triggerId, true).withOperationId(operationId);

        // WHEN / THEN
        assertThatThrownBy(() -> handler.handle(CLOCK, TEST_VNODE, event))
            .isInstanceOf(RuntimeException.class)
            .hasMessage("boom");

        // AND: a FAILED processed event is emitted with the error message.
        ArgumentCaptor<AsyncOperationProcessedEvent> captor = ArgumentCaptor.forClass(AsyncOperationProcessedEvent.class);
        Mockito.verify(asyncOperationProcessedEventQueue).emit(captor.capture());
        AsyncOperationProcessedEvent emitted = captor.getValue();
        assertThat(emitted.operationId()).isEqualTo(operationId);
        assertThat(emitted.itemId()).isEqualTo(event.uid());
        assertThat(emitted.outcome()).isEqualTo(AsyncOperationProcessedEvent.Outcome.FAILED);
        assertThat(emitted.error()).isEqualTo("boom");
    }

    private static FlowWithSource withRevision(FlowWithSource flow, int revision) {
        return flow.toBuilder().revision(revision).build();
    }
}
