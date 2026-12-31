package io.kestra.queue.jdbc.client;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.jdbc.runner.JdbcQueueConfiguration;
import io.kestra.queue.jdbc.client.QueueWakeRegistry.Channel;
import io.kestra.queue.poller.QueueWaker;

import static org.assertj.core.api.Assertions.assertThat;

class QueueWakeRegistryTest {
    private static final Duration MIN_POLL_INTERVAL = Duration.ofMillis(300);

    private final QueueWakeRegistry registry = new QueueWakeRegistry(
        new JdbcQueueConfiguration(MIN_POLL_INTERVAL, Duration.ofSeconds(1), Duration.ofSeconds(60), 100, 5, true, true, Duration.ofSeconds(30), Duration.ofSeconds(1))
    );

    @Test
    void shouldNotWaitWhenAMessageWasPublishedDuringThePoll() throws Exception {
        QueueWaker waker = registry.register("queue", null);
        registry.signal(Channel.of("queue", null));

        assertThat(awaitDuration(waker)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void shouldOnlyWakeTheSubscribersOfThePublishedRoutingKey() throws Exception {
        QueueWaker routed = registry.register("queue", List.of("a", "b"));
        QueueWaker otherKey = registry.register("queue", List.of("c"));
        QueueWaker unrouted = registry.register("queue", null);

        registry.signal(Channel.of("queue", "b"));

        assertThat(routed.await(Duration.ofSeconds(10))).isTrue();
        assertThat(otherKey.await(Duration.ofMillis(100))).isFalse();
        assertThat(unrouted.await(Duration.ofMillis(100))).isFalse();
    }

    @Test
    void shouldWakeAtMostOncePerMinPollInterval() throws Exception {
        QueueWaker waker = registry.register("queue", null);
        registry.signal(Channel.of("queue", null));
        waker.await(Duration.ofSeconds(10));
        registry.signal(Channel.of("queue", null));

        assertThat(awaitDuration(waker)).isBetween(Duration.ofMillis(200), Duration.ofSeconds(5));
    }

    @Test
    void shouldNotWakeForAPendingWakeUpAlreadyTaken() throws Exception {
        QueueWaker waker = registry.register("queue", null);
        registry.signal(Channel.of("queue", null));

        assertThat(waker.takePending()).isTrue();

        assertThat(waker.await(Duration.ofMillis(100))).isFalse();
    }

    @Test
    void shouldForgetAClosedSubscriber() {
        QueueWaker waker = registry.register("queue", null);
        QueueWaker other = registry.register("queue", null);

        waker.close();

        assertThat(registry.waiterCount("queue")).isEqualTo(1);
        other.close();
        assertThat(registry.waiterCount("queue")).isZero();
    }

    private static Duration awaitDuration(QueueWaker waker) throws InterruptedException {
        long start = System.nanoTime();
        waker.await(Duration.ofSeconds(10));
        return Duration.ofNanos(System.nanoTime() - start);
    }
}
