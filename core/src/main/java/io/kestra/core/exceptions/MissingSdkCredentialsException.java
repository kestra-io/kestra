package io.kestra.core.exceptions;

/**
 * Thrown by {@link io.kestra.core.runners.SDK#requireDefaultAuthentication()} when no default SDK credentials resolve for a task.
 *
 * <p>
 * Extends {@link IllegalArgumentException} so that plugins already handling {@code IllegalArgumentException}
 * for a missing authentication keep working.
 */
public class MissingSdkCredentialsException extends IllegalArgumentException {

    public MissingSdkCredentialsException(String message) {
        super(message);
    }
}
