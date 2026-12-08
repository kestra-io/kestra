package io.kestra.core.events;

/**
 * The share an {@link Event} came through, and the tenant that emitted it.
 */
public record EventOrigin(String shareId, String tenantId) {
}
