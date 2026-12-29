package io.kestra.core.worker;

import io.micronaut.core.annotation.Nullable;

/**
 * A change to a flow, namespace or tenant pushed to workers.
 *
 * @param deleted whether the change deletes it, so that a worker can release what it holds for it
 */
public record MetadataChangePayload(Type type, String tenantId, @Nullable String namespace, boolean deleted) {

    public MetadataChangePayload(Type type, String tenantId, @Nullable String namespace) {
        this(type, tenantId, namespace, false);
    }

    public enum Type {
        NAMESPACE,
        TENANT,
        FLOW
    }
}
