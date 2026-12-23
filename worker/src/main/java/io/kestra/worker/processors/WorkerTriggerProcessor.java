package io.kestra.worker.processors;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.lang3.time.DurationFormatUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.slf4j.Logger;
import org.slf4j.event.Level;

import com.google.common.base.Throwables;

import io.kestra.core.exceptions.TimeoutExceededException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.conditions.ConditionContext;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.models.triggers.PollingTriggerInterface;
import io.kestra.core.models.triggers.RealtimeTriggerInterface;
import io.kestra.core.models.triggers.TriggerContext;
import io.kestra.core.models.triggers.TriggerEvaluationResult;
import io.kestra.core.models.triggers.TriggerService;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.runners.RunContextLogger;
import io.kestra.core.runners.WorkerTrigger;
import io.kestra.core.server.ServerConfig;
import io.kestra.core.trace.Tracer;
import io.kestra.core.utils.Logs;
import io.kestra.core.worker.models.WorkerTriggerResult;
import io.kestra.worker.WorkerSecurityService;
import io.kestra.worker.processors.internals.WorkerTriggerCallable;
import io.kestra.worker.processors.internals.WorkerTriggerRealtimeCallable;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.services.ExecutionKilledManager;

import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.models.flows.State.Type.FAILED;
import static io.kestra.core.models.flows.State.Type.SUCCESS;

@Slf4j
public class WorkerTriggerProcessor extends AbstractWorkerJobProcessor<WorkerTrigger> {
    private static final Map<String, AtomicInteger> EVALUATE_TRIGGER_RUNNING_COUNT = new ConcurrentHashMap<>();

    private final WorkerQueue<LogEntry> workerLogQueue;
    private final WorkerQueue<WorkerTriggerResult> workerTriggerResultQueue;
    private final RunContextInitializer runContextInitializer;
    private final ServerConfig serverConfig;
    private final Duration pollingTriggerTimeout;

    // Whoever gets here first reports the trigger: the evaluation, or the worker giving up on it.
    private final AtomicBoolean reported = new AtomicBoolean(false);
    private volatile ConditionContext conditionContext;

    public WorkerTriggerProcessor(String workerGroup,
        MetricRegistry metricRegistry,
        WorkerSecurityService workerSecurityService,
        Tracer tracer,
        RunContextInitializer runContextInitializer,
        WorkerQueue<LogEntry> workerLogQueue,
        WorkerQueue<WorkerTriggerResult> workerTriggerResultQueue,
        ExecutionKilledManager executionKilledManager,
        ServerConfig serverConfig,
        Duration pollingTriggerTimeout) {
        super(workerGroup, metricRegistry, workerSecurityService, tracer, executionKilledManager);
        this.workerLogQueue = workerLogQueue;
        this.workerTriggerResultQueue = workerTriggerResultQueue;
        this.runContextInitializer = runContextInitializer;
        this.serverConfig = serverConfig;
        this.pollingTriggerTimeout = pollingTriggerTimeout;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void doProcess(WorkerTrigger workerTrigger) {
        final String[] metricsTags = metricRegistry.tags(workerTrigger, workerGroup);

        this.metricRegistry
            .counter(MetricRegistry.METRIC_WORKER_TRIGGER_STARTED_COUNT, MetricRegistry.METRIC_WORKER_TRIGGER_STARTED_COUNT_DESCRIPTION, metricsTags)
            .increment();

        this.metricRegistry
            .timer(MetricRegistry.METRIC_WORKER_TRIGGER_DURATION, MetricRegistry.METRIC_WORKER_TRIGGER_DURATION_DESCRIPTION, metricsTags)
            .record(() ->
            {
                StopWatch stopWatch = new StopWatch();
                stopWatch.start();

                EVALUATE_TRIGGER_RUNNING_COUNT.computeIfAbsent(
                    workerTrigger.uid(), s -> metricRegistry
                        .gauge(MetricRegistry.METRIC_WORKER_TRIGGER_RUNNING_COUNT, MetricRegistry.METRIC_WORKER_TRIGGER_RUNNING_COUNT_DESCRIPTION, new AtomicInteger(0), metricsTags)
                );

                EVALUATE_TRIGGER_RUNNING_COUNT.get(workerTrigger.uid()).addAndGet(1);

                ConditionContext conditionContext = runContextInitializer.forWorker(workerTrigger);
                TriggerContext triggerContext = TriggerContext.of(workerTrigger);
                RunContext runContext = conditionContext.getRunContext();
                // Published for onTimeout(), which reports the trigger from the worker thread when this one is stuck.
                this.conditionContext = conditionContext;
                try {

                    Logs.logTrigger(
                        workerTrigger.triggerId(),
                        runContext.logger(),
                        Level.INFO,
                        "Type {} started",
                        workerTrigger.getTrigger().getType()
                    );

                    if (workerTrigger.getTrigger() instanceof PollingTriggerInterface pollingTrigger) {
                        WorkerTriggerCallable workerCallable = new WorkerTriggerCallable(runContext, conditionContext, triggerContext, workerTrigger, pollingTrigger);
                        io.kestra.core.models.flows.State.Type state = callJob(workerCallable);

                        // Lost against onTimeout(): reporting here would be a second result for one evaluation.
                        // A force-stop must not report either: the result deletes the running entry, and the
                        // liveness coordinator then has nothing to turn into TriggerWorkerLost. NEVER still
                        // reports, because that strategy is not reclaimed and the trigger would stay locked.
                        // An evaluation that still completed with an event has consumed it, so it is reported.
                        boolean completedWithEvent = state.equals(SUCCESS) && workerCallable.getEvaluate().isPresent();
                        if (!completedWithEvent && deferResultAfterShutdownInterrupt()) {
                            reported.compareAndSet(false, true);
                        } else if (reported.compareAndSet(false, true)) {
                            Throwable exception = workerCallable.getException();
                            if (exception != null || !state.equals(SUCCESS)) {
                                this.handleTriggerError(workerTrigger, triggerContext, conditionContext, exception);
                            }

                            if (!state.equals(FAILED)) {
                                this.publishTriggerExecution(workerTrigger, workerCallable.getEvaluate());
                            }
                        }
                    } else if (workerTrigger.getTrigger() instanceof RealtimeTriggerInterface streamingTrigger) {
                        WorkerTriggerRealtimeCallable workerCallable = new WorkerTriggerRealtimeCallable(
                            runContext,
                            conditionContext,
                            triggerContext,
                            workerTrigger,
                            streamingTrigger,
                            throwable -> this.handleTriggerError(workerTrigger, triggerContext, conditionContext, throwable),
                            result -> this.publishTriggerExecution(workerTrigger, Optional.of(result))
                        );
                        io.kestra.core.models.flows.State.Type state = callJob(workerCallable);

                        // Same as a polling trigger: a force-stop leaves the running entry for TriggerWorkerLost.
                        if (deferResultAfterShutdownInterrupt()) {
                            reported.compareAndSet(false, true);
                        } else if (workerCallable.getException() != null || !state.equals(SUCCESS)) {
                            // here the realtime trigger fail before the publisher being call so we create a fail execution
                            this.handleRealtimeTriggerError(workerTrigger, triggerContext, conditionContext, runContext, workerCallable.getException());
                        } else if (!workerCallable.isErrorReported()) {
                            // The publisher terminated cleanly (stream ended, stop or kill): send a terminal
                            // result so the trigger is unlocked and can be resubmitted. Stream errors are
                            // excluded as they were already reported through the onError callback.
                            this.workerTriggerResultQueue.put(WorkerTriggerResult.of(workerTrigger, null));
                        }
                    }
                } catch (Exception e) {
                    if (deferResultAfterShutdownInterrupt()) {
                        reported.compareAndSet(false, true);
                    } else if (reported.compareAndSet(false, true)) {
                        this.handleTriggerError(workerTrigger, triggerContext, conditionContext, e);
                    }
                } finally {
                    Logs.logTrigger(
                        workerTrigger.triggerId(),
                        runContext.logger(),
                        Level.INFO,
                        "Type {} completed in {}",
                        workerTrigger.getTrigger().getType(),
                        DurationFormatUtils.formatDurationHMS(stopWatch.getTime(TimeUnit.MILLISECONDS))
                    );

                    // A timeout kill interrupts from another thread: clear the flag a plugin may have swallowed,
                    // so it neither breaks cleanup nor follows the pool thread into the next job.
                    Thread.interrupted();
                    runContext.cleanup();
                }

                EVALUATE_TRIGGER_RUNNING_COUNT.get(workerTrigger.uid()).addAndGet(-1);
            }
            );

        metricRegistry
            .counter(MetricRegistry.METRIC_WORKER_TRIGGER_ENDED_COUNT, MetricRegistry.METRIC_WORKER_TRIGGER_ENDED_COUNT_DESCRIPTION, metricsTags)
            .increment();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Duration timeout(WorkerTrigger workerTrigger) {
        return workerTrigger.getTrigger() instanceof PollingTriggerInterface ? pollingTriggerTimeout : null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void onTimeout(WorkerTrigger workerTrigger) {
        if (deferResultAfterShutdownInterrupt()) {
            // The force-stop already owns this trigger. A timeout result would delete its running entry.
            reported.compareAndSet(false, true);
            return;
        }
        if (!reported.compareAndSet(false, true)) {
            // The evaluation returned just as the deadline passed and reported itself.
            return;
        }

        metricRegistry
            .counter(MetricRegistry.METRIC_WORKER_TIMEOUT_COUNT, MetricRegistry.METRIC_WORKER_TIMEOUT_COUNT_DESCRIPTION, metricRegistry.tags(workerTrigger, workerGroup))
            .increment();

        try {
            this.handleTriggerError(workerTrigger, TriggerContext.of(workerTrigger), conditionContext, new TimeoutExceededException(pollingTriggerTimeout));
        } catch (Exception e) {
            Logs.logTrigger(workerTrigger.triggerId(), Level.ERROR, "[date: {}] Failed to report the trigger evaluation timeout", workerTrigger.getData().date(), e);
            this.workerTriggerResultQueue.put(WorkerTriggerResult.of(workerTrigger, null));
        }

        // Reported first: kill() is plugin code too, so one that blocks must not also cost the trigger its result.
        killCurrentCallable();
    }

    /**
     * Whether this evaluation was torn down by a force-stop whose jobs the coordinator will reclaim.
     * Publishing a result would delete the running entry before that reclaim, so the scheduler would
     * see a finished trigger instead of {@code TriggerWorkerLost}.
     */
    private boolean deferResultAfterShutdownInterrupt() {
        return isShutdownInterrupted() && serverConfig.workerTaskRestartStrategy().isRestartable();
    }

    private void handleTriggerError(WorkerTrigger workerTrigger, TriggerContext triggerContext, ConditionContext conditionContext, Throwable e) {
        if (deferResultAfterShutdownInterrupt()) {
            reported.compareAndSet(false, true);
            return;
        }
        String[] tags = metricRegistry.tags(workerTrigger, workerGroup);

        metricRegistry
            .counter(MetricRegistry.METRIC_WORKER_TRIGGER_ERROR_COUNT, MetricRegistry.METRIC_WORKER_TRIGGER_ERROR_COUNT_DESCRIPTION, tags)
            .increment();

        logError(workerTrigger, conditionContext.getRunContext().logger(), e);

        TriggerEvaluationResult result = null;
        if (workerTrigger.getTrigger().isFailOnTriggerError()) {
            result = TriggerService.generateEvaluationResult(
                workerTrigger.getTrigger(), conditionContext, (Output) null
            ).withState(FAILED);
            Execution execution = result.toExecution(workerTrigger.triggerId());
            RunContextLogger.logEntries(Execution.loggingEventFromException(e), LogEntry.of(execution)).forEach(workerLogQueue::put);
        }
        this.workerTriggerResultQueue.put(WorkerTriggerResult.of(workerTrigger, result));
    }

    private void handleRealtimeTriggerError(WorkerTrigger workerTrigger, TriggerContext triggerContext, ConditionContext conditionContext, RunContext runContext, Throwable e) {
        String[] tags = metricRegistry.tags(workerTrigger, workerGroup);

        this.metricRegistry
            .counter(MetricRegistry.METRIC_WORKER_TRIGGER_ERROR_COUNT, MetricRegistry.METRIC_WORKER_TRIGGER_ERROR_COUNT_DESCRIPTION, tags)
            .increment();

        // We create a FAILED result, so the user is aware that the realtime trigger failed to be created
        TriggerEvaluationResult result = TriggerService.generateRealtimeEvaluationResult(
            workerTrigger.getTrigger(), conditionContext, null
        ).withState(FAILED);

        // We create an ERROR log attached to the execution
        Execution execution = result.toExecution(workerTrigger.triggerId());
        Logger logger = runContext.logger();
        Logs.logExecution(
            execution,
            logger,
            Level.ERROR,
            "[date: {}] Realtime trigger failed to be created in the worker with error: {}",
            workerTrigger.getData().date(),
            e != null ? e.getMessage() : "unknown",
            e
        );
        if (logger.isTraceEnabled() && e != null) {
            logger.trace(Throwables.getStackTraceAsString(e));
        }
        this.workerTriggerResultQueue.put(WorkerTriggerResult.of(workerTrigger, result));
    }

    private void publishTriggerExecution(WorkerTrigger workerTrigger, Optional<TriggerEvaluationResult> evaluate) {
        if (evaluate.isEmpty() && deferResultAfterShutdownInterrupt()) {
            reported.compareAndSet(false, true);
            return;
        }
        metricRegistry
            .counter(
                MetricRegistry.METRIC_WORKER_TRIGGER_EXECUTION_COUNT,
                MetricRegistry.METRIC_WORKER_TRIGGER_EXECUTION_COUNT_DESCRIPTION,
                metricRegistry.tags(workerTrigger, workerGroup)
            ).increment();

        if (log.isDebugEnabled()) {
            Logs.logTrigger(
                workerTrigger.triggerId(),
                Level.DEBUG,
                "[type: {}] {}",
                workerTrigger.getTrigger().getType(),
                evaluate.map(result -> "New execution '" + result.executionId() + "'").orElse("Empty evaluation")
            );
        }

        this.workerTriggerResultQueue.put(WorkerTriggerResult.of(workerTrigger, evaluate.orElse(null)));
    }

    private void logError(WorkerTrigger workerTrigger, Logger logger, Throwable e) {
        if (e instanceof InterruptedException || (e != null && e.getCause() instanceof InterruptedException)) {
            Logs.logTrigger(
                workerTrigger.triggerId(),
                logger,
                Level.WARN,
                "[date: {}] Trigger evaluation interrupted in the worker",
                workerTrigger.getData().date()
            );
        } else {
            Logs.logTrigger(
                workerTrigger.triggerId(),
                logger,
                Level.WARN,
                "[date: {}] Trigger evaluation failed in the worker with error: {}",
                workerTrigger.getData().date(),
                e != null ? e.getMessage() : "unknown",
                e
            );
        }

        if (logger.isTraceEnabled() && e != null) {
            logger.trace(Throwables.getStackTraceAsString(e));
        }
    }
}
