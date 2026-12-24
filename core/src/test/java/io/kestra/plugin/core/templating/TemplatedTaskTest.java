package io.kestra.plugin.core.templating;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.runners.RunContext;
import io.kestra.core.tenant.TenantService;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.log.PurgeLogs;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest(rebuildContext = true)
class TemplatedTaskTest {

    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void templatedType() throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("type", "io.kestra.plugin.core.debug.Return"));
        TemplatedTask templatedTask = TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofExpression("""
                type: {{ type }}
                format: It's alive!"""))
            .build();

        Output output = templatedTask.run(runContext);

        assertThat(output).isNotNull();
        assertThat(output).isInstanceOf(Return.Output.class);
        assertThat(((Return.Output) output).getValue()).isEqualTo("It's alive!");
    }

    @Test
    void templatedFlowable() {
        RunContext runContext = runContextFactory.of();
        TemplatedTask templatedTask = TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofValue("""
                type: io.kestra.plugin.core.flow.Pause
                delay: PT10S"""))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> templatedTask.run(runContext));
        assertThat(exception.getMessage()).isEqualTo("The templated task must be a runnable task");
    }

    @Test
    void templatedTemplated() {
        RunContext runContext = runContextFactory.of();
        TemplatedTask templatedTask = TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofValue("""
                type: io.kestra.plugin.core.templating.TemplatedTask
                spec: whatever"""))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> templatedTask.run(runContext));
        assertThat(exception.getMessage()).isEqualTo("The templated task cannot be of type 'io.kestra.plugin.core.templating.TemplatedTask'");
    }

    @ParameterizedTest
    @CsvSource(
        {
            "'', template",
            "'id: null', template",
            "'id: inner', inner"
        }
    )
    void shouldSetTaskIdFromSpecOrTemplatedTask(String idLine, String expectedId) throws Exception {
        TemplatedTask templatedTask = TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofValue("unused"))
            .build();

        var task = templatedTask.parseTask("""
            type: io.kestra.plugin.core.debug.Return
            format: value
            """ + idLine);

        assertThat(task.getId()).isEqualTo(expectedId);
    }

    @ParameterizedTest
    @ValueSource(strings = { " ", "null", "just a string", "- type: io.kestra.plugin.core.debug.Return" })
    void shouldThrowExplicitErrorWhenSpecIsNotAnObject(String spec) {
        RunContext runContext = runContextFactory.of();
        TemplatedTask templatedTask = TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofValue(spec))
            .build();

        var exception = assertThrows(IllegalArgumentException.class, () -> templatedTask.run(runContext));
        assertThat(exception.getMessage()).isEqualTo("The templated task spec must be a YAML object defining a task");
    }

    @Test
    @io.micronaut.context.annotation.Property(name = "kestra.server-type", value = "WORKER")
    void shouldRejectSystemTaskWhenOnSeparateWorker() {
        RunContext runContext = runContextFactory.of();
        TemplatedTask templatedTask = purgeLogsTemplate();

        var exception = assertThrows(IllegalArgumentException.class, () -> templatedTask.run(runContext));
        assertThat(exception.getMessage()).isEqualTo(
            "The templated task 'io.kestra.plugin.core.log.PurgeLogs' is a system task and cannot run on a separate worker. Declare it directly in the flow instead of using TemplatedTask."
        );
    }

    @Test
    void shouldRunSystemTaskWhenNotOnSeparateWorker() throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("flow", Map.of("tenantId", TenantService.MAIN_TENANT, "namespace", "io.kestra.tests", "id", "templated")));

        Output output = purgeLogsTemplate().run(runContext);

        assertThat(output).isInstanceOf(PurgeLogs.Output.class);
    }

    private static TemplatedTask purgeLogsTemplate() {
        return TemplatedTask.builder()
            .id("template")
            .type(TemplatedTask.class.getName())
            .spec(Property.ofValue("""
                type: io.kestra.plugin.core.log.PurgeLogs
                endDate: "2000-01-01T00:00:00Z"
                """))
            .build();
    }
}
