package io.kestra.core.operations;

import java.time.Duration;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

@ConfigurationProperties("kestra.worker-operations")
public record WorkerOperationConfig(
    @Bindable(defaultValue = "PT30S") Duration defaultTimeout,
    @Bindable(defaultValue = "PT10M") Duration maxTimeout) {
}
