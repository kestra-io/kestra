package io.kestra.core.validations;

import java.net.URI;

import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.StringInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.validations.ModelValidator;

import jakarta.inject.Inject;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
@WireMockTest
class InputTest {
    @Inject
    private ModelValidator modelValidator;

    @Test
    void inputValidation() {
        final StringInput validInput = StringInput.builder()
            .id("test")
            .type(Type.STRING)
            .validator("[A-Z]+")
            .build();

        assertThat(modelValidator.isValid(validInput).isEmpty()).isTrue();
    }

    @SuppressWarnings("deprecation")
    @Test
    void inputNameDeprecation() {
        String id = "test";
        StringInput validInput = StringInput.builder()
            .id(id)
            .type(Type.STRING)
            .build();

        assertThat(validInput.getId()).isEqualTo(id);
        assertThat(validInput.getName()).isNull();

        String newName = "newName";
        validInput = StringInput.builder()
            .type(Type.STRING)
            .build();

        validInput.setName(newName);

        assertThat(validInput.getName()).isEqualTo(newName);
        assertThat(validInput.getId()).isEqualTo(newName);
    }

    @Test
    void shouldFailFileInputWithDefault() {
        var fileInput = FileInput.builder()
            .id("test")
            .type(Type.FILE)
            .defaults(Property.ofValue(URI.create("http://some.uri")))
            .build();

        assertThat(modelValidator.isValid(fileInput)).isPresent();
    }

    @Test
    void shouldValidateFileInputWithFileDefault() {
        var fileInput = FileInput.builder()
            .id("test")
            .type(Type.FILE)
            .defaults(Property.ofValue(URI.create("file:///tmp.file.txt")))
            .build();

        assertThat(modelValidator.isValid(fileInput)).isEmpty();
    }

    @Test
    void shouldNotCallHttpWhenValidatingFileInputDefault(WireMockRuntimeInfo wireMock) {
        stubFor(get("/name").willReturn(ok("tmp.txt")));
        var fileInput = FileInput.builder()
            .id("test")
            .type(Type.FILE)
            .defaults(Property.ofExpression("{{ 'file:///' ~ http('" + wireMock.getHttpBaseUrl() + "/name') }}"))
            .build();

        assertThat(modelValidator.isValid(fileInput)).hasValueSatisfying(
            e -> assertThat(e.getMessage()).contains("only support `defaults` with expression that can be rendered immediately")
        );
        verify(0, getRequestedFor(urlEqualTo("/name")));
    }

    @Test
    void shouldValidateFileInputWithExpressionDefault() {
        var fileInput = FileInput.builder()
            .id("test")
            .type(Type.FILE)
            .defaults(Property.ofExpression("{{ 'file:///' ~ uuid() }}"))
            .build();

        assertThat(modelValidator.isValid(fileInput)).isEmpty();
    }
}
