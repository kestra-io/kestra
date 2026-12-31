package io.kestra.core.runners.pebble.functions;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.hc.client5.http.utils.Base64;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.VariableRenderer;
import io.kestra.core.serializers.JacksonMapper;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.pebbletemplates.pebble.error.PebbleException;
import jakarta.inject.Inject;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@MicronautTest
@WireMockTest(httpPort = 28182)
@Execution(ExecutionMode.SAME_THREAD)
class HttpFunctionTest {
    @Inject
    private VariableRenderer variableRenderer;

    @Test
    void defaultHttpCall() throws IllegalVariableEvaluationException {
        String rendered = render("{{ http(url) }}", Map.of("url", "https://dummyjson.com/todos"));
        Assertions.assertTrue(rendered.startsWith("{\"todos\":[{"));
    }

    @Test
    void postWithBodyHttpCall() throws IllegalVariableEvaluationException {
        String rendered = render(
            "{{ http(url,'POST',body=body) }}", Map.of(
                "url", "https://dummyjson.com/todos/add",
                "body", Map.of(
                    "todo", "New todo",
                    "userId", 1,
                    "completed", false
                )
            )
        );
        Assertions.assertTrue(rendered.contains("\"todo\":\"New todo\""));
    }

    @Test
    void wrongMethod() {
        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> render("{{ http(url) }}", Map.of("url", "https://dummyjson.com/todos/add")));
        assertThat(exception.getCause()).isInstanceOf(PebbleException.class);
        assertThat(exception.getCause().getMessage()).isEqualTo("Failed to execute HTTP Request, server respond with status 404 : Not Found ({{ http(url) }}:1)");
    }

    @Test
    void getWithQueryHttpCall() throws IllegalVariableEvaluationException, JsonProcessingException {
        String rendered = render(
            """
                {{
                  http(
                    url,
                    'GET',
                    {
                      'limit': 2
                    }
                  )
                }}""", Map.of(
                "url", "https://dummyjson.com/todos"
            )
        );
        Assertions.assertEquals(2, ((List<Map<String, Object>>) JacksonMapper.toMap(rendered).get("todos")).size());
    }

    @Test
    void anotherContentTypeAndAccept(WireMockRuntimeInfo wmRuntimeInfo) throws IllegalVariableEvaluationException {
        String responseBody = """
            response: body
            with:
            - yaml
            - content
            """;
        stubFor(
            post(urlMatching("/yamlApi"))
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/x-yaml")
                        .withBody(responseBody)
                )
        );

        // Assert that we receive properly YAML but we also can access the body as an object directly
        String rendered = render(
            """
                {{
                    http(
                        url,
                        'POST',
                        body=body,
                        contentType='application/yaml',
                        accept='application/yaml'
                    ).with[0]
                }}""", Map.of(
                "url", "http://localhost:28182/yamlApi",
                "body", Map.of(
                    "request", "body",
                    "with", List.of("yaml", "content")
                )
            )
        );

        WireMock wireMock = wmRuntimeInfo.getWireMock();
        String receivedRequestBody = wireMock.getServeEvents().getFirst().getRequest().getBodyAsString();
        Assertions.assertTrue(receivedRequestBody.contains("request: body"));
        Assertions.assertTrue(receivedRequestBody.contains("""
            with:
            - yaml
            - content"""));

        Assertions.assertEquals("yaml", rendered);
    }

    @Test
    void withHeaders() throws IllegalVariableEvaluationException {
        stubFor(
            post(urlMatching("/withHeadersApi"))
                .withHeader("custom-header", equalTo("custom-value"))
                .withHeader("multiple-value-header", havingExactly("value1", "value2"))
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                                {"headers":"received"}"""
                        )
                )
        );

        String rendered = render(
            """
                {{
                    http(
                        url,
                        'POST',
                        headers={
                            'custom-header': 'custom-value',
                            'multiple-value-header': ['value1', 'value2']
                        }
                    )
                }}""", Map.of(
                "url", "http://localhost:28182/withHeadersApi"
            )
        );

        Assertions.assertEquals("{\"headers\":\"received\"}", rendered);
    }

    @Test
    void withOptions() throws IllegalVariableEvaluationException {
        stubFor(
            get(urlMatching("/withBasicAuthApi"))
                .withHeader("Authorization", equalTo("Basic " + Base64.encodeBase64String("myUser:myPassword".getBytes(StandardCharsets.UTF_8))))
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(
                            """
                                {"successfully":"authenticated"}"""
                        )
                )
        );

        String rendered = render(
            """
                {{
                    http(
                        url,
                        'GET',
                        options={
                            'auth': {
                                'type': 'BASIC',
                                'username': user,
                                'password': password
                            }
                        }
                    )
                }}""", Map.of(
                "url", "http://localhost:28182/withBasicAuthApi",
                "user", "myUser",
                "password", "myPassword"
            )
        );

        Assertions.assertEquals("{\"successfully\":\"authenticated\"}", rendered);
    }

    @Test
    void shouldNotEvaluateExpressionsContainedInOptions() throws IllegalVariableEvaluationException {
        // Given
        var password = "{{ 40 + 2 }}";
        stubFor(
            WireMock.get(urlEqualTo("/basicAuthWithExpression"))
                .withBasicAuth("myUser", password)
                .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}"))
        );

        // When
        String rendered = render(
            "{{ http(url, options={'auth': {'type': 'BASIC', 'username': 'myUser', 'password': password}}) }}",
            Map.of("url", "http://localhost:28182/basicAuthWithExpression", "password", password)
        );

        // Then
        assertThat(rendered).isEqualTo("{}");
    }

    @Test
    void shouldFailOnUnknownOption() {
        stubFor(WireMock.get(urlEqualTo("/unknownOption")).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}")));

        assertThrows(
            IllegalVariableEvaluationException.class,
            () -> render("{{ http(url, options={'unknown': true}) }}", Map.of("url", "http://localhost:28182/unknownOption"))
        );
    }

    @Test
    void shouldNotMergeOptionsWithAVariableOfTheSameName() throws IllegalVariableEvaluationException {
        // Given
        stubFor(WireMock.get(urlEqualTo("/withoutAuth")).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("{}")));

        // When
        render(
            """
                {% set options = {'auth': {'type': 'BASIC', 'username': 'user', 'password': 'password'}} %}
                {{ http(url, options={'allowFailed': true}) }}""",
            Map.of("url", "http://localhost:28182/withoutAuth")
        );

        // Then
        WireMock.verify(getRequestedFor(urlEqualTo("/withoutAuth")).withoutHeader("Authorization"));
    }

    @Test
    void shouldFailWhenTheVariablesHoldNoFlowTenant() {
        assertThatThrownBy(() -> variableRenderer.render("{{ http(url) }}", Map.of("url", "http://localhost:28182/noTenant")))
            .hasStackTraceContaining("A tenant id is required to create a run context.");
    }

    private String render(String template, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        Map<String, Object> withFlow = new HashMap<>(variables);
        withFlow.put("flow", Map.of("id", "id", "namespace", "namespace", "tenantId", MAIN_TENANT));
        return variableRenderer.render(template, withFlow);
    }
}
