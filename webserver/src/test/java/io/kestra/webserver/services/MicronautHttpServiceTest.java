package io.kestra.webserver.services;

import org.junit.jupiter.api.Test;

import io.kestra.core.http.HttpRequest;

import static org.assertj.core.api.Assertions.assertThat;

class MicronautHttpServiceTest {
    private static final String URI = "/api/v1/main/executions/webhook/io.kestra.tests/webhook/a-secret-key";

    @Test
    void shouldLeaveOutCookiesWhenConvertingRequest() {
        HttpRequest request = MicronautHttpService.from(
            io.micronaut.http.HttpRequest.GET(URI).header("cookie", "a=b").header("X-Custom", "value")
        );

        assertThat(request.getHeaders().firstValue("Cookie")).isEmpty();
        assertThat(request.getHeaders().firstValue("X-Custom")).contains("value");
    }
}
