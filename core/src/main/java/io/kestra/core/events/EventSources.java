package io.kestra.core.events;

import java.util.Objects;

/**
 * Builds the {@link Event#source()} of events: a URI-reference, relative to the Kestra instance, naming the context that produced the event.
 * <p>
 * Users filter on these values in their conditions, so a format must not change once released.
 */
public final class EventSources {

    private EventSources() {
    }

    /**
     * @return {@code /{tenantId}/flows/{namespace}/{flowId}}, the source of the events emitted by a flow
     */
    public static String flow(String tenantId, String namespace, String flowId) {
        return "/%s/flows/%s/%s".formatted(Objects.requireNonNull(tenantId), Objects.requireNonNull(namespace), Objects.requireNonNull(flowId));
    }

    /**
     * @return {@code /{targetTenantId}/shares/{shareId}}, the source of the events a tenant receives through a share
     */
    public static String share(String targetTenantId, String shareId) {
        return "/%s/shares/%s".formatted(Objects.requireNonNull(targetTenantId), Objects.requireNonNull(shareId));
    }
}
