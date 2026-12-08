package io.kestra.scheduler.events;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;
import io.kestra.core.scheduler.SchedulerConfiguration;
import io.kestra.core.vnodes.VNodes;

/**
 * A {@link WaiterStateStore} decorator holding every waiter of the vNodes assigned to this scheduler in memory.
 * <p>
 * The scheduler is the only writer of the store, so the cache is authoritative for the assigned vNodes:
 * {@link #find(String)} never reads the delegate, and returns nothing for a vNode that was not initialized.
 * Writes and {@link #init(Set)} are serialized by one lock; {@link #find(String)} does not take it.
 */
public class CachedWaiterStateStore implements WaiterStateStore {

    private static final Logger LOG = LoggerFactory.getLogger(CachedWaiterStateStore.class);

    private final WaiterStateStore delegate;
    private final SchedulerConfiguration schedulerConfiguration;
    private final Map<Integer, Map<String, List<EventWaiter>>> waitersByVNode = new ConcurrentHashMap<>();
    private final Map<String, EventWaiter> waitersByTaskRunId = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    public CachedWaiterStateStore(WaiterStateStore delegate, SchedulerConfiguration schedulerConfiguration) {
        this.delegate = delegate;
        this.schedulerConfiguration = schedulerConfiguration;
    }

    @Override
    public void save(EventWaiter waiter) {
        lock.lock();
        try {
            delegate.save(waiter);
            EventWaiter previous = waitersByTaskRunId.get(waiter.taskRunId());
            if (previous != null && (previous.vNode() != waiter.vNode() || !previous.partitionKey().equals(waiter.partitionKey()))) {
                uncache(waiter.taskRunId());
            }
            Map<String, List<EventWaiter>> bucket = waitersByVNode.get(waiter.vNode());
            if (bucket == null) {
                waitersByTaskRunId.remove(waiter.taskRunId());
                return;
            }
            add(bucket, waiter);
            waitersByTaskRunId.put(waiter.taskRunId(), waiter);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<EventWaiter> find(String partitionKey) {
        int vNode = VNodes.computeVNode(schedulerConfiguration.vnodes(), partitionKey);
        Map<String, List<EventWaiter>> bucket = waitersByVNode.get(vNode);
        return bucket == null ? List.of() : bucket.getOrDefault(partitionKey, List.of());
    }

    @Override
    public List<EventWaiter> findAllForVNodes(Set<Integer> vNodes) {
        Set<Integer> uncached = vNodes.stream().filter(vNode -> !waitersByVNode.containsKey(vNode)).collect(Collectors.toSet());
        List<EventWaiter> waiters = new ArrayList<>(uncached.isEmpty() ? List.of() : delegate.findAllForVNodes(uncached));
        vNodes.stream()
            .map(waitersByVNode::get)
            .filter(Objects::nonNull)
            .forEach(bucket -> bucket.values().forEach(waiters::addAll));
        return waiters;
    }

    @Override
    public void delete(String taskRunId) {
        lock.lock();
        try {
            delegate.delete(taskRunId);
            uncache(taskRunId);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void init(Set<Integer> vNodes) {
        lock.lock();
        try {
            load(vNodes == null ? Set.of() : vNodes);
        } finally {
            lock.unlock();
        }
    }

    private void load(Set<Integer> assigned) {
        Set.copyOf(waitersByVNode.keySet()).stream()
            .filter(vNode -> !assigned.contains(vNode))
            .forEach(this::evict);

        Set<Integer> added = assigned.stream()
            .filter(vNode -> !waitersByVNode.containsKey(vNode))
            .collect(Collectors.toSet());
        if (added.isEmpty()) {
            return;
        }

        Map<Integer, Map<String, List<EventWaiter>>> loaded = new HashMap<>();
        added.forEach(vNode -> loaded.put(vNode, new ConcurrentHashMap<>()));
        List<EventWaiter> waiters = delegate.findAllForVNodes(added);
        waiters.forEach(waiter ->
        {
            Map<String, List<EventWaiter>> bucket = loaded.get(waiter.vNode());
            if (bucket != null) {
                add(bucket, waiter);
                waitersByTaskRunId.put(waiter.taskRunId(), waiter);
            }
        });
        waitersByVNode.putAll(loaded);
        LOG.debug("Loaded {} event waiters for vNodes {}", waiters.size(), added);
    }

    private void uncache(String taskRunId) {
        EventWaiter previous = waitersByTaskRunId.remove(taskRunId);
        if (previous == null) {
            return;
        }
        Map<String, List<EventWaiter>> bucket = waitersByVNode.get(previous.vNode());
        if (bucket != null) {
            remove(bucket, previous);
        }
    }

    private void evict(int vNode) {
        LOG.debug("Revoking event waiters of vNode {}", vNode);
        waitersByVNode.remove(vNode);
        waitersByTaskRunId.values().removeIf(waiter -> waiter.vNode() == vNode);
    }

    private static void add(Map<String, List<EventWaiter>> bucket, EventWaiter waiter) {
        bucket.compute(
            waiter.partitionKey(),
            (key, waiters) -> Stream.concat(
                withoutTaskRun(waiters, waiter.taskRunId()),
                Stream.of(waiter)
            ).toList()
        );
    }

    private static void remove(Map<String, List<EventWaiter>> bucket, EventWaiter waiter) {
        bucket.computeIfPresent(
            waiter.partitionKey(),
            (key, waiters) ->
            {
                List<EventWaiter> remaining = withoutTaskRun(waiters, waiter.taskRunId()).toList();
                return remaining.isEmpty() ? null : remaining;
            }
        );
    }

    private static Stream<EventWaiter> withoutTaskRun(List<EventWaiter> waiters, String taskRunId) {
        return waiters == null ? Stream.empty() : waiters.stream().filter(waiter -> !waiter.taskRunId().equals(taskRunId));
    }
}
