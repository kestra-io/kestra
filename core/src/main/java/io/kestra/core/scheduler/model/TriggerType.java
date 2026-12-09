package io.kestra.core.scheduler.model;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonCreator;

import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.models.triggers.RealtimeTriggerInterface;
import io.kestra.core.models.triggers.Schedulable;
import io.kestra.core.utils.Enums;

/**
 * Types of triggers the scheduler holds a state for.
 */
public enum TriggerType {
    SCHEDULE,
    POLLING,
    REALTIME,
    /**
     * A trigger the scheduler stores a state for but never evaluates, because something else fires it:
     * a webhook or MCP call served by the webserver, or a flow trigger evaluated by the executor.
     */
    UNSCHEDULED,
    /**
     * A type written by a newer Kestra version, read during a rolling upgrade or after a rollback.
     */
    UNKNOWN;

    /**
     * The types the scheduler evaluates. The scheduling queries select on this rather than exclude the others,
     * so that a type this version does not know is never scheduled.
     */
    public static final Set<TriggerType> EVALUATED_BY_SCHEDULER = Collections.unmodifiableSet(EnumSet.of(SCHEDULE, POLLING, REALTIME));

    @JsonCreator
    public static TriggerType fromString(final String value) {
        return Enums.getForNameIgnoreCase(value, TriggerType.class, UNKNOWN);
    }

    /**
     * Resolves the trigger type for the given trigger class.
     *
     * @param trigger the trigger object.
     * @return the {@link TriggerType}, or {@code null} if the trigger is {@code null}.
     */
    public static TriggerType from(final AbstractTrigger trigger) {
        return switch (trigger) {
            case null -> null;
            case Schedulable _ -> SCHEDULE;
            case RealtimeTriggerInterface _ -> REALTIME;
            case PollingTriggerInterface _ -> POLLING;
            default -> UNSCHEDULED;
        };
    }

    /**
     * Returns whether the scheduler evaluates a trigger of this type.
     *
     * @param type the trigger type; {@code null} for a state written before {@link #UNSCHEDULED} existed
     *        (the 1.x migration leaves the type unset), which is always a scheduler-evaluated trigger.
     */
    public static boolean isEvaluatedByScheduler(final TriggerType type) {
        return type == null || EVALUATED_BY_SCHEDULER.contains(type);
    }
}
