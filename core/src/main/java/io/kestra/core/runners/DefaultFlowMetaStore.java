package io.kestra.core.runners;

import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.exceptions.FlowBlockedException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithException;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowParsingService;

import io.micronaut.core.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class DefaultFlowMetaStore implements FlowMetaStoreInterface {
    private final FlowRepositoryInterface flowRepository;
    private final FlowParsingService flowParsingService;
    private final RunContextLoggerFactory runContextLoggerFactory;
    private final ConcurrentHashMap<String, FlowWithSource> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FlowWithSource> publishedCache = new ConcurrentHashMap<>();
    // revision of the last applied deletion, so that an older event cannot bring a deleted flow back
    private final ConcurrentHashMap<String, Integer> deletedRevisions = new ConcurrentHashMap<>();
    private final BroadcastQueueInterface<FlowInterface> flowQueue;
    private final FlowWithDefaultCache withDefaultCache;

    private QueueSubscriber<FlowInterface> subscriber;

    public DefaultFlowMetaStore(FlowRepositoryInterface flowRepository, FlowParsingService flowParsingService,
        RunContextLoggerFactory runContextLoggerFactory, BroadcastQueueInterface<FlowInterface> flowQueue,
        FlowWithDefaultCache withDefaultCache) {
        this.flowRepository = flowRepository;
        this.flowParsingService = flowParsingService;
        this.runContextLoggerFactory = runContextLoggerFactory;
        this.flowQueue = flowQueue;
        this.withDefaultCache = withDefaultCache;

        flowRepository.findAllWithSourceForAllTenants().forEach(it ->
        {
            cache.put(it.uidWithoutRevision(), it);
            Optional<FlowWithSource> published = it.isDraft()
                ? flowRepository.findByIdWithSourceForExecutionWithoutAcl(it.getTenantId(), it.getNamespace(), it.getId())
                : Optional.of(it);
            published.ifPresent(flow -> publishedCache.put(flow.uidWithoutRevision(), flow));
        });
    }

    @VisibleForTesting
    void clearCache() {
        cache.clear();
        publishedCache.clear();
        deletedRevisions.clear();
    }

    @PostConstruct
    void start() {
        // listen to flow updates from the flow queue
        this.subscriber = this.flowQueue.subscriber().subscribe(either ->
        {
            if (either.isRight()) {
                log.error("Unable to deserialize a flow event: {}", either.getRight().getMessage());
            } else {
                onFlowEvent(either.getLeft());
            }
        });
    }

    @VisibleForTesting
    void onFlowEvent(FlowInterface flow) {
        // we only keep the last version of a flow so we use uidWithoutRevision
        cache.compute(flow.uidWithoutRevision(), (key, current) ->
        {
            // events are emitted after the revision is stored, so overlapping saves can deliver an older revision last
            if (isNewer(deletedRevisions.get(key), flow.getRevision())) {
                log.debug("Ignoring the outdated event for flow '{}' revision {}.", key, flow.getRevision());
                return current;
            }

            FlowWithSource updated = flow.isDeleted() ? null : parseOrKeepAsException(flow);
            if (flow.isDeleted()) {
                deletedRevisions.put(key, flow.getRevision());
            }
            // a draft leaves the published revision in place, and a late published revision still applies under a newer draft
            if (!flow.isDraft()) {
                publishedCache.compute(key, (ignored, published) -> keepNewest(published, flow, updated));
            }
            return keepNewest(current, flow, updated);
        });

        // always clear the withDefault cache so it's recomputed
        withDefaultCache.invalidate(flow.uid());
    }

    @Nullable
    private static FlowWithSource keepNewest(@Nullable FlowWithSource current, FlowInterface event, @Nullable FlowWithSource updated) {
        return current != null && isNewer(current.getRevision(), event.getRevision()) ? current : updated;
    }

    private static boolean isNewer(@Nullable Integer known, @Nullable Integer event) {
        return known != null && event != null && known > event;
    }

    @PreDestroy
    void close() {
        this.subscriber.close();
    }

    @Override
    public boolean isNamespaceExists(String tenant, String namespace) {
        return flowRepository.isNamespaceExists(tenant, namespace);
    }

    @Override
    public Collection<FlowWithSource> allLastVersion() {
        return this.publishedCache.values();
    }

    @Override
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Optional<FlowInterface> findById(String tenantId, String namespace, String id, Optional<Integer> revision) {
        FlowWithSource flow = cache.get(FlowId.uidWithoutRevision(tenantId, namespace, id));
        // as we only keep the last version of a flow, we need to check if the revision is the one we asked for
        if (flow != null && revision.isPresent() && !revision.get().equals(flow.getRevision())) {
            flow = null; // force a reload
        }
        // No explicit revision requested: this is an execution-time lookup (subflow, etc.) and
        // must resolve to the latest non-draft revision. If the cached head is a draft we drop
        // the cache hit and let the repository find the most recent non-draft revision.
        if (revision.isEmpty() && flow != null && flow.isDraft()) {
            flow = null;
        }
        if (flow != null) {
            return (Optional) Optional.of(flow);
        }
        // this can happen if an execution is still running with an old revision or if the flow was deleted
        if (revision.isEmpty()) {
            return (Optional) flowRepository.findByIdWithSourceForExecution(tenantId, namespace, id);
        }
        return (Optional) flowRepository.findByIdWithSource(tenantId, namespace, id, revision);
    }

    @Override
    public Optional<FlowInterface> findByIdFromTask(String tenantId, String namespace, String id, Optional<Integer> revision, String fromTenant, String fromNamespace, String fromId) {
        if (revision.isEmpty()) {
            return findById(tenantId, namespace, id, revision);
        }

        // A delete only flags the last revision, so the older ones still resolve when named explicitly.
        return isLive(tenantId, namespace, id) ? findById(tenantId, namespace, id, revision).filter(flow -> !flow.isDeleted()) : Optional.empty();
    }

    private boolean isLive(String tenantId, String namespace, String id) {
        // A flow missing from the cache was either deleted, or created too recently for its event to be received.
        return cache.containsKey(FlowId.uidWithoutRevision(tenantId, namespace, id))
            || flowRepository.findByIdWithoutAcl(tenantId, namespace, id, Optional.empty()).filter(flow -> !flow.isDeleted()).isPresent();
    }

    @Override
    public Optional<Integer> findLatestRevision(String tenantId, String namespace, String id) {
        return Optional.ofNullable(cache.get(FlowId.uidWithoutRevision(tenantId, namespace, id))).map(FlowInterface::getRevision);
    }

    @Override
    public Optional<FlowWithSource> findByExecutionForRuntime(Execution execution) {
        // probe the cache before resolving the flow: this runs on every executor message, and an execution
        // pinned to a revision the meta-store no longer holds resolves through the repository. The key is the
        // one injectDefaults would compute, as findByExecution asks for that exact revision.
        if (execution.getFlowRevision() != null) {
            var fromCache = withDefaultCache.getIfPresent(
                FlowId.uid(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), Optional.of(execution.getFlowRevision()))
            );
            if (fromCache.isPresent()) {
                return fromCache.map(ProcessedFlow::flow);
            }
        }

        return findByExecution(execution).map(it -> injectDefaults(it, execution).flow());
    }

    @Override
    public Optional<ProcessedFlow> findByIdForRuntime(String tenantId, String namespace, String id, Optional<Integer> revision) {
        return findById(tenantId, namespace, id, revision).map(it -> injectDefaults(it, null));
    }

    @Override
    public Optional<FlowWithSource> findByIdFromTaskForRuntime(String tenantId, String namespace, String id, Optional<Integer> revision, String fromTenant,
        String fromNamespace, String fromId) {
        return findByIdFromTask(tenantId, namespace, id, revision, fromTenant, fromNamespace, fromId).map(it -> injectDefaults(it, null).flow());
    }

    /**
     * Parses a flow for runtime, memoized on the resolved flow UID. Keying on the resolved flow rather than on
     * the requested identifier is what makes the cache safe: the UID always carries a revision, and the entry
     * for a revision is expired whenever that flow — or a setting it resolves against — changes.
     */
    private ProcessedFlow injectDefaults(FlowInterface flow, @Nullable Execution execution) {
        var fromCache = withDefaultCache.getIfPresent(flow.uid());
        if (fromCache.isPresent()) {
            return fromCache.get();
        }

        ParsedFlow parsed = parseForRuntimeSafely(flow, execution);
        if (parsed.cacheable()) {
            withDefaultCache.put(flow.uid(), parsed.processed());
        }
        return parsed.processed();
    }

    /**
     * Parses the flow resolved for an execution — running or about to be created — converting failures into
     * outcomes the executor handles: this method must never throw, a throw here would escape the executor's
     * queue consumer:
     * <ul>
     * <li>governance rejection ({@link FlowBlockedException}) is logged and surfaced as a
     * {@link FlowWithException}, which the executor fails fast on;</li>
     * <li>any other parse failure is logged and the flow is returned as stored, so the execution proceeds
     * with the un-processed flow.</li>
     * </ul>
     * Failures are logged against the execution when there is one, which is not the case on the creation path
     * where the execution does not exist yet.
     */
    private ParsedFlow parseForRuntimeSafely(FlowInterface flow, @Nullable Execution execution) {
        try {
            return new ParsedFlow(flowParsingService.parseForRuntime(flow), true);
        } catch (FlowBlockedException e) {
            logBlocked(flow, execution, e);
            // a governance rejection is deterministic, so it is memoized like a successful parse
            return new ParsedFlow(ProcessedFlow.of(FlowWithException.from(flow, e)), true);
        } catch (Exception e) {
            logParseFailure(flow, execution, e);
            // possibly transient, and the cache has no TTL: memoizing it would pin an un-governed flow for
            // every later execution of this revision until the flow or a setting it resolves against changes.
            // Pins are empty here, so the execution's creator wins: governance fails open rather than
            // stripping a caller's labels over a transient failure.
            return new ParsedFlow(ProcessedFlow.of(FlowParsingService.toFlowWithSource(flow)), false);
        }
    }

    /**
     * Parses a flow for the meta-store cache, keeping unparsable flows as {@link FlowWithException} entries so
     * lookups can still resolve them.
     */
    private FlowWithSource parseOrKeepAsException(FlowInterface flow) {
        if (flow instanceof FlowWithSource flowWithSource) {
            return flowWithSource;
        }
        try {
            return flowParsingService.parse(flow, false);
        } catch (Exception e) {
            log.error("Unable to parse flow {}", flow.getId(), e);
            return FlowWithException.from(flow, e).toBuilder().deleted(flow.isDeleted()).build();
        }
    }

    private void logBlocked(FlowInterface flow, @Nullable Execution execution, FlowBlockedException e) {
        if (execution == null) {
            log.warn("Flow {} is blocked by governance: {}", flow.uid(), e.getMessage());
            return;
        }

        logToExecution(execution, e);
    }

    private void logParseFailure(FlowInterface flow, @Nullable Execution execution, Exception e) {
        if (execution == null) {
            log.error("Unable to parse flow {} for runtime", flow.uid(), e);
            return;
        }

        logToExecution(execution, e);
    }

    private void logToExecution(Execution execution, Exception e) {
        var logger = runContextLoggerFactory.create(execution);
        logger.emitLogs(RunContextLogger.logEntries(Execution.loggingEventFromException(e), LogEntry.of(execution)));
    }

    /**
     * A flow parsed for runtime, and whether the outcome is stable enough to memoize.
     */
    private record ParsedFlow(ProcessedFlow processed, boolean cacheable) {
    }

}
