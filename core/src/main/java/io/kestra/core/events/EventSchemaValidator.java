package io.kestra.core.events;

import java.net.URI;
import java.util.Map;
import java.util.Optional;

import io.kestra.core.runners.RunContext;

import jakarta.annotation.Nullable;

/**
 * Checks the data of an event against the schema of its type when the Emit task runs.
 */
public interface EventSchemaValidator {
    /**
     * Throws when the event cannot be emitted: its schema version is unknown or disabled, or its data breaks a schema
     * enforced strictly.
     *
     * @param schemaVersion the version the Emit task declares, the latest enabled one when null
     * @return the {@code dataschema} the event carries, empty when its type has no schema
     */
    Optional<URI> validate(RunContext runContext, String type, @Nullable String schemaVersion, Map<String, Object> data);
}
