package io.kestra.mcp;

import java.util.Optional;
import java.util.Set;

import io.kestra.core.mcp.models.McpServer;

import io.micronaut.core.annotation.Nullable;

/**
 * Supplies MCP server definitions, whether stored by users or defined by configuration.
 * <p>
 * {@link McpServerCache} asks the providers by their {@code @Order} and keeps the first server found, so an
 * earlier provider shadows a server with the same id from a later one. {@link RepositoryMcpServerProvider} is
 * always asked last. An implementation must not depend on {@link McpServerCache}.
 */
public interface McpServerProvider {
    /**
     * @return the kind of tool source that serves the servers this provider defines
     */
    McpToolSource.Kind toolSource();

    Optional<McpServer> get(@Nullable String tenantId, String serverId);

    /**
     * @return the authentication methods a caller may use on a server this provider defines
     */
    default Set<McpServer.AuthType> authTypes(McpServer server) {
        return Set.of(server.authType());
    }
}
