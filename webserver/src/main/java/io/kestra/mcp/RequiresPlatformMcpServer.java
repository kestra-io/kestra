package io.kestra.mcp;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import io.micronaut.context.annotation.Requires;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * Restricts a bean to an instance where the platform MCP server is enabled in the configuration.
 *
 * @see PlatformMcpServerConfig#enabled()
 */
@Documented
@Requires(property = "kestra.mcp.platform-server.enabled", value = "true")
@Retention(RUNTIME)
@Target({ ElementType.ANNOTATION_TYPE, ElementType.TYPE })
public @interface RequiresPlatformMcpServer {
}
