package io.kestra.core.runners;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.LogEntry;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedLogEntryEmitterTest {
    private final List<CompletableFuture<Void>> pending = new CopyOnWriteArrayList<>();
    private final BoundedLogEntryEmitter emitter = new BoundedLogEntryEmitter(new PendingEmitter(), 2 * 1024);

    @Test
    void shouldBlockUntilAPendingEntryIsWrittenWhenFull() throws Exception {
        // Given
        emitter.emits(entry("first"));
        emitter.emits(entry("second"));

        // When
        Thread script = Thread.ofVirtual().start(emitter::awaitCapacity);

        // Then
        assertThat(script.join(Duration.ofMillis(300))).isFalse();
        pending.getFirst().complete(null);
        assertThat(script.join(Duration.ofSeconds(5))).isTrue();
    }

    @Test
    void shouldFreeTheSpaceOfAnEntryThatFailedToBeWritten() throws Exception {
        // Given
        emitter.emits(List.of(entry("first"), entry("second")));
        pending.getFirst().completeExceptionally(new IllegalStateException("the database refused the message"));

        // When
        Thread script = Thread.ofVirtual().start(emitter::awaitCapacity);

        // Then
        assertThat(script.join(Duration.ofSeconds(5))).isTrue();
    }

    @Test
    void shouldNeverBlockTheThreadThatEmitsWhenFull() throws Exception {
        // Given
        emitter.emits(entry("a".repeat(100 * 1024)));

        // When
        Thread kill = Thread.ofVirtual().start(() -> emitter.emits(entry("Container was killed.")));

        // Then
        assertThat(kill.join(Duration.ofSeconds(5))).isTrue();
        assertThat(pending).hasSize(2);
    }

    private static LogEntry entry(String message) {
        return LogEntry.builder().message(message).build();
    }

    private class PendingEmitter implements LogEntryEmitter {
        @Override
        public CompletionStage<Void> emits(LogEntry entry) {
            return emits(List.of(entry));
        }

        @Override
        public CompletionStage<Void> emits(List<LogEntry> entries) {
            CompletableFuture<Void> written = new CompletableFuture<>();
            pending.add(written);
            return written;
        }
    }
}
