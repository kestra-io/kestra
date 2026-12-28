package io.kestra.core.runners;

import java.util.List;
import java.util.concurrent.CompletionStage;

import com.google.common.util.concurrent.Monitor;

import io.kestra.core.models.executions.LogEntry;

/**
 * Measures the log entries waiting to be written by the wrapped emitter, for {@link #awaitCapacity()} to block while they
 * hold too much memory. Emitting itself never blocks, as it happens under the lock of the logger, which the thread killing
 * or cleaning up a task also needs.
 */
class BoundedLogEntryEmitter implements LogEntryEmitter {
    private static final long BYTES_PER_ENTRY = 1024;

    private final LogEntryEmitter delegate;
    private final Monitor monitor = new Monitor(true);
    private final Monitor.Guard hasCapacity;
    private long pendingBytes = 0;

    BoundedLogEntryEmitter(LogEntryEmitter delegate, long maxPendingBytes) {
        this.delegate = delegate;
        this.hasCapacity = monitor.newGuard(() -> pendingBytes < maxPendingBytes);
    }

    @Override
    public CompletionStage<Void> emits(LogEntry entry) {
        return emits(List.of(entry));
    }

    @Override
    public CompletionStage<Void> emits(List<LogEntry> entries) {
        long bytes = entries.stream().mapToLong(BoundedLogEntryEmitter::sizeOf).sum();
        addPending(bytes);
        try {
            return delegate.emits(entries).whenComplete((ignored, throwable) -> addPending(-bytes));
        } catch (Throwable e) {
            addPending(-bytes);
            throw e;
        }
    }

    @Override
    public void awaitCapacity() {
        delegate.awaitCapacity();
        // Uninterruptible, as an interrupted thread that keeps reading the output of a script would no longer be slowed down.
        monitor.enterWhenUninterruptibly(hasCapacity);
        monitor.leave();
    }

    private void addPending(long bytes) {
        monitor.enter();
        try {
            pendingBytes += bytes;
        } finally {
            monitor.leave();
        }
    }

    private static long sizeOf(LogEntry entry) {
        return BYTES_PER_ENTRY + (entry.getMessage() == null ? 0 : 2L * entry.getMessage().length());
    }
}
