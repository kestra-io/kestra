package io.kestra.core.services;

/**
 * Decides whether the current caller may execute flows of a namespace, for code paths that start an
 * execution outside the execution endpoints, such as the {@code subflow()} Pebble function.
 */
public interface FlowExecutionAccessControl {

    /**
     * @param tenantId the tenant of the flow being rendered, which is not necessarily the tenant of the request.
     */
    boolean canExecute(String tenantId, String namespace);
}
