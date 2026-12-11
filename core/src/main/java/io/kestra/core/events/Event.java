package io.kestra.core.events;

import jakarta.annotation.Nullable;

import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * An event published on the Kestra event bus by an Emit task, or by the platform for the {@code kestra.internal.*} types.
 * Its {@code source} is built by {@link EventSources}.
 */
public record Event(
    String id,
    String type,
    String source,
    @Nullable String subject,
    Instant time,
    String tenantId,
    String namespace,
    Map<String, Object> data,
    @Nullable URI dataschema,
    Map<String, URI> attachments,
    EventProducer producer,
    EventCausality causality,
    boolean shareable,
    @Nullable EventOrigin origin
) {
    /** The longest subject an event can carry, since the subject keys the event on the queue. */
    public static final int MAX_SUBJECT_LENGTH = 250;

    public Map<String, Object> toVariables() {
        Map<String, Object> variables = new HashMap<>();
        variables.put("id", id);
        variables.put("type", type);
        variables.put("subject", subject);
        variables.put("time", time);
        variables.put("source", source);
        variables.put("namespace", namespace);
        variables.put("data", data);
        variables.put("dataschema", dataschema == null ? null : dataschema.toString());
        variables.put("attachments", attachments);
        variables.put("correlationId", causality.correlationId());
        return variables;
    }
}
