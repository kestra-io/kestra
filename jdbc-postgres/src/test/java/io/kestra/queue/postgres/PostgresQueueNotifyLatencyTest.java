package io.kestra.queue.postgres;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.KeyedDispatchQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.VNodeDispatchQueueInterface;
import io.kestra.core.queues.event.Event;
import io.kestra.core.utils.IdUtils;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.queue.AbstractDispatchQueueTest;
import io.kestra.queue.AbstractKeyedDispatchQueueTest.TestKeyedDispatch;
import io.kestra.queue.AbstractVNodeDispatchQueueTest.TestVNodeDispatchDispatch;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the Postgres LISTEN/NOTIFY wake-up actually cuts delivery latency, end to end
 * (publish -&gt; pg_notify -&gt; {@link PgQueueListener} -&gt; {@link PgQueueSignalRegistry} -&gt;
 * subscriber poll loop woken early), rather than exercising only the in-JVM registry logic.
 * <p>
 * The poll backoff is deliberately set far above what a test should ever wait on a plain poll
 * (5s): the test publishes only after sleeping past the point where the subscriber
 * would have already gone to sleep for its first backoff, then asserts delivery well under that
 * backoff. If the message could only be delivered here, it proves the NOTIFY path woke the
 * subscriber early rather than the fallback poll happening to catch it.
 */
@KestraTest(environments = { "test", "queue" }, rebuildContext = true)
@Property(name = "kestra.queue.type", value = "postgres") // the "queue" env sets this to "h2" (still matches @JdbcQueueEnabled generically), which would disable the @PostgresQueueEnabled beans under test
@Property(name = "kestra.jdbc.queues.min-poll-interval", value = "5s")
@Property(name = "kestra.jdbc.queues.max-poll-interval", value = "5s")
@Execution(ExecutionMode.SAME_THREAD)
class PostgresQueueNotifyLatencyTest {
    private static final Set<Integer> ALL_VNODES = IntStream.range(0, 16).boxed().collect(Collectors.toSet());

    @Inject
    private DispatchQueueInterface<AbstractDispatchQueueTest.TestDispatch> dispatchQueue;

    @Inject
    private KeyedDispatchQueueInterface<TestKeyedDispatch> keyedQueue;

    @Inject
    private VNodeDispatchQueueInterface<TestVNodeDispatchDispatch> vNodeQueue;

    @Inject
    private JdbcTestUtils jdbcTestUtils;

    @BeforeEach
    void init() {
        jdbcTestUtils.drop();
        jdbcTestUtils.migrate();
    }

    @Test
    void shouldDeliverWellUnderThePollBackoffOnceTheSubscriberIsAsleep() throws Throwable {
        assertWokenByPublish(dispatchQueue.subscriber(), () -> dispatchQueue.emit(new AbstractDispatchQueueTest.TestDispatch(IdUtils.create(), 1)));
    }

    @Test
    void shouldWakeTheSubscriberOfTheRoutingKeyWhenPublishingOneMessage() throws Throwable {
        assertWokenByPublish(keyedQueue.subscriber("group"), () -> keyedQueue.emit("group", new TestKeyedDispatch(IdUtils.create(), 1)));
    }

    @Test
    void shouldWakeTheSubscriberOfTheVNodeWhenPublishingABatch() throws Throwable {
        assertWokenByPublish(vNodeQueue.subscriber(ALL_VNODES), () -> vNodeQueue.emit(List.of(new TestVNodeDispatchDispatch(IdUtils.create(), 1))));
    }

    private static <T extends Event> void assertWokenByPublish(QueueSubscriber<T> queueSubscriber, Executable publisher) throws Throwable {
        CountDownLatch received = new CountDownLatch(1);
        QueueSubscriber<T> subscriber = queueSubscriber.subscribe(either -> received.countDown());

        try {
            // Let the subscriber's first (empty) poll happen and go to sleep for its 5s backoff, and
            // give PgQueueListener time to notice the newly-registered channel and LISTEN to it (it
            // re-syncs every ~200ms), so the message below can only be delivered via a realtime
            // wake-up, not the initial poll.
            Thread.sleep(1000);

            publisher.execute();

            assertThat(received.await(1, TimeUnit.SECONDS)).as("message should be delivered well before the next poll").isTrue();
        } finally {
            subscriber.close();
        }
    }
}
