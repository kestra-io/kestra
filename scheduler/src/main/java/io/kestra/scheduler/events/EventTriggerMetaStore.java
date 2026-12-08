package io.kestra.scheduler.events;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.events.EventTypes;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.FlowParsingService;
import io.kestra.core.utils.ListUtils;
import io.kestra.plugin.core.trigger.Event;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * The {@link Event} triggers of the last non-draft revision of every enabled flow, by tenant, as authored: governance
 * is applied by the {@link EventRouter} when an event matches, so that a policy change takes effect on the next event.
 * Written by the flow broadcast listener and read concurrently by the event consumers.
 */
@Singleton
@Slf4j
public class EventTriggerMetaStore {

    private final FlowRepositoryInterface flowRepository;
    private final FlowParsingService flowParsingService;
    private final BroadcastQueueInterface<FlowInterface> flowQueue;
    private final Map<String, Map<String, StoredFlow>> flowsByTenant = new ConcurrentHashMap<>();

    private volatile QueueSubscriber<FlowInterface> subscriber;
    private volatile boolean loaded;

    @Inject
    public EventTriggerMetaStore(FlowRepositoryInterface flowRepository, FlowParsingService flowParsingService, BroadcastQueueInterface<FlowInterface> flowQueue) {
        this.flowRepository = Objects.requireNonNull(flowRepository);
        this.flowParsingService = Objects.requireNonNull(flowParsingService);
        this.flowQueue = Objects.requireNonNull(flowQueue);
    }

    /**
     * Subscribes to flow changes and loads every flow. On failure the flow subscriber is closed, so the call can be retried.
     */
    public void start() {
        // subscribed before loading so that no update is lost in between: the revision check orders both sources
        this.subscriber = flowQueue.subscriber().subscribe(either ->
        {
            if (either.isRight()) {
                log.error("Unable to deserialize a flow event: {}", either.getRight().getMessage());
            } else {
                onFlowEvent(either.getLeft());
            }
        });
        try {
            flowRepository.findAllWithSourceForExecutionForAllTenants().forEach(this::store);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
        loaded = true;
        flowsByTenant.values().forEach(flows -> flows.values().removeIf(flow -> flow.triggers().isEmpty()));
    }

    public List<EventTriggerMeta> findByType(String tenantId, String type) {
        Map<String, StoredFlow> flows = flowsByTenant.get(tenantKey(tenantId));
        if (flows == null) {
            return List.of();
        }
        return flows.values().stream()
            .flatMap(flow -> flow.triggers().stream())
            .filter(meta -> meta.types().stream().anyMatch(pattern -> EventTypes.matches(pattern, type)))
            .toList();
    }

    @PreDestroy
    public void close() {
        if (subscriber != null) {
            subscriber.close();
            subscriber = null;
        }
    }

    @VisibleForTesting
    void onFlowEvent(FlowInterface flow) {
        if (flow.isDraft() && !flow.isDeleted()) {
            log.debug("Ignoring the draft revision {} of flow '{}'.", flow.getRevision(), flow.uidWithoutRevision());
            return;
        }
        store(flow);
    }

    private void store(FlowInterface flow) {
        flowsByTenant.computeIfAbsent(tenantKey(flow.getTenantId()), key -> new ConcurrentHashMap<>())
            .compute(flow.uidWithoutRevision(), (key, current) ->
            {
                if (current != null && flow.getRevision() != null && current.revision() > flow.getRevision()) {
                    log.debug("Ignoring the outdated event for flow '{}' revision {}.", key, flow.getRevision());
                    return current;
                }
                int revision = Objects.requireNonNullElse(flow.getRevision(), 0);
                List<EventTriggerMeta> triggers = flow.isDeleted() ? List.of() : triggers(flow, revision);
                // until the load ends, an entry without triggers keeps its revision so that an older loaded copy cannot override it
                return triggers.isEmpty() && loaded ? null : new StoredFlow(revision, triggers);
            });
    }

    private List<EventTriggerMeta> triggers(FlowInterface flow, int revision) {
        if (flow.isDisabled()) {
            return List.of();
        }
        FlowWithSource stored = parse(flow);
        if (stored == null) {
            return List.of();
        }
        return ListUtils.emptyOnNull(stored.getTriggers()).stream()
            .filter(trigger -> trigger instanceof Event event && !event.isDisabled() && event.getOn() != null)
            .map(Event.class::cast)
            .map(
                trigger -> new EventTriggerMeta(
                    flow.getTenantId(),
                    flow.getNamespace(),
                    flow.getId(),
                    revision,
                    trigger.getId(),
                    ListUtils.emptyOnNull(trigger.getOn().getTypes()),
                    trigger.getWhen(),
                    stored,
                    trigger
                )
            )
            .toList();
    }

    private FlowWithSource parse(FlowInterface flow) {
        if (flow instanceof FlowWithSource stored) {
            return stored;
        }
        try {
            return flowParsingService.parse(flow, false);
        } catch (Exception e) {
            log.warn("Unable to parse flow '{}', its event triggers are ignored.", flow.uidWithoutRevision(), e);
            return null;
        }
    }

    private static String tenantKey(String tenantId) {
        return Objects.requireNonNullElse(tenantId, "");
    }

    private record StoredFlow(int revision, List<EventTriggerMeta> triggers) {
    }
}
