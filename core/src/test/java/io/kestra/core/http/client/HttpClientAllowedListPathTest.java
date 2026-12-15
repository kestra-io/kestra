package io.kestra.core.http.client;

import java.io.IOException;
import java.net.URI;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.http.HttpRequest;
import io.kestra.core.junit.annotations.KestraTest;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@Property(name = "kestra.tasks.http.allowed-list", value = "http://localhost:1/v1/reports")
@Property(name = "kestra.tasks.http.denied-list", value = "http://localhost:1/v1/reports/private")
class HttpClientAllowedListPathTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void shouldRejectAdjacentPathWhenAllowedEntryHasPath() throws IllegalVariableEvaluationException, IOException {
        assertNotAllowed("http://localhost:1/v1/reports-admin");
    }

    @Test
    void shouldRejectDotSegmentsWhenAllowedEntryHasPath() throws IllegalVariableEvaluationException, IOException {
        assertNotAllowed("http://localhost:1/v1/reports/../admin");
        assertNotAllowed("http://localhost:1/v1/reports/%2e%2e/admin");
    }

    @Test
    void shouldAllowPathWhenItIsUnderAllowedEntryPath() throws IllegalVariableEvaluationException, IOException {
        assertConnects("http://localhost:1/v1/reports");
        assertConnects("http://localhost:1/v1/reports/daily");
    }

    @Test
    void shouldRejectPathParametersWhenDeniedEntryHasPath() throws IllegalVariableEvaluationException, IOException {
        assertDenied("http://localhost:1/v1/reports/private;x=1");
        assertConnects("http://localhost:1/v1/reports/private-public");
    }

    @Test
    void shouldKeepPathParametersWhenMatchingAllowedEntryPath() throws IllegalVariableEvaluationException, IOException {
        assertNotAllowed("http://localhost:1/v1/reports/..;x=1/admin");
        assertNotAllowed("http://localhost:1/v1/reports;x=1");
        assertNotAllowed("http://localhost:1/v1/reports;/admin");
        assertNotAllowed("http://localhost:1/v1/reports/a;%5c..%5cadmin");
        assertNotAllowed("http://localhost:1/v1/reports/a;%252f..%252fadmin");
        assertConnects("http://localhost:1/v1/reports/daily;x=1");
    }

    private void assertNotAllowed(String uri) throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = HttpClient.builder().runContext(runContextFactory.of()).build()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(HttpRequest.of(URI.create(uri)), String.class));
            assertThat(exception.getMessage()).isEqualTo("The URI %s is not in the configured allowed list (kestra.tasks.http.allowed-list).".formatted(uri));
        }
    }

    private void assertDenied(String uri) throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = HttpClient.builder().runContext(runContextFactory.of()).build()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(HttpRequest.of(URI.create(uri)), String.class));
            assertThat(exception.getMessage()).isEqualTo("The URI %s is in the configured denied list (kestra.tasks.http.denied-list).".formatted(uri));
        }
    }

    private void assertConnects(String uri) throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = HttpClient.builder().runContext(runContextFactory.of()).build()) {
            assertThrows(HttpClientRequestException.class, () -> client.request(HttpRequest.of(URI.create(uri)), String.class));
        }
    }
}
