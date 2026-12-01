package io.kestra.core.serializers;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.services.FlowParsingService;
import io.kestra.plugin.core.log.Log;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class YamlAnchorsParsePathsTest {
    private static final String SOURCE = """
        id: anchored
        namespace: &ns io.kestra.unittest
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
        assertThat(((Log) viaStrict.getTasks().get(1)).getMessage()).isNotNull();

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
    void shouldKeepSourceAsWrittenWhenFlowWithSourceIsParsed() throws Exception {
        // When
        FlowWithSource flow = flowParsingService.parse(null, SOURCE, true);

        // Then
        assertThat(flow.getSource()).contains("<<: *log");
        assertThat(flow.getTasks()).hasSize(2);
    }
}
