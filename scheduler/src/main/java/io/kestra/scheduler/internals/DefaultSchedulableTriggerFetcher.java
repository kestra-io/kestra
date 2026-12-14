package io.kestra.scheduler.internals;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.InvalidTriggerConfigurationException;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.Schedulable;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.scheduler.model.Blocker;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.store.TriggerStateStore;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.Logs;
import io.kestra.scheduler.SchedulableTriggerFetcher;
import io.kestra.scheduler.models.TriggerEvaluationContext;
import io.kestra.scheduler.stores.FlowMetaStore;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
public class DefaultSchedulableTriggerFetcher implements SchedulableTriggerFetcher {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultSchedulableTriggerFetcher.class);

    // Services
    private final RunContextFactory runContextFactory;

    // Stores
    private final TriggerStateStore triggerStateStore;
    private final FlowMetaStore flowMetaStore;
    private final FlowParsingService flowParsingService;

    public DefaultSchedulableTriggerFetcher(RunContextFactory runContextFactory,
        @Named("cached") TriggerStateStore triggerStateStore,
        FlowMetaStore flowMetaStore,
        FlowParsingService flowParsingService) {
        this.runContextFactory = runContextFactory;
        this.triggerStateStore = triggerStateStore;
        this.flowMetaStore = flowMetaStore;
        this.flowParsingService = flowParsingService;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<TriggerEvaluationContext> getSchedulableTriggers(final Clock clock, final ZonedDateTime now, final Set<Integer> assignments) {
        List<TriggerState> triggers = this.triggerStateStore.findTriggersEligibleForScheduling(now, assignments, false);

        return triggers.stream()
            .filter(triggerState -> !triggerState.isDisabled())
            // A paused backfill freezes the trigger's next evaluation date, so the trigger stays eligible on
            // every loop: evaluating it would re-create an execution for the same date about once per second.
            .filter(triggerState -> !triggerState.hasPausedBackfill())
            .map(triggerState ->
            {
                Optional<FlowWithSource> maybeFlowTrigger = flowMetaStore.find(
                    FlowId.of(
                        triggerState.getTenantId(),
                        triggerState.getNamespace(),
                        triggerState.getFlowId(),
                        null
                    )
                );

                // Check whether the Flow still exists
                if (maybeFlowTrigger.isEmpty() || maybeFlowTrigger.get().isDeleted()) {
                    triggerStateStore.delete(triggerState);
                    return null;
                }

                final FlowWithSource rawFlow = maybeFlowTrigger.get();

                final boolean disabledInDefinition = isDisabledInDefinition(rawFlow, triggerState.getTriggerId());
                final boolean reEnabledInDefinition = triggerState.isSourceDisabled() && !disabledInDefinition;

                // The mirror is only refreshed by a trigger event, so correct it here: it is what the search
                // filter and the API report, and a state written before it existed carries the wrong value.
                if (disabledInDefinition != triggerState.isSourceDisabled()) {
                    triggerState = triggerStateStore.save(triggerState.sourceDisabled(clock, disabledInDefinition));
                }

                if (disabledInDefinition) {
                    clearBlock(clock, triggerState);
                    return null;
                }

                final FlowWithSource flow;
                try {
                    flow = TriggerFlowParser.parseForTrigger(flowParsingService, rawFlow, LOG);
                } catch (FlowBlockedException e) {
                    // Skip the flow: it is blocked by governance and must not run.
                    recordBlockedByGovernance(clock, rawFlow, triggerState, e);
                    return null;
                } catch (FlowProcessingException e) {
                    disableUnparseable(clock, triggerState, e);
                    return null;
                }

                // Validate that the trigger still exists and is enabled before processing. This check covers several cases:
                // 1. The overall Flow might be disabled 
                // 2. The specific trigger may have been removed.
                // 3. The trigger itself may have been disabled.
                // 
                // 2. and 3. can occur if the Flow has been updated but the associated TriggerEvent
                // has not yet been processed. In these cases, 
                final String triggerId = triggerState.getTriggerId();
                Optional<AbstractTrigger> maybeTrigger = ListUtils.emptyOnNull(flow.getTriggers()).stream().filter(it -> it.getId().equals(triggerId)).findFirst();
                // Drafts are resolved away by the meta-store (find(revision=null) returns the latest
                // non-draft revision), so no draft check is needed here — a draft never reaches this point.
                if (flow.isDisabled() || maybeTrigger.isEmpty() || maybeTrigger.get().isDisabled()) {
                    // Skip processing this trigger to avoid acting on stale or invalid trigger.
                    // No event tells the scheduler that a flow is enabled again, so remember the skip:
                    // the schedules missed meanwhile are recovered once the trigger is seen enabled.
                    if (maybeTrigger.isPresent() && !triggerState.isSuspended()) {
                        triggerState = triggerStateStore.save(triggerState.suspended(clock, true));
                    }
                    clearBlock(clock, triggerState);
                    return null;
                }

                final AbstractTrigger trigger = maybeTrigger.get();

                RunContext runContext = runContextFactory.of(flow, trigger);
                ConditionContext conditionContext = ConditionContext.builder().flow(flow).runContext(runContext).build();

                try {
                    // The trigger or its flow is enabled again: the stored date still predates every schedule
                    // missed while it was off, whether or not the trigger event was processed yet.
                    if (reEnabledInDefinition || triggerState.isSuspended()) {
                        TriggerState resumed = triggerState.suspended(clock, false);
                        if (trigger instanceof Schedulable) {
                            resumed = TriggerResumer.resume(clock, new TriggerEvaluationContext(flow, trigger, resumed, conditionContext));
                        }
                        resumed = triggerStateStore.save(resumed);
                        if (resumed.getNextEvaluationDate() != null && resumed.getNextEvaluationDate().isAfter(now.toInstant())) {
                            return null;
                        }
                        triggerState = resumed;
                    }

                    if (triggerState.getBlockedBy() != null) {
                        TriggerState unblocked = unblock(clock, flow, triggerState, trigger, conditionContext);
                        if (unblocked.getNextEvaluationDate() != null && unblocked.getNextEvaluationDate().isAfter(now.toInstant())) {
                            return null;
                        }
                        triggerState = unblocked;
                    }

                    if (triggerState.getNextEvaluationDate() == null) {
                        ZonedDateTime nextEvaluationDate = NextEvaluationDate.get(clock, trigger, triggerState.context(), conditionContext);
                        triggerState = triggerState.updateForNextEvaluationDate(clock, nextEvaluationDate);
                    }

                    return new TriggerEvaluationContext(
                        flow,
                        trigger,
                        triggerState,
                        conditionContext.withVariables(Map.of("trigger", Map.of("date", getTriggerDateForConditionContext(clock, now, triggerState, trigger))))
                    );
                } catch (Exception e) {
                    logError(now, conditionContext, flow, trigger, e);
                    if (e instanceof InvalidTriggerConfigurationException) {
                        disableForInvalidConfiguration(clock, triggerState, e);
                    }
                    return null;
                }
            })
            .filter(Objects::nonNull)
            .toList();
    }

    /**
     * Returns the {@code trigger.date} to be injected into the {@link ConditionContext}.
     */
    private static ZonedDateTime getTriggerDateForConditionContext(Clock clock, ZonedDateTime now, TriggerState state, AbstractTrigger trigger) {
        try {
            ZoneId tz = trigger instanceof Schedulable schedulable ? ZoneId.of(schedulable.getTimezone()) : clock.getZone();
            return Optional.ofNullable(state.getNextEvaluationDate())
                .map(instant -> instant.atZone(tz))
                .orElseGet(() -> now.truncatedTo(ChronoUnit.SECONDS));
        } catch (DateTimeException e) {
            throw new InvalidTriggerConfigurationException(
                "The timezone of trigger '%s' is not a valid zone id: %s.".formatted(trigger.getId(), e.getMessage()),
                e
            );
        }
    }

    private void clearBlock(final Clock clock, final TriggerState triggerState) {
        if (triggerState.getBlockedBy() != null) {
            triggerStateStore.save(triggerState.blockedBy(clock, null));
        }
    }

    private static boolean isDisabledInDefinition(final FlowWithSource flow, final String triggerId) {
        return ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(it -> it.getId().equals(triggerId))
            .findFirst()
            .map(AbstractTrigger::isDisabled)
            .orElse(false);
    }

    private void disableUnparseable(final Clock clock, final TriggerState triggerState, final FlowProcessingException e) {
        triggerStateStore.save(triggerState.disabled(clock, true));
        Logs.logTrigger(
            triggerState,
            LOG,
            Level.WARN,
            "Disabled: the flow cannot be parsed on this version ({}). Fix the flow, then enable the trigger again.",
            e.getMessage()
        );
    }

    private void disableForInvalidConfiguration(final Clock clock, final TriggerState triggerState, final Throwable e) {
        triggerStateStore.save(triggerState.disabled(clock, true));
        Logs.logTrigger(
            triggerState,
            LOG,
            Level.WARN,
            "Disabled: the trigger configuration is invalid ({}). Fix the flow, then enable the trigger again.",
            e.getMessage()
        );
    }

    /**
     * Records the block and reports it in the trigger's own logs, only when it changed since the last loop: the
     * trigger stays due while blocked, so it is rejected again on every loop.
     */
    private void recordBlockedByGovernance(final Clock clock, final FlowWithSource flow, final TriggerState triggerState, final FlowBlockedException e) {
        Blocker block = Blocker.from(e);
        if (block.equals(triggerState.getBlockedBy())) {
            return;
        }

        triggerStateStore.save(triggerState.blockedBy(clock, block));
        if (e.getReason() == Blocker.Reason.POLICY_CHECK_FAILED) {
            // The cause stays out of the flow logs, which users can read.
            LOG.warn(
                "Governance policies could not be checked for trigger '{}' of flow '{}.{}' on tenant {}",
                triggerState.getTriggerId(),
                flow.getNamespace(),
                flow.getId(),
                flow.getTenantId(),
                e
            );
        }
        ListUtils.emptyOnNull(flow.getTriggers()).stream()
            .filter(it -> it.getId().equals(triggerState.getTriggerId()))
            .findFirst()
            .ifPresent(trigger ->
                Logs.logExecution(
                    flow,
                    runContextFactory.of(flow, trigger).logger(),
                    Level.WARN,
                    "[trigger: {}] Skipped: {}",
                    trigger.getId(),
                    block.message()
                )
            );
    }

    /**
     * Clears the block and lets a schedule catch up on the dates it missed as its {@code recoverMissedSchedules} says.
     */
    private TriggerState unblock(final Clock clock, final FlowWithSource flow, final TriggerState triggerState, final AbstractTrigger trigger, final ConditionContext conditionContext) {
        TriggerState unblocked = triggerState.blockedBy(clock, null);
        if (trigger instanceof Schedulable) {
            unblocked = TriggerResumer.resume(clock, new TriggerEvaluationContext(flow, trigger, unblocked, conditionContext));
        }
        Logs.logExecution(
            flow,
            conditionContext.getRunContext().logger(),
            Level.INFO,
            "[trigger: {}] No longer blocked by governance, next evaluation on {}",
            trigger.getId(),
            unblocked.getNextEvaluationDate()
        );
        return triggerStateStore.save(unblocked);
    }

    private void logError(final ZonedDateTime now, ConditionContext conditionContext, FlowInterface flow, AbstractTrigger trigger, Throwable e) {
        Logger logger = conditionContext.getRunContext().logger();

        Logs.logExecution(
            flow,
            logger,
            Level.ERROR,
            "[trigger: {}] [date: {}] Evaluate Failed with error '{}'",
            trigger.getId(),
            now.truncatedTo(ChronoUnit.SECONDS),
            e.getMessage(),
            e
        );
    }
}
