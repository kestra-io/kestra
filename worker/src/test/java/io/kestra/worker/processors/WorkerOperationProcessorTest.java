package io.kestra.worker.processors;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import io.kestra.core.async.AsyncOperationProcessedEvent.Progress;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.operations.OperationError;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.OperationScope;
import io.kestra.core.operations.UntypedOperation;
import io.kestra.core.operations.UntypedOutput;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.EchoWorkerOperation;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.core.worker.models.WorkerOperationResult;
import io.kestra.worker.queues.InMemoryWorkerQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerOperationProcessorTest {
    private static final String PING = EchoWorkerOperation.class.getName();
    private static final OperationScope SCOPE = new OperationScope.Tenant("main");

    private final InMemoryWorkerQueue<WorkerOperationResult> results = new InMemoryWorkerQueue<>(100);
    private final PluginRegistry pluginRegistry = mock(PluginRegistry.class);

    @Test
    void shouldReportTheAnswerWhenTheOperationSucceeds() throws InterruptedException {
        WorkerOperationProcessor processor = processor();

        processor.process(job(ping("hello", null), Duration.ofSeconds(10)));

        OperationResult<UntypedOutput> result = terminalResults().getFirst().result();
        assertThat(result).isInstanceOf(OperationResult.Succeeded.class);
        EchoWorkerOperation.Output output = ((OperationResult.Succeeded<UntypedOutput>) result).output().as(EchoWorkerOperation.Output.class);
        assertThat(output.message()).isEqualTo("hello");
        assertThat(output.workerId()).isEqualTo("worker-1");
        assertThat(output.workerName()).isEqualTo("worker-name");
    }

    @Test
    void shouldReportAnInvalidOperationWhenItsTypeIsNotInstalled() throws InterruptedException {
        processor().process(job(new UntypedOperation("io.kestra.Unknown", null, Map.of()), Duration.ofSeconds(10)));

        OperationResult<UntypedOutput> result = terminalResults().getFirst().result();
        assertThat(result).isInstanceOfSatisfying(
            OperationResult.Failed.class,
            failed -> assertThat(failed.error().code()).isEqualTo(OperationError.Code.INVALID_OPERATION)
        );
    }

    @Test
    void shouldReportOnlyTheTimeoutWhenTheOperationOutlivesIt() throws Exception {
        WorkerOperationProcessor processor = processor();
        WorkerOperation job = job(ping(null, Duration.ofMinutes(1)), Duration.ofSeconds(1));

        CompletableFuture<Void> running = CompletableFuture.runAsync(() -> processor.process(job));
        await().atMost(Duration.ofSeconds(5)).until(() -> results.size() > 0);
        processor.onTimeout(job);
        running.get(5, TimeUnit.SECONDS);

        List<WorkerOperationResult> terminal = terminalResults();
        assertThat(terminal).hasSize(1);
        assertThat(terminal.getFirst().result()).isEqualTo(new OperationResult.TimedOut<>(Duration.ofSeconds(1)));
    }

    @Test
    void shouldReportExpiredWithoutRunningWhenNobodyWaitsForItAnymore() throws InterruptedException {
        Instant expiresAt = Instant.now().minusSeconds(1);

        processor().process(job(ping("late", null), Duration.ofSeconds(10), expiresAt));

        assertThat(drain()).extracting(WorkerOperationResult::result).containsExactly(new OperationResult.Expired<>(expiresAt));
    }

    @Test
    void shouldStopAtItsExpiryWhenItComesBeforeTheTimeout() {
        WorkerOperationProcessor processor = processor();
        WorkerOperation job = job(ping(null, null), Duration.ofMinutes(10), Instant.now().plusSeconds(2));

        assertThat(processor.timeout(job)).isLessThanOrEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void shouldReportExpiredWhenStoppedAtItsExpiry() throws InterruptedException {
        Instant expiresAt = Instant.now().minusMillis(1);
        WorkerOperation job = job(ping(null, null), Duration.ofMinutes(10), expiresAt);

        processor().onTimeout(job);

        assertThat(terminalResults()).extracting(WorkerOperationResult::result).containsExactly(new OperationResult.Expired<>(expiresAt));
    }

    @Test
    void shouldCoalesceFeedbackThenFlushTheLastUpdate() {
        List<WorkerOperationResult> sent = new ArrayList<>();
        DefaultOperationContext.CoalescingFeedback<EchoWorkerOperation.Output> feedback = new DefaultOperationContext.CoalescingFeedback<>("op", SCOPE, Duration.ofHours(1), sent::add);

        feedback.updateProgress(1, 3);
        feedback.updateProgress(2, 3);
        feedback.updateProgress(3, 3);
        feedback.flush();

        assertThat(sent).extracting(WorkerOperationResult::progress).containsExactly(new Progress(1, 3), new Progress(3, 3));
    }

    private WorkerOperationProcessor processor() {
        when(pluginRegistry.findClassByIdentifier(PING)).thenAnswer(ignored -> EchoWorkerOperation.class);
        RunContextInitializer runContextInitializer = mock(RunContextInitializer.class);
        when(runContextInitializer.forOperation(any())).thenReturn(mock(RunContext.class, RETURNS_DEEP_STUBS));
        return new WorkerOperationProcessor(
            new WorkerContext("worker-1", "group-1", 1), "worker-name", pluginRegistry, mock(ModelValidator.class), runContextInitializer, results, mock(StorageInterface.class), mock(ApplicationContext.class)
        );
    }

    private static UntypedOperation ping(String message, Duration delay) {
        return UntypedOperation.of(PING, new EchoWorkerOperation.Spec(message, delay));
    }

    private static WorkerOperation job(UntypedOperation operation, Duration timeout) {
        return job(operation, timeout, Instant.now().plus(Duration.ofHours(1)));
    }

    private static WorkerOperation job(UntypedOperation operation, Duration timeout, Instant expiresAt) {
        return WorkerOperation.builder()
            .operationId("op")
            .scope(SCOPE)
            .operation(operation)
            .timeout(timeout)
            .expiresAt(expiresAt)
            .build();
    }

    private List<WorkerOperationResult> terminalResults() throws InterruptedException {
        return drain().stream().filter(WorkerOperationResult::isTerminal).toList();
    }

    private List<WorkerOperationResult> drain() throws InterruptedException {
        return results.poll(100, Duration.ZERO);
    }
}
