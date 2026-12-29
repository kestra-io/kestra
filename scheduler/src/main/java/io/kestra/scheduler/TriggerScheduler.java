package io.kestra.scheduler;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import com.google.common.base.Throwables;

import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.InvalidTriggerConfigurationException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.Label;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.models.triggers.RealtimeTriggerInterface;
import io.kestra.core.models.triggers.RecoverMissedSchedules;
import io.kestra.core.models.triggers.Schedulable;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.models.triggers.WorkerTriggerInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.scheduler.service.TriggerExecutionPublisher;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.Logs;
import io.kestra.core.utils.TruthUtils;
import io.kestra.core.utils.TypeConverter;
import io.kestra.core.vnodes.VNodes;
import io.kestra.scheduler.internals.DefaultSchedulableTriggerFetcher;
import io.kestra.scheduler.internals.NextEvaluationDate;
import io.kestra.scheduler.internals.SchedulableEvaluator;
import io.kestra.scheduler.internals.TriggerFlowParser;
import io.kestra.scheduler.models.TriggerEvaluationContext;
import io.kestra.scheduler.pubsub.TriggerKillPublisher;
import io.kestra.scheduler.pubsub.TriggerWorkerJobPublisher;
import io.kestra.scheduler.stores.FlowMetaStore;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

/**
 * Service responsible for evaluating and scheduling triggers.
 */
@Singleton
public class TriggerScheduler {

    private static final Logger log = LoggerFactory.getLogger(TriggerScheduler.class);

    // Config
    private final SchedulerConfiguration schedulerConfiguration;

    // Services
    private final RunContextFactory runContextFactory;
    private final ConditionService conditionService;
    private final TriggerWorkerJobPublisher triggerWorkerJobPublisher;
    private final TriggerKillPublisher triggerKillPublisher;
    private final SchedulableEvaluator schedulableEvaluator;
    private final TriggerExecutionPublisher triggerExecutionSender;
    private final FlowParsingService flowParsingService;
    private final DefaultSchedulableTriggerFetcher schedulableTriggerFetcher;

    // Stores
    private final TriggerStateStore triggerStateStore;
    private final FlowMetaStore flowMetaStore;

    // Metrics
    private final MetricRegistry metricRegistry;
    private final Counter metricScheduleLoopCounter;
    private final Counter metricEvaluatedTriggerCounter;
    private final Timer metricEvaluationLoopDuration;

    @Inject
    public TriggerScheduler(@Named("cached") TriggerStateStore triggerStateStore,
        FlowMetaStore flowMetaStore,
        MetricRegistry metricRegistry,
        RunContextFactory runContextFactory,
        ConditionService conditionService,
        FlowParsingService flowParsingService,
        SchedulableEvaluator schedulableEvaluator,
        DefaultSchedulableTriggerFetcher schedulableTriggerFetcher,
        TriggerWorkerJobPublisher triggerWorkerJobPublisher,
        TriggerKillPublisher triggerKillPublisher,
        TriggerExecutionPublisher triggerExecutionPublisher,
        SchedulerConfiguration schedulerConfiguration) {
        this.triggerStateStore = triggerStateStore;
        this.flowMetaStore = flowMetaStore;
        this.runContextFactory = runContextFactory;
        this.flowParsingService = flowParsingService;
        this.metricRegistry = metricRegistry;
        this.conditionService = conditionService;
        this.triggerWorkerJobPublisher = triggerWorkerJobPublisher;
        this.triggerKillPublisher = triggerKillPublisher;
        this.schedulableEvaluator = schedulableEvaluator;
        this.triggerExecutionSender = triggerExecutionPublisher;
        this.schedulerConfiguration = schedulerConfiguration;
        this.schedulableTriggerFetcher = schedulableTriggerFetcher;

        // Metrics
        metricScheduleLoopCounter = metricRegistry
            .counter(MetricRegistry.METRIC_SCHEDULER_LOOP_COUNT, MetricRegistry.METRIC_SCHEDULER_LOOP_COUNT_DESCRIPTION);

        metricEvaluatedTriggerCounter = metricRegistry
            .counter(MetricRegistry.METRIC_SCHEDULER_EVALUATE_COUNT, MetricRegistry.METRIC_SCHEDULER_EVALUATE_COUNT_DESCRIPTION);

        metricEvaluationLoopDuration = metricRegistry
            .timer(MetricRegistry.METRIC_SCHEDULER_EVALUATION_LOOP_DURATION, MetricRegistry.METRIC_SCHEDULER_EVALUATION_LOOP_DURATION_DESCRIPTION);
    }

    /**
     * Initializes all triggers for the given set of virtual nodes (vNodes).
     * <p>
     * This method is expected to be invoked by a {@link TriggerSchedulingLoop} on any vNodes assignment changes.
     * </p>
     *
     * @param clock the scheduler's clock, used to obtain the current time reference and perform time-based evaluations.
     * @param scheduledTime the target time for which triggers should be evaluated and potentially scheduled;
     *        represents the scheduler’s current cycle timestamp.
     * @param vNodesAssignments the set of virtual node identifiers whose associated triggers should be initialized.
     */
    public void onStart(final Clock clock, final Instant scheduledTime, final Set<Integer> vNodesAssignments) {
        log.info("Starting trigger scheduling for {} vNodes", vNodesAssignments);
        final long start = System.nanoTime();

        Map<String, TriggerState> triggers = triggerStateStore.findAllForVNodes(vNodesAssignments).stream()
            .collect(Collectors.toMap(TriggerId::uid, Function.identity(), (existing, replacement) ->
            {
                // duplicate keys could only happen in unit-tests
                log.warn("Detected duplicate keys for triggers: {}", TriggerId.of(replacement));
                return existing;
            }));

        parseWorkerTriggers(flowMetaStore.findAllForVNodes(vNodesAssignments).stream(), triggers)
            .forEach(flowAndTrigger ->
            {
                try {
                    initializeTriggerState(clock, triggers, flowAndTrigger.getLeft(), flowAndTrigger.getRight());
                } catch (Exception e) {
                    log.error("Failed to initialize the state of trigger {}.", TriggerId.of(flowAndTrigger.getLeft(), flowAndTrigger.getRight()), e);
                }
            });

        log.debug("Started trigger scheduling in {}ms", Duration.ofNanos(System.nanoTime() - start).toMillis());
    }

    private void initializeTriggerState(final Clock clock, final Map<String, TriggerState> triggers, final FlowWithSource flow, final AbstractTrigger trigger)
        throws InvalidTriggerConfigurationException {
        // Compute trigger vNode
        int vNode = VNodes.computeVNodeFromFlow(flow, schedulerConfiguration.vnodes());

        // Check whether a state already exist for this trigger
        TriggerState triggerState = triggers.get(TriggerId.of(flow, trigger).uid());

        if (triggerState != null && triggerState.getDefinitionHash() == null) {
            // A state written before definitions were recorded adopts the current one, so an upgrade does not restart every realtime trigger.
            triggerState = triggerState.definitionHash(clock, trigger);
            triggerStateStore.save(triggerState);
        }

        if (triggerState == null) {
            RunContext runContext = runContextFactory.of(flow, trigger);
            ConditionContext conditionContext = conditionService.conditionContext(runContext, flow, null);
            TriggerState newTriggerState = TriggerState.of(flow, trigger, vNode);
            try {
                if (trigger instanceof Schedulable schedulableTrigger) {
                    ZonedDateTime nextEvaluationDate = schedulableTrigger.nextEvaluationDate(conditionContext, Optional.empty());
                    // schedule are evaluated at the next cron schedule
                    newTriggerState = newTriggerState.updateForNextEvaluationDate(clock, nextEvaluationDate);
                } else if (trigger instanceof WorkerTriggerInterface) {
                    // worker triggers are evaluated immediately
                    newTriggerState = newTriggerState.updateForNextEvaluationDate(clock, ZonedDateTime.now(clock));
                }

                triggerStateStore.save(newTriggerState);
                Logs.logTrigger(newTriggerState, log, Level.INFO, "New state initialized");
            } catch (InvalidTriggerConfigurationException e) {
                logError(clock, conditionContext, flow, trigger.getId(), e);
                disableInvalidTrigger(clock, newTriggerState, conditionContext.getRunContext().logger(), e);
            } catch (Exception e) {
                logError(clock, conditionContext, flow, trigger.getId(), e);
            }
        } else {
            boolean definitionChanged = triggerState.hasDefinitionChanged(trigger);
            if (definitionChanged) {
                triggerState = applyDefinition(clock, flow, trigger, triggerState);
                if (!(trigger instanceof Schedulable)) {
                    triggerState = withNextEvaluationDate(clock, flow, trigger, triggerState);
                }
                triggerStateStore.save(triggerState);
            }
            // A running backfill is left untouched: recomputing the next evaluation date would drop its remaining range.
            if (!(trigger instanceof Schedulable schedulableTrigger) || triggerState.getBackfill() != null) {
                return;
            }
            RunContext runContext = runContextFactory.of(flow, trigger);

            ConditionContext conditionContext = conditionService.conditionContext(runContext, flow, null);
            RecoverMissedSchedules recoverMissedSchedules = Optional.ofNullable(schedulableTrigger.getRecoverMissedSchedules())
                .orElseGet(() -> schedulableTrigger.defaultRecoverMissedSchedules(runContext));
            try {
                TriggerState currentTriggerState = triggerState;
                switch (recoverMissedSchedules) {
                    case LAST -> {
                        Optional<ZonedDateTime> previousDate = schedulableTrigger.previousEvaluationDate(conditionContext);
                        Instant lastKnownDate = Optional.ofNullable(currentTriggerState.getEvaluatedAt())
                            .orElse(currentTriggerState.getNextEvaluationDate());
                        if (previousDate.isPresent() && lastKnownDate != null && previousDate.get().toInstant().isAfter(lastKnownDate)) {
                            currentTriggerState = currentTriggerState.updateForNextEvaluationDate(clock, previousDate.get());
                            triggerStateStore.save(currentTriggerState);
                        } else if (definitionChanged) {
                            recomputeFromLastEvaluation(clock, trigger, currentTriggerState, conditionContext);
                        }
                    }
                    case NONE -> {
                        // Skip missed slots by starting from now (null triggerContext causes
                        // NextEvaluationDate.get to seed date=now), which also lets Schedule
                        // apply trigger conditions (e.g. DayWeek) to the next computed tick.
                        ZonedDateTime nextEvaluationDate = NextEvaluationDate.get(clock, trigger, null, conditionContext);
                        if (!Objects.equals(currentTriggerState.getNextEvaluationDate(), nextEvaluationDate.toInstant())) {
                            currentTriggerState = currentTriggerState.updateForNextEvaluationDate(clock, nextEvaluationDate);
                            triggerStateStore.save(currentTriggerState);
                        }
                    }
                    case ALL -> {
                        // the stored date was computed from another definition, and nothing else corrects it
                        if (definitionChanged) {
                            recomputeFromLastEvaluation(clock, trigger, currentTriggerState, conditionContext);
                        }
                    }
                }
            } catch (InvalidTriggerConfigurationException e) {
                logError(clock, conditionContext, flow, trigger.getId(), e);
                disableInvalidTrigger(clock, triggerState, conditionContext.getRunContext().logger(), e);
            } catch (Exception e) {
                logError(clock, conditionContext, flow, trigger.getId(), e);
            }
        }
    }

    private void recomputeFromLastEvaluation(final Clock clock, final AbstractTrigger trigger, final TriggerState triggerState, final ConditionContext conditionContext)
        throws InvalidTriggerConfigurationException {
        ZonedDateTime nextEvaluationDate = NextEvaluationDate.get(clock, trigger, triggerState.context(), conditionContext);
        triggerStateStore.save(triggerState.updateForNextEvaluationDate(clock, nextEvaluationDate));
    }

    /**
     * Applies the governed definition to the triggers of the flows matching {@code inScope}, for the given set of
     * virtual nodes (vNodes), when their state was computed from another definition.
     * <p>
     * This method is expected to be invoked by a {@link TriggerSchedulingLoop} once the governance of those flows
     * changed. A state with no recorded definition is updated, since its definition cannot be compared.
     * </p>
     */
    public void onGovernanceChanged(final Clock clock, final Set<Integer> vNodesAssignments, final Predicate<FlowId> inScope) {
        Map<String, TriggerState> states = triggerStateStore.findAllForVNodes(vNodesAssignments).stream()
            .collect(Collectors.toMap(TriggerId::uid, Function.identity(), (existing, replacement) -> existing));

        parseWorkerTriggers(flowMetaStore.findAllForVNodes(vNodesAssignments).stream().filter(inScope), states)
            .forEach(flowAndTrigger ->
            {
                FlowWithSource flow = flowAndTrigger.getLeft();
                AbstractTrigger trigger = flowAndTrigger.getRight();
                TriggerState state = states.get(TriggerId.of(flow, trigger).uid());
                if (state == null || state.isDefinedBy(trigger)) {
                    return;
                }
                try {
                    // Written directly rather than as an event: a locally created event id would be newer than every event still in flight, which would then be skipped.
                    triggerStateStore.save(withNextEvaluationDate(clock, flow, trigger, applyDefinition(clock, flow, trigger, state)));
                } catch (Exception e) {
                    log.error("Failed to apply the governed definition of trigger {}.", TriggerId.of(flow, trigger), e);
                }
            });
    }

    private TriggerState applyDefinition(final Clock clock, final FlowWithSource flow, final AbstractTrigger trigger, final TriggerState state) {
        // A running realtime instance keeps the definition it was dispatched with until it is killed.
        triggerKillPublisher.maySendExecutionKilled(state);
        // sourceDisabled mirrors the authored flag, which only a flow save changes.
        return state
            .update(clock, trigger, flow.getRevision())
            .sourceDisabled(clock, state.isSourceDisabled());
    }

    private TriggerState withNextEvaluationDate(final Clock clock, final FlowWithSource flow, final AbstractTrigger trigger, final TriggerState state)
        throws InvalidTriggerConfigurationException {
        // A running backfill is left untouched: its pending date is the current backfill slot, which recomputing would skip.
        if (!TriggerType.isEvaluatedByScheduler(state.getType()) || state.getBackfill() != null) {
            return state;
        }
        ConditionContext conditionContext = conditionService.conditionContext(runContextFactory.of(flow, trigger), flow, null);
        return state.updateForNextEvaluationDate(clock, NextEvaluationDate.get(clock, trigger, state.context(), conditionContext));
    }

    /**
     * Parses the flows with their governance applied and returns their worker triggers; a blocked flow is left out,
     * after its running realtime triggers are stopped.
     */
    private Stream<Pair<FlowWithSource, AbstractTrigger>> parseWorkerTriggers(final Stream<FlowWithSource> flows, final Map<String, TriggerState> states) {
        return flows
            .map(flow -> parseOrStopBlocked(flow, states))
            .filter(Objects::nonNull)
            .filter(flow -> flow.getTriggers() != null && !flow.getTriggers().isEmpty())
            .flatMap(
                flow -> flow.getTriggers().stream()
                    .filter(trigger -> trigger instanceof WorkerTriggerInterface)
                    .map(trigger -> Pair.of(flow, trigger))
            )
            .distinct();
    }

    /**
     * Evaluates and schedules all triggers that are due to be executed at or before the specified {@code scheduledTime}
     * for the given set of virtual nodes (vNodes).
     * <p>
     * This method is expected to be invoked periodically by a {@link TriggerSchedulingLoop} to ensure that all time-based
     * triggers are processed in a timely manner.
     * </p>
     *
     * @param clock the scheduler's clock, used to obtain the current time reference and perform time-based evaluations.
     * @param scheduledTime the target time for which triggers should be evaluated and potentially scheduled;
     *        represents the scheduler’s current cycle timestamp.
     * @param vNodesAssignments the set of virtual node identifiers whose associated triggers should be evaluated.
     * @return the number of triggers evaluated.
     */
    public int onSchedule(final Clock clock, final Instant scheduledTime, final Set<Integer> vNodesAssignments) {
        metricScheduleLoopCounter.increment();
        long startNanos = System.nanoTime();

        ZonedDateTime zoneScheduleTime = ZonedDateTime.ofInstant(scheduledTime, clock.getZone());

        // Get schedulable triggers
        List<TriggerEvaluationContext> schedulableTriggers = schedulableTriggerFetcher.getSchedulableTriggers(clock, zoneScheduleTime, vNodesAssignments);

        if (log.isTraceEnabled()) {
            log.trace("Found {} schedulable triggers at {}", schedulableTriggers.size(), scheduledTime);
        }

        metricEvaluatedTriggerCounter.increment(schedulableTriggers.size());

        // Process Triggers
        schedulableTriggers.forEach(triggerEvaluationContext -> evaluate(clock, zoneScheduleTime, triggerEvaluationContext));

        // Record metrics
        metricEvaluationLoopDuration.record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);

        return schedulableTriggers.size();
    }

    /**
     * Parses a flow for its triggers, or returns {@code null} when governance blocks it, after reporting the block
     * and stopping its running realtime triggers.
     */
    private FlowWithSource parseOrStopBlocked(final FlowWithSource flow, final Map<String, TriggerState> states) {
        try {
            return TriggerFlowParser.parseForTrigger(flowParsingService, flow, log);
        } catch (FlowBlockedException e) {
            log.warn(
                "Flow on tenant {}, namespace '{}', flow '{}' is blocked by governance, skipping its triggers: {}",
                flow.getTenantId(),
                flow.getNamespace(),
                flow.getId(),
                e.getMessage()
            );
            logBlockedByGovernance(flow, e);
            killRunningRealtimeTriggers(flow, states);
            return null;
        } catch (FlowProcessingException e) {
            return null;
        }
    }

    private void killRunningRealtimeTriggers(final FlowWithSource flow, final Map<String, TriggerState> states) {
        // A running realtime trigger is never due, so the fetcher never rejects it once its flow is blocked.
        ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .map(trigger -> states.get(TriggerId.of(flow, trigger).uid()))
            .filter(state -> state != null && state.isLocked())
            .forEach(triggerKillPublisher::maySendExecutionKilled);
    }

    /**
     * Reports a governance block in the logs of every trigger the blocked flow declares. No trigger state is
     * initialized for such a flow, so this is the only report those triggers ever get.
     */
    private void logBlockedByGovernance(final FlowWithSource flow, final FlowBlockedException e) {
        ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(Predicate.not(AbstractTrigger::isDisabled))
            .forEach(trigger ->
                Logs.logExecution(
                    flow,
                    runContextFactory.of(flow, trigger).logger(),
                    Level.WARN,
                    "[trigger: {}] Skipped: {}",
                    trigger.getId(),
                    e.getMessage()
                )
            );
    }

    /**
     * Evaluates the given trigger context.
     *
     * @param clock the scheduler's clock.
     * @param scheduledTime the scheduler’s current cycle timestamp.
     * @param context the {@link TriggerEvaluationContext}.
     */
    private void evaluate(Clock clock, ZonedDateTime scheduledTime, TriggerEvaluationContext context) {

        final AbstractTrigger trigger = context.trigger();
        final Logger logger = context.conditionContext().getRunContext().logger();

        TriggerState triggerState = context.triggerState();

        try {
            triggerState = triggerState.evaluatedAt(clock, triggerState.getNextEvaluationDate());

            if (!TruthUtils.isTruthy(context.conditionContext().getRunContext().render(trigger.getWhen(), context.conditionContext().getVariables()))) {
                updateNextEvaluationDateAndGetOnSuccess(clock, triggerState, context).ifPresent(triggerStateStore::save);
                return;
            }

            switch (trigger) {
                case Schedulable schedulableTrigger ->
                    processSchedulableTrigger(clock, scheduledTime, context, triggerState, schedulableTrigger);
                case PollingTriggerInterface pollingTrigger ->
                    processPollingTrigger(clock, triggerState, context, pollingTrigger);
                case RealtimeTriggerInterface realtimeTrigger ->
                    processWorkerTrigger(clock, triggerState, context, realtimeTrigger);
                default -> {
                    logger.error("Unable to evaluate trigger '{}'. Cause: Unsupported type '{}'", trigger.getId(), trigger.getClass().getName());
                }
            }
        } catch (Exception e) {
            logger.error("Unable to evaluate trigger '{}'", trigger.getId(), e);

            if (e instanceof InvalidTriggerConfigurationException) {
                disableInvalidTrigger(clock, triggerState, logger, e);
                return;
            }

            ZonedDateTime failedDate = triggerState.context().getDate();
            ZonedDateTime recoveredNextEvaluationDate;
            try {
                recoveredNextEvaluationDate = NextEvaluationDate.get(clock, trigger, triggerState.context(), context.conditionContext());
            } catch (RuntimeException invalid) {
                disableInvalidTrigger(clock, triggerState, logger, invalid);
                return;
            }

            // Save the final trigger state
            triggerState = triggerState
                .updateForNextEvaluationDate(clock, recoveredNextEvaluationDate)
                .updateOnExecutionTerminated(clock, State.Type.FAILED)
                .locked(clock, false);
            triggerStateStore.save(triggerState);

            // Send the FAILED execution
            boolean scheduled = trigger instanceof Schedulable && failedDate != null;
            TriggerEvaluationResult failed = new TriggerEvaluationResult(
                IdUtils.create(),
                State.Type.FAILED,
                scheduled ? ExecutionTrigger.of(trigger, Map.of("date", failedDate)) : null,
                null,
                context.flow().getRevision(),
                scheduled ? failedDate.toInstant() : scheduledTime.toInstant(),
                null
            );

            triggerExecutionSender.send(triggerState, failed);
        }
    }

    private void disableInvalidTrigger(Clock clock, TriggerState triggerState, Logger logger, Throwable cause) {
        triggerStateStore.save(triggerState.disabled(clock, true).locked(clock, false));
        Logs.logTrigger(
            triggerState,
            logger,
            Level.WARN,
            "Disabled: the trigger configuration is invalid ({}). Fix the flow, then enable the trigger again.",
            cause.getMessage()
        );
    }

    private void processSchedulableTrigger(Clock clock, ZonedDateTime scheduleTime, TriggerEvaluationContext triggerEvaluationContext, TriggerState triggerState, Schedulable trigger) {
        // Compute and update next evaluation date
        TriggerContext triggerContext = triggerState.context();
        ZonedDateTime nextEvaluationDate = trigger.nextEvaluationDate(triggerEvaluationContext.conditionContext(), Optional.of(triggerContext));
        triggerState = triggerState.updateForNextEvaluationDate(clock, nextEvaluationDate);

        // Evaluate Schedulable
        Optional<TriggerEvaluationResult> evaluationResult = schedulableEvaluator.evaluate(trigger, triggerContext, triggerEvaluationContext.conditionContext());
        if (evaluationResult.isPresent()) {
            log(clock, triggerContext, evaluationResult.get(), triggerEvaluationContext.flow().getLabels());
            boolean allowConcurrent = ((AbstractTrigger) trigger).isAllowConcurrent();
            triggerState = triggerState
                .updateOnExecutionCreated(clock, evaluationResult.get().stateType())
                .locked(clock, !allowConcurrent)
                .executionId(clock, allowConcurrent ? null : evaluationResult.get().executionId());
        }
        // Save the final trigger state
        triggerStateStore.save(triggerState);

        // May send a new execution - if Schedulable trigger or on error
        evaluationResult.ifPresent(res ->
            triggerExecutionSender.send(triggerContext, res.withScheduleDate(scheduleTime.toInstant()))
        );
    }

    private void processPollingTrigger(Clock clock, TriggerState triggerState, TriggerEvaluationContext triggerEvaluationContext, PollingTriggerInterface trigger) {
        if (trigger.getInterval() == null) {
            Logs.logTrigger(
                triggerState,
                triggerEvaluationContext.conditionContext().getRunContext().logger(),
                Level.ERROR,
                "Trigger must have a non-empty 'interval' configuration."
            );
            return;
        }
        processWorkerTrigger(clock, triggerState, triggerEvaluationContext, trigger);
    }

    private void processWorkerTrigger(Clock clock, TriggerState triggerState, TriggerEvaluationContext triggerEvaluationContext, WorkerTriggerInterface trigger) {
        final boolean mustBeLocked = trigger instanceof RealtimeTriggerInterface || !((AbstractTrigger) trigger).isAllowConcurrent();
        updateNextEvaluationDateAndGetOnSuccess(clock, triggerState, triggerEvaluationContext).ifPresent(state ->
        {
            try {
                TriggerState dispatched = state.nextDispatchEpoch(clock);
                if (this.triggerWorkerJobPublisher.send(dispatched, triggerEvaluationContext.trigger(), triggerEvaluationContext.flow(), triggerEvaluationContext.conditionContext())) {
                    triggerStateStore.save(
                        dispatched
                            .lastTriggeredDate(clock)
                            .locked(clock, mustBeLocked)
                    );
                } else {
                    // When the job was not dispatched, save without taking the lock so the
                    // trigger is retried at its next evaluation date.
                    triggerStateStore.save(state);
                }
            } catch (Exception e) {
                Logs.logTrigger(
                    triggerState,
                    triggerEvaluationContext.conditionContext().getRunContext().logger(),
                    Level.ERROR,
                    "Unable to send worker trigger to worker",
                    e
                );
            }
        });
    }

    private Optional<TriggerState> updateNextEvaluationDateAndGetOnSuccess(Clock clock, TriggerState currentTriggerState, TriggerEvaluationContext lastTriggerEvaluationContext) {
        Logger logger = lastTriggerEvaluationContext.conditionContext().getRunContext().logger();
        try {
            // Use currentTriggerState.context() — the caller has already set evaluatedAt=nextEvaluationDate on it.
            // lastTriggerEvaluationContext.triggerState() is frozen at fetch time and can still carry a null
            // evaluatedAt (first evaluation after creation), which would make Schedule skip the conditions branch.
            ZonedDateTime nextEvaluationDate = NextEvaluationDate
                .get(clock, lastTriggerEvaluationContext.trigger(), currentTriggerState.context(), lastTriggerEvaluationContext.conditionContext());
            return Optional.of(currentTriggerState.updateForNextEvaluationDate(clock, nextEvaluationDate));
        } catch (Exception e) {
            if (e instanceof InvalidTriggerConfigurationException) {
                disableInvalidTrigger(clock, currentTriggerState, logger, e);
            }
            Logs.logTrigger(
                lastTriggerEvaluationContext.triggerState(),
                logger,
                Level.WARN,
                "[date: {}] Evaluation failed. Cause: '{}'",
                lastTriggerEvaluationContext.triggerState().getEvaluatedAt(),
                e.getMessage(),
                e
            );
            if (logger.isTraceEnabled()) {
                logger.trace(Throwables.getStackTraceAsString(e));
            }
        }
        return Optional.empty();
    }

    private void log(Clock clock, TriggerContext triggerContext, TriggerEvaluationResult evaluationResult, List<Label> flowLabels) {
        metricRegistry
            .counter(
                MetricRegistry.METRIC_SCHEDULER_TRIGGER_COUNT, MetricRegistry.METRIC_SCHEDULER_TRIGGER_COUNT_DESCRIPTION, metricRegistry.tags(evaluationResult, triggerContext, flowLabels)
            )
            .increment();

        ZonedDateTime now = ZonedDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);

        if (
            evaluationResult.trigger() != null &&
                evaluationResult.trigger().getVariables() != null &&
                evaluationResult.trigger().getVariables().containsKey("next")
        ) {
            Object nextVariable = evaluationResult.trigger().getVariables().get("next");

            ZonedDateTime next = TypeConverter.toZonedDateTime(nextVariable);

            // Exclude backfills
            // FIXME : "late" are not excluded and can increase delay value (false positive)
            if (next != null && now.isBefore(next)) {
                metricRegistry
                    .timer(
                        MetricRegistry.METRIC_SCHEDULER_TRIGGER_DELAY_DURATION, MetricRegistry.METRIC_SCHEDULER_TRIGGER_DELAY_DURATION_DESCRIPTION,
                        metricRegistry.tags(evaluationResult, triggerContext, flowLabels)
                    )
                    .record(Duration.between(triggerContext.getDate(), now));
            }
        }

        Logs.logTrigger(
            triggerContext,
            Level.INFO,
            "Scheduled execution {} at '{}' started at '{}'",
            evaluationResult.executionId(),
            triggerContext.getDate(),
            now
        );
    }

    private void logError(Clock clock, ConditionContext conditionContext, FlowId flow, String triggerId, Throwable e) {
        Logger logger = conditionContext.getRunContext().logger();

        Logs.logExecution(
            flow,
            logger,
            Level.ERROR,
            "[trigger: {}] [date: {}] Evaluate Failed with error '{}'",
            triggerId,
            clock,
            e.getMessage(),
            e
        );
    }

}
