package io.kestra.queue.jdbc.client;

import jakarta.annotation.Nullable;

/**
 * Notifies a realtime wake-up mechanism (if the underlying JDBC backend supports one) that a
 * message was published, so subscribers waiting on a {@link io.kestra.queue.poller.QueueWaker}
 * can be woken before their next scheduled poll. Only Postgres provides an implementation (via
 * {@code LISTEN}/{@code NOTIFY}); the bean is absent for other dialects, in which case
 * {@link JdbcQueueClient} skips the call entirely and subscribers fall back to plain polling.
 * <p>
 * This is a pure latency optimization: the caller must remain correct if the notification is
 * silently lost or coalesced away (e.g. no active listener, a listener reconnecting, or a
 * rate-limiting implementation dropping a redundant signal), since durable delivery is guaranteed
 * by the poll + transactional ack path regardless.
 */
public interface QueueChangeNotifier {
    /**
     * Signals that at least one message was published to {@code queueName}. Called once the
     * outermost publish transaction has ended, so a woken subscriber sees the row, unless that
     * transaction was rolled back, in which case it only polls for nothing.
     *
     * @param queueName the published queue name
     * @param routingKey the routing key of the message, {@code null} or empty when it has none
     */
    void notifyChange(String queueName, @Nullable String routingKey);
}
