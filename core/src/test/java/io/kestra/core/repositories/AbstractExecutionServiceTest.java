package io.kestra.core.repositories;

import java.io.File;
import java.io.FileInputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionMetadata;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.data.model.Pageable;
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

    @Inject
    SearchableDataRepositoryInterface searchableDataRepository;

    @Test
    void shouldCopyTheSearchableDataOfAReplayedExecution() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        Flow flow = Flow.builder()
            .namespace("io.kestra.test")
            .id("replay-searchable")
            .tenantId(tenantId)
            .revision(1)
            .build();
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS))
            .flowId(flow.getId())
            .namespace(flow.getNamespace())
            .flowRevision(flow.getRevision())
            .metadata(ExecutionMetadata.builder().originalCreatedDate(Instant.now()).build())
            .build();
        searchableDataRepository.saveBatch(List.of(
            new SearchableData(tenantId, execution.getId(), "orderId", 0, "ORD-1"),
            new SearchableData(tenantId, execution.getId(), "orderIds", 0, "ORD-2"),
            new SearchableData(tenantId, execution.getId(), "orderIds", 1, "ORD-3")
        ));

        Execution replayed = executionService.replay(execution, flow, null, null, Optional.empty());

        assertThat(searchableDataRepository.findByExecutionId(tenantId, replayed.getId(), Pageable.from(1, 10)))
            .containsExactly(
                new SearchableData(tenantId, replayed.getId(), "orderId", 0, "ORD-1"),
                new SearchableData(tenantId, replayed.getId(), "orderIds", 0, "ORD-2"),
                new SearchableData(tenantId, replayed.getId(), "orderIds", 1, "ORD-3")
            );
        assertThat(searchableDataRepository.findByExecutionId(tenantId, execution.getId(), Pageable.from(1, 10))).hasSize(3);
    }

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
    void purgeShouldPurgeSearchableOutputs() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);
        Execution execution = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId("abc")
            .namespace("io.kestra.test")
            .flowRevision(1)
            .build();
        executionRepository.save(execution);
        searchableDataRepository.save(new SearchableData(tenantId, execution.getId(), "first", "value"));
        searchableDataRepository.save(new SearchableData(tenantId, execution.getId(), "second", "value"));

        assertThat(searchableDataRepository.findById(tenantId, execution.getId(), "first")).isPresent();

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            true,
            true,
            true,
            tenantId,
            "io.kestra.test",
            "abc",
            null,
            ZonedDateTime.now(),
            null,
            100
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(1);
        assertThat(purge.getSearchableOutputsCount()).isEqualTo(2);
        assertThat(searchableDataRepository.findById(tenantId, execution.getId(), "first")).isEmpty();
        assertThat(searchableDataRepository.findById(tenantId, execution.getId(), "second")).isEmpty();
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

    @Test
    void shouldAccumulateSearchableOutputsCountAcrossBatches() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);

        Execution execution1 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId("purge-searchable-batches")
            .namespace("io.kestra.test")
            .flowRevision(1)
            .build();
        executionRepository.save(execution1);
        searchableDataRepository.save(new SearchableData(tenantId, execution1.getId(), "first", "value1"));
        searchableDataRepository.save(new SearchableData(tenantId, execution1.getId(), "second", "value2"));

        Execution execution2 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId("purge-searchable-batches")
            .namespace("io.kestra.test")
            .flowRevision(1)
            .build();
        executionRepository.save(execution2);
        searchableDataRepository.save(new SearchableData(tenantId, execution2.getId(), "first", "value3"));
        searchableDataRepository.save(new SearchableData(tenantId, execution2.getId(), "second", "value4"));

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            true,
            true,
            true,
            tenantId,
            "io.kestra.test",
            "purge-searchable-batches",
            null,
            ZonedDateTime.now(),
            null,
            1
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(2);
        assertThat(purge.getSearchableOutputsCount()).isEqualTo(4);
    }
}
