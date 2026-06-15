package io.kestra.core.models.executions;

import io.kestra.core.models.Label;
import io.kestra.core.utils.IdUtils;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import io.kestra.core.models.flows.State;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExecutionTest {
    private static final TaskRun.TaskRunBuilder TASK_RUN = TaskRun.builder()
        .id("test");

    @Test
    void hasTaskRunJoinableTrue() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State(State.Type.RUNNING, new State()))
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State(State.Type.FAILED, new State()
                .withState(State.Type.RUNNING)
            ))
            .build()
        )).isTrue();
    }

    @Test
    void hasTaskRunJoinableSameState() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State())
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State())
            .build()
        )).isFalse();
    }

    @Test
    void hasTaskRunJoinableFailedExecutionFromExecutor() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State(State.Type.FAILED, new State()
                    .withState(State.Type.RUNNING)
                ))
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State(State.Type.RUNNING, new State()))
            .build()
        )).isFalse();
    }

    @Test
    void hasTaskRunJoinableRestartFailed() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State(State.Type.CREATED, new State()
                    .withState(State.Type.RUNNING)
                    .withState(State.Type.FAILED)
                ))
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State(State.Type.FAILED, new State()
                .withState(State.Type.RUNNING)
            ))
            .build()
        )).isFalse();
    }

    @Test
    void hasTaskRunJoinableRestartSuccess() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State(State.Type.CREATED, new State()
                    .withState(State.Type.RUNNING)
                    .withState(State.Type.SUCCESS)
                ))
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State(State.Type.SUCCESS, new State()
                .withState(State.Type.RUNNING)
                .withState(State.Type.SUCCESS)
            ))
            .build()
        )).isTrue();
    }

    @Test
    void hasTaskRunJoinableAfterRestart() {
        Execution execution = Execution.builder()
            .taskRunList(Collections.singletonList(TASK_RUN
                .state(new State(State.Type.CREATED, new State()
                    .withState(State.Type.RUNNING)
                    .withState(State.Type.FAILED)
                ))
                .build())
            )
            .build();

        assertThat(execution.hasTaskRunJoinable(TASK_RUN
            .state(new State(State.Type.SUCCESS, new State()
                .withState(State.Type.RUNNING)
                .withState(State.Type.FAILED)
                .withState(State.Type.CREATED)
                .withState(State.Type.RUNNING)
            ))
            .build()
        )).isTrue();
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
    void shouldReturnDefaultMetadataWhenNull() {
        // Given an execution whose metadata is null (e.g. persisted by a very old version)
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .state(new State(State.Type.RUNNING, new State()))
            .build()
            .withMetadata(null);

        // When / Then getMetadata() never returns null and defaults the attempt number to 1
        assertThat(execution.getMetadata()).isNotNull();
        assertThat(execution.getMetadata().getAttemptNumber()).isEqualTo(1);
        // originalCreatedDate is derived from the execution state so retry/maxDuration stays safe
        assertThat(execution.getMetadata().getOriginalCreatedDate()).isNotNull();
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
            null
        );
        assertThat(executionNew.getLabels()).containsExactly(new Label("test", "value2"));
    }
}
