package io.kestra.core.models.tasks.runners;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.core.log.Log;
import io.kestra.plugin.core.runner.Process;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import static org.assertj.core.api.Assertions.assertThat;

class TaskRunnersTest {
    @Test
    void shouldDetectOwnTaskRunnerWhenSubclassDeclaresField() {
        assertThat(TaskRunners.declaresOwnTaskRunner(OwnRunnerTask.class)).isTrue();
        assertThat(TaskRunners.declaresOwnTaskRunner(Log.class)).isFalse();
    }

    @Test
    void shouldUseSeamWhenRunnableTaskSetsTaskRunnerWithoutDeclaringIt() {
        Log log = Log.builder().id("log").type(Log.class.getName()).message("hi")
            .taskRunner(Process.builder().type(Process.class.getName()).build())
            .build();

        assertThat(TaskRunners.usesTaskRunnerSeam(log)).isTrue();
    }

    @Test
    void shouldNotUseSeamWhenTaskRunnerIsNotSet() {
        Log log = Log.builder().id("log").type(Log.class.getName()).message("hi").build();

        assertThat(TaskRunners.usesTaskRunnerSeam(log)).isFalse();
    }

    @Test
    void shouldNotUseSeamWhenTaskDeclaresItsOwnTaskRunner() {
        OwnRunnerTask task = OwnRunnerTask.builder().id("own").type(OwnRunnerTask.class.getName())
            .taskRunner(Process.builder().type(Process.class.getName()).build())
            .build();

        assertThat(TaskRunners.usesTaskRunnerSeam(task)).isFalse();
    }

    @SuperBuilder
    @ToString
    @EqualsAndHashCode
    @Getter
    @NoArgsConstructor
    public static class OwnRunnerTask extends Task implements RunnableTask<VoidOutput> {
        protected TaskRunner<?> taskRunner;

        @Override
        public VoidOutput run(RunContext runContext) {
            return null;
        }
    }
}
