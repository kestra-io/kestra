package io.kestra.worker.senders;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.kestra.controller.grpc.OpaqueData;
import io.kestra.controller.messages.BatchMessage;
import io.kestra.controller.messages.MessageFormats;
import io.kestra.controller.messages.RequestOrResponseHeaderFactory;
import io.kestra.core.models.HasUID;
import io.kestra.core.worker.models.WorkerContext;
import io.kestra.worker.WorkerLoop;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.queues.WorkerQueueRegistry;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import jakarta.annotation.Nullable;

/**
 * Sends worker data to the controller via gRPC.
 * <p>
 * Instances are created by {@link GrpcWorkerIOSenderFactory} with the appropriate
 * event type, gRPC method reference, and {@link SendStrategy}.
 *
 * @param <T> the type of event to send.
 * @see GrpcWorkerIOSenderFactory
 */
public class GrpcWorkerIOSender<T> extends WorkerLoop implements WorkerIOSender {

    private static final Logger LOG = LoggerFactory.getLogger(GrpcWorkerIOSender.class);
    private static final int MAX_BATCH_SIZE = 100; // TODO to test and fine-tune
    private static final Duration POLL_TIMEOUT = Duration.ofSeconds(1);
    /** Throttle applied after a retryable send failure, so a network partition cannot spin the loop. */
    private static final Duration RESEND_BACKOFF = Duration.ofSeconds(1);
    /** Kept under the 30s {@code AbstractWorker} gives its I/O threads to terminate. */
    private static final Duration DEFAULT_REPLY_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration REPLY_POLL_INTERVAL = Duration.ofMillis(50);

    private final WorkerQueueRegistry workerQueueRegistry;
    private final Class<T> eventType;
    private final SendStrategy sendStrategy;
    private final BiConsumer<OpaqueData, StreamObserver<OpaqueData>> grpcSendMethod;
    private final boolean resendOnFailure;
    private final Duration replyTimeout;
    private final long maxBytesInFlight;
    private final AtomicLong bytesInFlight = new AtomicLong();
    private final AtomicInteger callsInFlight = new AtomicInteger();
    private final AtomicBoolean resultsDropped = new AtomicBoolean();
    private WorkerQueue<T> queue;
    private WorkerContext workerContext;
    /** {@code nanoTime} until which the loop throttles after a retryable send failure. */
    private volatile long resendBackoffUntilNanos;
    @Nullable
    private final Function<T, T> fallbackMapperOnResourceExhausted;
    @Nullable
    private final Consumer<T> onAccepted;

    /**
     * Strategy for sending data to the controller.
     */
    public enum SendStrategy {
        /** Send each item individually via separate gRPC calls. */
        PER_ITEM,
        /** Send the entire batch in a single gRPC call. */
        BATCH
    }

    /**
     * Creates a new {@code GrpcWorkerIOSender} instance.
     *
     * @param workerQueueRegistry the worker queue factory.
     * @param name the name of the sender.
     * @param eventType the event type.
     * @param sendStrategy the strategy for sending data (per-item or batch).
     * @param grpcSendMethod the gRPC method to call for sending data.
     * @param fallbackMapperOnResourceExhausted optional mapper applied to each item when the server rejects the
     *        message with {@code RESOURCE_EXHAUSTED}; the mapped item is
     *        re-sent once. Pass {@code null} to disable fallback.
     * @param resendOnFailure when {@code true}, a batch that fails to send with a retryable transport error
     *        (e.g. the controller is unreachable during a network partition) is re-queued so the loop
     *        redrives it once the channel recovers, instead of being dropped. Enable for results that must
     *        not be lost; leave {@code false} for best-effort, high-volume streams (logs, metrics) where
     *        re-queuing would risk back-pressuring the worker.
     * @param onAccepted optional callback invoked with each item once the controller has replied to the call that
     *        carried it, so after it has processed the item. Pass {@code null} when nothing depends on it.
     */
    public GrpcWorkerIOSender(final WorkerQueueRegistry workerQueueRegistry,
        final String name,
        final Class<T> eventType,
        final SendStrategy sendStrategy,
        final BiConsumer<OpaqueData, StreamObserver<OpaqueData>> grpcSendMethod,
        @Nullable final Function<T, T> fallbackMapperOnResourceExhausted,
        final boolean resendOnFailure,
        @Nullable final Consumer<T> onAccepted) {
        this(workerQueueRegistry, name, eventType, sendStrategy, grpcSendMethod, fallbackMapperOnResourceExhausted, resendOnFailure, onAccepted, DEFAULT_REPLY_TIMEOUT, Long.MAX_VALUE);
    }

    GrpcWorkerIOSender(final WorkerQueueRegistry workerQueueRegistry,
        final String name,
        final Class<T> eventType,
        final SendStrategy sendStrategy,
        final BiConsumer<OpaqueData, StreamObserver<OpaqueData>> grpcSendMethod,
        @Nullable final Function<T, T> fallbackMapperOnResourceExhausted,
        final boolean resendOnFailure,
        @Nullable final Consumer<T> onAccepted,
        final Duration replyTimeout,
        final long maxBytesInFlight) {
        super(name);
        this.eventType = eventType;
        this.workerQueueRegistry = workerQueueRegistry;
        this.sendStrategy = Objects.requireNonNull(sendStrategy, "sendStrategy must not be null");
        this.grpcSendMethod = Objects.requireNonNull(grpcSendMethod, "grpcSendMethod must not be null");
        this.fallbackMapperOnResourceExhausted = fallbackMapperOnResourceExhausted;
        this.resendOnFailure = resendOnFailure;
        this.onAccepted = onAccepted;
        this.maxBytesInFlight = maxBytesInFlight;
        this.replyTimeout = Objects.requireNonNull(replyTimeout, "replyTimeout must not be null");
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public synchronized void init(WorkerContext workerContext) {
        this.queue = workerQueueRegistry.getOrCreate(workerContext, eventType);
        this.workerContext = workerContext;
        this.resendBackoffUntilNanos = System.nanoTime();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void doOnLoop() throws Exception {
        throttleAfterSendFailure();
        if (!awaitRoomInFlight()) {
            return;
        }
        send(queue.poll(MAX_BATCH_SIZE, POLL_TIMEOUT));
    }

    /**
     * Waits for a reply when {@link #maxBytesInFlight} are pending, which leaves the next items in the bounded worker queue
     * and so slows down the tasks producing them.
     *
     * @return {@code false} if there is still no room, for the loop to check whether it was stopped or paused
     */
    private boolean awaitRoomInFlight() throws InterruptedException {
        synchronized (bytesInFlight) {
            if (bytesInFlight.get() >= maxBytesInFlight) {
                bytesInFlight.wait(POLL_TIMEOUT.toMillis());
            }
            return bytesInFlight.get() < maxBytesInFlight;
        }
    }

    private void onCallEnded(final int bytes) {
        callsInFlight.decrementAndGet();
        synchronized (bytesInFlight) {
            bytesInFlight.addAndGet(-bytes);
            bytesInFlight.notifyAll();
        }
    }

    /**
     * Sleeps off any remaining {@link #RESEND_BACKOFF} window opened by a retryable send failure.
     * While the controller is unreachable, this keeps a re-queued batch from spinning the loop
     * (poll → fail → re-queue → poll …) into a hot loop. A successful send leaves the window in the
     * past, so the steady state pays no cost.
     */
    private void throttleAfterSendFailure() throws InterruptedException {
        long remainingNanos = resendBackoffUntilNanos - System.nanoTime();
        if (remainingNanos > 0) {
            TimeUnit.NANOSECONDS.sleep(remainingNanos);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void cleanup() throws Exception {
        // Clear the interrupt flag so we can drain the queue without
        // LinkedBlockingQueue.poll() throwing InterruptedException
        // from lockInterruptibly(). We restore it afterwards.
        boolean interrupted = Thread.interrupted();
        try {
            List<T> results;
            do {
                results = queue.poll(MAX_BATCH_SIZE, Duration.ZERO);
                send(results);
            } while (!results.isEmpty());

            if (resendOnFailure) {
                awaitReplies();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Waits for the controller to reply to every call still in flight, since the controller releases the lease of a
     * job only once it has received its result: a worker reporting a graceful termination before that would let its
     * jobs be resubmitted while their results are still on their way.
     */
    private void awaitReplies() throws InterruptedException {
        long deadline = System.nanoTime() + replyTimeout.toNanos();
        while (callsInFlight.get() > 0 && System.nanoTime() < deadline) {
            TimeUnit.NANOSECONDS.sleep(REPLY_POLL_INTERVAL.toNanos());
        }
        if (callsInFlight.get() > 0) {
            LOG.warn("The controller did not reply to {} call(s) sending {} within {}.", callsInFlight.get(), eventType.getSimpleName(), replyTimeout);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean hasUndeliveredResults() {
        return resendOnFailure && (resultsDropped.get() || callsInFlight.get() > 0 || (queue != null && queue.size() > 0));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void stop() {
        stop(Duration.ZERO); // no need to wait for termination here
    }

    /**
     * Sends the given results to the controller using the configured {@link SendStrategy}.
     *
     * @param results the results to send.
     */
    void send(final List<T> results) {
        if (results == null || results.isEmpty())
            return;

        switch (sendStrategy) {
            case PER_ITEM -> results.forEach(result -> sendOpaqueData(BatchMessage.of(List.of(result))));
            case BATCH -> sendOpaqueData(BatchMessage.of(results));
        }
    }

    private void sendOpaqueData(final BatchMessage<T> batchMessage) {
        OpaqueData request = buildRequest(batchMessage);
        StreamObserver<OpaqueData> baseObserver = fallbackMapperOnResourceExhausted != null
            ? new FallbackOnResourceExhaustedObserver(batchMessage)
            : new ResendOnFailureObserver(batchMessage);
        StreamObserver<OpaqueData> observer = new RetryOnUnauthenticatedObserver(batchMessage, baseObserver);
        call(request, observer);
    }

    /**
     * Issues a gRPC call, counted in flight until it completes. An observer that issues a retry or a fallback call does
     * so before its own call is uncounted, so the count never drops to zero while a delivery is still going on.
     */
    private void call(final OpaqueData request, final StreamObserver<OpaqueData> observer) {
        int bytes = request.getSerializedSize();
        callsInFlight.incrementAndGet();
        bytesInFlight.addAndGet(bytes);
        try {
            grpcSendMethod.accept(request, new InFlightObserver(observer, bytes));
        } catch (RuntimeException e) {
            onCallEnded(bytes);
            throw e;
        }
    }

    private OpaqueData buildRequest(final BatchMessage<T> batchMessage) {
        return OpaqueData.newBuilder()
            .setHeader(RequestOrResponseHeaderFactory.create(workerContext))
            .setMessage(MessageFormats.JSON.toByteString(batchMessage))
            .build();
    }

    /**
     * Terminal handler for a send that could not be delivered. When {@link #resendOnFailure} is enabled
     * and the error is a retryable transport failure (the controller is transiently unreachable, e.g. a
     * network partition), the batch is re-queued so the loop redrives it once the channel recovers — the
     * alternative is silently dropping a worker result, leaving a completed task stuck RUNNING. Re-queuing
     * is intentionally bounded to the running loop: past the liveness timeout the worker self-disconnects
     * and the executor resubmits its tasks, so we never re-queue during shutdown (which would also turn the
     * drain in {@link #cleanup()} into an unbounded loop while partitioned).
     */
    private void onSendFailed(final BatchMessage<T> batchMessage, final Throwable t) {
        if (resendOnFailure && isRunning() && isRetryable(t)) {
            LOG.warn(
                "Retryable error while sending {} — re-queuing {} item(s) for redelivery",
                eventType.getSimpleName(), batchMessage.records().size(), t
            );
            batchMessage.records().forEach(queue::put);
            resendBackoffUntilNanos = System.nanoTime() + RESEND_BACKOFF.toNanos();
        } else if (resendOnFailure) {
            resultsDropped.set(true);
            LOG.error(
                "Failed to send {} to the controller, dropping {}. The task runs or triggers they belong to stay in a non-terminal state until the executor detects this worker as lost.",
                eventType.getSimpleName(), describeRecords(batchMessage), t
            );
        } else {
            LOG.error(
                "Failed to send {} to the controller, dropping {}.",
                eventType.getSimpleName(), describeRecords(batchMessage), t
            );
        }
    }

    private void notifyAccepted(final BatchMessage<T> batchMessage) {
        if (onAccepted == null) {
            return;
        }
        for (T item : batchMessage.records()) {
            try {
                onAccepted.accept(item);
            } catch (RuntimeException e) {
                LOG.warn("Failed to handle the acceptance of a {} by the controller: {}", eventType.getSimpleName(), e.getMessage(), e);
            }
        }
    }

    /**
     * Describes the items of a batch for a log message: their uids when the event type carries one, so a
     * dropped result can be traced back to the task run it belonged to, and their count otherwise, since
     * logs and metrics have no stable identifier.
     */
    private String describeRecords(final BatchMessage<T> batchMessage) {
        if (!HasUID.class.isAssignableFrom(eventType)) {
            return batchMessage.records().size() + " item(s)";
        }
        return batchMessage.records().stream()
            .map(record -> ((HasUID) record).uid())
            .collect(Collectors.joining(", "));
    }

    /**
     * Whether a send failure is worth re-queuing. {@code UNAVAILABLE} covers a partition or a controller
     * restart; {@code DEADLINE_EXCEEDED} a send that timed out in transit; {@code UNAUTHENTICATED} an
     * access token the controller rejected, which the worker recovers from asynchronously by refreshing
     * or re-registering, so the batch has to wait for that instead of being dropped. The single immediate
     * retry in {@link RetryOnUnauthenticatedObserver} only covers a token that has already been renewed.
     */
    private static boolean isRetryable(final Throwable t) {
        return t instanceof StatusRuntimeException sre
            && switch (sre.getStatus().getCode()) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, UNAUTHENTICATED -> true;
                default -> false;
            };
    }

    /**
     * A per-call {@link StreamObserver} that retries once when the server
     * rejects the request with {@code UNAUTHENTICATED} (e.g. expired access token).
     * <p>
     * The retry re-invokes the gRPC method, which goes through the auth interceptor
     * again and picks up a refreshed token. The delegate observer handles any further
     * errors, preventing infinite retry loops.
     */
    private class RetryOnUnauthenticatedObserver implements StreamObserver<OpaqueData> {

        private final BatchMessage<T> originalBatch;
        private final StreamObserver<OpaqueData> delegate;

        RetryOnUnauthenticatedObserver(final BatchMessage<T> originalBatch, final StreamObserver<OpaqueData> delegate) {
            this.originalBatch = originalBatch;
            this.delegate = delegate;
        }

        @Override
        public void onNext(OpaqueData value) {
            delegate.onNext(value);
        }

        @Override
        public void onError(Throwable t) {
            if (isUnauthenticated(t)) {
                LOG.warn("UNAUTHENTICATED error while sending {}, retrying once", eventType.getSimpleName());
                call(buildRequest(originalBatch), delegate);
            } else {
                delegate.onError(t);
            }
        }

        @Override
        public void onCompleted() {
            delegate.onCompleted();
        }

        private static boolean isUnauthenticated(final Throwable t) {
            return t instanceof StatusRuntimeException sre
                && sre.getStatus().getCode() == Status.Code.UNAUTHENTICATED;
        }
    }

    /**
     * A per-call {@link StreamObserver} that retries with a fallback message when the server
     * rejects the original message with {@code RESOURCE_EXHAUSTED} (e.g. message too large).
     */
    private class FallbackOnResourceExhaustedObserver implements StreamObserver<OpaqueData> {

        private final BatchMessage<T> originalBatch;

        FallbackOnResourceExhaustedObserver(final BatchMessage<T> originalBatch) {
            this.originalBatch = originalBatch;
        }

        @Override
        public void onNext(OpaqueData value) {
        }

        @Override
        public void onError(Throwable t) {
            if (isResourceExhausted(t) && fallbackMapperOnResourceExhausted != null) {
                List<T> fallbackItems = originalBatch.records().stream()
                    .map(fallbackMapperOnResourceExhausted)
                    .filter(Objects::nonNull)
                    .toList();
                if (!fallbackItems.isEmpty()) {
                    // Route the fallback (failed-state) resend through the same resend handler as the primary
                    // send: if it too fails with a retryable transport error, the failed-state result is
                    // re-queued instead of dropped — otherwise the task would still be left stuck RUNNING.
                    BatchMessage<T> fallbackBatch = BatchMessage.of(fallbackItems);
                    call(buildRequest(fallbackBatch), new ResendOnFailureObserver(fallbackBatch));
                }
            } else {
                onSendFailed(originalBatch, t);
            }
        }

        @Override
        public void onCompleted() {
            notifyAccepted(originalBatch);
        }

        private static boolean isResourceExhausted(final Throwable t) {
            return t instanceof StatusRuntimeException sre
                && sre.getStatus().getCode() == Status.Code.RESOURCE_EXHAUSTED;
        }
    }

    private class InFlightObserver implements StreamObserver<OpaqueData> {

        private final StreamObserver<OpaqueData> delegate;
        private final int bytes;

        InFlightObserver(final StreamObserver<OpaqueData> delegate, final int bytes) {
            this.bytes = bytes;
            this.delegate = delegate;
        }

        @Override
        public void onNext(OpaqueData value) {
            delegate.onNext(value);
        }

        @Override
        public void onError(Throwable t) {
            try {
                delegate.onError(t);
            } finally {
                onCallEnded(bytes);
            }
        }

        @Override
        public void onCompleted() {
            try {
                delegate.onCompleted();
            } finally {
                onCallEnded(bytes);
            }
        }
    }

    /**
     * Default per-call observer: ignores successful responses and routes errors to
     * {@link #onSendFailed(BatchMessage, Throwable)}, which re-queues retryable failures when
     * {@link #resendOnFailure} is set and otherwise logs and drops.
     */
    private class ResendOnFailureObserver implements StreamObserver<OpaqueData> {

        private final BatchMessage<T> batchMessage;

        ResendOnFailureObserver(final BatchMessage<T> batchMessage) {
            this.batchMessage = batchMessage;
        }

        @Override
        public void onNext(OpaqueData value) {
        }

        @Override
        public void onError(Throwable t) {
            onSendFailed(batchMessage, t);
        }

        @Override
        public void onCompleted() {
            notifyAccepted(batchMessage);
        }
    }
}
