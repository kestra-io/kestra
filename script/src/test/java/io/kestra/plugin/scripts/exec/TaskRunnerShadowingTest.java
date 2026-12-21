package io.kestra.plugin.scripts.exec;

import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.docs.JsonSchemaGenerator;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.tasks.Task;

import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.models.tasks.runners.TaskRunners;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.plugin.core.runner.Process;
import io.kestra.plugin.scripts.runner.docker.Docker;

import jakarta.inject.Inject;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class TaskRunnerShadowingTest {
    @Inject
    private JsonSchemaGenerator jsonSchemaGenerator;

    @SuppressWarnings("unchecked")
    @Test
    void shouldKeepScriptTaskRunnerSchemaWhenBaseTaskDeclaresTaskRunner() {
        Map<String, Object> schema = jsonSchemaGenerator.properties(Task.class, TestScript.class);

        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertThat((Map<String, Object>) properties.get("taskRunner")).containsEntry("title", "The task runner to use.");
    }

    @Test
    void shouldKeepDockerDefaultWhenScriptTaskOmitsTaskRunner() throws Exception {
        TestScript task = JacksonMapper.ofYaml().readValue("""
            id: script
            type: io.kestra.plugin.scripts.exec.TaskRunnerShadowingTest$TestScript
            """, TestScript.class);

        assertThat(task.getTaskRunner()).isInstanceOf(Docker.class);
        assertThat(TaskRunners.usesTaskRunnerSeam(task)).isFalse();
    }

    @Test
    void shouldKeepDeclaredRunnerWhenScriptTaskSetsTaskRunner() throws Exception {
        TestScript task = JacksonMapper.ofYaml().readValue("""
            id: script
            type: io.kestra.plugin.scripts.exec.TaskRunnerShadowingTest$TestScript
            taskRunner:
              type: io.kestra.plugin.core.runner.Process
            """, TestScript.class);

        assertThat(task.getTaskRunner()).isInstanceOf(Process.class);
        assertThat(TaskRunners.usesTaskRunnerSeam(task)).isFalse();
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class TestScript extends AbstractExecScript implements RunnableTask<VoidOutput> {
        private Property<String> containerImage;

        @Override
        public VoidOutput run(RunContext runContext) {
            return null;
        }
    }
}
