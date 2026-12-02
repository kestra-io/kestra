package io.kestra.core.executions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.*;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.statistics.TaskRunStateCounts;
import io.kestra.core.models.executions.statistics.TaskRunStatistic;
import io.kestra.core.models.flows.State;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@org.openjdk.jmh.annotations.State(Scope.Thread)
public class LoopTaskRunStateCountsBenchmark {
    private static final State.Type[] TERMINAL_STATES = { State.Type.SUCCESS, State.Type.FAILED, State.Type.WARNING, State.Type.SKIPPED };

    @Param({ "20", "100" })
    private int tasksPerIteration;

    private List<TaskRun> iterationTaskRuns;
    private Map<String, Object> accumulatedStatistic;
    private Map<String, Map<String, Integer>> accumulatedStateCounts;
    private TaskRunStatistic iterationStatistic;
    private TaskRunStateCounts iterationStateCounts;

    @Setup(Level.Trial)
    public void setup() {
        iterationTaskRuns = new ArrayList<>(tasksPerIteration);
        for (int task = 0; task < tasksPerIteration; task++) {
            iterationTaskRuns.add(
                TaskRun.builder()
                    .id(IdUtils.create())
                    .taskId("task-" + task)
                    .state(new State().withState(TERMINAL_STATES[task % TERMINAL_STATES.length]))
                    .build()
            );
        }
        iterationStatistic = TaskRunStatistic.of(iterationTaskRuns);
        iterationStateCounts = TaskRunStateCounts.of(iterationTaskRuns);

        TaskRunStatistic statistic = TaskRunStatistic.of(List.of());
        TaskRunStateCounts stateCounts = TaskRunStateCounts.fromMap(null);
        for (int iteration = 0; iteration < 1000; iteration++) {
            statistic = statistic.plus(iterationStatistic);
            stateCounts = stateCounts.plus(iterationStateCounts);
        }
        accumulatedStatistic = statistic.toMap();
        accumulatedStateCounts = stateCounts.toMap();
    }

    @Benchmark
    public TaskRunStatistic emitStatistic() {
        return TaskRunStatistic.of(iterationTaskRuns);
    }

    @Benchmark
    public TaskRunStateCounts emitStateCounts() {
        return TaskRunStateCounts.of(iterationTaskRuns);
    }

    @Benchmark
    public Map<String, Object> mergeStatistic() {
        return TaskRunStatistic.fromMap(accumulatedStatistic).plus(iterationStatistic).toMap();
    }

    @Benchmark
    public Map<String, Map<String, Integer>> mergeStateCounts() {
        return TaskRunStateCounts.fromMap(accumulatedStateCounts).plus(iterationStateCounts).toMap();
    }

    @Benchmark
    public String serializeStateCounts() throws JsonProcessingException {
        return JacksonMapper.ofJson().writeValueAsString(accumulatedStateCounts);
    }
}
