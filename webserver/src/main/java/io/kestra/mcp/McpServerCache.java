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
import io.kestra.core.mcp.repositories.McpServerRepositoryInterface;
import io.kestra.core.queues.BroadcastQueueInterface;
import io.kestra.core.queues.QueueSubscriber;
import io.kestra.core.server.ClusterEvent;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Nullable;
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

    private final McpServerRepositoryInterface mcpServerRepository;
    private final BroadcastQueueInterface<ClusterEvent> clusterEventQueue;
    private final List<McpServerProvider> serverProviders;

    private final Cache<McpCacheKey, McpServer> cache;
    private final List<BiConsumer<String, String>> invalidationListeners = new CopyOnWriteArrayList<>();
    private QueueSubscriber<ClusterEvent> clusterEventSubscriber;

    @Inject
    public McpServerCache(
        McpServerRepositoryInterface mcpServerRepository,
        BroadcastQueueInterface<ClusterEvent> clusterEventQueue,
        McpConfig mcpConfig,
        List<McpServerProvider> serverProviders) {
        this.mcpServerRepository = Objects.requireNonNull(mcpServerRepository);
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
     * Returns the {@link McpServer} for the given tenant + server id, whether defined by a
     * {@link McpServerProvider} or stored.
     */
    public Optional<McpServer> get(@Nullable String tenantId, String serverId) {
        return resolve(tenantId, serverId).map(ResolvedServer::server);
    }

    /**
     * Returns the {@link McpServer} for the given tenant + server id along with the kind of tool source
     * serving it. Provided servers come first; stored servers are always backed by flows, and are read from
     * the repository on a cache miss and cached if present.
     */
    public Optional<ResolvedServer> resolve(@Nullable String tenantId, String serverId) {
        for (McpServerProvider provider : serverProviders) {
            Optional<McpServer> provided = provider.get(tenantId, serverId);
            if (provided.isPresent()) {
                return Optional.of(new ResolvedServer(provided.get(), provider.toolSource(), provider.authTypes(provided.get())));
            }
        }
        // Stored servers always belong to a tenant, so a request without one can only reach a provided server.
        if (tenantId == null) {
            return Optional.empty();
        }
        return stored(tenantId, serverId).map(server -> new ResolvedServer(server, McpToolSource.Kind.FLOWS, Set.of(server.authType())));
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

    private Optional<McpServer> stored(String tenantId, String serverId) {
        McpCacheKey key = new McpCacheKey(tenantId, serverId);
        McpServer cached = cache.getIfPresent(key);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<McpServer> server = mcpServerRepository.get(tenantId, serverId);
        server.ifPresent(s -> cache.put(key, s));
        return server;
    }

    public record ResolvedServer(McpServer server, McpToolSource.Kind toolSource, Set<McpServer.AuthType> authTypes) {
    }

    private record McpCacheKey(String tenantId, String serverId) {
    }
}
