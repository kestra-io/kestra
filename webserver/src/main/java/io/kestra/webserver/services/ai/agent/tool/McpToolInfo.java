package io.kestra.webserver.services.ai.agent.tool;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The text people see for an {@link McpExposedTool}, which the tool description written for the model is not.
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface McpToolInfo {
    /**
     * @return a short name, such as "Read flow", shown by MCP clients and in the UI instead of the tool name
     */
    String title();

    /**
     * @return one sentence telling what the tool is for, shown in the UI
     */
    String summary();
}
