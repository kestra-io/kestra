package io.kestra.core.exceptions;

import java.io.Serial;

/**
 * Thrown when the outputs of a task cannot be read while they are being accessed.
 * <p>
 * Outputs are loaded in the middle of a rendering, so code that tolerates a failing expression must let this one through:
 * the expression is not at fault, and ignoring it would silently lose data.
 */
public class OutputLoadingException extends KestraRuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public OutputLoadingException(String message, Throwable cause) {
        super(message, cause);
    }
}
