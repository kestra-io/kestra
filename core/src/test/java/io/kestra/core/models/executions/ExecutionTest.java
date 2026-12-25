package io.kestra.core.models.executions;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.Label;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExecutionTest {

    @Test
    void findTaskRunByTaskRunIdIfPresentShouldReturnEmptyWhenTaskRunNotFound() {
        // Given
        Execution execution = Execution.builder()
            .id("executionId")
            .taskRunList(List.of(TaskRun.builder().id("existing").state(new State()).build()))
            .state(new State())
            .build();

        // When
        Optional<TaskRun> result = execution.findTaskRunByTaskRunIdIfPresent("missing");

        // Then
        assertThat(result).isEqualTo(Optional.empty());
    }

    @Test
    void findTaskRunByTaskRunIdShouldThrowWhenTaskRunNotFound() {
        // Given
        Execution execution = Execution.builder()
            .id("executionId")
            .taskRunList(List.of(TaskRun.builder().id("existing").state(new State()).build()))
            .state(new State())
            .build();

        // When / Then
        assertThatThrownBy(() -> execution.findTaskRunByTaskRunId("missing"))
            .isInstanceOf(InternalException.class)
            .hasMessageContaining("Can't find taskrun with taskrunId 'missing'");
    }

    @Test
    void shouldSetTheTaskRunStateWhenItsParentTaskRunIsNotInTheExecution() {
        Execution execution = Execution.builder()
            .id("executionId")
            .taskRunList(List.of(TaskRun.builder().id("child").parentTaskRunId("inParentExecution").state(new State()).build()))
            .state(new State())
            .build();

        Execution cascaded = execution.withTaskRunStateCascaded(execution.getTaskRunList().getFirst(), State.Type.CANCELLED);

        assertThat(cascaded.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    void hasTaskRunJoinableTrue() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(new State(State.Type.RUNNING, new State()))
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(
                        new State(
                            State.Type.FAILED, new State()
                                .withState(State.Type.RUNNING)
                        )
                    )
                    .build()
            )
        ).isTrue();
    }

    @Test
    void hasTaskRunJoinableSameState() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(new State())
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(new State())
                    .build()
            )
        ).isFalse();
    }

    @Test
    void hasTaskRunJoinableFailedExecutionFromExecutor() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(
                            new State(
                                State.Type.FAILED, new State()
                                    .withState(State.Type.RUNNING)
                            )
                        )
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(new State(State.Type.RUNNING, new State()))
                    .build()
            )
        ).isFalse();
    }

    @Test
    void hasTaskRunJoinableRestartFailed() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(
                            new State(
                                State.Type.CREATED, new State()
                                    .withState(State.Type.RUNNING)
                                    .withState(State.Type.FAILED)
                            )
                        )
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(
                        new State(
                            State.Type.FAILED, new State()
                                .withState(State.Type.RUNNING)
                        )
                    )
                    .build()
            )
        ).isFalse();
    }

    @Test
    void hasTaskRunJoinableRestartSuccess() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(
                            new State(
                                State.Type.CREATED, new State()
                                    .withState(State.Type.RUNNING)
                                    .withState(State.Type.SUCCESS)
                            )
                        )
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(
                        new State(
                            State.Type.SUCCESS, new State()
                                .withState(State.Type.RUNNING)
                                .withState(State.Type.SUCCESS)
                        )
                    )
                    .build()
            )
        ).isTrue();
    }

    @Test
    void hasTaskRunJoinableAfterRestart() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(
                            new State(
                                State.Type.CREATED, new State()
                                    .withState(State.Type.RUNNING)
                                    .withState(State.Type.FAILED)
                            )
                        )
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(
                        new State(
                            State.Type.SUCCESS, new State()
                                .withState(State.Type.RUNNING)
                                .withState(State.Type.FAILED)
                                .withState(State.Type.CREATED)
                                .withState(State.Type.RUNNING)
                        )
                    )
                    .build()
            )
        ).isTrue();
    }

    @Test
    void hasTaskRunJoinableLateResultAfterTheExecutorEndedIt() {
        Execution execution = Execution.builder()
            .taskRunList(
                Collections.singletonList(
                    TaskRun.builder()
                        .id("test")
                        .state(
                            new State(
                                State.Type.FAILED, new State()
                                    .withState(State.Type.SUBMITTED)
                            )
                        )
                        .build()
                )
            )
            .build();

        assertThat(
            execution.hasTaskRunJoinable(
                TaskRun.builder()
                    .id("test")
                    .state(
                        new State(
                            State.Type.SUCCESS, new State()
                                .withState(State.Type.SUBMITTED)
                                .withState(State.Type.RUNNING)
                        )
                    )
                    .build()
            )
        ).isFalse();
    }

    @Test
    void shouldFindLastNotTerminatedWhenLastTaskRunIsTerminated() {
        // Given a task run list whose last run is terminated (SUCCESS) but is preceded by a running one
        Execution execution = Execution.builder()
            .taskRunList(List.of(
                TaskRun.builder().id("running").state(new State(State.Type.RUNNING, new State())).build(),
                TaskRun.builder().id("success").state(new State(State.Type.SUCCESS, new State())).build()
            ))
            .build();

        // When looking for the last not terminated task run

        // Then the running run is returned, not the trailing terminated one
        assertThat(execution.findLastNotTerminated())
            .isPresent()
            .get()
            .extracting(TaskRun::getId)
            .isEqualTo("running");
    }

    @Test
    void shouldFindLastNotTerminatedWhenLastTaskRunIsPaused() {
        // Given a task run list whose last run is paused but is preceded by a running one
        Execution execution = Execution.builder()
            .taskRunList(List.of(
                TaskRun.builder().id("running").state(new State(State.Type.RUNNING, new State())).build(),
                TaskRun.builder().id("paused").state(new State(State.Type.PAUSED, new State())).build()
            ))
            .build();

        // When looking for the last not terminated task run

        // Then the paused run is skipped and the running run is returned
        assertThat(execution.findLastNotTerminated())
            .isPresent()
            .get()
            .extracting(TaskRun::getId)
            .isEqualTo("running");
    }

    @Test
    void shouldNotFindLastNotTerminatedWhenAllTaskRunsAreTerminated() {
        // Given a task run list where every run is terminated
        Execution execution = Execution.builder()
            .taskRunList(List.of(
                TaskRun.builder().id("failed").state(new State(State.Type.FAILED, new State())).build(),
                TaskRun.builder().id("success").state(new State(State.Type.SUCCESS, new State())).build()
            ))
            .build();

        // When looking for the last not terminated task run

        // Then no task run is returned
        assertThat(execution.findLastNotTerminated()).isEmpty();
    }

    @Test
    void originalId() {
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .state(new State())
            .build();
        assertThat(execution.getOriginalId()).isEqualTo(execution.getId());

        Execution restart1 = execution.childExecution(
            IdUtils.create(),
            execution.getTaskRunList(),
            execution.withState(State.Type.RESTARTED).getState()
        );
        assertThat(restart1.getOriginalId()).isEqualTo(execution.getId());

        Execution restart2 = restart1.childExecution(
            IdUtils.create(),
            restart1.getTaskRunList(),
            restart1.withState(State.Type.PAUSED).getState()
        );
        assertThat(restart2.getOriginalId()).isEqualTo(execution.getId());
    }

    @Test
    void labels() {
        final Execution execution = Execution.builder()
            .labels(List.of(new Label("test", "test-value")))
            .build();

        assertThat(execution.getLabels()).containsExactly(new Label("test", "test-value"));
    }

    @Test
    void labelsGetDeduplicated() {
        final List<Label> duplicatedLabels = List.of(
            new Label("test", "value1"),
            new Label("test", "value2")
        );

        final Execution executionWithLabels = Execution.builder()
            .build()
            .withLabels(duplicatedLabels);
        assertThat(executionWithLabels.getLabels()).containsExactly(new Label("test", "value2"));

        final Execution executionBuilder = Execution.builder()
            .labels(duplicatedLabels)
            .build();
        assertThat(executionBuilder.getLabels()).containsExactly(new Label("test", "value2"));
    }

    @Test
    @Disabled("Solve label deduplication on instantization")
    void labelsGetDeduplicatedOnNewInstance() {
        final List<Label> duplicatedLabels = List.of(
            new Label("test", "value1"),
            new Label("test", "value2")
        );

        final Execution executionNew = new Execution(
            "foo",
            "id",
            "namespace",
            "flowId",
            1,
            Collections.emptyList(),
            Map.of(),
            Map.of(),
            duplicatedLabels,
            Map.of(),
            State.of(State.Type.SUCCESS, Collections.emptyList()),
            "parentId",
            "originalId",
            null,
            false,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
        assertThat(executionNew.getLabels()).containsExactly(new Label("test", "value2"));
    }

    @Test
    void shouldComputeCancelledWhenTaskRunCancelled() {
        // Given a flow whose single task run ended CANCELLED (e.g. workerSelector fallback: CANCEL)
        Flow flow = flowWithTask("will-cancel");
        Execution execution = executionWithTaskRun("will-cancel", State.Type.CANCELLED);

        // When guessing the final state

        // Then the execution must not be silently reported as SUCCESS
        assertThat(execution.computeFinalState(flow)).isEqualTo(State.Type.CANCELLED);
    }

    @Test
    void shouldComputeFailedWhenTaskRunFailedTakesPrecedenceOverCancelled() {
        // Given one FAILED and one CANCELLED task run
        Return failed = Return.builder().id("failed").type(Return.class.getName()).build();
        Return cancelled = Return.builder().id("cancelled").type(Return.class.getName()).build();
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.test")
            .tasks(List.of(failed, cancelled))
            .build();
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .state(new State(State.Type.RUNNING, new State()))
            .taskRunList(
                List.of(
                    TaskRun.builder().id(IdUtils.create()).taskId("failed").state(new State(State.Type.FAILED, new State())).build(),
                    TaskRun.builder().id(IdUtils.create()).taskId("cancelled").state(new State(State.Type.CANCELLED, new State())).build()
                )
            )
            .build();

        // When guessing the final state

        // Then FAILED takes precedence over CANCELLED
        assertThat(execution.computeFinalState(flow)).isEqualTo(State.Type.FAILED);
    }

    private static Flow flowWithTask(String taskId) {
        return Flow.builder()
            .id(IdUtils.create())
            .namespace("io.kestra.test")
            .tasks(List.of(Return.builder().id(taskId).type(Return.class.getName()).build()))
            .build();
    }

    private static Execution executionWithTaskRun(String taskId, State.Type state) {
        return Execution.builder()
            .id(IdUtils.create())
            .state(new State(State.Type.RUNNING, new State()))
            .taskRunList(
                List.of(
                    TaskRun.builder()
                        .id(IdUtils.create())
                        .taskId(taskId)
                        .state(new State(state, new State()))
                        .build()
                )
            )
            .build();
    }

    @Test
    void isTerminatedShouldRequireEveryTaskNotJustATerminatedCount() {
        // Regression for #18909: with a duplicated task run (retry race), the terminated
        // task run COUNT can match the number of tasks while one task never ran - the old
        // count-based check then reported terminated and the flow ended SUCCESS with its
        // last task silently skipped.
        ResolvedTask a = resolvedTask("a");
        ResolvedTask b = resolvedTask("b");
        ResolvedTask c = resolvedTask("c");

        Execution.ExecutionBuilder base = Execution.builder()
            .id("executionId")
            .state(new State());

        // two terminated runs for task b, none for task c
        Execution withDuplicate = base
            .taskRunList(List.of(
                taskRun(a, State.Type.SUCCESS),
                taskRun(b, State.Type.SUCCESS),
                taskRun(b, State.Type.SUCCESS)
            ))
            .build();
        assertThat(withDuplicate.isTerminated(List.of(a, b, c))).isFalse();

        // one terminated run per task: terminated
        Execution complete = base
            .taskRunList(List.of(
                taskRun(a, State.Type.SUCCESS),
                taskRun(b, State.Type.SUCCESS),
                taskRun(c, State.Type.SUCCESS)
            ))
            .build();
        assertThat(complete.isTerminated(List.of(a, b, c))).isTrue();

        // one task still running: not terminated
        Execution inFlight = base
            .taskRunList(List.of(
                taskRun(a, State.Type.SUCCESS),
                taskRun(b, State.Type.RUNNING),
                taskRun(c, State.Type.SUCCESS)
            ))
            .build();
        assertThat(inFlight.isTerminated(List.of(a, b, c))).isFalse();
    }

    @Test
    void shouldStartLoopIterationRunningWhenParentIsPaused() {
        // Given
        Execution parent = loopParent().withState(State.Type.RUNNING).withState(State.Type.PAUSED);

        // When
        Execution iteration = parent.loopExecution(loopTaskRun(parent), 1, null, "b", false, false);

        // Then
        assertThat(iteration.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
    }

    @Test
    void shouldStartLoopIterationWithItsOwnStateHistory() {
        // Given
        Execution parent = loopParent().withState(State.Type.RUNNING).withState(State.Type.PAUSED);

        // When
        Execution iteration = parent.loopExecution(loopTaskRun(parent), 1, null, "b", false, false);

        // Then
        assertThat(iteration.getState().getHistories()).extracting(State.History::getState)
            .containsExactly(State.Type.CREATED, State.Type.RUNNING);
        assertThat(iteration.getState().getStartDate()).isAfterOrEqualTo(parent.getState().getHistories().getLast().getDate());
    }

    private static Execution loopParent() {
        return Execution.newExecution(
            Flow.builder().id("flow").namespace("ns").tenantId("tenant").build(),
            Collections.emptyList()
        );
    }

    private static TaskRun loopTaskRun(Execution parent) {
        return TaskRun.builder().id("loop").taskId("loop").executionId(parent.getId()).state(new State()).build();
    }

    private static ResolvedTask resolvedTask(String id) {
        return ResolvedTask.of(
            Return.builder()
                .id(id)
                .type(Return.class.getName())
                .format(io.kestra.core.models.property.Property.ofValue(id))
                .build()
        );
    }

    private static int taskRunSeq = 0;

    private static TaskRun taskRun(ResolvedTask task, State.Type state) {
        return TaskRun.builder()
            .id("taskrun-" + (++taskRunSeq))
            .taskId(task.getTask().getId())
            .state(new State().withState(state))
            .build();
    }

    @Test
    void shouldKeepTheLoopModeAcrossSerializationAndLeaveItUnsetForALoopRunStoredWithoutIt() throws Exception {
        TaskRun loopTaskRun = TaskRun.builder().id(IdUtils.create()).taskId("loop").executionId(IdUtils.create()).state(new State()).build();
        Execution parent = Execution.builder().id(loopTaskRun.getExecutionId()).namespace("io.kestra.tests").flowId("loop").state(new State()).build();
        String json = JacksonMapper.ofJson().writeValueAsString(parent.loopExecution(loopTaskRun, 0, null, "a", false, true));

        Execution current = JacksonMapper.ofJson().readValue(json, Execution.class);
        Execution storedWithoutTheMode = JacksonMapper.ofJson().readValue(json.replace(",\"valuesFromUri\":true", ""), Execution.class);

        assertThat(json).contains(",\"valuesFromUri\":true");
        assertThat(current.getLoopRun().valuesFromUri()).isTrue();
        assertThat(storedWithoutTheMode.getLoopRun().valuesFromUri()).isNull();
    }

    @Test
    void shouldNotJoinATaskRunThatIsNoLongerPartOfTheExecution() {
        Execution execution = Execution.builder()
            .id("execution")
            .state(new State())
            .taskRunList(List.of(TaskRun.builder().id("current").state(new State()).build()))
            .build();

        assertThat(execution.hasTaskRunJoinable(TaskRun.builder().id("dropped").state(new State()).build())).isFalse();
    }
}
