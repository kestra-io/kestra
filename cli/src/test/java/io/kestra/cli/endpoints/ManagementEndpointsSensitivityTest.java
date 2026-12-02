package io.kestra.cli.endpoints;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.micronaut.configuration.metrics.management.endpoint.MetricsEndpoint;
import io.micronaut.configuration.metrics.micrometer.prometheus.management.PrometheusEndpoint;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.Environment;
import io.micronaut.core.io.socket.SocketUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.management.endpoint.EndpointSensitivityProcessor;
import io.micronaut.runtime.server.EmbeddedServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Micronaut defaults /prometheus to sensitive but not /metrics, so scrapers 401 once the security filter is on (EE).
@SuppressWarnings("rawtypes")
class ManagementEndpointsSensitivityTest {
    @Test
    void metricsAndPrometheusAreNotSensitive() {
        try (ApplicationContext ctx = ApplicationContext.run(Environment.CLI, Environment.TEST)) {
            Map<ExecutableMethod, Boolean> sensitivity = ctx.getBean(EndpointSensitivityProcessor.class).getEndpointMethods();

            assertThat(sensitiveFlags(sensitivity, PrometheusEndpoint.class)).isNotEmpty().containsOnly(false);
            assertThat(sensitiveFlags(sensitivity, MetricsEndpoint.class)).isNotEmpty().containsOnly(false);
        }
    }

    @Test
    void shouldRejectAnonymousCallsToSensitiveEndpointsWhenNoManagementCredentialsAreSet() {
        int port = SocketUtils.findAvailableTcpPort();
        try (ApplicationContext ctx = ApplicationContext.run(Map.of("endpoints.all.port", port), Environment.CLI, Environment.TEST)) {
            ctx.getBean(EmbeddedServer.class).start();

            try (HttpClient client = ctx.createBean(HttpClient.class, URI.create("http://localhost:" + port))) {
                assertThatThrownBy(() -> client.toBlocking().exchange(HttpRequest.GET("/routes")))
                    .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode()));
                assertThat(client.toBlocking().exchange(HttpRequest.GET("/prometheus")).getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
            }
        }
    }

    @Test
    void shouldOnlyAllowSensitiveEndpointsWithValidManagementCredentials() {
        int port = SocketUtils.findAvailableTcpPort();
        Map<String, Object> properties = Map.of(
            "endpoints.all.port", port,
            "endpoints.all.basic-auth.username", "foo",
            "endpoints.all.basic-auth.password", "bar"
        );
        try (ApplicationContext ctx = ApplicationContext.run(properties, Environment.CLI, Environment.TEST)) {
            ctx.getBean(EmbeddedServer.class).start();

            try (HttpClient client = ctx.createBean(HttpClient.class, URI.create("http://localhost:" + port))) {
                assertThat(client.toBlocking().exchange(HttpRequest.GET("/routes").basicAuth("foo", "bar")).getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
                assertThatThrownBy(() -> client.toBlocking().exchange(HttpRequest.GET("/routes")))
                    .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode()));
                assertThatThrownBy(() -> client.toBlocking().exchange(HttpRequest.GET("/routes").basicAuth("foo", "wrong")))
                    .isInstanceOfSatisfying(HttpClientResponseException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode()));
            }
        }
    }

    private static List<Boolean> sensitiveFlags(Map<ExecutableMethod, Boolean> sensitivity, Class<?> endpoint) {
        return sensitivity.entrySet().stream()
            .filter(entry -> entry.getKey().getDeclaringType().equals(endpoint))
            .map(Map.Entry::getValue)
            .toList();
    }
}
