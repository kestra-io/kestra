package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest
class LoopUntilTest {
    private static final String LOOP_TASK_RUN_ID = "loopTaskRun";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void shouldScheduleTheNextIterationAfterTheIntervalWhileTheConditionIsFalse() throws Exception {
        LoopUntil loop = loop("{{ false }}", LoopUntil.CheckFrequency.builder().interval(Property.ofValue(Duration.ofMinutes(5))).build(), false, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));
        Instant before = Instant.now();

        Instant next = loop.nextExecutionDate(runContext(1, Map.of()), execution, loopTaskRun);

        assertThat(next).isBetween(before.plus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(5)));
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).isEmpty();
    }

    @Test
    void shouldEndInSuccessOnceTheConditionIsTrue() throws Exception {
        LoopUntil loop = loop("{{ true }}", frequency(null, null), false, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.nextExecutionDate(runContext(1, Map.of()), execution, loopTaskRun)).isNull();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).contains(State.Type.SUCCESS);
    }

    @ParameterizedTest
    @CsvSource(
        {
            "1, 1, true",
            "3, 1, false",
            "3, 2, false",
            "3, 3, true",
        }
    )
    void shouldStopAtTheMaxIterationsRenderedFromAnInput(int maxIterations, int iterationCount, boolean stops) throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofExpression("{{ inputs.maxIterations }}"), null), false, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));
        RunContext runContext = runContext(iterationCount, Map.of("maxIterations", maxIterations));

        assertThat(loop.nextExecutionDate(runContext, execution, loopTaskRun) == null).isEqualTo(stops);
    }

    @Test
    void shouldFailOnceMaxIterationsIsReachedWhenFailOnMaxReachedIsSet() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(3), null), true, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.resolveState(runContext(3, Map.of()), execution, loopTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldSucceedOnceMaxIterationsIsReachedWhenFailOnMaxReachedIsNotSet() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(5), null), false, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.nextExecutionDate(runContext(5, Map.of()), execution, loopTaskRun)).isNull();
        assertThat(loop.resolveState(runContext(5, Map.of()), execution, loopTaskRun)).contains(State.Type.SUCCESS);
    }

    @Test
    void shouldFailOnceMaxDurationHasElapsedWhenFailOnMaxReachedIsSet() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(null, Duration.ofSeconds(5)), true, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now().minus(Duration.ofSeconds(10)));
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.nextExecutionDate(runContext(1, Map.of()), execution, loopTaskRun)).isNull();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldKeepLoopingBeforeMaxDurationHasElapsed() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(null, Duration.ofHours(1)), true, child("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.nextExecutionDate(runContext(1, Map.of()), execution, loopTaskRun)).isNotNull();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).isEmpty();
    }

    @Test
    void shouldFailWithoutAnotherIterationWhenAChildFailed() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(5), null), false, child("a"), child("b"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS), childTaskRun("b", State.Type.FAILED));

        assertThat(loop.childTaskRunExecuted(execution, loopTaskRun)).isFalse();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldStartAnotherIterationWhenAChildEndedInWarning() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(5), null), false, child("a"), child("b"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.WARNING), childTaskRun("b", State.Type.SUCCESS));

        assertThat(loop.childTaskRunExecuted(execution, loopTaskRun)).isTrue();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).isEmpty();
    }

    @Test
    void shouldWaitForEveryChildBeforeEndingAnIteration() throws Exception {
        LoopUntil loop = loop("{{ true }}", frequency(null, null), false, child("a"), child("b"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS), childTaskRun("b", State.Type.RUNNING));

        assertThat(loop.childTaskRunExecuted(execution, loopTaskRun)).isFalse();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).isEmpty();
    }

    @Test
    void shouldSkipADisabledChildWhenEndingAnIteration() throws Exception {
        // a disabled task never gets a task run, so waiting for it would end the loop without checking the condition
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(3), null), true, child("a"), disabledChild("b"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(loop.childTaskRunExecuted(execution, loopTaskRun)).isTrue();
        assertThat(loop.nextExecutionDate(runContext(1, Map.of()), execution, loopTaskRun)).isNotNull();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).isEmpty();
        assertThat(loop.resolveState(runContext(3, Map.of()), execution, loopTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldEndInSuccessWithoutIteratingWhenEveryChildIsDisabled() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(Property.ofValue(3), null), true, disabledChild("a"));
        TaskRun loopTaskRun = loopTaskRun(Instant.now());
        Execution execution = execution(loopTaskRun);

        assertThat(loop.childTaskRunExecuted(execution, loopTaskRun)).isFalse();
        assertThat(loop.resolveState(runContext(1, Map.of()), execution, loopTaskRun)).contains(State.Type.SUCCESS);
    }

    @Test
    void shouldIncrementTheIterationCountFromThePreviousOutput() throws Exception {
        LoopUntil loop = loop("{{ false }}", frequency(null, null), false, child("a"));

        assertThat(loop.outputs((Map<String, Object>) null).getIterationCount()).isEqualTo(1);
        assertThat(loop.outputs(Map.<String, Object> of("iterationCount", 2)).getIterationCount()).isEqualTo(3);
        assertThat(loop.outputs(runContextFactory.of(Map.of("task", Map.of("id", "loop"), "taskrun", Map.of("id", LOOP_TASK_RUN_ID)))).getIterationCount()).isEqualTo(1);
    }

    private static LoopUntil loop(String condition, LoopUntil.CheckFrequency checkFrequency, boolean failOnMaxReached, Task... tasks) {
        return LoopUntil.builder()
            .id("loop")
            .type(LoopUntil.class.getName())
            .condition(Property.ofExpression(condition))
            .checkFrequency(checkFrequency)
            .failOnMaxReached(Property.ofValue(failOnMaxReached))
            .tasks(List.of(tasks))
            .build();
    }

    private static LoopUntil.CheckFrequency frequency(Property<Integer> maxIterations, Duration maxDuration) {
        return LoopUntil.CheckFrequency.builder()
            .maxIterations(maxIterations)
            .maxDuration(maxDuration == null ? null : Property.ofValue(maxDuration))
            .interval(Property.ofValue(Duration.ofMillis(100)))
            .build();
    }

    private static Task child(String id) {
        return Return.builder().id(id).type(Return.class.getName()).format(Property.ofValue(id)).build();
    }

    private static Task disabledChild(String id) {
        return Return.builder().id(id).type(Return.class.getName()).format(Property.ofValue(id)).disabled(true).build();
    }

    private static TaskRun loopTaskRun(Instant createdAt) {
        return TaskRun.builder()
            .id(LOOP_TASK_RUN_ID)
            .executionId("execution")
            .namespace("io.kestra.tests")
            .flowId("loop-until")
            .taskId("loop")
            .state(
                new State(
                    State.Type.RUNNING, new ArrayList<>(
                        List.of(
                            new State.History(State.Type.CREATED, createdAt),
                            new State.History(State.Type.RUNNING, createdAt)
                        )
                    )
                )
            )
            .build();
    }

    private static TaskRun childTaskRun(String taskId, State.Type state) {
        return TaskRun.builder()
            .id(taskId + "TaskRun")
            .executionId("execution")
            .namespace("io.kestra.tests")
            .flowId("loop-until")
            .taskId(taskId)
            .parentTaskRunId(LOOP_TASK_RUN_ID)
            .state(new State(state))
            .build();
    }

    private static Execution execution(TaskRun... taskRuns) {
        return Execution.builder()
            .id("execution")
            .namespace("io.kestra.tests")
            .flowId("loop-until")
            .state(new State(State.Type.RUNNING))
            .taskRunList(new ArrayList<>(List.of(taskRuns)))
            .build();
    }

    private RunContext runContext(int iterationCount, Map<String, Object> inputs) {
        return runContextFactory.of(
            Map.of(
                "task", Map.of("id", "loop"),
                "taskrun", Map.of("id", LOOP_TASK_RUN_ID),
                "outputs", Map.of("loop", Map.of("iterationCount", iterationCount)),
                "inputs", inputs
            )
        );
    }
}
