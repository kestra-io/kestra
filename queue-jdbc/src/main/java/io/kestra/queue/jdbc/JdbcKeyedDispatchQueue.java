package io.kestra.queue.jdbc;

import java.nio.charset.StandardCharsets;
import java.util.List;

import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueService;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.queues.event.KeyedDispatchEvent;
import io.kestra.core.services.IgnoreExecutionService;
import io.kestra.core.utils.ExecutorsUtils;
import io.kestra.queue.AbstractKeyedDispatchQueue;
import io.kestra.queue.QueueRecord;
import io.kestra.queue.jdbc.client.JdbcDispatchSubscriber;
import io.kestra.queue.jdbc.client.JdbcQueueClient;
import io.kestra.queue.jdbc.client.QueueWakeRegistry;

import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class JdbcKeyedDispatchQueue<T extends KeyedDispatchEvent> extends AbstractKeyedDispatchQueue<T> {
    private final JdbcQueueClient jdbcQueueClient;
    private final MetricRegistry metricRegistry;
    private final IgnoreExecutionService ignoreExecutionService;

    @Nullable
    private final QueueWakeRegistry queueWakeRegistry;

    /**
     * @deprecated use the overload taking a {@link QueueWakeRegistry} — kept so existing callers
     *             built against the pre-{@link QueueWakeRegistry} signature keep compiling; they
     *             simply get no realtime wake-up.
     */
    @Deprecated
    public JdbcKeyedDispatchQueue(Class<T> cls, QueueService queueService, JdbcQueueClient JdbcQueueClient, ExecutorsUtils executorsUtils, MetricRegistry metricRegistry,
        IgnoreExecutionService ignoreExecutionService) {
        this(cls, queueService, JdbcQueueClient, executorsUtils, metricRegistry, ignoreExecutionService, null);
    }

    public JdbcKeyedDispatchQueue(Class<T> cls, QueueService queueService, JdbcQueueClient JdbcQueueClient, ExecutorsUtils executorsUtils, MetricRegistry metricRegistry,
        IgnoreExecutionService ignoreExecutionService, @Nullable QueueWakeRegistry queueWakeRegistry) {
        super(cls, queueService, executorsUtils, metricRegistry);

        this.jdbcQueueClient = JdbcQueueClient;
        this.metricRegistry = metricRegistry;
        this.ignoreExecutionService = ignoreExecutionService;
        this.queueWakeRegistry = queueWakeRegistry;
    }

    @Override
    protected QueueSubscriber<T> doSubscriber(String routingKey) {
        return new JdbcDispatchSubscriber<>(
            cls,
            queueService,
            jdbcQueueClient,
            queueName(),
            routingKey == null ? List.of() : List.of(routingKey),
            metricRegistry,
            ignoreExecutionService,
            queueWakeRegistry
        );
    }

    @Override
    public Integer queueLag(String routingKey) {
        return this.jdbcQueueClient.queueLag(queueName(), routingKey);
    }

    @Override
    protected void doEmit(String routingKey, byte[] message, String key) throws QueueException {
        jdbcQueueClient.publish(this.queueName(), routingKey, key, new String(message, StandardCharsets.UTF_8));
    }

    @Override
    protected void doEmit(String routingKey, List<QueueRecord> messages) throws QueueException {
        String queueName = this.queueName();
        jdbcQueueClient.publish(
            messages
                .stream()
                .map(e -> new JdbcQueueClient.PublishedMessage(queueName, routingKey, e.key(), new String(e.value(), StandardCharsets.UTF_8)))
                .toList()
        );
    }
}
