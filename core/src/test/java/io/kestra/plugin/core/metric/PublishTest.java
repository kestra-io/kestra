package io.kestra.plugin.core.metric;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.metrics.CounterMetric;
import io.kestra.core.models.tasks.metrics.GaugeMetric;
import io.kestra.core.models.tasks.metrics.TimerMetric;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
public class PublishTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void run() throws Exception {
        var publish = Publish.builder()
            .id(Publish.class.getSimpleName())
            .type(Publish.class.getName())
            .metrics(
                Property.ofValue(
                    List.of(
                        CounterMetric.builder()
                            .value(Property.ofValue(1.0))
                            .name(Property.ofValue("counter"))
                            .build(),
                        TimerMetric.builder()
                            .value(Property.ofValue(Duration.parse("PT5H")))
                            .name(Property.ofValue("timer"))
                            .build(),
                        GaugeMetric.builder()
                            .value(Property.ofValue(1.0))
                            .name(Property.ofValue("gauge"))
                            .build()
                    )
                )
            )
            .build();

        final RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, publish, Map.of("inputs", Map.of("test", "counter")));

        publish.run(runContext);

        assertThat(runContext.metrics().size()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            """
                [{"type": "counter", "name": "{{ data }}", "value": "{{ number }}", "description": "{{ data }}", "tags": {"tag": "{{ data }}"}}]""",
            """
                [{"type": "gauge", "name": "gauge {{ data }}", "value": "{{ number }}", "description": "{{ data }}", "tags": {"tag": "{{ data }}"}}]""",
            """
                [{"type": "timer", "name": "timer {{ data }}", "value": "PT1S", "description": "{{ data }}", "tags": {"tag": "{{ data }}"}}]""",
            """
                [{"type": "counter", "name": "{{ data }}", "value": 1, "description": "{{ data }}", "tags": "{{ tags }}"}]""",
            """
                ["{{ metric }}"]""",
            """
                "{{ [metric] }}\""""
        }
    )
    void shouldNotEvaluateExpressionsContainedInData(String metrics) throws Exception {
        // Given
        var data = "{{ 40 + 2 }}";
        var tags = Map.of("tag", data);
        var publish = JacksonMapper.ofJson().readValue(
            """
                {"id": "publish", "type": "io.kestra.plugin.core.metric.Publish", "metrics": %s}""".formatted(metrics),
            Publish.class
        );
        var runContext = runContextFactory.of(
            Map.of(
                "data", data,
                "number", 1,
                "tags", tags,
                "metric", Map.of("type", "counter", "name", data, "value", 1, "description", data, "tags", tags)
            )
        );

        // When
        publish.run(runContext);

        // Then
        assertThat(runContext.metrics()).singleElement().satisfies(metric ->
        {
            assertThat(metric.getName()).endsWith(data);
            assertThat(metric.getDescription()).isEqualTo(data);
            assertThat(metric.getTags()).containsEntry("tag", data);
        });
    }
}
