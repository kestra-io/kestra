package io.kestra.core.serializers;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.services.FlowParsingService;
import io.kestra.plugin.core.log.Log;

import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@KestraTest
class YamlAnchorsParsePathsTest {
    private static final String SOURCE = """
        id: anchored
        description: &ns io.kestra.unittest
        namespace: *ns
        tasks:
          - &log
            id: first
            type: io.kestra.plugin.core.log.Log
            message: &msg hello
          - <<: *log
            id: second
            message: *msg
        """;

    @Inject
    private FlowParsingService flowParsingService;

    @Test
    void shouldExposeSameContentOnEveryParsePathWhenFlowUsesAnchors() throws Exception {
        // Given
        FlowWithSource executed = flowParsingService.parse(null, SOURCE, true);

        // When
        Map<?, ?> viaMapper = JacksonMapper.ofYaml().readValue(SOURCE, Map.class);
        Map<?, ?> viaMapperCopy = JacksonMapper.ofYaml().copy().readValue(SOURCE, Map.class);
        Map<?, ?> viaDraft = YamlParser.parse(SOURCE, Map.class, false);
        Flow viaStrict = YamlParser.parse(SOURCE, Flow.class);

        // Then
        assertThat(executed.getNamespace()).isEqualTo("io.kestra.unittest");
        assertThat(viaStrict.getNamespace()).isEqualTo("io.kestra.unittest");
        assertThat(viaStrict.getTasks()).hasSize(2);
        assertThat(viaStrict.getTasks()).allSatisfy(task -> {
            assertThat(task).isInstanceOf(Log.class);
        });
        assertThat(((Log) viaStrict.getTasks().get(1)).getMessage()).isEqualTo("hello");

        for (Map<?, ?> map : List.of(viaMapper, viaMapperCopy, viaDraft)) {
            assertThat(map.get("namespace")).isEqualTo("io.kestra.unittest");
            List<?> tasks = (List<?>) map.get("tasks");
            assertThat(tasks).hasSize(2);
            for (Object task : tasks) {
                Map<?, ?> t = (Map<?, ?>) task;
                assertThat(t.get("type")).isEqualTo("io.kestra.plugin.core.log.Log");
                assertThat(t.get("message")).isEqualTo("hello");
                assertThat(t.containsKey("<<")).isFalse();
            }
            assertThat(map.toString()).doesNotContain("<<").doesNotContain("=log").doesNotContain("=msg").doesNotContain("=ns");
        }

        assertThat(executed.getTasks()).extracting(t -> t.getId()).containsExactly("first", "second");
        assertThat(executed.getTasks()).allSatisfy(task -> assertThat(task).isInstanceOf(Log.class));
    }

    @Test
    void shouldReportSameLinesAsPlainFlowWhenAnchoredFlowHasInvalidTaskType() {
        // Given
        String anchored = """
            # shared namespace
            # reused as description
            id: anchored
            namespace: &ns io.kestra.unittest
            description: *ns
            tasks:
              - id: first
                type: io.kestra.plugin.core.log.Unknown
                message: hello
            """;
        String plain = anchored.replace("&ns ", "").replace("*ns", "io.kestra.unittest");

        // When
        Set<String> anchoredMessages = violationMessages(anchored);
        Set<String> plainMessages = violationMessages(plain);

        // Then
        assertThat(plainMessages).anySatisfy(message -> assertThat(message).contains("line: "));
        assertThat(anchoredMessages).isEqualTo(plainMessages);
    }

    @Test
    void shouldReportSameLinesAsPlainFlowWhenInvalidTaskTypeIsMerged() {
        // Given
        String merged = """
            id: anchored
            namespace: io.kestra.unittest
            variables:
              shared: &defaults
                type: io.kestra.plugin.core.log.Unknown
            tasks:
              - id: first
                <<: *defaults
                message: hello
            """;
        String plain = merged.replace("&defaults", "").replace("<<: *defaults", "type: io.kestra.plugin.core.log.Unknown");

        // When
        Set<String> mergedMessages = violationMessages(merged);
        Set<String> plainMessages = violationMessages(plain);

        // Then
        assertThat(plainMessages).anySatisfy(message -> assertThat(message).contains("line: "));
        assertThat(mergedMessages).isEqualTo(plainMessages);
    }

    private static Set<String> violationMessages(String source) {
        ConstraintViolationException exception = catchThrowableOfType(ConstraintViolationException.class, () -> YamlParser.parse(source, Flow.class));
        return exception.getConstraintViolations().stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }
}
