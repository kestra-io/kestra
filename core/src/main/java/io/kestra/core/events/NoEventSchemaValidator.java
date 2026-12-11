package io.kestra.core.events;

import java.net.URI;
import java.util.Map;
import java.util.Optional;

import io.kestra.core.runners.RunContext;

import jakarta.annotation.Nullable;
import jakarta.inject.Singleton;

/**
 * Event schemas are an Enterprise Edition feature: no event is checked, and none carries a {@code dataschema}.
 */
@Singleton
public class NoEventSchemaValidator implements EventSchemaValidator {
    @Override
    public Optional<URI> validate(RunContext runContext, String type, @Nullable String schemaVersion, Map<String, Object> data) {
        if (schemaVersion != null) {
            runContext.logger().warn("Event schemas are an Enterprise Edition feature: schema version '{}' of event type '{}' is ignored.", schemaVersion, type);
        }
        return Optional.empty();
    }
}
