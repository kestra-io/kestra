package io.kestra.worker;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;
import com.google.common.collect.Comparators;
import com.google.common.util.concurrent.Uninterruptibles;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.runners.DefaultLogEntryEmitter;
import io.kestra.core.runners.LogEntryEmitter;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.queues.WorkerQueueRegistry;

import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/**
 * Implementation of {@link LogEntryEmitter} that emits log entries to intra worker queue {@link WorkerQueue}.
 */
@Singleton
@Requires(property = "kestra.server-type", value = "WORKER")
@Replaces(DefaultLogEntryEmitter.class)
public class WorkerLogEntryEmitter implements LogEntryEmitter {

    private static final Duration MIN_CAPACITY_POLL_INTERVAL = Duration.ofNanos(200_000);
    private static final Duration MAX_CAPACITY_POLL_INTERVAL = Duration.ofMillis(20);

    private final Supplier<WorkerQueue<LogEntry>> workerLogQueue;

    /**
     * Creates a new {@link WorkerLogEntryEmitter} instance;
     *
     * @param workerQueueRegistry The worker queue registry used to retrieve the worker log queue.
     */
    public WorkerLogEntryEmitter(WorkerQueueRegistry workerQueueRegistry) {
        // Lazily retrieve the worker log queue from the registry.
        // Queue is created during the worker initialization, so we need to delay the retrieval until it's available.
        this.workerLogQueue = Suppliers.memoize(() -> workerQueueRegistry.get(LogEntry.class));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public CompletionStage<Void> emits(LogEntry entry) {
        this.workerLogQueue.get().put(entry);
        return CompletableFuture.completedFuture(null);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public CompletionStage<Void> emits(List<LogEntry> entries) {
        entries.forEach(this::emits);
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Waits while the queue is more than half full. Emitting itself never blocks.
     */
    @Override
    public void awaitCapacity() {
        WorkerQueue<LogEntry> queue = this.workerLogQueue.get();
        Duration pollInterval = MIN_CAPACITY_POLL_INTERVAL;
        while (queue.remainingCapacity() * 2 < queue.capacity()) {
            Uninterruptibles.sleepUninterruptibly(pollInterval);
            pollInterval = Comparators.min(pollInterval.multipliedBy(2), MAX_CAPACITY_POLL_INTERVAL);
        }
    }
}
