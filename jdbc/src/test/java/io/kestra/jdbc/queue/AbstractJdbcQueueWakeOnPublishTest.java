package io.kestra.jdbc.queue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.queue.AbstractDispatchQueueTest.TestDispatch;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

/** Subclasses must set a {@code min-poll-interval} of 30s, so only a wake-up can deliver within the test timeouts. */
public abstract class AbstractJdbcQueueWakeOnPublishTest {
    @Inject
    private DispatchQueueInterface<TestDispatch> testQueue;

    @Inject
    private QueueJdbcDataSourceProvider queueJdbcDataSourceProvider;

    @Inject
    private JdbcTestUtils jdbcTestUtils;

    @BeforeEach
    void init() {
        jdbcTestUtils.drop();
        jdbcTestUtils.migrate();
    }

    @Test
    void shouldDeliverBeforeTheNextPollWhenPublishing() throws Exception {
        assertDeliveredBeforeTheNextPoll(this::emit);
    }

    @Test
    void shouldDeliverBeforeTheNextPollWhenPublishingInATransactionCommittedLater() throws Exception {
        assertDeliveredBeforeTheNextPoll(() -> queueJdbcDataSourceProvider.wrapper().transaction(configuration ->
        {
            emit();
            Thread.sleep(500);
        }));
    }

    private void assertDeliveredBeforeTheNextPoll(Runnable publisher) throws InterruptedException {
        CountDownLatch received = new CountDownLatch(1);
        QueueSubscriber<TestDispatch> subscriber = testQueue.subscriber().subscribe(either -> received.countDown());
        // lets the first poll find nothing
        Thread.sleep(500);

        publisher.run();

        assertThat(received.await(10, TimeUnit.SECONDS)).isTrue();
        // not closed: close() would wait for the end of the 30s poll interval, the context is rebuilt for this class only
        subscriber.pause();
    }

    private void emit() {
        try {
            testQueue.emit(new TestDispatch("key", 1));
        } catch (QueueException e) {
            throw new IllegalStateException(e);
        }
    }
}
