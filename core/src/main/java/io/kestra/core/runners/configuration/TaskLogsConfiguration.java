package io.kestra.core.runners.configuration;

import io.kestra.core.models.tasks.runners.AbstractLogConsumer;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Context;
import io.micronaut.core.bind.annotation.Bindable;
import jakarta.validation.constraints.Min;

/**
 * Configures how the logs of tasks are read.
 *
 * @param maxLineLength The number of characters a script can write on a single line before the line is cut. A
 *        {@code ::{...}::} line longer than that is ignored.
 */
// The minimum leaves room for what kotlp adds around each line, which includes the whole command of the task.
// Eager, for an invalid value to prevent the server from starting instead of failing every task.
@Context
@ConfigurationProperties("kestra.tasks.logs")
public record TaskLogsConfiguration(
    @Min(1024 * 1024) @Bindable(defaultValue = "" + AbstractLogConsumer.DEFAULT_MAX_LINE_LENGTH) int maxLineLength) {
}
