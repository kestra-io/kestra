package io.kestra.queue.poller;

import java.time.Duration;

/**
 * How a {@link QueuePoller} waits between two polls. An implementation can return early when it knows a message was
 * published, but never later than asked, as polling remains what guarantees the delivery.
 */
@FunctionalInterface
public interface QueueWaker extends AutoCloseable {
    QueueWaker SLEEP = max ->
    {
        Thread.sleep(max);
        return false;
    };

    /**
     * @param max the longest time to wait
     * @return whether it returned because a message was published
     */
    boolean await(Duration max) throws InterruptedException;

    /**
     * Takes the wake-up already pending, if any, so that the next {@link #await(Duration)} does not return for it.
     */
    default boolean takePending() {
        return false;
    }

    @Override
    default void close() {
    }
}
