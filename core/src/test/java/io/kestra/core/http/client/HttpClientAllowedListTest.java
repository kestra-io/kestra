package io.kestra.core.http.client;

import java.io.IOException;
import java.net.Proxy;
import java.net.URI;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.ProxyConfiguration;
import io.kestra.core.junit.annotations.KestraTest;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@Property(name = "kestra.tasks.http.allowed-list", value = "http://localhost")
class HttpClientAllowedListTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    private HttpClient client() throws IllegalVariableEvaluationException {
        return HttpClient.builder().runContext(runContextFactory.of()).build();
    }

    @Test
    void shouldRejectUriWhenHostIsDisguisedViaUserInfo() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost@169.254.169.254/")),
                String.class
            ));
            assertThat(exception.getMessage()).isEqualTo("The URI http://localhost@169.254.169.254/ is not in the configured allowed list (kestra.tasks.http.allowed-list).");
        }
    }

    @Test
    void shouldRejectTaskProxyWhenItIsNotInTheAllowedList() throws IllegalVariableEvaluationException {
        HttpConfiguration configuration = HttpConfiguration.builder()
            .proxy(
                ProxyConfiguration.builder()
                    .type(io.kestra.core.models.property.Property.ofValue(Proxy.Type.HTTP))
                    .address(io.kestra.core.models.property.Property.ofValue("203.0.113.7"))
                    .port(io.kestra.core.models.property.Property.ofValue(3128))
                    .build()
            )
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> HttpClient.builder()
            .runContext(runContextFactory.of())
            .configuration(configuration)
            .build());
        assertThat(exception.getMessage()).isEqualTo("The URI http://203.0.113.7:3128 is not in the configured allowed list (kestra.tasks.http.allowed-list).");
    }

    @Test
    void shouldRejectTaskProxyWhenItsAddressHidesAnotherHost() {
        HttpConfiguration configuration = HttpConfiguration.builder()
            .proxy(
                ProxyConfiguration.builder()
                    .type(io.kestra.core.models.property.Property.ofValue(Proxy.Type.HTTP))
                    .address(io.kestra.core.models.property.Property.ofValue("169.254.169.254@localhost"))
                    .port(io.kestra.core.models.property.Property.ofValue(3128))
                    .build()
            )
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> HttpClient.builder()
            .runContext(runContextFactory.of())
            .configuration(configuration)
            .build());
        assertThat(exception.getMessage()).isEqualTo("The proxy address '169.254.169.254@localhost' is not valid (options.proxy.address).");
    }

    @Test
    void shouldRejectUriWhenHostIsDisguisedViaSubdomainSuffix() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost.attacker.example/")),
                String.class
            ));
            assertThat(exception.getMessage()).isEqualTo("The URI http://localhost.attacker.example/ is not in the configured allowed list (kestra.tasks.http.allowed-list).");
        }
    }

    @Test
    void shouldAllowRequestWhenHostExactlyMatchesAllowedEntry() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            // localhost matches the allowed list, so the request must fail on connecting to the
            // (almost certainly unbound) port rather than on the allow-list check itself.
            assertThrows(HttpClientRequestException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost:1/")),
                String.class
            ));
        }
    }

    @Test
    void shouldRejectRequestWhenHostHeaderNamesAnotherHost() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost:1/"), Map.of("Host", List.of("internal.example"))),
                String.class
            ));
            assertThat(exception.getMessage()).startsWith("The Host header 'internal.example' does not match the host of the URI");

            assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost:1/"), Map.of("Host", List.of("localhost", "internal.example"))),
                String.class
            ));
            assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost:1/"), Map.of("Host", List.of("localhost:2"))),
                String.class
            ));
            assertThrows(HttpClientRequestException.class, () -> client.request(
                HttpRequest.of(URI.create("http://localhost:1/"), Map.of("Host", List.of("LOCALHOST:1"))),
                String.class
            ));
        }
    }

    @Test
    void shouldRejectUriWhenHostIsASubdomainOfAnExactAllowedEntry() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http://sub.localhost/")),
                String.class
            ));
            assertThat(exception.getMessage()).isEqualTo("The URI http://sub.localhost/ is not in the configured allowed list (kestra.tasks.http.allowed-list).");
        }
    }

    @Test
    void shouldRejectUriWhenAuthorityHasNoParsableHost() throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = client()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(
                HttpRequest.of(URI.create("http:///path")),
                String.class
            ));
            assertThat(exception.getMessage()).isEqualTo("The URI http:///path has no resolvable host to check against the configured allow/deny lists (kestra.tasks.http.allowed-list / kestra.tasks.http.denied-list).");
        }
    }
}
