package io.kestra.core.models.executions.statistics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;

import static org.assertj.core.api.Assertions.assertThat;

class TaskRunStateCountsTest {

    @Test
    void shouldCountTerminatedTaskRunsPerTaskIdAndState() {
        var counts = TaskRunStateCounts.of(
            List.of(
                taskRun("sub", State.Type.SUCCESS),
                taskRun("sub", State.Type.FAILED),
                taskRun("sub", State.Type.SUCCESS),
                taskRun("log", State.Type.WARNING)
            )
        );

        assertThat(counts.toMap()).isEqualTo(
            Map.of(
                "sub", Map.of("SUCCESS", 2, "FAILED", 1),
                "log", Map.of("WARNING", 1)
            )
        );
    }

    @Test
    void shouldIgnoreNonTerminatedTaskRuns() {
        var counts = TaskRunStateCounts.of(
            List.of(
                taskRun("sub", State.Type.RUNNING),
                taskRun("sub", State.Type.CREATED)
            )
        );

        assertThat(counts.isEmpty()).isTrue();
        assertThat(counts.toMap()).isEmpty();
    }

    @Test
    void shouldMergeCountsOfTwoIterations() {
        var first = TaskRunStateCounts.of(List.of(taskRun("sub", State.Type.SUCCESS)));
        var second = TaskRunStateCounts.of(List.of(taskRun("sub", State.Type.FAILED), taskRun("log", State.Type.SUCCESS)));

        assertThat(first.plus(second).toMap()).isEqualTo(
            Map.of(
                "sub", Map.of("SUCCESS", 1, "FAILED", 1),
                "log", Map.of("SUCCESS", 1)
            )
        );
        assertThat(first.toMap()).isEqualTo(Map.of("sub", Map.of("SUCCESS", 1)));
    }

    @Test
    void shouldReturnThisWhenMergingNullOrEmpty() {
        var counts = TaskRunStateCounts.of(List.of(taskRun("sub", State.Type.SUCCESS)));

        assertThat(counts.plus(null)).isSameAs(counts);
        assertThat(counts.plus(TaskRunStateCounts.of(List.of()))).isSameAs(counts);
    }

    @Test
    void shouldRoundTripThroughJsonOutputs() throws JsonProcessingException {
        var counts = TaskRunStateCounts.of(List.of(taskRun("sub", State.Type.SUCCESS), taskRun("sub", State.Type.FAILED)));

        String json = JacksonMapper.ofJson().writeValueAsString(counts.toMap());
        Map<String, Object> read = JacksonMapper.toMap(json);

        assertThat(TaskRunStateCounts.fromMap(read)).isEqualTo(counts);
    }

    @Test
    void shouldReturnEmptyFromNullOrEmptyMap() {
        assertThat(TaskRunStateCounts.fromMap(null).isEmpty()).isTrue();
        assertThat(TaskRunStateCounts.fromMap(Map.of()).isEmpty()).isTrue();
    }

    @Test
    void shouldCapTheNumberOfTaskIds() {
        List<TaskRun> taskRuns = IntStream.range(0, TaskRunStateCounts.MAX_TASK_IDS + 50)
            .mapToObj(i -> taskRun("task-" + i, State.Type.SUCCESS))
            .toList();

        var fromOneIteration = TaskRunStateCounts.of(taskRuns);
        var merged = TaskRunStateCounts.of(taskRuns.subList(0, 10))
            .plus(TaskRunStateCounts.of(taskRuns.subList(10, taskRuns.size())));

        assertThat(fromOneIteration.counts()).hasSize(TaskRunStateCounts.MAX_TASK_IDS);
        assertThat(merged.counts()).hasSize(TaskRunStateCounts.MAX_TASK_IDS);
    }

    @Test
    void shouldStayBoundedOverThousandIterationsOfTwentyTasks() throws JsonProcessingException {
        int iterations = 1000;
        int tasks = 20;
        State.Type[] states = { State.Type.SUCCESS, State.Type.FAILED, State.Type.WARNING, State.Type.SKIPPED };
        String sizeAfterTenIterations = null;

        var accumulated = TaskRunStateCounts.fromMap(null);
        for (int iteration = 0; iteration < iterations; iteration++) {
            List<TaskRun> iterationTaskRuns = new ArrayList<>(tasks);
            for (int task = 0; task < tasks; task++) {
                iterationTaskRuns.add(taskRun("task-" + task, states[(iteration + task) % states.length]));
            }
            accumulated = TaskRunStateCounts.fromMap(accumulated.toMap()).plus(TaskRunStateCounts.of(iterationTaskRuns));
            if (iteration == 9) {
                sizeAfterTenIterations = JacksonMapper.ofJson().writeValueAsString(accumulated.toMap());
            }
        }

        String json = JacksonMapper.ofJson().writeValueAsString(accumulated.toMap());
        assertThat(accumulated.counts()).hasSize(tasks);
        assertThat(accumulated.counts().values())
            .allSatisfy(byState -> assertThat(byState.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(iterations));
        assertThat(json.length()).isLessThan(2 * sizeAfterTenIterations.length());
        assertThat(json.length()).isLessThan(2048);
    }

    private static TaskRun taskRun(String taskId, State.Type state) {
        return TaskRun.builder()
            .id(IdUtils.create())
            .taskId(taskId)
            .state(new State().withState(state))
            .build();
    }
}
