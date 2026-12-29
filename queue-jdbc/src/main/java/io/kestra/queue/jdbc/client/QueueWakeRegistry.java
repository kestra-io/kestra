package io.kestra.queue.jdbc.client;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import io.kestra.jdbc.runner.JdbcQueueConfiguration;
import io.kestra.queue.poller.QueueWaker;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Wakes the subscribers of this JVM waiting between two polls when a message is published to their queue.
 * Subscribers of another JVM get the message from their next poll.
 */
@Singleton
public class QueueWakeRegistry {
    private final Map<Channel, Set<Waiter>> waitersByChannel = new ConcurrentHashMap<>();
    private final long minWakeIntervalNanos;

    @Inject
    public QueueWakeRegistry(JdbcQueueConfiguration configuration) {
        this.minWakeIntervalNanos = configuration.minPollInterval().toNanos();
    }

    /**
     * @param routingKeys the keys the subscriber consumes, {@code null} or empty for the messages published without one
     * @return a waker to close once the subscriber is done, waking it at most once per {@code min-poll-interval}
     */
    public QueueWaker register(String queue, @Nullable List<String> routingKeys) {
        List<Channel> channels = routingKeys == null || routingKeys.isEmpty()
            ? List.of(Channel.of(queue, null))
            : routingKeys.stream().map(routingKey -> Channel.of(queue, routingKey)).toList();
        Waiter waiter = new Waiter(channels);
        channels.forEach(channel -> waitersByChannel.computeIfAbsent(channel, ignored -> ConcurrentHashMap.newKeySet()).add(waiter));
        return waiter;
    }

    public void signal(Channel channel) {
        waitersByChannel.getOrDefault(channel, Set.of()).forEach(Waiter::signal);
    }

    int waiterCount(String queue) {
        return waitersByChannel.getOrDefault(Channel.of(queue, null), Set.of()).size();
    }

    public record Channel(String queue, @Nullable String routingKey) {
        public static Channel of(String queue, @Nullable String routingKey) {
            return new Channel(queue, routingKey == null || routingKey.isEmpty() ? null : routingKey);
        }
    }

    private final class Waiter implements QueueWaker {
        private final List<Channel> channels;
        private final Semaphore published = new Semaphore(0);
        private long nextWake = System.nanoTime();

        private Waiter(List<Channel> channels) {
            this.channels = channels;
        }

        private void signal() {
            if (published.availablePermits() == 0) {
                published.release();
            }
        }

        @Override
        public boolean await(Duration max) throws InterruptedException {
            long deadline = System.nanoTime() + max.toNanos();
            TimeUnit.NANOSECONDS.sleep(Math.min(nextWake - System.nanoTime(), max.toNanos()));

            if (!published.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                return false;
            }
            takePending();
            nextWake = System.nanoTime() + minWakeIntervalNanos;
            return true;
        }

        @Override
        public boolean takePending() {
            return published.drainPermits() > 0;
        }

        // an emptied set is kept, as removing it could race with a subscriber registering on the same channel
        @Override
        public void close() {
            channels.forEach(channel -> waitersByChannel.get(channel).remove(this));
        }
    }
}
