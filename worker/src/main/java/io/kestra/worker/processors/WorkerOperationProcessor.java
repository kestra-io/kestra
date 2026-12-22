package io.kestra.worker.processors;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import io.kestra.core.models.Plugin;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.operations.Operation;
import io.kestra.core.operations.OperationError;
import io.kestra.core.operations.OperationOutput;
import io.kestra.core.operations.OperationResult;
import io.kestra.core.operations.OperationSpec;
import io.kestra.core.operations.UntypedOperation;
import io.kestra.core.operations.UntypedOutput;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.core.worker.models.WorkerOperationResult;
import io.kestra.worker.queues.WorkerQueue;

import jakarta.annotation.Nullable;
import io.micronaut.context.ApplicationContext;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs a {@link WorkerOperation}: resolves its plugin, runs it within its timeout and reports how it ended, once.
 */
@Slf4j
public class WorkerOperationProcessor implements WorkerJobProcessor<WorkerOperation> {
    static final Duration FEEDBACK_INTERVAL = Duration.ofSeconds(1);

    private final WorkerContext workerContext;
    @Nullable
    private final String workerName;
    private final PluginRegistry pluginRegistry;
    private final ModelValidator modelValidator;
    private final RunContextInitializer runContextInitializer;
    private final WorkerQueue<WorkerOperationResult> resultQueue;
    private final StorageInterface storage;
    private final ApplicationContext applicationContext;

    private final AtomicBoolean stopping = new AtomicBoolean(false);
    // Whoever gets here first reports the operation: its run, or the worker giving up on it at the timeout.
    private final AtomicBoolean reported = new AtomicBoolean(false);
    private final Object runnerLock = new Object();
    private Thread runner;

    public WorkerOperationProcessor(WorkerContext workerContext,
        @Nullable String workerName,
        PluginRegistry pluginRegistry,
        ModelValidator modelValidator,
        RunContextInitializer runContextInitializer,
        WorkerQueue<WorkerOperationResult> resultQueue,
        StorageInterface storage,
        ApplicationContext applicationContext) {
        this.workerContext = workerContext;
        this.workerName = workerName;
        this.pluginRegistry = pluginRegistry;
        this.modelValidator = modelValidator;
        this.runContextInitializer = runContextInitializer;
        this.resultQueue = resultQueue;
        this.storage = storage;
        this.applicationContext = applicationContext;
    }

    @Override
    public void process(WorkerOperation job) {
        if (isExpired(job)) {
            log.debug("Skipping operation '{}': it expired at {} and nobody waits for it anymore.", job.getOperationId(), job.getExpiresAt());
            report(job, new OperationResult.Expired<>(job.getExpiresAt()));
            return;
        }

        synchronized (runnerLock) {
            runner = Thread.currentThread();
        }
        try {
            report(job, run(job));
        } finally {
            synchronized (runnerLock) {
                runner = null;
            }
            // A timeout interrupts from another thread: clear the flag so it does not follow the pool thread into the next job.
            Thread.interrupted();
        }
    }

    @Override
    public Duration timeout(WorkerOperation job) {
        Duration untilExpiry = Duration.between(Instant.now(), job.getExpiresAt());
        if (untilExpiry.isNegative()) {
            return Duration.ZERO;
        }
        return untilExpiry.compareTo(job.getTimeout()) < 0 ? untilExpiry : job.getTimeout();
    }

    @Override
    public void onTimeout(WorkerOperation job) {
        stopping.set(true);
        report(job, isExpired(job) ? new OperationResult.Expired<>(job.getExpiresAt()) : new OperationResult.TimedOut<>(job.getTimeout()));
        interruptRunner();
    }

    @Override
    public void stop() {
        stopping.set(true);
    }

    @Override
    public void kill() {
        stopping.set(true);
        interruptRunner();
    }

    @Override
    public void signalShutdownInterrupt() {
        kill();
    }

    @SuppressWarnings("unchecked")
    private OperationResult<UntypedOutput> run(WorkerOperation job) {
        Operation<OperationSpec, OperationOutput> operation;
        try {
            operation = (Operation<OperationSpec, OperationOutput>) resolve(job.getOperation());
        } catch (IllegalArgumentException | ConstraintViolationException e) {
            return failed(OperationError.Code.INVALID_OPERATION, e);
        }

        DefaultOperationContext<OperationOutput> context = new DefaultOperationContext<>(
            job,
            workerContext,
            workerName,
            pluginRegistry,
            LoggerFactory.getLogger(operation.getClass()),
            FEEDBACK_INTERVAL,
            resultQueue::put,
            stopping::get,
            runContextInitializer.forOperation(job.getScope()),
            storage,
            applicationContext
        );
        try (MDC.MDCCloseable ignored = MDC.putCloseable("operationId", job.getOperationId())) {
            OperationOutput output = operation.run(context);
            context.flush();
            if (output == null) {
                return new OperationResult.Failed<>(new OperationError(OperationError.Code.OPERATION_FAILED, "The operation ended without an answer."));
            }
            return new OperationResult.Succeeded<>(UntypedOutput.of(output));
        } catch (Exception e) {
            log.debug("Operation '{}' of type '{}' failed", job.getOperationId(), job.getOperation().type(), e);
            return failed(OperationError.Code.OPERATION_FAILED, e);
        } finally {
            context.close();
        }
    }

    private Operation<?, ?> resolve(UntypedOperation untyped) {
        String identifier = untyped.version() == null ? untyped.type() : untyped.type() + ":" + untyped.version();
        Class<? extends Plugin> pluginClass = pluginRegistry.findClassByIdentifier(identifier);
        if (pluginClass == null || !Operation.class.isAssignableFrom(pluginClass)) {
            throw new IllegalArgumentException("No operation of type '%s' is installed on worker '%s'.".formatted(identifier, workerContext.workerId()));
        }

        Map<String, Object> raw = new HashMap<>();
        raw.put("type", untyped.type());
        raw.put("spec", untyped.spec() == null ? Map.of() : untyped.spec());
        Operation<?, ?> operation = (Operation<?, ?>) JacksonMapper.toMap(raw, pluginClass);
        modelValidator.validate(operation);
        return operation;
    }

    private static boolean isExpired(WorkerOperation job) {
        return !Instant.now().isBefore(job.getExpiresAt());
    }

    private void report(WorkerOperation job, OperationResult<UntypedOutput> result) {
        if (reported.compareAndSet(false, true)) {
            resultQueue.put(WorkerOperationResult.ended(job.getOperationId(), job.getScope(), result));
        }
    }

    private void interruptRunner() {
        synchronized (runnerLock) {
            if (runner != null) {
                runner.interrupt();
            }
        }
    }

    private static OperationResult<UntypedOutput> failed(OperationError.Code code, Exception e) {
        String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return new OperationResult.Failed<>(new OperationError(code, message));
    }
}
