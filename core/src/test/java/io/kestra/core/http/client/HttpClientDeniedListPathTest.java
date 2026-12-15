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
@Property(name = "kestra.tasks.http.allowed-list", value = "http://localhost:1")
@Property(name = "kestra.tasks.http.denied-list", value = "http://localhost:1/admin")
class HttpClientDeniedListPathTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void shouldRejectDotSegmentsWhenDeniedEntryHasPath() throws IllegalVariableEvaluationException, IOException {
        assertDenied("http://localhost:1/x/../admin");
    }

    @Test
    void shouldIgnorePathParametersWhenMatchingDeniedEntryPath() throws IllegalVariableEvaluationException, IOException {
        assertDenied("http://localhost:1/admin;x=1");
        assertDenied("http://localhost:1/x;%5c..%5cadmin");
        assertDenied("http://localhost:1/x;%252f..%252fadmin");
    }

    private void assertDenied(String uri) throws IllegalVariableEvaluationException, IOException {
        try (HttpClient client = HttpClient.builder().runContext(runContextFactory.of()).build()) {
            var exception = assertThrows(IllegalArgumentException.class, () -> client.request(HttpRequest.of(URI.create(uri)), String.class));
            assertThat(exception.getMessage()).isEqualTo("The URI %s is in the configured denied list (kestra.tasks.http.denied-list).".formatted(uri));
        }
    }
}
