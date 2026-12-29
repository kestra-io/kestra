package io.kestra.core.queues;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.queues.event.Event;
import io.kestra.core.utils.Either;

/**
 * A subscriber for consuming messages from a queue.
 * <p>
 * This interface provides methods to subscribe to a queue, pause and resume message consumption,
 * and close the subscriber when no longer needed.
 *
 * @param <T> the type of event this subscriber handles
 */
public interface QueueSubscriber<T extends Event> {
    /**
     * Starts a subscription to consume messages one by one from the queue.
     *
     * @param consumer the consumer that will process messages; receives either a successfully
     *        deserialized event or a {@link DeserializationException}
     * @return this subscriber instance for method chaining
     *
     * @see #subscribeBatch(Consumer)
     */
    QueueSubscriber<T> subscribe(Consumer<Either<T, DeserializationException>> consumer);

    /**
     * Starts a subscription to consume messages in batch from the queue.
     *
     * @param consumer the consumer that will process messages; receives a list of either a successfully
     *        deserialized event or a {@link DeserializationException}
     * @return this subscriber instance for method chaining
     *
     * @see #subscribe(Consumer)
     */
    default QueueSubscriber<T> subscribeBatch(Consumer<List<Either<T, DeserializationException>>> consumer) {
        return subscribe(either -> consumer.accept(List.of(either)));
    }

    /**
     * Same as {@link #subscribeBatch(Consumer)}, reading no more messages than the consumer can handle.
     * A failed batch is not replayed one by one. Implementors without support for it deliver messages one at a time.
     *
     * @param maxMessages evaluated before each read; at least one message is read whatever its value
     */
    default QueueSubscriber<T> subscribeBatch(Consumer<List<Either<T, DeserializationException>>> consumer, IntSupplier maxMessages) {
        return subscribe(either -> consumer.accept(List.of(either)));
    }

    /**
     * Pauses this subscriber, temporarily stopping message consumption.
     * <p>
     * This method is idempotent: calling it when already paused has no effect.
     * Messages will not be consumed until {@link #resume()} is called.
     *
     * @see #isPaused()
     * @see #resume()
     */
    void pause();

    /**
     * Whether this subscriber is currently paused.
     *
     * @return true if the subscriber is paused, false otherwise.
     *
     * @see #pause()
     * @see #resume()
     */
    boolean isPaused();

    /**
     * Resumes this subscriber if currently paused.
     * <p>
     * This method is idempotent: calling it when already running has no effect.
     *
     * @see #isPaused()
     * @see #pause()
     */
    void resume();

    /**
     * Closes this subscriber and releases any associated resources.
     * <p>
     * If the subscriber is paused, it will be resumed before closing to allow
     * any blocked threads to complete. This method blocks until the subscriber
     * has fully stopped.
     */
    void close();

    /**
     * Returns whether this subscriber is currently active (subscribed and not yet closed).
     *
     * @return true if active; false if not yet started or already closed
     */
    default boolean isActive() {
        return true;
    }
}
