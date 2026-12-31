package io.kestra.core.exceptions;

import java.io.Serial;

import io.pebbletemplates.pebble.error.AttributeNotFoundException;

public class IllegalVariableEvaluationException extends InternalException {
    @Serial
    private static final long serialVersionUID = 1L;

    public IllegalVariableEvaluationException(Throwable e) {
        super(e);
    }

    public IllegalVariableEvaluationException(String message) {
        super(message);
    }

    public IllegalVariableEvaluationException(String message, Throwable e) {
        super(message, e);
    }

    /**
     * Whether the expression failed because a variable or an attribute does not exist, in which case the message names it without showing any value.
     */
    public boolean isMissingAttribute() {
        return this.getCause() instanceof AttributeNotFoundException;
    }
}
