package io.kestra.webserver.filter;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.webserver.services.BasicAuthService;

import io.micronaut.context.annotation.Property;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.security.csrf.CsrfConfiguration;
import io.micronaut.security.csrf.generator.CsrfTokenGenerator;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CsrfTokenFilter}'s {@code "/api/.*"} pattern also covers {@code <context-path>/api/...}, because Micronaut
 * prepends the server context path to {@code @ServerFilter} patterns, regex ones included ({@code appendContextPath}
 * defaults to true): CSRF is not bypassed when {@code micronaut.server.context-path} is set.
 */
@MicronautTest
@Property(name = "micronaut.server.context-path", value = "/kestra")
class CsrfTokenFilterContextPathTest {
    @Inject
    @Client("/")
    private ReactorHttpClient client;

    @Inject
    private BasicAuthService.BasicAuthConfiguration basicAuthConfiguration;

    @Inject
    private CsrfTokenGenerator<HttpRequest<?>> csrfTokenGenerator;

    @Inject
    private CsrfConfiguration csrfConfiguration;

    @ParameterizedTest
    @ValueSource(strings = {"/kestra/api/v1/main/flows", "/kestra/api/v1/flows"})
    void shouldRejectCrossSitePostWithoutCsrfTokenWhenContextPathIsSet(String path) {
        MutableHttpRequest<?> request = HttpRequest.POST(path, "")
            .cookie(Cookie.of(BasicAuthService.BASIC_AUTH_COOKIE_NAME, basicAuthCookieValue()));

        assertThat(statusCodeOf(request)).isEqualTo(HttpStatus.FORBIDDEN.getCode());
    }

    @Test
    void shouldAcceptPostWithValidCsrfTokenWhenContextPathIsSet() {
        String csrfToken = csrfTokenGenerator.generateCsrfToken(HttpRequest.GET("/kestra/api/v1/configs"));
        MutableHttpRequest<?> request = HttpRequest.POST("/kestra/api/v1/main/flows", "")
            .cookie(Cookie.of(BasicAuthService.BASIC_AUTH_COOKIE_NAME, basicAuthCookieValue()))
            .cookie(Cookie.of(csrfConfiguration.getCookieName(), csrfToken))
            .header("X-CSRF-TOKEN", csrfToken);

        assertThat(statusCodeOf(request)).isNotEqualTo(HttpStatus.FORBIDDEN.getCode());
    }

    private int statusCodeOf(MutableHttpRequest<?> request) {
        try {
            return client.toBlocking().exchange(request).getStatus().getCode();
        } catch (HttpClientResponseException e) {
            return e.getStatus().getCode();
        }
    }

    private String basicAuthCookieValue() {
        return Base64.getEncoder().encodeToString(
            (basicAuthConfiguration.getUsername() + ":" + basicAuthConfiguration.getPassword()).getBytes()
        );
    }
}
