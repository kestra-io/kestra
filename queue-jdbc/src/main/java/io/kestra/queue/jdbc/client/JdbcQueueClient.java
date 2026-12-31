package io.kestra.queue.jdbc.client;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

import org.jooq.*;
import org.jooq.Record;
import org.jooq.exception.DataException;
import org.jooq.impl.DSL;

import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.UnsupportedMessageException;
import io.kestra.jdbc.JdbcJsonbUtils;
import io.kestra.jdbc.JdbcTableConfig;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.jdbc.runner.JdbcQueueConfiguration;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.Getter;

import static io.kestra.jdbc.repository.AbstractJdbcRepository.VALUE_BYTES_FIELD;
import static io.kestra.jdbc.repository.AbstractJdbcRepository.field;

@Singleton
public class JdbcQueueClient {
    public static final Field<String> TYPE = field("type", String.class);
    public static final Field<String> ROUTING_KEY = field("routing_key", String.class);
    public static final Field<String> KEY = field("key", String.class);
    public static final Field<JSONB> VALUE = field("value", JSONB.class);
    public static final Field<Instant> CREATED = field("created", Instant.class);
    public static final Field<Long> OFFSET = field("offset", Long.class);

    private static final List<Field<?>> COLUMNS = List.of(
        TYPE,
        ROUTING_KEY,
        KEY,
        VALUE,
        CREATED
    );

    private final Table<Record> queueTable;

    private final JooqDSLContextWrapper dslContextWrapper;

    @Getter
    private final JdbcQueueConfiguration configuration;

    /**
     * Notifies a realtime wake-up mechanism after a publish transaction ends, so a waiting
     * subscriber's poll loop can be woken early instead of waiting out its full backoff. Only
     * present on Postgres; on other dialects this is {@code null} and publish behaves exactly as
     * before.
     */
    @Nullable
    private final QueueChangeNotifier changeNotifier;

    @Inject
    public JdbcQueueClient(@Named("queues") JdbcTableConfig jdbcTableConfig,
        final QueueJdbcDataSourceProvider queueJdbcDataSourceProvider, JdbcQueueConfiguration configuration,
        @Nullable QueueChangeNotifier changeNotifier) {
        this.queueTable = DSL.table(jdbcTableConfig.table());
        this.dslContextWrapper = queueJdbcDataSourceProvider.wrapper();
        this.configuration = configuration;
        this.changeNotifier = changeNotifier;
    }

    private boolean isUnsupportedUnicode(DataException e) {
        Throwable current = e;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (
                    message.contains("unsupported Unicode escape sequence") ||
                        lower.contains("surrogate") ||
                        lower.contains("unicode escape") ||
                        lower.contains("invalid unicode")
                ) {
                    return true;
                }
            }

            current = current.getCause();
        }

        return false;
    }

    /**
     * Normalizes a routing key the same way it is stored in the {@code routing_key} column
     * (empty treated as absent), so the realtime wake-up signal targets the same partitioning as
     * the data itself.
     */
    @Nullable
    private static String normalizeRoutingKey(@Nullable String routingKey) {
        return (routingKey == null || routingKey.isEmpty()) ? null : routingKey;
    }

    public void publish(String queue, @Nullable String routingKey, String key, String value) throws QueueException {
        try {
            dslContextWrapper.joinTransactionIfPresent(configuration ->
            {
                DSL.using(configuration)
                    .insertInto(queueTable)
                    .columns(COLUMNS)
                    .values(
                        queue,
                        normalizeRoutingKey(routingKey),
                        key,
                        JdbcJsonbUtils.valueOf(value),
                        Instant.now()
                    )
                    .execute();
            });

            if (changeNotifier != null) {
                dslContextWrapper.runAfterTransaction(() -> changeNotifier.notifyChange(queue, normalizeRoutingKey(routingKey)));
            }
        } catch (DataException e) { // The exception is from the data itself, not the database/network/driver so instead of fail fast, we throw a recoverable QueueException
            // Postgres refuses JSONB payloads with unsupported Unicode escape sequences such as '\0000'
            // or lone UTF-16 surrogates. Convert those into a recoverable queue error.
            // We try to detect that and fail with a specific exception so the Worker can recover from it.
            if (isUnsupportedUnicode(e)) {
                throw new UnsupportedMessageException(e.getMessage(), e);
            }
            throw new QueueException("Unable to emit a message to the queue", e);
        }
    }

    public Integer queueLag(String queue, @Nullable String routingKey) {
        return dslContextWrapper.transactionResult(configuration ->
        {
            DSLContext ctx = DSL.using(configuration);

            var condition = TYPE.eq(queue);
            if (routingKey != null && !routingKey.isEmpty()) {
                condition = condition.and(ROUTING_KEY.eq(routingKey));
            } else {
                condition = condition.and(ROUTING_KEY.isNull());
            }

            return ctx.selectCount()
                .from(queueTable)
                .where(condition)
                .fetchOneInto(Integer.class);
        });
    }

    public record PublishedMessage(String queue, String routingKey, String key, String value) {
    }

    private record Target(String queue, @Nullable String routingKey) {
    }

    public void publish(List<PublishedMessage> messages) throws QueueException {
        try {
            dslContextWrapper.joinTransactionIfPresent(configuration ->
            {
                InsertValuesStepN<Record> insert = DSL.using(configuration)
                    .insertInto(queueTable)
                    .columns(COLUMNS);

                Instant now = Instant.now();
                for (PublishedMessage entry : messages) {
                    insert = insert.values(
                        entry.queue,
                        normalizeRoutingKey(entry.routingKey),
                        entry.key,
                        JdbcJsonbUtils.valueOf(entry.value),
                        now
                    );
                }

                insert.execute();
            });

            if (changeNotifier != null) {
                List<Target> targets = messages.stream()
                    .map(message -> new Target(message.queue(), normalizeRoutingKey(message.routingKey())))
                    .distinct()
                    .toList();
                dslContextWrapper.runAfterTransaction(() -> targets.forEach(target -> changeNotifier.notifyChange(target.queue(), target.routingKey())));
            }
        } catch (DataException e) { // The exception is from the data itself, not the database/network/driver so instead of fail fast, we throw a recoverable QueueException
            // Postgres refuses JSONB payloads with unsupported Unicode escape sequences such as '\0000'
            // or lone UTF-16 surrogates. Convert those into a recoverable queue error.
            // We try to detect that and fail with a specific exception so the Worker can recover from it.
            if (isUnsupportedUnicode(e)) {
                throw new UnsupportedMessageException(e.getMessage(), e);
            }
            throw new QueueException("Unable to emit a message to the queue", e);
        }
    }

    public Integer subscribeDispatch(String queue, @Nullable List<String> routingKeys, Consumer<byte[]> consumer) {
        return dslContextWrapper.transactionResult(conf ->
        {
            DSLContext context = DSL.using(conf);

            var select = context.select(OFFSET, VALUE_BYTES_FIELD)
                .from(this.queueTable)
                .where(TYPE.eq(queue));

            if (routingKeys != null && !routingKeys.isEmpty()) {
                select = select.and(ROUTING_KEY.in(routingKeys));
            } else {
                select = select.and(ROUTING_KEY.isNull());
            }

            var result = select
                .orderBy(OFFSET.asc())
                .limit(configuration.pollSize())
                .forUpdate()
                .skipLocked()
                .fetch();

            if (!result.isEmpty()) {
                List<Long> processedItems = result
                    .stream()
                    .map(record ->
                    {
                        consumer.accept(record.get(VALUE_BYTES_FIELD));
                        return record.get(OFFSET);
                    })
                    .toList();

                if (!processedItems.isEmpty()) {
                    DeleteConditionStep<Record> delete = context.delete(this.queueTable)
                        .where(OFFSET.in(processedItems));

                    delete.execute();
                }
            }

            return result.size();
        });
    }

    public Integer subscribeDispatchBatch(String queue, List<String> routingKeys, Consumer<List<byte[]>> consumer) {
        return dslContextWrapper.transactionResult(conf ->
        {
            DSLContext context = DSL.using(conf);

            var select = context.select(OFFSET, VALUE_BYTES_FIELD)
                .from(this.queueTable)
                .where(TYPE.eq(queue));

            if (routingKeys != null && !routingKeys.isEmpty()) {
                select = select.and(ROUTING_KEY.in(routingKeys));
            } else {
                select = select.and(ROUTING_KEY.isNull());
            }

            var result = select
                .orderBy(OFFSET.asc())
                .limit(configuration.pollSize())
                .forUpdate()
                .skipLocked()
                .fetch();

            if (!result.isEmpty()) {
                consumer.accept(result.stream().map(record -> record.get(VALUE_BYTES_FIELD)).toList());

                List<Long> processedItems = result
                    .stream()
                    .map(record -> record.get(OFFSET))
                    .toList();

                DeleteConditionStep<Record> delete = context.delete(this.queueTable)
                    .where(OFFSET.in(processedItems));
                delete.execute();
            }

            return result.size();
        });
    }

    public @Nullable Long fetchMaxOffset(String queue) {
        Long initialOffset = dslContextWrapper.transactionResult(conf ->
        {
            DSLContext context = DSL.using(conf);

            // Filters identically to subscribeBroadcast/subscribeBroadcastBatch so the seeded
            // offset and the poll queries always operate over the same row set.
            return context.select(DSL.max(OFFSET))
                .from(this.queueTable)
                .where(TYPE.eq(queue))
                .and(ROUTING_KEY.isNull())
                .fetchAny("max", Long.class);
        });

        return initialOffset != null ? initialOffset : 0L;
    }

    /**
     * @return the offsets of the messages read, in ascending order
     */
    public List<Long> subscribeBroadcastBatch(String queue, @Nullable Long maxOffset, Consumer<List<byte[]>> consumer) {
        return readBroadcast(queue, maxOffset != null ? OFFSET.gt(maxOffset) : DSL.trueCondition(), consumer);
    }

    /**
     * Deliberately unlimited: a message committed late can sit anywhere in the range, so a page would hide the ones above it.
     *
     * @return the offsets in {@code ]afterOffset, untilOffset]}, in ascending order, without reading the payloads
     */
    public List<Long> fetchBroadcastOffsets(String queue, Long afterOffset, Long untilOffset) {
        return dslContextWrapper.transactionResult(
            conf -> DSL.using(conf)
                .select(OFFSET)
                .from(this.queueTable)
                .where(TYPE.eq(queue))
                .and(ROUTING_KEY.isNull())
                .and(OFFSET.gt(afterOffset))
                .and(OFFSET.le(untilOffset))
                .orderBy(OFFSET.asc())
                .fetch(OFFSET)
        );
    }

    public List<Long> subscribeBroadcastByOffsets(String queue, Collection<Long> offsets, Consumer<List<byte[]>> consumer) {
        return readBroadcast(queue, OFFSET.in(offsets), consumer);
    }

    private List<Long> readBroadcast(String queue, Condition condition, Consumer<List<byte[]>> consumer) {
        return dslContextWrapper.transactionResult(conf ->
        {
            // Broadcast messages are always published with a null routing key. Binding it explicitly here
            // (instead of leaving it unconstrained) lets the (type, routing_key, offset) index be used as a
            // seek on offset instead of a full scan of every retained row for this type on each poll.
            var result = DSL.using(conf)
                .select(OFFSET, VALUE_BYTES_FIELD)
                .from(this.queueTable)
                .where(TYPE.eq(queue))
                .and(ROUTING_KEY.isNull())
                .and(condition)
                .orderBy(OFFSET.asc())
                .limit(configuration.pollSize())
                .fetch();

            if (!result.isEmpty()) {
                consumer.accept(result.map(record -> record.get(VALUE_BYTES_FIELD)));
            }

            return result.map(record -> record.get(OFFSET));
        });
    }
}
