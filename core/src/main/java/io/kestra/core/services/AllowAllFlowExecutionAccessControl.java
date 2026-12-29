package io.kestra.core.services;

import jakarta.inject.Singleton;

/**
 * Default OSS {@link FlowExecutionAccessControl}: OSS has no per-user permission, so every caller may
 * execute every flow.
 */
@Singleton
public class AllowAllFlowExecutionAccessControl implements FlowExecutionAccessControl {

    @Override
    public boolean canExecute(String tenantId, String namespace) {
        return true;
    }
}
