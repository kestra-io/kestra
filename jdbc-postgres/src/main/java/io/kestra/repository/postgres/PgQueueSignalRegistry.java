package io.kestra.repository.postgres;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import io.kestra.queue.jdbc.client.QueueWakeRegistry;
import io.kestra.queue.poller.QueueWaker;

import io.micronaut.context.BeanProvider;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Registers a {@link QueueWaker} per Postgres subscriber and wakes the ones consuming the published
 * routing key when {@link PgQueueListener} receives a {@code NOTIFY} for their channel.
 * <p>
 * Waiters are never removed: a subscriber closed on a vnode rebalance or a worker queue change leaves its
 * waiter behind, which costs a little memory and no correctness.
 * <p>
 * Waking is a pure latency optimization: correctness never depends on it. A subscriber whose
 * notification was missed (channel not yet listened to, listener reconnecting) still gets its
 * message from the regular poll backoff.
 */
@Singleton
@PostgresQueueEnabled
public class PgQueueSignalRegistry implements QueueWakeRegistry {
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<Waiter>> waitersByChannel = new ConcurrentHashMap<>();
    private final BeanProvider<PgQueueListener> listener;

    @Inject
    public PgQueueSignalRegistry(BeanProvider<PgQueueListener> listener) {
        this.listener = listener;
    }

    @Override
    public QueueWaker waker(String queueName, @Nullable List<String> routingKeys) {
        String channel = PgQueueChannels.channelFor(queueName);
        Waiter waiter = new Waiter(routingKeys == null || routingKeys.isEmpty() ? Set.of(PgQueueChannels.NO_ROUTING_KEY) : Set.copyOf(routingKeys));

        waitersByChannel.computeIfAbsent(channel, ignored -> new CopyOnWriteArrayList<>()).add(waiter);
        listener.get();

        return max -> waiter.semaphore.tryAcquire(max.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Wakes the waiters registered on {@code channel} that consume {@code routingKey}.
     */
    void signal(String channel, String routingKey) {
        for (Waiter waiter : waiters(channel)) {
            if (waiter.routingKeys.contains(routingKey)) {
                waiter.release();
            }
        }
    }

    /**
     * Wakes every waiter registered on {@code channel}, whatever its routing keys.
     */
    void signalChannel(String channel) {
        waiters(channel).forEach(Waiter::release);
    }

    private List<Waiter> waiters(String channel) {
        List<Waiter> waiters = waitersByChannel.get(channel);
        return waiters == null ? List.of() : waiters;
    }

    /**
     * Force-wakes every waiter across every channel. Called on every (re)connect of
     * {@link PgQueueListener} so no message published while disconnected is left waiting out its
     * full poll backoff.
     */
    void signalAll() {
        waitersByChannel.values().forEach(waiters -> waiters.forEach(Waiter::release));
    }

    /**
     * Snapshot of the channels with at least one registered waiter — the set {@link PgQueueListener}
     * must be {@code LISTEN}ing on.
     */
    Set<String> channels() {
        return Set.copyOf(waitersByChannel.keySet());
    }

    private static final class Waiter {
        private final Semaphore semaphore = new Semaphore(0);
        private final Set<String> routingKeys;

        private Waiter(Set<String> routingKeys) {
            this.routingKeys = routingKeys;
        }

        private void release() {
            // Coalescing: don't stack permits beyond 1, a subscriber only needs "something changed".
            if (semaphore.availablePermits() == 0) {
                semaphore.release();
            }
        }
    }
}
