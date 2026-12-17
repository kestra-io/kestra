package io.kestra.scheduler.stores;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.scheduler.model.TriggerState;
import io.kestra.core.scheduler.model.TriggerType;
import io.kestra.core.scheduler.store.TriggerStateStore;

/**
 * A decorator refusing to save a trigger state whose type was written by a newer Kestra version,
 * since writing it back would replace that type with {@link TriggerType#UNKNOWN}.
 */
public class KnownTypeTriggerStateStore implements TriggerStateStore {

    private final TriggerStateStore delegate;

    public KnownTypeTriggerStateStore(TriggerStateStore delegate) {
        this.delegate = delegate;
    }

    @Override
    public List<TriggerState> findTriggersEligibleForScheduling(ZonedDateTime now, Set<Integer> vNodes, boolean locked) {
        return delegate.findTriggersEligibleForScheduling(now, vNodes, locked);
    }

    @Override
    public List<TriggerState> findAllForVNodes(Set<Integer> vNodes) {
        return delegate.findAllForVNodes(vNodes);
    }

    @Override
    public Optional<TriggerState> findByIdWithoutAcl(TriggerId triggerId) {
        return delegate.findByIdWithoutAcl(triggerId);
    }

    /**
     * @throws KestraRuntimeException if the state's type is {@link TriggerType#UNKNOWN}.
     */
    @Override
    public TriggerState save(TriggerState triggerState) {
        if (TriggerType.UNKNOWN == triggerState.getType()) {
            throw new KestraRuntimeException(
                "Cannot save the state of trigger '%s': its type was written by a newer Kestra version.".formatted(triggerState.uid())
            );
        }
        return delegate.save(triggerState);
    }

    @Override
    public void delete(TriggerId triggerId) {
        delegate.delete(triggerId);
    }

    @Override
    public void init(Set<Integer> vNodes) {
        delegate.init(vNodes);
    }
}
