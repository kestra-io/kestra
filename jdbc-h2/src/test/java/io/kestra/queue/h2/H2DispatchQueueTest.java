package io.kestra.queue.h2;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.utils.IdUtils;
import io.kestra.jdbc.JdbcTestUtils;
import io.kestra.queue.AbstractDispatchQueueTest;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@KestraTest(environments = { "test", "queue" })
@Execution(ExecutionMode.SAME_THREAD)
class H2DispatchQueueTest extends AbstractDispatchQueueTest {
    @Inject
    JdbcTestUtils jdbcTestUtils;

    @Inject
    private DispatchQueueInterface<TestDispatch> dispatchQueue;

    @BeforeEach
    protected void init() {
        jdbcTestUtils.drop();
        jdbcTestUtils.migrate();
    }

    @Test
    void shouldReadNoMoreMessagesThanTheConsumerAccepts() throws QueueException {
        // Given
        List<Integer> batchSizes = new CopyOnWriteArrayList<>();
        dispatchQueue.emit(IntStream.range(0, 7).mapToObj(i -> new TestDispatch(IdUtils.create(), i)).toList());

        // When
        QueueSubscriber<TestDispatch> subscriber = dispatchQueue.subscriber().subscribeBatch(items -> batchSizes.add(items.size()), () -> 3);

        // Then
        try {
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(batchSizes).containsExactly(3, 3, 1));
        } finally {
            subscriber.close();
        }
    }

    @Test
    void shouldNotReplayFailedBatchWhenTheConsumerLimitsItsReads() throws QueueException {
        // Given
        List<Integer> batchSizes = new CopyOnWriteArrayList<>();
        dispatchQueue.emit(IntStream.range(0, 3).mapToObj(i -> new TestDispatch(IdUtils.create(), i)).toList());

        // When
        QueueSubscriber<TestDispatch> subscriber = dispatchQueue.subscriber().subscribeBatch(items ->
        {
            batchSizes.add(items.size());
            throw new IllegalStateException("failure after sending some messages");
        }, () -> 3);

        // Then
        try {
            await().atMost(Duration.ofSeconds(15)).until(() -> !subscriber.isActive());
            assertThat(batchSizes).containsExactly(3);
        } finally {
            subscriber.close();
        }
    }
}
