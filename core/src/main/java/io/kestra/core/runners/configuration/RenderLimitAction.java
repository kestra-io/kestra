package io.kestra.core.runners.configuration;

/**
 * What a render does once it computes more than {@code kestra.variables.max-computed-size}.
 */
public enum RenderLimitAction {
    NONE,
    WARN,
    FAIL
}
