package io.kestra.worker.fetchers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.event.Level;

import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.google.common.base.Throwables;
import com.google.protobuf.ByteString;

import io.kestra.controller.GrpcChannelManager;
import io.kestra.controller.config.GrpcConfiguration;
import io.kestra.controller.grpc.JobSync;
import io.kestra.controller.grpc.WorkerConnectionInfo;
import io.kestra.controller.grpc.WorkerControllerServiceGrpc.WorkerControllerServiceStub;
import io.kestra.controller.grpc.WorkerJobPayload;
import io.kestra.controller.grpc.WorkerJobRequest;
import io.kestra.controller.grpc.WorkerJobResponse;
import io.kestra.controller.messages.MessageFormats;
import io.kestra.controller.messages.RequestOrResponseHeaderFactory;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.runners.WorkerJob;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.core.server.ClusterEvent;
import io.kestra.core.worker.WorkerBroadcastEvent;
import io.kestra.core.worker.WorkerMetadataChangeHandler;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.worker.WorkerJobStreamConfig;
import io.kestra.worker.WorkerLoop;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.queues.WorkerQueueRegistry;
import io.kestra.worker.services.ExecutionKilledManager;

import io.grpc.ConnectivityState;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Component responsible for fetching worker jobs using a bidirectional streaming pattern
 * with permit-based flow control.
 * <p>
 * This client:
 * <ul>
 * <li>Opens a bidirectional stream to the controller on startup</li>
 * <li>Sends initial connection info (workerId, workerGroupId, maxConcurrency) + initial permits</li>
 * <li>Receives jobs from the controller and puts them in the local queue</li>
 * <li>Sends updated permit values back to the controller as local capacity changes</li>
 * <li>Piggy-backs job completion signals (job UIDs that reached a terminal state) on
 * the same stream so the controller can release the per-queue bucket reserved
 * for the job — see {@link #onJobCompleted(String)}</li>
 * </ul>
 * <p>
 * The controller only sends jobs when the worker has permits (capacity), providing flow control
 * and preventing worker overload.
 */
@Singleton
@Slf4j
public class WorkerJobFetcher extends WorkerLoop implements JobFetcher {

    /**
     * Qualifier of the worker-local cluster-event broadcast bus.
     * <p>
     * Bound only on a dedicated worker process, which has no direct access to the shared
     * broadcast queue backend. In every other topology the qualifier is unbound and the
     * gRPC relay is a no-op.
     */
    public static final String WORKER_LOCAL_CLUSTER_EVENTS = "workerLocalClusterEvents";

    /**
     * Interval for checking capacity changes and sending permit updates.
     */
    private static final Duration PERMIT_CHECK_INTERVAL = Duration.ofMillis(100);

    /**
     * Minimum delay before the first reconnection attempt after a stream error.
     */
    private static final long MIN_RECONNECT_DELAY_MS = Duration.ofMillis(500).toMillis();

    /**
     * Maximum delay between reconnection attempts (exponential backoff ceiling).
     */
    private static final long MAX_RECONNECT_DELAY_MS = Duration.ofSeconds(30).toMillis();

    private final WorkerControllerServiceStub workerControllerServiceStub;
    private final GrpcChannelManager channelManager;
    private final WorkerQueueRegistry workerQueueRegistry;
    private final ExecutionKilledManager executionKilledManager;
    private final GrpcConfiguration grpcConfiguration;
    private final BroadcastQueueInterface<ClusterEvent> clusterEventQueue;
    private final List<WorkerMetadataChangeHandler> metadataChangeHandlers;
    private final WorkerJobStreamConfig jobStreamConfig;
    private final MetricRegistry metricRegistry;

    private WorkerQueue<WorkerJob> workerJobQueue;
    private WorkerContext workerContext;

    /**
     * Reference to the current stream's request observer for sending permits and
     * completion signals back to the controller.
     */
    private final AtomicReference<ClientCallStreamObserver<WorkerJobRequest>> requestObserverRef = new AtomicReference<>();

    /**
     * Lock to serialize onNext() calls on the request stream observer.
     * gRPC's StreamObserver is not thread-safe for concurrent onNext() calls.
     */
    private final Object streamLock = new Object();

    /**
     * Tracks the last permits value sent to avoid sending duplicates.
     */
    private final AtomicInteger lastSentPermits = new AtomicInteger(-1);

    /**
     * Whether job intake is paused (maintenance mode or cordon). When {@code true},
     * {@link #calculatePermits()} reports zero so the controller stops dispatching, while the
     * stream and fetch loop stay alive. Toggled by {@link #pause()} / {@link #resume()}.
     */
    private final AtomicBoolean fetchingPaused = new AtomicBoolean(false);

    /**
     * UIDs of jobs that reached a terminal state on this worker and need to be
     * signaled back to the owning controller on the next outgoing
     * {@link WorkerJobRequest}. Drained into the {@code completedJobIds} field;
     * a non-empty queue also triggers a permit-update flush so completions don't
     * sit when permits aren't changing.
     */
    private final Queue<String> pendingCompletions = new ConcurrentLinkedQueue<>();

    /**
     * UIDs of jobs received from the controller and not yet completed, queued or running. Keyed by UID rather
     * than counted so that a completion for a job this fetcher never received cannot release a permit.
     */
    private final Set<String> inFlightJobs = ConcurrentHashMap.newKeySet();

    /**
     * UIDs of jobs received from the controller whose terminal result the controller has not accepted yet, reported to
     * it as the jobs this worker holds. A job stays here after it ends, while its result is still on its way, so that
     * the controller never resubmits a job whose result is in flight.
     */
    private final Set<String> heldJobs = ConcurrentHashMap.newKeySet();

    /**
     * Generation of the current stream, increased each time a stream is opened.
     */
    private final AtomicLong streamGeneration = new AtomicLong();

    /**
     * {@code nanoTime} at which the jobs held were last reported on the current stream.
     */
    private volatile long lastSyncSentNanos;

    /**
     * {@code nanoTime} at which the controller last acknowledged a sync of the current stream, or at which the
     * stream was opened.
     */
    private volatile long lastSyncAckNanos;

    /**
     * Whether the controller of the current stream has acknowledged a sync. Until then, a missing acknowledgement may
     * only mean that this controller predates job stream syncs, so it is not taken as a sign of a dead stream.
     */
    private volatile boolean syncAcknowledged = false;

    /**
     * Whether the current stream was cancelled for going unacknowledged and waits for its error callback.
     */
    private volatile boolean streamDropRequested = false;

    /**
     * Why the previous stream was lost, recorded on the reconnection metric when the next stream opens.
     */
    private volatile ReconnectReason reconnectReason;

    /**
     * Latch to detect when stream completes.
     */
    private volatile CountDownLatch streamCompleted;

    /**
     * Current reconnect backoff delay. Doubles after each failure, capped at {@link #MAX_RECONNECT_DELAY_MS}.
     * Reset to {@link #MIN_RECONNECT_DELAY_MS} on successful connection.
     */
    private final AtomicLong currentReconnectDelayMs = new AtomicLong(MIN_RECONNECT_DELAY_MS);

    /**
     * Whether the current stream's transport has been confirmed {@code READY}. Until then the
     * reconnect backoff must NOT be reset: a buffered initial request does not prove a live
     * connection, so resetting on send would flatten the backoff to the minimum on every
     * failed attempt. Set back to {@code false} whenever a new stream is started.
     */
    private volatile boolean connectionConfirmed = false;

    /**
     * Epoch-millisecond timestamp before which no reconnection attempt should be made.
     * Set in {@code onError()} and cleared on successful connection.
     */
    private final AtomicLong reconnectNotBefore = new AtomicLong(0L);

    /**
     * Creates a new {@code WorkerJobFetcher} instance.
     *
     * @param workerControllerServiceStub the gRPC worker controller service stub.
     * @param channelManager the shared gRPC channel manager, used to confirm a reconnection
     *        only once the transport reaches {@code READY}.
     * @param workerQueueRegistry the worker queue registry.
     * @param executionKilledManager the execution killed manager.
     * @param clusterEventQueue the worker-local cluster-event broadcast queue used to relay events
     *        received from the controller to in-process subscribers. May be {@code null}
     *        when the process has direct access to the shared broadcast queue (see
     *        {@link #WORKER_LOCAL_CLUSTER_EVENTS}).
     * @param metadataChangeHandlers worker-side handlers invoked for each
     *        {@link WorkerBroadcastEvent.MetadataChangeEvent} received from the controller
     *        and on stream (re-)connection. Typically one handler per cached metastore;
     *        may be empty on workers that do not participate in metastore caching.
     * @param jobStreamConfig how the worker syncs the jobs it holds with the controller.
     * @param metricRegistry the metric registry.
     */
    @Inject
    public WorkerJobFetcher(final WorkerControllerServiceStub workerControllerServiceStub,
        final GrpcChannelManager channelManager,
        final WorkerQueueRegistry workerQueueRegistry,
        final ExecutionKilledManager executionKilledManager,
        @Nullable @Named(WORKER_LOCAL_CLUSTER_EVENTS) final BroadcastQueueInterface<ClusterEvent> clusterEventQueue,
        final List<WorkerMetadataChangeHandler> metadataChangeHandlers,
        final GrpcConfiguration grpcConfiguration,
        final WorkerJobStreamConfig jobStreamConfig,
        final MetricRegistry metricRegistry) {
        super(WorkerJobFetcher.class.getSimpleName());
        this.workerQueueRegistry = workerQueueRegistry;
        this.workerControllerServiceStub = workerControllerServiceStub;
        this.channelManager = channelManager;
        this.executionKilledManager = executionKilledManager;
        this.grpcConfiguration = grpcConfiguration;
        this.clusterEventQueue = clusterEventQueue;
        this.metadataChangeHandlers = metadataChangeHandlers;
        this.jobStreamConfig = jobStreamConfig;
        this.metricRegistry = metricRegistry;
    }

    /**
     * Initialize the fetcher.
     *
     * @param workerContext the worker context.
     */
    public synchronized void init(final WorkerContext workerContext) {
        this.workerJobQueue = workerQueueRegistry.getOrCreate(workerContext, WorkerJob.class);
        this.workerContext = workerContext;
    }

    /**
     * {@inheritDoc}
     * <p>
     * Pauses job intake <em>without</em> parking the fetch loop or tearing down the stream: the
     * worker advertises zero permits so the controller stops dispatching, while the long-lived
     * stream keeps delivering kill commands, metadata changes, the cluster-event relay (including
     * the uncordon that lifts this pause on a dedicated worker) and completion signals. In-flight
     * jobs continue running. Unlike {@link WorkerLoop#pause()} the loop thread is never blocked, so
     * reconnect/backoff stays active while paused.
     */
    @Override
    public void pause() {
        if (fetchingPaused.compareAndSet(false, true)) {
            // Tell the controller we have no capacity now; otherwise it keeps dispatching up to the
            // last advertised permit level. If the stream isn't connected yet, calculatePermits()
            // reports zero on the next outgoing request (the initial request on connect).
            ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
            if (observer != null && lastSentPermits.get() >= 0) {
                sendPermits(observer, calculatePermits());
            }
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * Resumes job intake by re-advertising the worker's current remaining capacity. No-op when the
     * fetcher is already stopping.
     */
    @Override
    public void resume() {
        if (fetchingPaused.compareAndSet(true, false) && isRunning()) {
            ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
            if (observer != null && lastSentPermits.get() >= 0) {
                sendPermits(observer, calculatePermits());
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean isPaused() {
        return fetchingPaused.get();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    protected void doOnLoop() throws Exception {
        // Check if we need to establish a new stream connection
        if (requestObserverRef.get() == null) {
            long remainingBackoffMs = reconnectNotBefore.get() - System.currentTimeMillis();
            if (remainingBackoffMs > 0) {
                // Honor the exponential backoff window; wake up periodically so stop signals are respected
                Thread.sleep(Math.min(remainingBackoffMs, PERMIT_CHECK_INTERVAL.toMillis()));
                return;
            }
            startStream();
            return;
        }

        // Stream is active - wait for a short period and check for capacity changes
        boolean completed = streamCompleted.await(PERMIT_CHECK_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);

        if (completed) {
            // Stream ended, will reconnect on next loop iteration
            return;
        }

        // Confirm the connection only once the transport actually reaches READY — not when the
        // initial request was merely enqueued. onNext() buffers without proving a live connection,
        // so resetting the backoff on send would flatten it to the minimum on every failed attempt.
        if (!connectionConfirmed && channelManager.getState(false) == ConnectivityState.READY) {
            confirmConnection();
        }

        // Check if capacity has changed and send permit update if needed
        sendPermitUpdateIfNeeded();

        syncHeldJobs();
    }

    /**
     * Drops the stream when the controller has stopped acknowledging the jobs reported on it, and otherwise reports
     * them again once the interval has elapsed.
     */
    private void syncHeldJobs() {
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
        if (observer == null || streamDropRequested) {
            return;
        }

        long now = System.nanoTime();
        if (syncAcknowledged && now - lastSyncAckNanos > jobStreamConfig.syncTimeout().toNanos()) {
            log.warn(
                "The controller has not acknowledged the jobs held by this worker for {}: the job stream no longer delivers, reconnecting.",
                jobStreamConfig.syncTimeout()
            );
            streamDropRequested = true;
            reconnectReason = ReconnectReason.SYNC_UNACKNOWLEDGED;
            observer.cancel("The controller stopped acknowledging the jobs held by the worker", null);
            return;
        }

        if (now - lastSyncSentNanos >= jobStreamConfig.syncInterval().toNanos()) {
            sendPermits(observer, calculatePermits(), true);
        }
    }

    /**
     * Starts a new bidirectional stream to the controller.
     */
    private void startStream() {
        // Reset state for new connection
        lastSentPermits.set(-1);
        connectionConfirmed = false;
        streamDropRequested = false;
        syncAcknowledged = false;
        lastSyncAckNanos = System.nanoTime();
        if (streamGeneration.getAndIncrement() > 0) {
            countReconnection();
        }
        streamCompleted = new CountDownLatch(1);

        ClientResponseObserver<WorkerJobRequest, WorkerJobResponse> responseObserver = new ClientResponseObserver<>() {

            @Override
            public void beforeStart(ClientCallStreamObserver<WorkerJobRequest> requestStream) {
                requestObserverRef.set(requestStream);
            }

            @Override
            public void onNext(WorkerJobResponse response) {
                handleJobResponse(response);
            }

            @Override
            public void onError(Throwable t) {
                if (!isRunning()) {
                    log.debug("Stream closed during shutdown: {}", t.getMessage());
                    // log with WARN level if stream fails during normal operation because it will be automatically retried and can indicate transient issues
                } else if (t.getCause() != null) {
                    log.warn("Stream error: {}. Cause: {}", t.getMessage(), t.getCause().getMessage());
                } else {
                    log.warn("Stream error: {}", t.getMessage());
                }
                requestObserverRef.set(null);
                if (reconnectReason == null) {
                    reconnectReason = ReconnectReason.STREAM_ERROR;
                }
                scheduleReconnectBackoff();
                streamCompleted.countDown();
            }

            @Override
            public void onCompleted() {
                log.trace("Stream completed by server");
                requestObserverRef.set(null);
                if (reconnectReason == null) {
                    reconnectReason = ReconnectReason.STREAM_COMPLETED;
                }
                streamCompleted.countDown();
            }
        };

        // Start the bidirectional stream
        workerControllerServiceStub.streamWorkerJobs(responseObserver);

        // Send initial connection request with connection info and initial permits.
        // requestObserverRef is set by beforeStart() which is called synchronously
        // during streamWorkerJobs(), but an onError() callback on another thread
        // may have already nulled it if the stream failed immediately.
        ClientCallStreamObserver<WorkerJobRequest> requestStream = requestObserverRef.get();
        if (requestStream != null) {
            sendInitialRequest(requestStream);
        } else {
            log.debug("Stream failed before initial request could be sent, will retry on next loop");
        }
    }

    private void countReconnection() {
        ReconnectReason reason = reconnectReason == null ? ReconnectReason.STREAM_ERROR : reconnectReason;
        reconnectReason = null;
        metricRegistry.counter(
            MetricRegistry.METRIC_WORKER_STREAM_RECONNECT_COUNT,
            MetricRegistry.METRIC_WORKER_STREAM_RECONNECT_COUNT_DESCRIPTION,
            metricRegistry.workerGroupTags(workerContext.workerGroupId(), MetricRegistry.TAG_REASON, reason.tag())
        ).increment();
    }

    /**
     * Sends the initial request with connection info and initial permits.
     */
    private void sendInitialRequest(ClientCallStreamObserver<WorkerJobRequest> requestStream) {
        int initialPermits = calculatePermits();

        String workerGroupId = workerContext.workerGroupId();

        // Advertise the worker's true maximum in-flight capacity: threads currently
        // executing plus jobs pending in the buffer. Controller bases its reservation
        // math (guaranteedCapacity / sharedCapacity) on this value.
        int maxConcurrency = maxConcurrency();

        WorkerJobRequest.Builder requestBuilder = WorkerJobRequest.newBuilder()
            .setHeader(RequestOrResponseHeaderFactory.create(workerContext))
            .setPermits(initialPermits)
            .setConnectionInfo(
                WorkerConnectionInfo.newBuilder()
                    .setWorkerId(workerContext.workerId())
                    .setWorkerGroupId(workerGroupId)
                    .setMaxConcurrency(maxConcurrency)
                    .setMaxInboundMessageSize(grpcConfiguration.maxInboundMessageSize())
                    .setStreamGeneration(streamGeneration.get())
                    .setLoadsTaskOutputs(true)
                    .build()
            );
        addPendingCompletions(requestBuilder);
        requestBuilder.setSync(jobSync());
        lastSyncSentNanos = System.nanoTime();

        doSend(requestStream, requestBuilder.build());
        // NOTE: the backoff is NOT reset here. Enqueuing the initial request does not prove the
        // transport is live, so the reset is deferred to confirmConnection(), invoked once the
        // channel reaches READY (see doOnLoop()).
    }

    /**
     * Marks the current stream as connected once the channel transport has reached
     * {@code READY}. Resets the reconnect backoff so the next disconnection starts from the
     * minimum delay, and notifies metadata-change handlers of the (re-)connection.
     */
    void confirmConnection() {
        connectionConfirmed = true;
        resetBackoff();
        log.info(
            "Connected to controller: workerId={}, workerGroup={}, maxConcurrency={}, initialPermits={}, streamGeneration={}",
            workerContext.workerId(),
            workerContext.workerGroupId(),
            maxConcurrency(),
            calculatePermits(),
            streamGeneration.get()
        );
        for (WorkerMetadataChangeHandler handler : metadataChangeHandlers) {
            try {
                handler.onReconnect();
            } catch (Exception e) {
                log.warn(
                    "Metadata-change handler {} failed onReconnect: {}",
                    handler.getClass().getSimpleName(), e.getMessage()
                );
            }
        }
    }

    /**
     * Resets the reconnect backoff to the minimum delay. Package-private for testing.
     */
    void resetBackoff() {
        currentReconnectDelayMs.set(MIN_RECONNECT_DELAY_MS);
        reconnectNotBefore.set(0L);
    }

    /**
     * Handles a job response from the controller.
     */
    private void handleJobResponse(WorkerJobResponse response) {
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
        if (observer == null || !isRunning()) {
            return;
        }

        if (response.getSyncAck() != 0 && response.getSyncAck() == streamGeneration.get()) {
            lastSyncAckNanos = System.nanoTime();
            syncAcknowledged = true;
        }

        // Process broadcast events (kill commands, cluster events, metadata changes)
        for (ByteString eventData : response.getEventsList()) {
            try {
                WorkerBroadcastEvent event = MessageFormats.JSON.fromByteString(eventData, WorkerBroadcastEvent.class);
                onBroadcastEvent(event);
            } catch (Exception e) {
                log.error("Error processing broadcast event: {}", e.getMessage(), e);
            }
        }

        int receivedJobs = 0;
        for (WorkerJobPayload payload : response.getJobsList()) {
            try {
                String jobId = payload.getJobId();
                WorkerJob job = MessageFormats.JSON.fromByteString(payload.getJobData(), WorkerJob.class);

                log.debug("Received job: {}", jobId);

                inFlightJobs.add(job.uid());
                heldJobs.add(job.uid());
                // Put job in local queue (blocking if full - provides local backpressure)
                workerJobQueue.put(job);
                receivedJobs++;

            } catch (Exception e) {
                log.error("Error processing job payload: {}", e.getMessage(), e);
                inFlightJobs.add(payload.getJobId());
                heldJobs.add(payload.getJobId());
                Thread.ofVirtual().name("undecodable-job-" + payload.getJobId()).start(() -> failUndecodableJob(payload, e));
            }
        }

        // After buffering jobs, push an updated permit value back. Event-only
        // responses don't need this update.
        if (receivedJobs > 0) {
            sendPermitsForReceivedJobs(observer, calculatePermits(), receivedJobs);
        }
    }

    /**
     * Fails a task the worker cannot decode, typically because its plugin is not installed here, so that the
     * execution ends instead of waiting forever for a result, and releases the slot the controller reserved for it.
     */
    private void failUndecodableJob(WorkerJobPayload payload, Exception error) {
        try {
            UndecodableJob job = MessageFormats.JSON.fromByteString(payload.getJobData(), UndecodableJob.class);
            if (job != null && job.taskRun() != null && (job.type() == null || WorkerTask.TYPE.equals(job.type()))) {
                LogEntry logEntry = LogEntry.of(job.taskRun(), job.executionKind()).toBuilder()
                    .level(Level.ERROR)
                    .message(undecodableTaskMessage(error))
                    .timestamp(Instant.now())
                    .thread(Thread.currentThread().getName())
                    .build();
                workerQueueRegistry.getOrCreate(workerContext, LogEntry.class).put(logEntry);
                workerQueueRegistry.getOrCreate(workerContext, WorkerTaskResult.class).put(new WorkerTaskResult(job.taskRun().fail()));
            }
        } catch (Exception e) {
            log.error("Unable to fail the job '{}' that could not be decoded: {}", payload.getJobId(), e.getMessage(), e);
        } finally {
            onJobCompleted(payload.getJobId());
        }
    }

    private String undecodableTaskMessage(Exception error) {
        return Throwables.getCausalChain(error).stream()
            .filter(InvalidTypeIdException.class::isInstance)
            .map(InvalidTypeIdException.class::cast)
            .findFirst()
            .map(e -> "The task cannot run on worker '%s' because the plugin type '%s' is not installed on it.".formatted(workerContext.workerId(), e.getTypeId()))
            .orElseGet(() -> "The task cannot run on worker '%s' because it could not be decoded: %s".formatted(workerContext.workerId(), Throwables.getRootCause(error).getMessage()));
    }

    /**
     * Routes a single decoded {@link WorkerBroadcastEvent} to its handler. Package-private for
     * unit testing.
     */
    void onBroadcastEvent(WorkerBroadcastEvent event) {
        switch (event) {
            case WorkerBroadcastEvent.KillEvent killEvent ->
                executionKilledManager.onKillReceived(killEvent.payload());
            case WorkerBroadcastEvent.ClusterBroadcast clusterBroadcast -> {
                if (clusterEventQueue != null) {
                    log.debug("Received cluster event via gRPC: type={}", clusterBroadcast.payload().eventType());
                    try {
                        clusterEventQueue.emit(clusterBroadcast.payload());
                    } catch (QueueException e) {
                        log.error("Error emitting cluster event to local queue: {}", e.getMessage(), e);
                    }
                }
            }
            case WorkerBroadcastEvent.MetadataChangeEvent metadataChange -> {
                if (!metadataChangeHandlers.isEmpty()) {
                    log.debug(
                        "Received metadata change via gRPC: type={}, tenantId={}, namespace={}",
                        metadataChange.payload().type(),
                        metadataChange.payload().tenantId(),
                        metadataChange.payload().namespace()
                    );
                    for (WorkerMetadataChangeHandler handler : metadataChangeHandlers) {
                        try {
                            handler.onMetadataChange(metadataChange.payload());
                        } catch (Exception e) {
                            log.warn(
                                "Metadata-change handler {} failed: {}",
                                handler.getClass().getSimpleName(), e.getMessage()
                            );
                        }
                    }
                }
            }
        }
    }

    /**
     * Sends an updated permit value after buffering jobs received from the controller,
     * piggy-backing any pending completion signals.
     */
    private void sendPermitsForReceivedJobs(ClientCallStreamObserver<WorkerJobRequest> observer, int permits, int receivedJobs) {
        WorkerJobRequest.Builder builder = WorkerJobRequest.newBuilder()
            .setHeader(RequestOrResponseHeaderFactory.create(workerContext))
            .setPermits(permits);
        int completions = addPendingCompletions(builder);

        try {
            doSend(observer, builder.build());
            log.trace("Sent permits={}, receivedJobs={}, completions={}", permits, receivedJobs, completions);
        } catch (Exception e) {
            log.error("Error sending permits: {}", e.getMessage());
        }
    }

    /**
     * Calculates the number of permits to request: the jobs the worker can still take on, threads plus job buffer
     * minus the jobs in flight, never more than the local queue can hold so that receiving them never blocks.
     * <p>
     * Reports zero while intake is paused (maintenance / cordon) so every outgoing request — the
     * initial request on (re)connect, periodic updates and completion piggy-backs — advertises no
     * capacity and the controller stops dispatching. In-flight jobs still drain normally.
     */
    private int calculatePermits() {
        if (fetchingPaused.get()) {
            return 0;
        }
        return Math.max(0, Math.min(maxConcurrency() - inFlightJobs.size(), workerJobQueue.remainingCapacity()));
    }

    private int maxConcurrency() {
        return workerContext.workerThreads() + workerContext.jobBufferSize();
    }

    /**
     * Sends a permit update to the controller if capacity has changed since last
     * send or if there are pending completion notifications to flush. The completion
     * piggy-back ensures terminal-state signals don't sit indefinitely when permits
     * happen to be stable.
     */
    private void sendPermitUpdateIfNeeded() {
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
        if (observer == null) {
            return;
        }

        int currentPermits = calculatePermits();
        int lastPermits = lastSentPermits.get();

        if (currentPermits != lastPermits || !pendingCompletions.isEmpty()) {
            sendPermits(observer, currentPermits);
        }
    }

    /**
     * Records a terminal-state signal for {@code jobId} and flushes it to the owning
     * controller immediately when the stream is connected. The controller uses this to
     * release the per-queue bucket slot reserved for the job, so reservations hold across
     * the whole job lifetime instead of only until receipt.
     * <p>
     * Flushing on completion — rather than waiting for the next {@link #PERMIT_CHECK_INTERVAL}
     * loop tick — removes up to that interval of dead time before the controller can dispatch
     * the next task gated by the same per-queue bucket. If the stream is not currently
     * connected, or its initial connection-info request has not been sent yet (the controller
     * rejects any other first message), the signal stays queued and is flushed by the next
     * outgoing request (the initial request on reconnect, or the permit tick).
     */
    public void onJobCompleted(String jobId) {
        if (jobId == null || jobId.isEmpty()) {
            return;
        }
        inFlightJobs.remove(jobId);
        pendingCompletions.offer(jobId);

        // lastSentPermits is reset to -1 before a new stream's observer is published and only
        // becomes >= 0 once its initial request was sent, so this gate cannot race a reconnect.
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
        if (observer != null && lastSentPermits.get() >= 0) {
            sendPermits(observer, calculatePermits());
        }
    }

    /**
     * Releases a job once the controller has accepted its terminal result: from then on its running entry is gone, so
     * the job no longer has to be reported as held.
     */
    public void onTerminalResultAccepted(String jobId) {
        if (jobId != null) {
            heldJobs.remove(jobId);
        }
    }

    private JobSync jobSync() {
        return JobSync.newBuilder().addAllHeldJobIds(heldJobs).build();
    }

    /**
     * Drains {@link #pendingCompletions} into the request builder and returns the
     * number of completions appended. Safe to call when the queue is empty (no-op).
     */
    private int addPendingCompletions(WorkerJobRequest.Builder builder) {
        int added = 0;
        String jobId;
        while ((jobId = pendingCompletions.poll()) != null) {
            builder.addCompletedJobIds(jobId);
            added++;
        }
        return added;
    }

    /**
     * Sends permits to the controller and updates the last sent value.
     */
    private void sendPermits(ClientCallStreamObserver<WorkerJobRequest> observer, int permits) {
        sendPermits(observer, permits, false);
    }

    private void sendPermits(ClientCallStreamObserver<WorkerJobRequest> observer, int permits, boolean withSync) {
        WorkerJobRequest.Builder builder = WorkerJobRequest.newBuilder()
            .setHeader(RequestOrResponseHeaderFactory.create(workerContext))
            .setPermits(permits);
        int completions = addPendingCompletions(builder);
        if (withSync) {
            builder.setSync(jobSync());
            lastSyncSentNanos = System.nanoTime();
        }

        try {
            doSend(observer, builder.build());
            log.debug("Sent permit update: permits={}, completions={}", permits, completions);
        } catch (Exception e) {
            log.error("Error sending permit update: {}", e.getMessage());
        }
    }

    /**
     * Records the current backoff delay as the reconnection deadline, then doubles the delay
     * for the next failure, capped at {@link #MAX_RECONNECT_DELAY_MS}.
     */
    long scheduleReconnectBackoff() {
        long backoffMs = currentReconnectDelayMs.get();
        currentReconnectDelayMs.set(Math.min(currentReconnectDelayMs.get() * 2, MAX_RECONNECT_DELAY_MS));
        reconnectNotBefore.set(System.currentTimeMillis() + backoffMs);
        log.debug("Stream error, will reconnect in {}ms", backoffMs);
        return backoffMs;
    }

    private void doSend(ClientCallStreamObserver<WorkerJobRequest> observer, WorkerJobRequest request) {
        synchronized (streamLock) {
            try {
                observer.onNext(request);
                // Recorded under the lock so the last value sent on the wire and the last value
                // recorded cannot diverge when multiple threads send concurrently.
                lastSentPermits.set(request.getPermits());
            } catch (IllegalStateException e) {
                log.warn("Stream cancelled, will reconnect: {}", e.getMessage());
                // CAS so a sender holding a stale observer cannot clobber a newer stream's observer.
                requestObserverRef.compareAndSet(observer, null);
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void cleanup() {
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.getAndSet(null);
        if (observer != null) {
            try {
                observer.onCompleted();
            } catch (Exception e) {
                log.debug("Error completing stream on cleanup: {}", e.getMessage());
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void signalJobStop() {
        ClientCallStreamObserver<WorkerJobRequest> observer = requestObserverRef.get();
        if (observer != null) {
            try {
                observer.cancel("Worker stopping", null);
            } catch (Exception e) {
                log.debug("Error cancelling stream: {}", e.getMessage());
            }
        }
    }

    private enum ReconnectReason {
        STREAM_ERROR("stream_error"),
        STREAM_COMPLETED("stream_completed"),
        SYNC_UNACKNOWLEDGED("sync_unacknowledged");

        private final String tag;

        ReconnectReason(String tag) {
            this.tag = tag;
        }

        String tag() {
            return tag;
        }
    }

    private record UndecodableJob(String type, TaskRun taskRun, ExecutionKind executionKind) {
    }
}
