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
 * Types of triggers supported by the scheduler.
 */
public enum TriggerType {
    SCHEDULE,
    POLLING,
    REALTIME,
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
     * @return the {@link TriggerType} of {@code null} if the trigger is not supported.
     */
    public static TriggerType from(final AbstractTrigger trigger) {
        return switch (trigger) {
            case Schedulable unused -> SCHEDULE;
            case RealtimeTriggerInterface unused -> REALTIME;
            case PollingTriggerInterface unused -> POLLING;
            case null, default -> null;
        };
    }
}
