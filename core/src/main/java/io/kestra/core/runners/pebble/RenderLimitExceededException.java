package io.kestra.core.runners.pebble;

import io.pebbletemplates.pebble.error.PebbleException;

/**
 * Thrown while rendering a Pebble expression when a resource limit would be exceeded.
 * <p>
 * It extends {@link PebbleException} because {@code VariableRenderer.renderOnce} only maps {@link java.io.IOException}
 * and {@link PebbleException} to an {@link io.kestra.core.exceptions.IllegalVariableEvaluationException}.
 */
public class RenderLimitExceededException extends PebbleException {
    public RenderLimitExceededException(String message) {
        super(null, message);
    }
}
