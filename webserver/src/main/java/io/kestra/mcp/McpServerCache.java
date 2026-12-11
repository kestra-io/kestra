package io.kestra.mcp;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.models.McpServerClusterEventPayload;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.server.ClusterEvent;

import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Shared, cluster-aware cache of {@link McpServer} entries keyed by {@code (tenantId, serverId)}.
 *
 * <p>
 * Subscribes once to {@link ClusterEvent.EventType#MCP_SERVER_CHANGED} and invalidates the
 * matching entry whenever a server is created, updated, or deleted on any node. Other components
 * that maintain derived caches keyed off the same {@code (tenantId, serverId)} can register an
 * invalidation listener via {@link #addInvalidationListener(BiConsumer)} instead of subscribing
 * to the cluster-event queue themselves.
 */
@Slf4j
@Singleton
@Requires(property = "kestra.server-type", pattern = "(WEBSERVER|STANDALONE)")
public class McpServerCache {

    private final BroadcastQueueInterface<ClusterEvent> clusterEventQueue;
    private final List<McpServerProvider> serverProviders;

    private final Cache<McpCacheKey, ResolvedServer> cache;
    private final List<BiConsumer<String, String>> invalidationListeners = new CopyOnWriteArrayList<>();
    private QueueSubscriber<ClusterEvent> clusterEventSubscriber;

    @Inject
    public McpServerCache(
        BroadcastQueueInterface<ClusterEvent> clusterEventQueue,
        McpConfig mcpConfig,
        List<McpServerProvider> serverProviders) {
        this.clusterEventQueue = Objects.requireNonNull(clusterEventQueue);
        this.serverProviders = Objects.requireNonNull(serverProviders);
        McpConfig.ServerCacheConfig serverCacheConfig = mcpConfig.serverCacheConfig();
        this.cache = Caffeine.newBuilder()
            .maximumSize(serverCacheConfig.maximumSize())
            .expireAfterAccess(serverCacheConfig.expireAfterAccess())
            .build();
    }

    @PostConstruct
    public void start() {
        clusterEventSubscriber = clusterEventQueue.subscriber().subscribe(either ->
        {
            if (either.isRight()) {
                log.warn("Failed to deserialize cluster event in MCP server cache: {}", either.getRight().getMessage());
                return;
            }
            ClusterEvent event = either.getLeft();
            if (event.eventType() == ClusterEvent.EventType.MCP_SERVER_CHANGED) {
                McpServerClusterEventPayload payload = McpServerClusterEventPayload.fromJson(event.message());
                invalidate(payload.tenantId(), payload.serverId());
            }
        });
    }

    @PreDestroy
    public void stop() {
        if (clusterEventSubscriber != null) {
            clusterEventSubscriber.close();
        }
    }

    /**
     * Returns the {@link McpServer} for the given tenant + server id.
     */
    public Optional<McpServer> get(String tenantId, String serverId) {
        return resolve(tenantId, serverId).map(ResolvedServer::server);
    }

    /**
     * Returns the {@link McpServer} for the given tenant + server id along with the kind of tool source
     * serving it, from the first {@link McpServerProvider} that defines it. A server found is cached until
     * invalidated; a missing one is not.
     */
    public Optional<ResolvedServer> resolve(String tenantId, String serverId) {
        McpCacheKey key = new McpCacheKey(tenantId, serverId);
        ResolvedServer cached = cache.getIfPresent(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        for (McpServerProvider provider : serverProviders) {
            Optional<McpServer> provided = provider.get(tenantId, serverId);
            if (provided.isPresent()) {
                ResolvedServer resolved = new ResolvedServer(provided.get(), provider.toolSource(), provider.authTypes(provided.get()));
                cache.put(key, resolved);
                return Optional.of(resolved);
            }
        }
        return Optional.empty();
    }

    /**
     * Drops any cached entry for the given tenant + server id and notifies invalidation listeners.
     */
    public void invalidate(String tenantId, String serverId) {
        cache.invalidate(new McpCacheKey(tenantId, serverId));
        for (BiConsumer<String, String> listener : invalidationListeners) {
            try {
                listener.accept(tenantId, serverId);
            } catch (Exception e) {
                log.warn("MCP server cache invalidation listener threw", e);
            }
        }
    }

    /**
     * Registers a listener invoked whenever an entry is invalidated (whether by a cluster event
     * or an explicit {@link #invalidate(String, String)} call). Useful for components that keep
     * derived caches keyed by the same {@code (tenantId, serverId)}.
     */
    public void addInvalidationListener(BiConsumer<String, String> listener) {
        invalidationListeners.add(Objects.requireNonNull(listener));
    }

    public record ResolvedServer(McpServer server, McpToolSource.Kind toolSource, Set<McpServer.AuthType> authTypes) {
    }

    private record McpCacheKey(String tenantId, String serverId) {
    }
}
