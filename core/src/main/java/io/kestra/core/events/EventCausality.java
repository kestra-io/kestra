package io.kestra.core.events;

import jakarta.annotation.Nullable;

/**
 * The conversation an {@link Event} belongs to: its correlation id, the id of the event that caused it, and its depth in the chain.
 */
public record EventCausality(String correlationId, @Nullable String causationId, int depth) {
}
