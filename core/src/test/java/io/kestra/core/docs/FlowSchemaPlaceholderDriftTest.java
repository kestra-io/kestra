package io.kestra.core.docs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.serializers.JacksonMapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class FlowSchemaPlaceholderDriftTest {

    private static final Path PLACEHOLDER = locatePlaceholder();
    private static final String REGENERATION_GUIDANCE = "Run `npm run generate:flow-schema-placeholder -- <file or URL of GET /api/v1/plugins/schemas/flow>` in ui/ and commit the result";

    @Inject
    JsonSchemaGenerator jsonSchemaGenerator;

    @Test
    void shouldMatchFlowModelPropertiesAndRequiredFields() throws IOException {
        Map<String, Object> generatedSchema = jsonSchemaGenerator.schemas(Flow.class);
        Map<String, Object> placeholderSchema = JacksonMapper.ofJson().readValue(
            Files.readString(PLACEHOLDER),
            JacksonMapper.MAP_TYPE_REFERENCE
        );
        Map<String, Object> generatedFlow = flowDefinition(generatedSchema);
        Map<String, Object> placeholderFlow = flowDefinition(placeholderSchema);

        @SuppressWarnings("unchecked")
        Map<String, Object> generatedProperties = (Map<String, Object>) generatedFlow.get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> placeholderProperties = (Map<String, Object>) placeholderFlow.get("properties");

        assertThat(placeholderProperties.keySet())
            .as("Flow property names in %s must match the Flow model. %s.", PLACEHOLDER, REGENERATION_GUIDANCE)
            .containsExactlyInAnyOrderElementsOf(generatedProperties.keySet());

        @SuppressWarnings("unchecked")
        List<String> generatedRequired = (List<String>) generatedFlow.get("required");
        @SuppressWarnings("unchecked")
        List<String> placeholderRequired = (List<String>) placeholderFlow.get("required");

        assertThat(placeholderRequired)
            .as("Flow required fields in %s must match the Flow model. %s.", PLACEHOLDER, REGENERATION_GUIDANCE)
            .containsExactlyInAnyOrderElementsOf(generatedRequired);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> flowDefinition(Map<String, Object> schema) {
        Map<String, Object> definitions = (Map<String, Object>) schema.get("definitions");
        return (Map<String, Object>) definitions.get(Flow.class.getName());
    }

    private static Path locatePlaceholder() {
        Path path = Paths.get("").toAbsolutePath();
        while (path != null && !Files.exists(path.resolve("ui/src/stores/flow-schema.json"))) {
            path = path.getParent();
        }
        if (path == null) {
            throw new IllegalStateException("Cannot locate ui/src/stores/flow-schema.json walking up from " + Paths.get("").toAbsolutePath());
        }
        return path.resolve("ui/src/stores/flow-schema.json");
    }
}
