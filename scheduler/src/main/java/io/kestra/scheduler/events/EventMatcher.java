package io.kestra.scheduler.events;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import io.kestra.core.events.Event;
import io.kestra.core.events.EventTypes;
import io.kestra.core.runners.configuration.VariableConfiguration;
import io.kestra.core.runners.pebble.JsonWriter;
import io.kestra.core.runners.pebble.PebbleEngineFactory;
import io.kestra.core.utils.TruthUtils;

import io.micronaut.core.annotation.Nullable;
import io.pebbletemplates.pebble.PebbleEngine;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Tells whether an event is delivered to a meta. The trigger's {@code when} condition is rendered once, never
 * recursively, with only {@code trigger.event} and {@code flow} in scope, on a restricted Pebble engine without
 * {@code secret()}, so functions with side effects or reaching secrets, the KV store, files or the network are
 * unavailable.
 */
@Singleton
@Slf4j
public class EventMatcher {

    private final PebbleEngine engine;
    private final long maxOutputSize;

    @Inject
    public EventMatcher(PebbleEngineFactory pebbleEngineFactory, @Nullable VariableConfiguration variableConfiguration) {
        this.engine = pebbleEngineFactory.createRestricted(false);
        this.maxOutputSize = (variableConfiguration != null ? variableConfiguration : new VariableConfiguration()).getMaxOutputSize();
    }

    public boolean matches(EventTriggerMeta meta, Event event) {
        if (meta.types().stream().noneMatch(pattern -> EventTypes.matches(pattern, event.type()))) {
            return false;
        }
        if (meta.when() == null || meta.when().isBlank()) {
            return true;
        }
        try {
            JsonWriter writer = new JsonWriter(maxOutputSize);
            engine.getLiteralTemplate(meta.when()).evaluate(writer, variables(meta, event));
            return TruthUtils.isTruthy(Objects.toString(writer.output(), ""));
        } catch (IOException | RuntimeException e) {
            log.warn(
                "Unable to evaluate the 'when' condition of trigger '{}' of flow '{}.{}' for event '{}': {}",
                meta.triggerId(), meta.namespace(), meta.flowId(), event.id(), e.getMessage()
            );
            return false;
        }
    }

    private static Map<String, Object> variables(EventTriggerMeta meta, Event event) {
        Map<String, Object> flow = new HashMap<>();
        flow.put("id", meta.flowId());
        flow.put("namespace", meta.namespace());
        flow.put("revision", meta.flowRevision());
        if (meta.tenantId() != null) {
            flow.put("tenantId", meta.tenantId());
        }
        return Map.of("trigger", Map.of("event", event.toVariables()), "flow", flow);
    }
}
