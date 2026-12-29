package io.kestra.queue.jdbc.client;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.queues.QueueService;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.event.Event;
import io.kestra.core.services.IgnoreExecutionService;
import io.kestra.core.utils.Either;
import io.kestra.jdbc.JooqDSLContextWrapper;

import lombok.extern.slf4j.Slf4j;

@Slf4j
public class JdbcDispatchSubscriber<T extends Event> extends JdbcSubscriber<T> {
    private final List<String> routingKeys;
    private volatile IntSupplier maxMessages;

    public JdbcDispatchSubscriber(
        Class<T> cls,
        QueueService queueService,
        JdbcQueueClient jdbcQueueClient,
        String queueName,
        List<String> routingKeys,
        MetricRegistry metricRegistry,
        IgnoreExecutionService ignoreExecutionService) {
        super(cls, queueService, jdbcQueueClient, queueName, metricRegistry, ignoreExecutionService);

        this.routingKeys = routingKeys;
    }

    @Override
    public QueueSubscriber<T> subscribeBatch(Consumer<List<Either<T, DeserializationException>>> consumer, IntSupplier maxMessages) {
        this.maxMessages = maxMessages;

        return subscribeBatch(consumer);
    }

    @Override
    protected Integer poll(Consumer<byte[]> messageConsumer) {
        return this.jdbcQueueClient.subscribeDispatch(this.queueName, this.routingKeys, messageConsumer);
    }

    @Override
    protected Integer pollBatch(Consumer<List<byte[]>> messageConsumer) {
        int pollSize = this.jdbcQueueClient.getConfiguration().pollSize();
        int limit = this.maxMessages == null ? pollSize : Math.clamp(this.maxMessages.getAsInt(), 1, pollSize);
        int count = this.jdbcQueueClient.subscribeDispatchBatch(this.queueName, this.routingKeys, limit, messageConsumer);

        // the poller only skips its sleep for a count equal to the poll size, more messages can be waiting after any full read
        return count == limit ? pollSize : count;
    }

    @Override
    protected boolean shouldReplayBatchOneByOne(RuntimeException failure) {
        return this.maxMessages == null && !JooqDSLContextWrapper.isDeadlock(failure);
    }

    @Override
    protected void init() {
        this.markReady();
    }
}
