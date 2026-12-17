package io.kestra.webserver.services.ai.agent.tool;

import io.kestra.core.mcp.models.McpToolAnnotations;

/**
 * A tool that is also exposed to external MCP clients on the platform MCP server. Only tools implementing this
 * interface are exposed there, so nothing reaches those clients without opting in.
 */
public interface McpExposedTool extends AiTool {
    /**
     * @return the hints MCP clients use to decide whether a call needs the user's approval
     */
    McpToolAnnotations annotations();

    default String title() {
        return info().title();
    }

    default String summary() {
        return info().summary();
    }

    private McpToolInfo info() {
        McpToolInfo info = getClass().getAnnotation(McpToolInfo.class);
        if (info == null) {
            throw new IllegalStateException("The MCP tool '%s' must be annotated with @McpToolInfo.".formatted(getClass().getName()));
        }
        return info;
    }
}
