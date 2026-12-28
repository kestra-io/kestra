package io.kestra.worker.queues;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Default in-memory {@link WorkerQueue} based on {@link LinkedBlockingQueue}.
 *
 * @param <T> the event type.
 */
public class InMemoryWorkerQueue<T> implements WorkerQueue<T> {

    private final int capacity;
    private final LinkedBlockingQueue<T> queue;

    public InMemoryWorkerQueue(int capacity) {
        this(capacity, capacity);
    }

    private InMemoryWorkerQueue(int capacity, int bound) {
        this.capacity = capacity;
        this.queue = new LinkedBlockingQueue<>(bound);
    }

    /**
     * Creates a queue whose {@link #put} never blocks: {@code capacity} is only what {@link #remainingCapacity()} is measured
     * against, for the producers able to wait to do so.
     */
    static <T> InMemoryWorkerQueue<T> nonBlocking(int capacity) {
        return new InMemoryWorkerQueue<>(capacity, Integer.MAX_VALUE);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public T poll(Duration timeout) throws InterruptedException {
        return queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<T> poll(int maxMessages, Duration timeout) throws InterruptedException {
        // Wait for the first element with timeout
        T first = queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (first == null) {
            return List.of();
        }

        List<T> results = new ArrayList<>();
        results.add(first);

        if (maxMessages == 1) {
            return results;
        }

        // Drain additional elements up to maxMessages - 1 (non-blocking)
        queue.drainTo(results, maxMessages - 1);

        return results;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void put(T event) {
        boolean interrupted = false;
        boolean enqueued = false;
        while (!enqueued) {
            try {
                this.queue.put(event);
                enqueued = true;
            } catch (InterruptedException e) {
                // Preserve interrupt status and retry until the event is enqueued
                // This is critical because worker threads may have their interrupt flag set
                // after a task timeout/kill, but the result must still be enqueued.
                interrupted = true;
            }
        }
        if (interrupted) {
            // Restore interrupt status after successfully enqueuing the event
            Thread.currentThread().interrupt();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int remainingCapacity() {
        return Math.max(0, this.capacity - this.queue.size());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int capacity() {
        return this.capacity;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int size() {
        return this.queue.size();
    }
}
