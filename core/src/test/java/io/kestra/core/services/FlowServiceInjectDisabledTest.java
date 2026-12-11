package io.kestra.core.services;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.flows.GenericFlow;

import static org.assertj.core.api.Assertions.assertThat;

class FlowServiceInjectDisabledTest {

    private static final String SOURCE = """
        id: flow
        namespace: company.team
        disabled: %s
        tasks:
          - id: log
            type: io.kestra.plugin.core.log.Log
            message: hello
        """;

    @Test
    void shouldUpdateDisabledFlagWhenValueUsesAnotherYamlBooleanSpelling() throws Exception {
        for (String value : List.of("True", "TRUE", "yes", "Yes")) {
            String source = SOURCE.formatted(value);

            assertThat(GenericFlow.fromYaml("main", source).isDisabled()).isTrue();
            assertThat(GenericFlow.fromYaml("main", FlowService.injectDisabled(source, false)).isDisabled()).isFalse();
        }
    }

    @Test
    void shouldUpdateDisabledFlagWhenValueUsesAnotherYamlBooleanSpellingAndIsEnabled() throws Exception {
        for (String value : List.of("False", "FALSE", "no", "No")) {
            String source = SOURCE.formatted(value);

            assertThat(GenericFlow.fromYaml("main", source).isDisabled()).isFalse();
            assertThat(GenericFlow.fromYaml("main", FlowService.injectDisabled(source, true)).isDisabled()).isTrue();
        }
    }
}
