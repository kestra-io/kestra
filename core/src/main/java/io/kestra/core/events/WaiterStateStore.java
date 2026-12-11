package io.kestra.core.events;

import java.util.List;
import java.util.Set;

/**
 * Read-write access to the {@link EventWaiter}s registered by running WaitForEvent tasks.
 * <p>
 * The scheduler is the only writer of this store.
 */
public interface WaiterStateStore {

    /**
     * Saves the given waiter, replacing any waiter registered for the same task run.
     */
    void save(EventWaiter waiter);

    /**
     * Returns the waiters registered on the given partition key, an empty list when there are none.
     */
    List<EventWaiter> find(String partitionKey);

    /**
     * Returns every waiter belonging to the given virtual nodes.
     */
    List<EventWaiter> findAllForVNodes(Set<Integer> vNodes);

    /**
     * Deletes the waiter registered for the given task run, if any.
     */
    void delete(String taskRunId);

    /**
     * Initializes this store for the given virtual nodes: drops the revoked ones and loads the newly assigned ones.
     */
    default void init(Set<Integer> vNodes) {
    }
}
