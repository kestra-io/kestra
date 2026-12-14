package io.kestra.core.scheduler.model;

import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.events.EventId;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.Backfill;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.scheduler.SchedulerClock;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * Immutable class representing the state of a trigger.
 */
@Getter
@EqualsAndHashCode
@AllArgsConstructor
@Builder
public final class TriggerState implements TriggerId {
    private final String tenantId;
    private final String namespace;
    private final String flowId;
    private final String triggerId;
    private final Instant updatedAt;
    private final Instant evaluatedAt;
    private final Instant nextEvaluationDate;
    private final Backfill backfill;
    private final List<State.Type> stopAfter;
    private final boolean disabled;
    private final boolean sourceDisabled;
    // whether the scheduler last skipped this trigger because its flow, or the trigger once governed, is disabled.
    private final boolean suspended;
    private final int vnode;
    private final boolean locked;
    private final String workerId;
    private final TriggerType type;
    // the last-event id that mutate this state.
    private final EventId lastEventId;
    private final Instant lastTriggeredDate;
    private final String executionId;
    private final long dispatchEpoch;
    private final Blocker blockedBy;
    // the flow revision the trigger definition was last applied from, null for a state written before it existed.
    private final Integer flowRevision;
    // a hash of the governed trigger definition the state was last computed from, null for a state written before it existed.
    private final String definitionHash;

    @JsonProperty
    public Long getNextEvaluationEpoch() {
        return Optional.ofNullable(nextEvaluationDate)
            .map(Instant::toEpochMilli)
            .orElse(null);
    }

    public TriggerContext context() {
        return TriggerContext.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .flowId(flowId)
            .triggerId(triggerId)
            .date(toZonedDateTime(evaluatedAt))
            .nextExecutionDate(toZonedDateTime(nextEvaluationDate))
            .backfill(backfill)
            .stopAfter(stopAfter)
            .disabled(disabled)
            .build();
    }

    /**
     * Factory method for constructing a new {@link TriggerState}.
     *
     * @return a new {@link TriggerState}
     */
    public static TriggerState of(FlowId flowId, AbstractTrigger trigger, Integer vnode) {
        return of(TriggerId.of(flowId, trigger), trigger, vnode).update(null).flowRevision(flowId.getRevision()).build();
    }

    /**
     * Factory method for constructing a new {@link TriggerState} from a trigger definition.
     *
     * @return a new {@link TriggerState}
     */
    public static TriggerState of(TriggerId id, AbstractTrigger trigger, Integer vnode) {
        return of(id, TriggerType.from(trigger), trigger.getStopAfter(), trigger.isDisabled(), vnode, TriggerDefinitions.hash(trigger));
    }

    /**
     * Factory method for constructing a new {@link TriggerState}.
     *
     * @return a new {@link TriggerState}
     */
    public static TriggerState of(TriggerId id, TriggerType type, List<State.Type> stopAfter, Integer vnode) {
        return of(id, type, stopAfter, false, vnode, null);
    }

    private static TriggerState of(TriggerId id, TriggerType type, List<State.Type> stopAfter, boolean sourceDisabled, Integer vnode, String definitionHash) {
        return new TriggerState(
            id.getTenantId(),
            id.getNamespace(),
            id.getFlowId(),
            id.getTriggerId(),
            Instant.now(),
            null,
            null,
            null,
            stopAfter,
            false,
            sourceDisabled,
            false,
            vnode,
            false,
            null,
            type,
            null,
            null,
            null,
            0L,
            null,
            null,
            definitionHash
        );
    }

    /**
     * Updates this trigger state based on the trigger.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState update(Clock clock, AbstractTrigger trigger, int flowRevision) {
        return update(clock)
            .stopAfter(trigger.getStopAfter())
            .sourceDisabled(trigger.isDisabled())
            // A type written by a newer version is kept, so that saving the update is refused rather than replacing it.
            .type(TriggerType.UNKNOWN == type ? TriggerType.UNKNOWN : TriggerType.from(trigger))
            .flowRevision(flowRevision)
            .definitionHash(TriggerDefinitions.hash(trigger))
            .build();
    }

    /**
     * Records the given trigger as the definition this state was computed from, leaving the state itself unchanged.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState definitionHash(final Clock clock, final AbstractTrigger trigger) {
        return update(clock).definitionHash(TriggerDefinitions.hash(trigger)).build();
    }

    /**
     * Checks whether this state was computed from a definition other than the given trigger. A state with no
     * recorded definition is never reported as changed.
     */
    public boolean hasDefinitionChanged(final AbstractTrigger trigger) {
        return definitionHash != null && !definitionHash.equals(TriggerDefinitions.hash(trigger));
    }

    /**
     * Checks whether this state is known to be computed from the given trigger. A state with no recorded definition
     * is not, since its definition cannot be compared.
     */
    public boolean isDefinedBy(final AbstractTrigger trigger) {
        return definitionHash != null && definitionHash.equals(TriggerDefinitions.hash(trigger));
    }

    public TriggerState flowRevision(final Clock clock, final int flowRevision) {
        return update(clock).flowRevision(flowRevision).build();
    }

    /**
     * Checks whether the trigger definition of this state was applied from a flow revision newer than the given one,
     * so that an event computed from that revision is stale. A state with no known revision is never newer.
     */
    public boolean isAppliedFromRevisionNewerThan(final int revision) {
        return flowRevision != null && flowRevision > revision;
    }

    /**
     * Updates the vNode of this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState vNode(final Clock clock, final int vnode) {
        return update(clock).vnode(vnode).build();
    }

    /**
     * Updates this trigger state with the given {@literal evaluatedAt}.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState evaluatedAt(final Clock clock, final ZonedDateTime evaluatedAt) {
        return evaluatedAt(clock, evaluatedAt.toInstant());
    }

    /**
     * Updates this trigger state with the given {@literal evaluatedAt}.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState evaluatedAt(final Clock clock, final Instant evaluatedAt) {
        return update(clock).evaluatedAt(evaluatedAt).build();
    }

    /**
     * Disabled this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState disabled(final Clock clock, boolean disabled) {
        return update(clock).disabled(disabled).blockedBy(null).build();
    }

    /**
     * Updates the definition mirror of this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState sourceDisabled(final Clock clock, boolean sourceDisabled) {
        return update(clock).sourceDisabled(sourceDisabled).build();
    }

    /**
     * Records whether the scheduler skips this trigger because its flow, or the trigger once governed, is disabled.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState suspended(final Clock clock, boolean suspended) {
        return update(clock).suspended(suspended).build();
    }

    /**
     * Records what blocks this trigger's flow, or clears it with {@code null}.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState blockedBy(final Clock clock, Blocker blocker) {
        return update(clock).blockedBy(blocker).build();
    }

    /**
     * Attaches a worker-id to this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState workerId(final Clock clock, String workerId) {
        return update(clock).workerId(workerId).build();
    }

    /**
     * Records the id of the execution currently holding this trigger's lock.
     * <p>
     * Set only for non-concurrent triggers (allowConcurrent=false); pass {@code null} to clear.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState executionId(final Clock clock, String executionId) {
        return update(clock).executionId(executionId).build();
    }

    /**
     * Locks this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState locked(final Clock clock, boolean locked) {
        return update(clock).locked(locked).build();
    }

    /**
     * Updates this trigger state for the given {@code nextEvaluationDate}.
     *
     * @param clock the scheduler clock.
     * @param nextEvaluationDate the next evaluation date.
     * @return a new {@link TriggerState}
     */
    public TriggerState updateForNextEvaluationDate(final Clock clock, final ZonedDateTime nextEvaluationDate) {
        return updateForNextEvaluationDate(clock, nextEvaluationDate.toInstant());
    }

    /**
     * Updates this trigger state for the given {@code nextEvaluationDate}.
     *
     * @param clock the scheduler clock.
     * @param nextEvaluationDate the next evaluation date.
     * @return a new {@link TriggerState}
     */
    public TriggerState updateForNextEvaluationDate(final Clock clock, final Instant nextEvaluationDate) {
        return update(clock)
            .nextEvaluationDate(nextEvaluationDate)
            .backfill(getBackFillForNextEvaluationDate(nextEvaluationDate))
            .build();
    }

    /**
     * Updates this trigger state for the given {@link Backfill}.
     *
     * @param clock the scheduler clock.
     * @param backfill the backfill.
     * @return a new {@link TriggerState}
     */
    public TriggerState backfill(final Clock clock, Backfill backfill) {
        if (backfill != null) {
            backfill = backfill
                .toBuilder()
                .end(backfill.getEnd() != null ? backfill.getEnd() : ZonedDateTime.now(clock))
                // Exclusive nextExecution(start) skips a cron tick that falls on start.
                // Seed just before start so the first evaluation is at-or-after start.
                .currentDate(backfill.getCurrentDate() != null ? backfill.getCurrentDate() : backfill.getStart().minusNanos(1))
                // captured once, on backfill creation: pausing re-enters this method while
                // nextEvaluationDate points inside the backfill window.
                .previousNextExecutionDate(backfill.getPreviousNextExecutionDate() != null ? backfill.getPreviousNextExecutionDate() : toZonedDateTime(nextEvaluationDate))
                .build();
        }
        return update(clock).backfill(backfill).build();
    }

    /**
     * Updates this trigger state when an execution is created.
     *
     * @param clock the scheduler clock.
     * @param stateType the execution state type.
     * @return a new {@link TriggerState}
     */
    public TriggerState updateOnExecutionCreated(final Clock clock, final State.Type stateType) {
        boolean disabled = isDisabled() || (getStopAfter() != null && getStopAfter().contains(stateType));
        return update(clock)
            .disabled(disabled)
            .lastTriggeredDate(clock.instant())
            .build();
    }

    /**
     * Updates this trigger state when an execution terminates.
     * <p>
     * Unlike {@link #updateOnExecutionCreated}, this does not set {@code lastTriggeredDate}
     * since the trigger was already marked as triggered when the execution was created.
     *
     * @param clock the scheduler clock.
     * @param state the terminal execution state.
     * @return a new {@link TriggerState}
     */
    public TriggerState updateOnExecutionTerminated(final Clock clock, final State.Type state) {
        // switch disabled automatically if the executionEndState is one of the stopAfter states
        boolean disabled = isDisabled() || (getStopAfter() != null && getStopAfter().contains(state));

        return update(clock)
            .disabled(disabled)
            .executionId(null)
            .workerId(null)
            .build();
    }

    /**
     * Resets this trigger state.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState reset(Clock clock) {
        return update(clock)
            .nextEvaluationDate(null)
            .locked(false)
            .workerId(null)
            .executionId(null)
            .blockedBy(null)
            .build();
    }

    /**
     * Sets the tenant of this trigger state.
     *
     * @return a new {@link TriggerState}
     */
    public TriggerState tenantId(String tenantId) {
        return update(null)
            .tenantId(tenantId)
            .build();
    }

    /**
     * Updates this trigger state with the given last triggered date.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState lastTriggeredDate(final Clock clock) {
        return update(clock).lastTriggeredDate(clock.instant()).build();
    }

    /**
     * Sets the last event id of this trigger state.
     *
     * @return a new {@link TriggerState}
     */
    public TriggerState lastEventId(Clock clock, EventId eventId) {
        return update(clock)
            .lastEventId(eventId)
            .build();
    }

    /**
     * Bumps the dispatch generation, marking a new dispatch to a worker.
     * <p>
     * The epoch is the dispatch time in milliseconds, kept strictly increasing, rather than a counter: a deleted
     * then re-created trigger starts from a new state, and a counter would reissue epochs its previous instance
     * already used.
     *
     * @param clock the scheduler clock.
     * @return a new {@link TriggerState}
     */
    public TriggerState nextDispatchEpoch(final Clock clock) {
        return update(clock)
            .dispatchEpoch(Math.max(clock.millis(), dispatchEpoch + 1))
            .build();
    }

    /**
     * Checks whether this state carries a backfill that is currently paused.
     * <p>
     * A paused backfill freezes its {@code currentDate}, hence the trigger's next evaluation date, so such a
     * trigger must not be evaluated until the backfill is resumed.
     *
     * @return {@code true} if the backfill is paused.
     */
    public boolean hasPausedBackfill() {
        return backfill != null && Boolean.TRUE.equals(backfill.getPaused());
    }

    private Backfill getBackFillForNextEvaluationDate(final Instant nextEvaluationDate) {
        final ZonedDateTime localNextEvaluationDate = toZonedDateTime(nextEvaluationDate);
        if (backfill != null && !hasPausedBackfill()) {
            if (localNextEvaluationDate.isAfter(backfill.getEnd())) {
                return null;
            } else {
                return backfill.toBuilder().currentDate(localNextEvaluationDate).build();
            }
        }
        return backfill;
    }

    private static ZonedDateTime toZonedDateTime(Instant instant) {
        return Optional.ofNullable(instant).map(it -> it.atZone(SchedulerClock.getClock().getZone())).orElse(null);
    }

    private TriggerStateBuilder update(final Clock clock) {
        return TriggerState.builder()
            .tenantId(tenantId)
            .namespace(namespace)
            .flowId(flowId)
            .triggerId(triggerId)
            .updatedAt(clock != null ? clock.instant() : updatedAt)
            .evaluatedAt(evaluatedAt)
            .nextEvaluationDate(nextEvaluationDate)
            .backfill(backfill)
            .stopAfter(stopAfter)
            .locked(locked)
            .workerId(workerId)
            .vnode(vnode)
            .disabled(disabled)
            .sourceDisabled(sourceDisabled)
            .suspended(suspended)
            .type(type)
            .lastEventId(lastEventId)
            .lastTriggeredDate(lastTriggeredDate)
            .executionId(executionId)
            .dispatchEpoch(dispatchEpoch)
            .blockedBy(blockedBy)
            .flowRevision(flowRevision)
            .definitionHash(definitionHash);
    }

    // Lombok hack to properly generate Javadoc
    public static class TriggerStateBuilder {
    }
}
