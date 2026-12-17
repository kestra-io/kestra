package io.kestra.mcp;

import java.util.Optional;

import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.repositories.McpServerRepositoryInterface;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Defines the MCP servers users store and manage, each exposing the flows whose {@code McpToolTrigger} targets it.
 */
@Singleton
@Order(Ordered.LOWEST_PRECEDENCE)
public class RepositoryMcpServerProvider implements McpServerProvider {
    private final McpServerRepositoryInterface mcpServerRepository;

    @Inject
    public RepositoryMcpServerProvider(McpServerRepositoryInterface mcpServerRepository) {
        this.mcpServerRepository = mcpServerRepository;
    }

    @Override
    public McpToolSource.Kind toolSource() {
        return McpToolSource.Kind.FLOWS;
    }

    @Override
    public Optional<McpServer> get(@Nullable String tenantId, String serverId) {
        return mcpServerRepository.get(tenantId, serverId);
    }
}
