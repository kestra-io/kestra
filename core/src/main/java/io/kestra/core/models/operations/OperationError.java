package io.kestra.core.models.operations;

import com.fasterxml.jackson.annotation.JsonCreator;

import io.kestra.core.utils.Enums;

/**
 * Why an operation has no answer.
 */
public record OperationError(Code code, String message) {

    public enum Code {
        INVALID_OPERATION,
        OPERATION_FAILED,
        WORKER_LOST,
        NO_WORKER_AVAILABLE,
        PAYLOAD_TOO_LARGE,
        UNKNOWN;

        @JsonCreator
        public static Code fromString(final String value) {
            return Enums.getForNameIgnoreCase(value, Code.class, UNKNOWN);
        }
    }
}
