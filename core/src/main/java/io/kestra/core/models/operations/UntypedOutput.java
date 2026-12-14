package io.kestra.core.models.operations;

import java.util.Map;

import io.kestra.core.serializers.JacksonMapper;

/**
 * An {@link OperationOutput} as it travels, converted by the caller into a type it owns.
 */
public record UntypedOutput(Map<String, Object> value) implements OperationOutput {

    public static UntypedOutput of(OperationOutput output) {
        return new UntypedOutput(JacksonMapper.toMap(output));
    }

    public <T extends OperationOutput> T as(Class<T> type) {
        return JacksonMapper.toMap(value, type);
    }
}
