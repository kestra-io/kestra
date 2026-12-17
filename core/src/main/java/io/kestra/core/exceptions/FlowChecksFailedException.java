package io.kestra.core.exceptions;

import java.io.Serial;
import java.util.List;
import java.util.stream.Collectors;

import io.kestra.core.models.flows.check.Check;

/**
 * Raised when a flow's checks block the creation of an execution.
 */
public class FlowChecksFailedException extends KestraRuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public FlowChecksFailedException(List<Check> failed) {
        super(
            "Flow execution blocked: one or more condition checks evaluated to false. Failed checks: %s."
                .formatted(failed.stream().map(Check::getMessage).collect(Collectors.joining(", ")))
        );
    }
}
