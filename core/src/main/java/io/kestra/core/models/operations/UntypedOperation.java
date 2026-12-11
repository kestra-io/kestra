package io.kestra.core.models.operations;

import java.util.Map;

import io.kestra.core.serializers.JacksonMapper;

import jakarta.annotation.Nullable;

/**
 * An {@link Operation} as it travels: its plugin type and raw properties, resolved and validated on the worker only.
 *
 * @param version an optional pin of the plugin version.
 */
public record UntypedOperation(String type, @Nullable String version, Map<String, Object> spec) {

    public static UntypedOperation of(String type, OperationSpec spec) {
        return new UntypedOperation(type, null, JacksonMapper.toMap(spec));
    }
}
