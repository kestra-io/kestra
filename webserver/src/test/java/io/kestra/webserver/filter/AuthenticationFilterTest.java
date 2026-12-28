package io.kestra.webserver.filter;

import java.net.URI;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.Setting;
import io.kestra.core.repositories.SettingRepositoryInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.webserver.services.BasicAuthCredentials;
import io.kestra.webserver.services.BasicAuthService;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.uri.UriMatchTemplate;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.UriRouteInfo;
import io.micronaut.web.router.UriRouteMatch;
import jakarta.inject.Inject;
import reactor.core.publisher.Mono;

import static io.kestra.webserver.services.BasicAuthService.BASIC_AUTH_SETTINGS_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class AuthenticationFilterTest {
    @Inject
    @Client("/")
    private ReactorHttpClient client;

    @Inject
    private BasicAuthService basicAuthService;

    @Inject
    private BasicAuthService.BasicAuthConfiguration basicAuthConfiguration;

    @Inject
    private AuthenticationFilter filter;

    @Inject
    private SettingRepositoryInterface settingRepository;

    @Test
    void testConfigEndpointRequiresAuthentication() {
        // GHSA fix follow-up: /api/v1/configs discloses sensitive instance metadata
        // (version, commit id, queue type, plugin hash, ...) so it must no longer be
        // reachable without valid credentials.
        HttpClientResponseException httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/configs").basicAuth("anonymous", "hacker"))
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void testLoginConfigEndpointAlwaysOpen() {
        // Only the minimal login-config endpoint is public; the login/setup UI only needs
        // isBasicAuthInitialized before the user is authenticated.
        var response = client.toBlocking()
            .exchange(HttpRequest.GET("/api/v1/configs/login").basicAuth("anonymous", "hacker"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void configEndpointShouldBeCheckedExactly() {
        // GHSA-5vc5-wxxq-3fjx: prevent unauthorized access to APIs ending with /configs which are not the config endpoint
        HttpClientResponseException httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/flows/namespace/configs").basicAuth("anonymous", "hacker"))
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void loginConfigEndpointShouldBeCheckedExactly() {
        // Same GHSA-5vc5-wxxq-3fjx class of bypass, applied to the new public /configs/login route:
        // a deeper path merely ending with /configs/login must not be treated as the public endpoint.
        HttpClientResponseException httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/flows/namespace/configs/login").basicAuth("anonymous", "hacker"))
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void basicAuthEndpointShouldBeCheckedExactly() {
        // GHSA-5vc5-wxxq-3fjx: prevent unauthorized access to APIs ending with /basicAuth which are not the basicAuth endpoint
        // Use a path with two segments before /basicAuth — the regex only allows zero or one tenant segment
        settingRepository.delete(Setting.builder().key(BASIC_AUTH_SETTINGS_KEY).build());
        try {
            HttpClientResponseException httpClientResponseException = assertThrows(
                HttpClientResponseException.class, () -> client.toBlocking()
                    .exchange(
                        HttpRequest.POST("/api/v1/main/namespace/basicAuth", new BasicAuthCredentials(IdUtils.create(), "anonymous", "hacker"))
                            .basicAuth("anonymous", "hacker")
                    )
            );
            assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
        } finally {
            basicAuthService.save(new BasicAuthCredentials(null, basicAuthConfiguration.getUsername(), basicAuthConfiguration.getPassword()));
        }
    }

    @Test
    void basicAuthValidationErrorsEndpointShouldBeCheckedExactly() {
        // GHSA-5vc5-wxxq-3fjx: prevent unauthorized access to APIs ending with /basicAuthValidationErrors which are not the basicAuthValidationErrors endpoint
        settingRepository.delete(Setting.builder().key(BASIC_AUTH_SETTINGS_KEY).build());
        try {
            HttpClientResponseException httpClientResponseException = assertThrows(
                HttpClientResponseException.class, () -> client.toBlocking()
                    .exchange(HttpRequest.GET("/api/v1/main/basicAuthValidationErrors").basicAuth("anonymous", "hacker"))
            );
            assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
        } finally {
            basicAuthService.save(new BasicAuthCredentials(null, basicAuthConfiguration.getUsername(), basicAuthConfiguration.getPassword()));
        }
    }

    @Test
    void testBasicAuthOpenedBeforeSetupOnly() {
        TestAuthFilter.ENABLED = false;

        HttpClientResponseException httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/basicAuthValidationErrors"))
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());

        httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(
                    HttpRequest.POST(
                        "/api/v1/basicAuth", new BasicAuthCredentials(
                            IdUtils.create(),
                            "anonymous",
                            "hacker"
                        )
                    )
                )
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());

        HttpResponse<?> response = client.toBlocking()
            .exchange(
                HttpRequest.POST(
                    "/api/v1/basicAuth", new BasicAuthCredentials(
                        IdUtils.create(),
                        "anonymous@hacker",
                        "hackerPassword1",
                        basicAuthConfiguration.getPassword()
                    )
                ).basicAuth(basicAuthConfiguration.getUsername(), basicAuthConfiguration.getPassword())
            );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());

        response = client.toBlocking()
            .exchange(HttpRequest.GET("/api/v1/basicAuthValidationErrors").basicAuth("anonymous@hacker", "hackerPassword1"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        // Only 1 basic auth user is allowed so the previous one is overridden
        httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/basicAuthValidationErrors").basicAuth(basicAuthConfiguration.getUsername(), basicAuthConfiguration.getPassword()))
        );
        assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());

        assertThat(basicAuthService.isBasicAuthInitialized()).isTrue();
        settingRepository.delete(Setting.builder().key(BASIC_AUTH_SETTINGS_KEY).build());
        assertThat(basicAuthService.isBasicAuthInitialized()).isFalse();

        response = client.toBlocking()
            .exchange(HttpRequest.GET("/api/v1/basicAuthValidationErrors"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());

        response = client.toBlocking()
            .exchange(
                HttpRequest.POST(
                    "/api/v1/basicAuth", new BasicAuthCredentials(
                        IdUtils.create(),
                        basicAuthConfiguration.getUsername(),
                        basicAuthConfiguration.getPassword()
                    )
                )
            );
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.NO_CONTENT.getCode());

        assertThat(basicAuthService.isBasicAuthInitialized()).isTrue();

        TestAuthFilter.ENABLED = true;
    }

    @Test
    void shouldWorkWithoutPersistedConfiguration() {
        settingRepository.delete(Setting.builder().key(BASIC_AUTH_SETTINGS_KEY).build());
        var response = client.toBlocking()
            .exchange(HttpRequest.GET("/api/v1/configs/login"));
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void testUnauthorized() {
        HttpClientResponseException httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").header("Authorization", ""))
        );
        assertThat(httpClientResponseException.getResponse().getHeaders().get("WWW-Authenticate")).isEqualTo("Basic");

        httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").basicAuth("anonymous", "hacker"))
        );
        assertThat(httpClientResponseException.getResponse().getHeaders().get("WWW-Authenticate")).isEqualTo("Basic");

        httpClientResponseException = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").header("Authorization", "").header("Referer", "http://localhost/login"))
        );
        assertThat(httpClientResponseException.getResponse().getHeaders().get("WWW-Authenticate")).isNull();
    }

    @Test
    void shouldNotChallengeScriptedRequests() {
        HttpClientResponseException fetchResponse = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").header("Authorization", "").header("Sec-Fetch-Dest", "empty"))
        );
        assertThat(fetchResponse.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
        assertThat(fetchResponse.getResponse().getHeaders().get("WWW-Authenticate")).isNull();

        HttpClientResponseException xhrResponse = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").header("Authorization", "").header("X-Requested-With", "XMLHttpRequest"))
        );
        assertThat(xhrResponse.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
        assertThat(xhrResponse.getResponse().getHeaders().get("WWW-Authenticate")).isNull();

        HttpClientResponseException navigationResponse = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.GET("/api/v1/main/dashboards").header("Authorization", "").header("Sec-Fetch-Dest", "document"))
        );
        assertThat(navigationResponse.getResponse().getHeaders().get("WWW-Authenticate")).isEqualTo("Basic");
    }

    @Test
    void testAnonymous() {
        var response = client.toBlocking().exchange("/ping");

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void testManagementEndpoint() {
        var response = client.toBlocking().exchange("/health");

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void testAuthenticated() {
        var response = client.toBlocking()
            .exchange(
                HttpRequest.GET("/api/v1/configs").basicAuth(
                    basicAuthConfiguration.getUsername(),
                    basicAuthConfiguration.getPassword()
                )
            );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
    }

    @Test
    void should_unauthorized_with_wrong_username() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking()
                .exchange(
                    HttpRequest.GET("/api/v1/main/dashboards").basicAuth(
                        "incorrect",
                        basicAuthConfiguration.getPassword()
                    )
                )
        );

        assertThat(e.getResponse().getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void should_unauthorized_with_wrong_password() {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking()
                .exchange(
                    HttpRequest.GET("/api/v1/main/dashboards").basicAuth(
                        basicAuthConfiguration.getUsername(),
                        "incorrect"
                    )
                )
        );

        assertThat(e.getResponse().getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void webhookOpenUrlShouldNotOpenTheGeneralExecutionRoute() {
        // GHSA-j5cv-8rw9-vv2p: "/api/v1/main/executions/webhook/" as an open-url prefix also matched
        // "/api/v1/main/executions/{namespace}/{id}" for a namespace literally named "webhook",
        // letting anyone create an execution anonymously.
        TestAuthFilter.ENABLED = false;
        try {
            HttpClientResponseException httpClientResponseException = assertThrows(
                HttpClientResponseException.class, () -> client.toBlocking()
                    .exchange(
                        HttpRequest.POST(
                            "/api/v1/main/executions/webhook/some-flow",
                            MultipartBody.builder().addPart("string", "myString").build()
                        ).contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                    )
            );
            assertThat(httpClientResponseException.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
        } finally {
            TestAuthFilter.ENABLED = true;
        }
    }

    @Test
    void webhookRouteShouldStayOpenWithAndWithoutTenant() {
        TestAuthFilter.ENABLED = false;
        try {
            HttpClientResponseException tenantFul = assertThrows(
                HttpClientResponseException.class, () -> client.toBlocking()
                    .exchange(HttpRequest.GET("/api/v1/main/executions/webhook/io.kestra.tests/unknown-flow/some-key"))
            );
            assertThat(tenantFul.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());

            HttpClientResponseException tenantLess = assertThrows(
                HttpClientResponseException.class, () -> client.toBlocking()
                    .exchange(HttpRequest.GET("/api/v1/executions/webhook/io.kestra.tests/unknown-flow/some-key"))
            );
            assertThat(tenantLess.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        } finally {
            TestAuthFilter.ENABLED = true;
        }
    }

    @Test
    void should_unauthorized_without_token() {
        MutableHttpResponse<?> response = Mono.from(
            filter.doFilter(
                HttpRequest.GET("/api/v1/main/dashboards"), null
            )
        ).block();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void shouldRequireAuthenticationWhenResolvedRouteIsApiRegardlessOfPathSpelling() {
        UriMatchTemplate template = UriMatchTemplate.of("/api/v1/{tenant}/dashboards");
        UriRouteInfo<?, ?> routeInfo = mock(UriRouteInfo.class);
        when(routeInfo.getUriMatchTemplate()).thenReturn(template);
        UriRouteMatch<?, ?> routeMatch = mock(UriRouteMatch.class);
        when(routeMatch.getRouteInfo()).thenAnswer(invocation -> routeInfo);
        MutableHttpRequest<?> request = HttpRequest.GET("/some/path/that/does/not/look/like/the/api");
        RouteAttributes.setRouteMatch(request, routeMatch);

        MutableHttpResponse<?> response = Mono.from(filter.doFilter(request, null)).block();

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void loginExemptionShouldRequireTheMatchedRouteToOptIn() {
        // GHSA-f22g-fhqh-467q: the login/config exemption used to compare normalizedPath (derived
        // from request.getUri().getPath()) as a bare string, with no check on what the router actually
        // matched. A request target where that string reads "/api/v1/login" while the router dispatches
        // to a different, unrelated route must still require authentication.
        UriMatchTemplate template = UriMatchTemplate.of("/api/v1/{tenant}/dashboards");
        UriRouteInfo<?, ?> routeInfo = mock(UriRouteInfo.class);
        when(routeInfo.getUriMatchTemplate()).thenReturn(template);
        UriRouteMatch<?, ?> routeMatch = mock(UriRouteMatch.class);
        when(routeMatch.getRouteInfo()).thenAnswer(invocation -> routeInfo);
        MutableHttpRequest<?> request = HttpRequest.GET("/api/v1/login");
        RouteAttributes.setRouteMatch(request, routeMatch);

        MutableHttpResponse<?> response = Mono.from(filter.doFilter(request, null)).block();

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }

    @Test
    void encodedSeparatorShouldNotBypassAuthentication() {
        // GHSA-rjhm-qm6w-m7x9: the filter used to be registered on the Ant
        // pattern "/api/v1/**", matched against the raw, percent-encoded request target. A raw target
        // such as "/api/v1%2Fdashboards" tokenises as two segments ("api", "v1%2Fdashboards"), never
        // matching the pattern, so the filter was skipped entirely, while TenantAliasingRooter decoded
        // the same target, rewrote it to "/api/v1/main/dashboards" and dispatched it straight into the
        // controller with no authentication check having run.
        TestAuthFilter.ENABLED = false;
        try {
            // control: the filter runs today and denies
            assertUnauthorized("/api/v1/main/dashboards");
            // control: raw tokenises as 3 segments (api / v1 / main%2Fdashboards), still matched today
            assertUnauthorized("/api/v1/main%2Fdashboards");
            // used to 404 by luck of EXCLUDED_ROUTES matching the decoded path; must now be 401
            assertUnauthorized("/api/v1%2Fmain/dashboards");
            // the bypass itself: used to be rewritten to /api/v1/main/dashboards and served unauthenticated
            assertUnauthorized("/api/v1%2Fdashboards");
        } finally {
            TestAuthFilter.ENABLED = true;
        }
    }

    private void assertUnauthorized(String rawTarget) {
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.GET(URI.create(rawTarget))),
            () -> "raw target " + rawTarget + " should not bypass authentication"
        );
        assertThat(e.getStatus().getCode())
            .as("raw target %s should not bypass authentication", rawTarget)
            .isEqualTo(HttpStatus.UNAUTHORIZED.getCode());
    }
}
