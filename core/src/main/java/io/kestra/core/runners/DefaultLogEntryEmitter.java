package io.kestra.core.runners;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.DispatchQueueInterface;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@Requires(property = "kestra.queue.type")
public class DefaultLogEntryEmitter implements LogEntryEmitter {

    private final DispatchQueueInterface<LogEntry> logQueue;
    private final BroadcastQueueInterface<FollowLogEvent> followLogQueue;

    @Inject
    public DefaultLogEntryEmitter(DispatchQueueInterface<LogEntry> logQueue,
        BroadcastQueueInterface<FollowLogEvent> followLogQueue) {
        this.logQueue = logQueue;
        this.followLogQueue = followLogQueue;
    }

    @Override
    public CompletionStage<Void> emits(LogEntry entry) {
        return bothOf(this.logQueue.emitAsync(entry), this.followLogQueue.emitAsync(FollowLogEvent.from(entry)));
    }

    @Override
    public CompletionStage<Void> emits(List<LogEntry> entries) {
        return bothOf(this.logQueue.emitAsync(entries), this.followLogQueue.emitAsync(entries.stream().map(FollowLogEvent::from).toList()));
    }

    private static CompletionStage<Void> bothOf(CompletionStage<Void> log, CompletionStage<Void> followLog) {
        return CompletableFuture.allOf(log.toCompletableFuture(), followLog.toCompletableFuture());
    }
}
