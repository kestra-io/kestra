package io.kestra.worker.processors;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import io.kestra.core.async.AsyncOperationProcessedEvent.Progress;
import io.kestra.core.models.property.Property;
import io.kestra.core.operations.Feedback;
import io.kestra.core.operations.OperationContext;
import io.kestra.core.operations.OperationOutput;
import io.kestra.core.operations.OperationScope;
import io.kestra.core.operations.UntypedOutput;
import io.kestra.core.operations.WorkerInfo;
import io.kestra.core.plugins.PluginRegistry;
import io.kestra.core.plugins.RegisteredPlugin;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextProperty;
import io.kestra.core.runners.WorkerOperation;
import io.kestra.core.runners.WorkingDir;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.core.worker.models.WorkerOperationResult;

import io.micronaut.context.ApplicationContext;
import jakarta.annotation.Nullable;

final class DefaultOperationContext<O extends OperationOutput> implements OperationContext<O>, AutoCloseable {
    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*$");

    private final WorkerOperation job;
    private final WorkerInfo worker;
    private final Logger logger;
    private final CoalescingFeedback<O> feedback;
    private final BooleanSupplier stopping;
    private final RunContext runContext;
    private final StorageInterface storage;
    private final ApplicationContext applicationContext;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    DefaultOperationContext(WorkerOperation job,
        WorkerContext workerContext,
        @Nullable String workerName,
        PluginRegistry pluginRegistry,
        Logger logger,
        Duration feedbackInterval,
        Consumer<WorkerOperationResult> sink,
        BooleanSupplier stopping,
        RunContext runContext,
        StorageInterface storage,
        ApplicationContext applicationContext) {
        this.job = job;
        this.worker = new DefaultWorkerInfo(workerContext, workerName, pluginRegistry);
        this.logger = logger;
        this.feedback = new CoalescingFeedback<>(job.getOperationId(), job.getScope(), feedbackInterval, sink);
        this.stopping = stopping;
        this.runContext = runContext;
        this.storage = storage;
        this.applicationContext = applicationContext;
    }

    @Override
    public String operationId() {
        checkOpen();
        return job.getOperationId();
    }

    @Override
    public OperationScope scope() {
        checkOpen();
        return job.getScope();
    }

    @Override
    public WorkerInfo worker() {
        checkOpen();
        return worker;
    }

    @Override
    public Logger logger() {
        checkOpen();
        return logger;
    }

    @Override
    public Feedback<O> feedback() {
        checkOpen();
        return feedback;
    }

    @Override
    public WorkingDir workingDir() {
        checkOpen();
        return runContext.workingDir();
    }

    @Override
    public <T> RunContextProperty<T> render(Property<T> property) {
        checkOpen();
        return runContext.render(property);
    }

    @Override
    public URI attach(String name, Path file) throws IOException {
        checkOpen();
        OperationScope scope = job.getScope();
        String namespace = switch (scope) {
            case OperationScope.Instance _ -> throw new UnsupportedOperationException(
                "Operation '%s' cannot attach file '%s': an operation of the instance has no storage to keep it in.".formatted(job.getOperationId(), name)
            );
            case OperationScope.Tenant _ -> null;
            case OperationScope.Namespace target -> target.namespace();
            case OperationScope.Flow target -> target.namespace();
        };
        if (name == null || !FILE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                "'%s' is not a valid file name for an operation: use letters, digits, dots, dashes and underscores, starting with a letter or a digit.".formatted(name)
            );
        }

        try (InputStream data = Files.newInputStream(file)) {
            return storage.put(scope.tenantId(), namespace, StorageContext.operationRootUri(namespace, job.getOperationId()).resolve(name), data);
        }
    }

    @Override
    public <T> T service(Class<T> type) {
        checkOpen();
        return applicationContext.getBean(type);
    }

    @Override
    public boolean isStopping() {
        return stopping.getAsBoolean();
    }

    /**
     * Sends the update still held back by the coalescing, so observers see the last state before the result.
     */
    void flush() {
        feedback.flush();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            try {
                runContext.workingDir().cleanup();
            } catch (IOException e) {
                logger.warn("Unable to delete the working directory of operation '{}'.", job.getOperationId(), e);
            }
        }
    }

    private void checkOpen() {
        if (closed.get()) {
            throw new IllegalStateException("The context of operation '%s' is no longer valid: its run has ended.".formatted(job.getOperationId()));
        }
    }

    private record DefaultWorkerInfo(WorkerContext workerContext, @Nullable String name, PluginRegistry pluginRegistry) implements WorkerInfo {
        @Override
        public String id() {
            return workerContext.workerId();
        }

        @Nullable
        @Override
        public String groupId() {
            return workerContext.workerGroupId();
        }

        @Override
        public List<InstalledPlugin> plugins() {
            return pluginRegistry.plugins().stream()
                .map(DefaultWorkerInfo::installedPlugin)
                .toList();
        }

        private static InstalledPlugin installedPlugin(RegisteredPlugin plugin) {
            return new InstalledPlugin(plugin.name(), plugin.group(), plugin.version());
        }
    }

    /**
     * Sends at most one update per interval, the last value winning, so a plugin can report inside a loop.
     */
    static final class CoalescingFeedback<O extends OperationOutput> implements Feedback<O> {
        private final String operationId;
        private final OperationScope scope;
        private final long intervalNanos;
        private final Consumer<WorkerOperationResult> sink;

        private Progress progress;
        private UntypedOutput partial;
        private boolean pending;
        private long lastSentNanos;
        private boolean sentOnce;

        CoalescingFeedback(String operationId, OperationScope scope, Duration interval, Consumer<WorkerOperationResult> sink) {
            this.operationId = operationId;
            this.scope = scope;
            this.intervalNanos = interval.toNanos();
            this.sink = Objects.requireNonNull(sink);
        }

        @Override
        public synchronized void updateProgress(long workDone, long totalWork) {
            progress = new Progress(workDone, totalWork);
            pending = true;
            sendIfDue();
        }

        @Override
        public synchronized void updateValue(O intermediate) {
            partial = UntypedOutput.of(intermediate);
            pending = true;
            sendIfDue();
        }

        synchronized void flush() {
            if (pending) {
                send(System.nanoTime());
            }
        }

        private void sendIfDue() {
            long now = System.nanoTime();
            if (!sentOnce || now - lastSentNanos >= intervalNanos) {
                send(now);
            }
        }

        private void send(long now) {
            sink.accept(WorkerOperationResult.running(operationId, scope, progress, partial));
            pending = false;
            sentOnce = true;
            lastSentNanos = now;
        }
    }
}
