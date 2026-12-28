package io.kestra.plugin.scripts.runner.docker;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.serializers.JacksonMapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class DockerServiceConfigTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldRenderConfigAndCredentialsOnlyOnce() throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("marker", "rendered", "data", "{{ marker }}"));
        Credentials credentials = Credentials.builder()
            .registry(Property.ofValue("registry.example.com"))
            .password(Property.ofExpression("{{ data }}"))
            .build();

        Path directory = DockerService.createConfig(runContext, Map.of("option", "{{ data }}", "known", "{{ marker }}"), List.of(credentials), null);

        Map<String, Object> config = JacksonMapper.ofJson().readValue(directory.resolve("config.json").toFile(), JacksonMapper.MAP_TYPE_REFERENCE);
        assertThat(config)
            .containsEntry("option", "{{ marker }}")
            .containsEntry("known", "rendered")
            .containsEntry("auths", Map.of("registry.example.com", Map.of("password", "{{ marker }}")));
    }

    @Test
    void shouldNotRenderImage() {
        RunContext runContext = runContextFactory.of(Map.of("marker", "registry.example.com/image"));
        Credentials credentials = Credentials.builder().password(Property.ofValue("password")).build();

        // The expression is kept as is, which is not a valid image reference.
        assertThatThrownBy(() -> DockerService.createConfig(runContext, null, List.of(credentials), "{{ marker }}"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
