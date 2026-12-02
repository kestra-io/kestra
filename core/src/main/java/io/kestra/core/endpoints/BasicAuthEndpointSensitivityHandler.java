package io.kestra.core.endpoints;

import io.micronaut.context.annotation.Requires;
import io.micronaut.management.endpoint.EndpointSensitivityHandler;
import jakarta.inject.Singleton;

/** Turns off Micronaut's {@code EndpointsFilter} so that {@link BasicAuthEndpointsFilter} decides who reaches sensitive endpoints. */
@Singleton
@Requires(property = "endpoints.all.basic-auth")
public class BasicAuthEndpointSensitivityHandler implements EndpointSensitivityHandler {
}
