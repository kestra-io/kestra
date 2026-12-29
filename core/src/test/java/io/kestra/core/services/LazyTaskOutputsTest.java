package io.kestra.core.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LoopRun;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;
import io.kestra.core.runners.TaskOutputsReference;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.configuration.TaskOutputConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class LazyTaskOutputsTest {
    private static final String TENANT = "tenant";

    private final List<TaskOutput> saved = new ArrayList<>();
    private TaskOutputRepositoryInterface repository;
    private TaskOutputService service;

    @BeforeEach
    void setUp() {
        repository = mock(TaskOutputRepositoryInterface.class);
        when(repository.findByExecution(any())).thenAnswer(call -> {
            String executionId = call.<Execution> getArgument(0).getId();
            return saved.stream().filter(output -> output.executionId().equals(executionId)).toList();
        });
        when(repository.findByIds(anyString(), anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(1);
            return saved.stream().filter(output -> ids.contains(output.taskRunId())).toList();
        });
        service = new TaskOutputService(repository, null, null, null, new TaskOutputConfiguration(-1));
    }

    @Test
    void shouldNotReadTheRepositoryWhenNoOutputIsAccessed() throws Exception {
        Execution execution = execution("e", null, taskRun("e", "a", "a1").build(), taskRun("e", "b", "b1").build());

        Map<String, Object> outputs = service.lazyOutputs(execution);

        assertThat(outputs.keySet()).containsExactlyInAnyOrder("a", "b");
        assertThat(outputs).hasSize(2).containsKey("a").doesNotContainKey("unknown");
        assertThat(outputs.get("unknown")).isNull();
        verifyNoInteractions(repository);
    }

    @Test
    void shouldLoadOnceOnlyTheTaskThatIsRead() throws Exception {
        Execution execution = execution("e", null, taskRun("e", "a", "a1").build(), taskRun("e", "b", "b1").build());
        Map<String, Object> outputs = service.lazyOutputs(execution);

        assertThat(outputs.get("a")).isEqualTo(Map.of("id", "a1"));
        assertThat(outputs.get("a")).isEqualTo(Map.of("id", "a1"));

        verify(repository, times(1)).findByIds(TENANT, List.of("a1"));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void shouldLoadEverythingInOneQueryWhenIterated() throws Exception {
        Execution execution = execution("e", null, taskRun("e", "a", "a1").build(), taskRun("e", "b", "b1").build());
        Map<String, Object> outputs = service.lazyOutputs(execution);

        assertThat(JacksonMapper.ofJson().writeValueAsString(outputs)).contains("a1", "b1");
        assertThat(outputs.get("b")).isEqualTo(Map.of("id", "b1"));

        verify(repository, times(1)).findByExecution(execution);
        verifyNoMoreInteractions(repository);
    }

    @Test
    @SuppressWarnings("deprecation")
    void shouldReturnTheSameOutputsAsTheEagerOnes() throws Exception {
        Execution root = execution(
            "root", null,
            taskRun("root", "shared", "s1").build(),
            taskRun("root", "loop", "l1").build()
        );
        Execution parent = execution("parent", root, taskRun("parent", "inner", "i1").build());
        TaskRun each1 = taskRun("child", "each", "e1").value("x").build();
        TaskRun each2 = taskRun("child", "each", "e2").value("y").build();
        Execution child = execution(
            "child", parent,
            taskRun("child", "shared", "s2").build(),
            each1, each2,
            taskRun("child", "nested", "n1").parentTaskRunId("e1").build(),
            taskRun("child", "nested", "n2").parentTaskRunId("e2").build(),
            taskRun("child", "until", "u1").iteration(0).build(),
            taskRun("child", "until", "u2").iteration(1).build(),
            taskRun("child", "legacy", "g1").outputs(Map.of("old", true)).build()
        );
        saved.removeIf(output -> output.taskRunId().equals("l1"));

        Map<String, Object> eager = service.computeOutputs(child);
        Map<String, Object> lazy = service.lazyOutputs(child);

        assertThat(lazy.keySet()).isEqualTo(eager.keySet());
        eager.forEach((taskId, expected) -> assertThat(lazy.get(taskId)).as(taskId).isEqualTo(expected));
        String reference = JacksonMapper.ofJson().writeValueAsString(TaskOutputsReference.of(child));
        Map<String, Object> onTheWorker = service.lazyOutputs(JacksonMapper.ofJson().readValue(reference, TaskOutputsReference.class).toExecution());
        assertThat(onTheWorker.keySet()).isEqualTo(eager.keySet());
        eager.forEach((taskId, expected) -> assertThat(onTheWorker.get(taskId)).as(taskId).isEqualTo(expected));

        assertThat(lazy.get("shared")).isEqualTo(Map.of("id", "s1"));
        assertThat(lazy.get("nested")).isEqualTo(Map.of("x", Map.of("id", "n1"), "y", Map.of("id", "n2")));
        assertThat(lazy.get("loop")).isEqualTo(Map.of());
    }

    private TaskRun.TaskRunBuilder taskRun(String executionId, String taskId, String id) throws Exception {
        saved.add(new TaskOutput(id, TENANT, executionId, JacksonMapper.ofIon().writeValueAsBytes(Map.of("id", id)), null));
        return TaskRun.builder().id(id).tenantId(TENANT).executionId(executionId).namespace("io.kestra.tests").flowId("flow").taskId(taskId).state(new State());
    }

    private static Execution execution(String id, Execution parent, TaskRun... taskRuns) {
        return Execution.builder()
            .id(id)
            .tenantId(TENANT)
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(new State())
            .loopRun(parent == null ? null : new LoopRun(parent, "loop", "l1", 0, null, "value", null, false))
            .taskRunList(List.of(taskRuns))
            .build();
    }
}
