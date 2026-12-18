package io.kestra.core.repositories;

import java.io.File;
import java.io.FileInputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest
public abstract class AbstractExecutionServiceTest {
    @Inject
    ExecutionService executionService;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    @Inject
    LogDataStoreInterface logRepository;

    @Inject
    RunContextFactory runContextFactory;

    @Test
    void purge() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        URL resource = AbstractExecutionServiceTest.class.getClassLoader().getResource("application-test.yml");
        File tempFile = File.createTempFile("test", "");
        Files.copy(new FileInputStream(Objects.requireNonNull(resource).getFile()), tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);

        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);

        Flow flow = Flow.builder()
            .namespace("io.kestra.test")
            .id("abc")
            .tenantId(tenantId)
            .revision(1)
            .build();

        Execution execution = Execution
            .builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flow.getId())
            .namespace(flow.getNamespace())
            .flowRevision(flow.getRevision())
            .build();

        Return task = Return.builder().id(IdUtils.create()).type(Return.class.getName()).build();

        TaskRun taskRun = TaskRun
            .builder()
            .namespace(flow.getNamespace())
            .id(IdUtils.create())
            .tenantId(tenantId)
            .executionId(execution.getId())
            .flowId(flow.getId())
            .taskId(task.getId())
            .state(state)
            .build();

        RunContext runContext = runContextFactory.of(
            flow,
            task,
            execution,
            taskRun
        );

        execution.withInputs(Map.of("test", runContext.storage().putFile(tempFile)));

        executionRepository.save(execution);

        for (int i = 0; i < 10; i++) {
            logRepository.save(
                LogEntry.builder()
                    .executionId(execution.getId())
                    .tenantId(tenantId)
                    .timestamp(Instant.now())
                    .message("Message " + i)
                    .flowId(flow.getId())
                    .level(Level.INFO)
                    .namespace(flow.getNamespace())
                    .build()
            );
        }

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            true,
            true,
            true,
            tenantId,
            flow.getNamespace(),
            flow.getId(),
            null,
            ZonedDateTime.now(),
            null,
            100
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(1);
        assertThat(purge.getLogsCount()).isEqualTo(10);
        assertThat(purge.getStoragesCount()).isEqualTo(5);

        purge = executionService.purge(
            true,
            true,
            true,
            true,
            tenantId,
            flow.getNamespace(),
            flow.getId(),
            null,
            ZonedDateTime.now(),
            null,
            100
        );

        assertThat(purge.getExecutionsCount()).isZero();
    }

    @Test
    void shouldAccumulateStoragesCountWithinBatch() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        URL resource = AbstractExecutionServiceTest.class.getClassLoader().getResource("application-test.yml");
        File tempFile1 = File.createTempFile("test1", "");
        File tempFile2 = File.createTempFile("test2", "");
        File tempFile3 = File.createTempFile("test3", "");
        Files.copy(new FileInputStream(Objects.requireNonNull(resource).getFile()), tempFile1.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(new FileInputStream(Objects.requireNonNull(resource).getFile()), tempFile2.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(new FileInputStream(Objects.requireNonNull(resource).getFile()), tempFile3.toPath(), StandardCopyOption.REPLACE_EXISTING);

        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);
        Flow flow = Flow.builder()
            .namespace("io.kestra.test")
            .id("purge-storages-batch")
            .tenantId(tenantId)
            .revision(1)
            .build();
        Return task = Return.builder().id(IdUtils.create()).type(Return.class.getName()).build();

        Execution execution1 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flow.getId())
            .namespace(flow.getNamespace())
            .flowRevision(flow.getRevision())
            .build();
        TaskRun taskRun1 = TaskRun.builder()
            .namespace(flow.getNamespace())
            .id(IdUtils.create())
            .tenantId(tenantId)
            .executionId(execution1.getId())
            .flowId(flow.getId())
            .taskId(task.getId())
            .state(state)
            .build();
        runContextFactory.of(flow, task, execution1, taskRun1).storage().putFile(tempFile1);
        executionRepository.save(execution1);

        Execution execution2 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flow.getId())
            .namespace(flow.getNamespace())
            .flowRevision(flow.getRevision())
            .build();
        TaskRun taskRun2 = TaskRun.builder()
            .namespace(flow.getNamespace())
            .id(IdUtils.create())
            .tenantId(tenantId)
            .executionId(execution2.getId())
            .flowId(flow.getId())
            .taskId(task.getId())
            .state(state)
            .build();
        RunContext runContext2 = runContextFactory.of(flow, task, execution2, taskRun2);
        runContext2.storage().putFile(tempFile2);
        runContext2.storage().putFile(tempFile3);
        executionRepository.save(execution2);

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            true,
            true,
            true,
            tenantId,
            flow.getNamespace(),
            flow.getId(),
            null,
            ZonedDateTime.now(),
            null,
            100
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(2);
        // deleteByPrefix returns the 4 parent directories under the execution prefix plus each file (5 + 6).
        assertThat(purge.getStoragesCount()).isEqualTo(11);
    }
}
