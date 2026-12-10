package io.kestra.core.app;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;

import io.kestra.core.plugins.Jackson3PluginModule;
import io.kestra.core.serializers.JacksonMapper;

import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppPluginInterfaceTest {

    private static final String UNREGISTERED_APP = """
        { "type": "%s" }
        """.formatted(UnregisteredApp.class.getName());

    @Test
    void shouldRejectUnregisteredAppTypeWhenDeserializing() {
        assertThatThrownBy(() -> JacksonMapper.ofJson().readValue(UNREGISTERED_APP, AppPluginInterface.class))
            .isInstanceOf(InvalidTypeIdException.class)
            .hasMessageContaining("No plugin registered for the defined type");
    }

    @Test
    void shouldRejectUnregisteredAppTypeWhenDeserializingWithJackson3() {
        JsonMapper mapper = JsonMapper.builder().addModule(new Jackson3PluginModule()).build();

        assertThatThrownBy(() -> mapper.readValue(UNREGISTERED_APP, AppPluginInterface.class))
            .isInstanceOf(tools.jackson.databind.exc.InvalidTypeIdException.class)
            .hasMessageContaining("No plugin registered for the defined type");
    }

    @Test
    void shouldRejectPluginOfAnotherKindWhenDeserializing() {
        String json = """
            { "type": "io.kestra.plugin.core.log.Log" }
            """;

        assertThatThrownBy(() -> JacksonMapper.ofJson().readValue(json, AppPluginInterface.class))
            .isInstanceOf(InvalidTypeIdException.class)
            .hasMessageContaining("is not a AppPluginInterface");
    }

    @Getter
    @Setter
    public static class UnregisteredApp implements AppPluginInterface {
        private String type;
    }
}
