package io.kestra.worker;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.awaitility.core.ConditionTimeoutException;

import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.runners.WorkerJob;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTrigger;
import io.kestra.core.server.AbstractService;
import io.kestra.core.server.Metric;
import io.kestra.core.server.ServerConfig;
import io.kestra.core.server.ServiceStateChangeEvent;
import io.kestra.core.server.ServiceType;
import io.kestra.core.services.MaintenanceService;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.Disposable;
import io.kestra.core.worker.WorkerGroups;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.worker.fetchers.JobFetcher;
import io.kestra.worker.queues.MonitoredWorkerQueue;
import io.kestra.worker.senders.WorkerIOSender;

import io.micronaut.context.event.ApplicationEventPublisher;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.server.Service.ServiceState.TERMINATED_FORCED;
import static io.kestra.core.server.Service.ServiceState.TERMINATED_GRACEFULLY;

/**
 * Common base class for worker-like services that:
 * <ul>
 * <li>fetch worker jobs through a {@link JobFetcher} (gRPC pull or direct
 * queue subscription);</li>
 * <li>execute them through a per-instance {@link WorkerJobExecutor};</li>
 * <li>forward emitted events (results, logs, metrics) through a list of
 * {@link WorkerIOSender}s (gRPC senders or direct-queue senders);</li>
 * <li>react to maintenance mode by pausing / resuming the fetcher.</li>
 * </ul>
 * <p>
 * Subclasses customize <em>which</em> fetcher and which IO senders are used,
 * and how the effective {@code workerGroupId} for the {@link WorkerContext} is
 * resolved (gRPC handshake for {@link WorkerAgent}, a fixed reserved id for
 * the {@code SystemWorker}). Everything else is shared.
 */
@Slf4j
public abstract class AbstractWorker extends AbstractService {

    // Keeps the shutdown wait outliving the executor shutdown it observes, so the two deadlines never
    // expire together and race on the resulting state. Must stay above the wait's poll interval.
    private static final Duration FORCED_SHUTDOWN_MARGIN = Duration.ofSeconds(5);

    protected final MetricRegistry metricRegistry;
    protected final ServerConfig serverConfig;
    protected final MaintenanceService maintenanceService;

    protected final WorkerJobExecutor workerJobExecutor;
    protected final JobFetcher jobFetcher;
    protected final List<WorkerIOSender> workerIOSenders;
    protected final ExecutorService workerIOThreadsExecutor;

    protected final AtomicBoolean skipGracefulTermination = new AtomicBoolean(false);

    // Thread-safe: populated by start() but iterated from doStop()/stopNow() on other threads.
    protected final List<Disposable> disposables = new CopyOnWriteArrayList<>();

    protected String workerGroupId;

    // Single per-Worker meter deriving the task completion rate from worker.ended.count.
    private RateMeter rateMeter;

    protected AbstractWorker(
        final String id,
        final ServiceType serviceType,
        final ApplicationEventPublisher<ServiceStateChangeEvent> eventPublisher,
        final WorkerJobExecutor workerJobExecutor,
        final JobFetcher jobFetcher,
        final List<? extends WorkerIOSender> workerIOSenders,
        final MaintenanceService maintenanceService,
        final MetricRegistry metricRegistry,
        final ServerConfig serverConfig,
        final String ioThreadNamePrefix) {
        super(id, serviceType, eventPublisher);
        this.workerJobExecutor = workerJobExecutor;
        this.jobFetcher = jobFetcher;
        this.workerIOSenders = List.copyOf(workerIOSenders);
        this.maintenanceService = maintenanceService;
        this.metricRegistry = metricRegistry;
        this.serverConfig = serverConfig;
        this.workerIOThreadsExecutor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name(ioThreadNamePrefix, 0).factory()
        );
    }

    /**
     * Resolve the Worker Queue id used to build the {@link WorkerContext}.
     * <p>
     * Called once during {@link #start(int)}. Subclasses may perform a gRPC
     * handshake here ({@link WorkerAgent}) or simply return a fixed reserved
     * id (SystemWorker).
     *
     * @return the resolved Worker Queue id; the controller normalizes the
     *         absent case to {@link WorkerGroups#DEFAULT_ID} so this value is
     *         always set.
     */
    protected abstract String resolveWorkerGroupId();

    /**
     * Returns how many fetched jobs this worker buffers while all its threads are busy, which also bounds the
     * permits it advertises. Defaults to the thread count.
     */
    protected int jobBufferSize(int numThreads) {
        return numThreads;
    }

    /**
     * Starts the worker.
     */
    public void start(int numThreads) {
        guardedStart(() -> doStart(numThreads), () ->
        {
            setState(maintenanceService.isInMaintenanceMode() ? ServiceState.MAINTENANCE : ServiceState.RUNNING);
            log.info("Worker started with {} thread(s)", numThreads);
        });
    }

    private void doStart(int numThreads) {
        // May block for a while: WorkerAgent performs a gRPC handshake with the controller here.
        // A stop() requested during that window waits (bounded) for this method to complete, then
        // tears down everything it created.
        this.workerGroupId = resolveWorkerGroupId();

        this.setState(ServiceState.CREATED);

        int jobBufferSize = jobBufferSize(numThreads);

        // create metrics to store thread count, pending jobs and running jobs, so we can have autoscaling easily
        this.metricRegistry.gauge(
            MetricRegistry.METRIC_WORKER_JOB_THREAD_COUNT,
            MetricRegistry.METRIC_WORKER_JOB_THREAD_COUNT_DESCRIPTION,
            numThreads,
            metricRegistry.workerGroupTags(workerGroupId)
        );
        // Total max in-flight capacity = executing threads + buffered jobs. This is the
        // authoritative figure the controller uses for reservation math, and what the
        // UI should display as the worker's "capacity total".
        this.metricRegistry.gauge(
            MetricRegistry.METRIC_WORKER_MAX_CONCURRENCY,
            MetricRegistry.METRIC_WORKER_MAX_CONCURRENCY_DESCRIPTION,
            numThreads + jobBufferSize,
            metricRegistry.workerGroupTags(workerGroupId)
        );
        // Tasks-completed throughput (tasks/s), surfaced in the Worker Group UI. The
        // rate is derived from the existing worker.ended.count counter and sampled on
        // each heartbeat (see getMetrics) — no extra metric is registered.
        this.rateMeter = new RateMeter(metricRegistry, workerGroupId);

        WorkerContext workerContext = new WorkerContext(getId(), workerGroupId, numThreads, jobBufferSize);

        disposables.add(maintenanceService.listen(new MaintenanceService.MaintenanceListener() {
            @Override
            public void onMaintenanceModeEnter() {
                enterMaintenance();
            }

            @Override
            public void onMaintenanceModeExit() {
                exitMaintenance();
            }
        }));

        // Initialize and start all WorkerIO senders
        workerIOSenders.forEach(sender -> sender.init(workerContext));
        workerIOSenders.forEach(workerIOThreadsExecutor::submit);

        workerJobExecutor.start(workerContext);

        boolean inMaintenanceMode = maintenanceService.isInMaintenanceMode();
        if (inMaintenanceMode) {
            // In maintenance mode, do not fetch new jobs but accept the ones already in flight
            jobFetcher.pause();
        }

        // The controller dispatches jobs to any connected stream regardless of the worker's state.
        // Don't start fetching when a stop is already pending.
        if (isStopRequested()) {
            log.info("Worker stop is pending, not starting the job fetcher");
            return;
        }
        jobFetcher.init(workerContext);
        workerIOThreadsExecutor.submit(jobFetcher);
    }

    private void enterMaintenance() {
        this.jobFetcher.pause();
        this.workerJobExecutor.stopRealtimeTriggers();
        this.setState(ServiceState.MAINTENANCE);
    }

    private void exitMaintenance() {
        this.jobFetcher.resume();
        this.setState(ServiceState.RUNNING);
    }

    /**
     * Gets the list of jobs currently running.
     */
    public List<WorkerJob> getRunningJobs() {
        return workerJobExecutor.getRunningJobs();
    }

    @Override
    public Set<Metric> getMetrics() {
        if (this.metricRegistry == null) {
            return Collections.emptySet();
        }

        Stream<String> metrics = Stream.of(
            MetricRegistry.METRIC_WORKER_JOB_THREAD_COUNT,
            MetricRegistry.METRIC_WORKER_MAX_CONCURRENCY,
            MetricRegistry.METRIC_WORKER_RUNNING_COUNT,
            MonitoredWorkerQueue.QUEUE_SIZE,
            MonitoredWorkerQueue.QUEUE_REMAINING_CAPACITY
        );

        String ownGroup = WorkerGroups.normalize(this.workerGroupId);
        // Only expose worker-level (global) gauges in the heartbeat.
        Set<Metric> result = metrics
            .flatMap(metric -> metricRegistry.findGauges(metric).stream())
            .filter(gauge -> ownGroup.equals(gauge.getId().getTag(MetricRegistry.TAG_WORKER_GROUP)))
            .filter(
                gauge -> gauge.getId().getTag(MetricRegistry.TAG_TENANT_ID) == null
                    && gauge.getId().getTag(MetricRegistry.TAG_NAMESPACE_ID) == null
            )
            .map(Metric::of)
            .collect(Collectors.toSet());

        // Task completion rate (tasks/s). Sampled here rather than registered as a
        // Micrometer gauge — the heartbeat is the only consumer, and getMetrics() is
        // serialized by the liveness manager so the meter is sampled single-threaded.
        if (rateMeter != null) {
            result.add(
                new Metric(
                    MetricRegistry.METRIC_WORKER_TASKS_RATE,
                    "GAUGE",
                    MetricRegistry.METRIC_WORKER_TASKS_RATE_DESCRIPTION,
                    null,
                    List.of(new Metric.Tag(MetricRegistry.TAG_WORKER_GROUP, ownGroup)),
                    rateMeter.sampleRatePerSecond()
                )
            );
        }

        return result;
    }

    @Override
    protected Map<String, Object> getProperties() {
        Map<String, Object> properties = new HashMap<>();
        properties.put(WorkerGroups.SERVICE_PROPS_KEY, workerGroupId);
        return properties;
    }

    @Override
    protected ServiceState doStop() {
        disposables.forEach(Disposable::dispose);

        // Stop fetching new jobs
        this.jobFetcher.stop(Duration.ZERO);

        // Pause the executor so no new jobs are started while we wind down
        this.workerJobExecutor.pause();

        final boolean terminatedGracefully;
        if (!skipGracefulTermination.get()) {
            terminatedGracefully = waitForJobsCompletion(serverConfig.terminationGracePeriod());
        } else {
            log.info("Terminating now and skip waiting for job completions.");
            this.workerJobExecutor.shutdownNow();
            terminatedGracefully = false;
        }

        stopAllWorkerIOThreads();

        if (terminatedGracefully && workerIOSenders.stream().anyMatch(WorkerIOSender::hasUndeliveredResults)) {
            log.warn("Some job results may not have reached the controller, so the worker reports a forced termination rather than a graceful one.");
            return TERMINATED_FORCED;
        }
        return terminatedGracefully ? TERMINATED_GRACEFULLY : TERMINATED_FORCED;
    }

    /**
     * Stop the worker immediately, without waiting for job completion.
     * <p>
     * Killing the threads is not enough. The process-wide liveness heartbeat keeps
     * refreshing whichever worker is still registered as {@code RUNNING}, so a worker
     * that only stops its own threads stays alive to the coordinator and its triggers
     * are never released. {@link #stop()} with graceful termination skipped publishes
     * {@code TERMINATED_FORCED}, which stops that heartbeat.
     */
    public void stopNow() {
        log.info("Stopping now");
        skipGracefulTermination(true);
        stop();
    }

    private void stopAllWorkerIOThreads() {
        workerIOSenders.forEach(WorkerIOSender::stop);

        workerIOThreadsExecutor.shutdown();
        try {
            if (!workerIOThreadsExecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                log.warn("WorkerIO senders did not terminate gracefully, forcing shutdown");
                workerIOThreadsExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            log.error("Interrupted while waiting for Worker IO thread termination", e);
            workerIOThreadsExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private boolean waitForJobsCompletion(final Duration timeout) {
        final Instant deadline = Instant.now().plus(timeout);
        final AtomicReference<ServiceState> shutdownState = new AtomicReference<>();

        Thread.ofVirtual().name("worker-shutdown").start(
            () ->
            {
                try {
                    long remaining = Math.max(0, Instant.now().until(deadline, ChronoUnit.MILLIS));
                    boolean gracefullyShutdown = this.workerJobExecutor.shutdown(Duration.ofMillis(remaining));
                    shutdownState.set(gracefullyShutdown ? TERMINATED_GRACEFULLY : TERMINATED_FORCED);
                } catch (InterruptedException e) {
                    log.error("Failed to shutdown. Thread was interrupted");
                    shutdownState.set(TERMINATED_FORCED);
                }
            }
        );

        try {
            Await.await()
                // Awaitility caps at 10s by default, and honouring the grace period is the whole point here.
                .atMost(timeout.plus(FORCED_SHUTDOWN_MARGIN))
                .pollInterval(Duration.ofSeconds(1))
                .ignoreExceptions()
                .until(() ->
                {
                    ServiceState serviceState = shutdownState.get();
                    if (serviceState == TERMINATED_FORCED || serviceState == TERMINATED_GRACEFULLY) {
                        log.info("All worker jobs are terminated");
                        return true;
                    }

                    long runningJobs = this.workerJobExecutor.getRunningJobCount();
                    if (runningJobs == 0) {
                        log.info("All worker threads are terminated");
                    } else {
                        List<WorkerJob> jobs = this.workerJobExecutor.getRunningJobs();
                        log.warn(
                            "Waiting for all worker job to terminate (remaining: {}, taskrun ids: {}, trigger ids: {}).",
                            runningJobs, uidsOf(jobs, WorkerTask.class), uidsOf(jobs, WorkerTrigger.class)
                        );
                    }
                    return false;
                });
        } catch (ConditionTimeoutException e) {
            // Returning instead of propagating keeps doStop() on its normal path, which still has the
            // Worker IO senders to flush.
            log.warn(
                "Worker job executor did not report back {} past its {} deadline, forcing termination "
                    + "({} job(s) still running).",
                FORCED_SHUTDOWN_MARGIN, timeout, this.workerJobExecutor.getRunningJobCount()
            );
            return false;
        }

        return shutdownState.get() == TERMINATED_GRACEFULLY;
    }

    private static List<String> uidsOf(final List<WorkerJob> jobs, final Class<? extends WorkerJob> type) {
        return jobs.stream()
            .filter(type::isInstance)
            .map(WorkerJob::uid)
            .toList();
    }

    /**
     * Specify whether to skip graceful termination on shutdown.
     */
    public void skipGracefulTermination(final boolean skipGracefulTermination) {
        this.skipGracefulTermination.set(skipGracefulTermination);
    }
}
