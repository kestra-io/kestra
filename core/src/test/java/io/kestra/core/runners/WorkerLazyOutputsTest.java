package io.kestra.core.runners;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.encryption.EncryptionService;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.services.TaskOutputReader;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageInterface;
import io.kestra.plugin.core.log.Log;

import io.micronaut.context.annotation.Value;
import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@KestraTest
class WorkerLazyOutputsTest {
    private static final String TENANT = "tenant";

    private final TaskOutputStateStore store = mock(TaskOutputStateStore.class);

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private RunContextInitializer runContextInitializer;

    @Value("${kestra.encryption.secret-key}")
    private String secretKey;

    @MockBean(TaskOutputReader.class)
    TaskOutputReader taskOutputReader(StorageInterface storageInterface, NamespaceFactory namespaceFactory, NamespaceService namespaceService) {
        return new TaskOutputReader(store, storageInterface, namespaceFactory, namespaceService);
    }

    @Test
    void shouldLoadOnTheWorkerOnlyTheOutputsThatAreRead() throws Exception {
        Instant date = Instant.parse("2026-12-29T10:00:00.123Z");
        Map<String, Object> outputs = Map.of(
            "date", date,
            "count", 3,
            "secret", Map.of("type", EncryptedString.TYPE, "value", EncryptionService.encrypt(secretKey, "s3cr3t"))
        );
        when(store.findByIds(TENANT, List.of("r1"))).thenReturn(List.of(new TaskOutput("r1", TENANT, "e", JacksonMapper.ofIon().writeValueAsBytes(outputs), null)));

        TaskOutputReader reader = new TaskOutputReader(store, null, null, null);
        RunContext submitted = runContextFactory.of(Map.of("outputs", reader.lazyOutputs(execution())));
        WorkerTaskData data = overTheWire(WorkerTaskData.from(submitted));

        assertThat(data.variables()).doesNotContainKey("outputs");
        RunContext runContext = runContextInitializer.forWorker(workerTask(data));
        assertThat(runContext.render("nothing to load")).isEqualTo("nothing to load");
        verifyNoInteractions(store);

        RunContext withOutputsInTheTask = runContextInitializer.forWorker(workerTask(overTheWire(new WorkerTaskData(Map.of("outputs", Map.of("read", outputs)), null))));
        for (String expression : List.of("{{ outputs.read.date }}", "{{ outputs.read.count + 1 }}", "{{ outputs.read.secret }}", "{{ outputs.read }}")) {
            assertThat(runContext.render(expression)).as(expression).isEqualTo(withOutputsInTheTask.render(expression));
        }
        assertThat(runContext.render("{{ outputs.read.secret }}")).isEqualTo("s3cr3t");
        verify(store, times(1)).findByIds(any(), any());
    }

    private static WorkerTaskData overTheWire(WorkerTaskData data) throws Exception {
        return JacksonMapper.ofJson().readValue(JacksonMapper.ofJson().writeValueAsBytes(data), WorkerTaskData.class);
    }

    private static WorkerTask workerTask(WorkerTaskData data) {
        return WorkerTask.builder()
            .taskRun(taskRun("r3", "current"))
            .task(Log.builder().id("current").type(Log.class.getName()).build())
            .data(data)
            .build();
    }

    private static Execution execution() {
        return Execution.builder()
            .id("e")
            .tenantId(TENANT)
            .namespace("io.kestra.tests")
            .flowId("flow")
            .state(new State())
            .taskRunList(List.of(taskRun("r1", "read"), taskRun("r2", "ignored")))
            .build();
    }

    private static TaskRun taskRun(String id, String taskId) {
        return TaskRun.builder().id(id).tenantId(TENANT).executionId("e").namespace("io.kestra.tests").flowId("flow").taskId(taskId).state(new State()).build();
    }
}
