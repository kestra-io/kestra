package io.kestra.core.repositories;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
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

    @Inject
    StorageInterface storageInterface;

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
        try (InputStream is = Objects.requireNonNull(resource).openStream()) {
            Files.copy(is, tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }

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
    void purgeShouldAccumulateStorageCountsInSingleBatch() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        String namespace = "io.kestra.test";
        String flowId = "purge-storage-batch";

        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);

        Execution execution1 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flowId)
            .namespace(namespace)
            .flowRevision(1)
            .build();
        executionRepository.save(execution1);

        URI exec1StorageUri = StorageContext.forExecution(execution1).getExecutionStorageURI(StorageContext.KESTRA_SCHEME);
        storageInterface.put(tenantId, namespace, URI.create(exec1StorageUri + "/file1.txt"), new ByteArrayInputStream("1".getBytes(StandardCharsets.UTF_8)));
        storageInterface.put(tenantId, namespace, URI.create(exec1StorageUri + "/file2.txt"), new ByteArrayInputStream("2".getBytes(StandardCharsets.UTF_8)));

        Execution execution2 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flowId)
            .namespace(namespace)
            .flowRevision(1)
            .build();
        executionRepository.save(execution2);

        URI exec2StorageUri = StorageContext.forExecution(execution2).getExecutionStorageURI(StorageContext.KESTRA_SCHEME);
        storageInterface.put(tenantId, namespace, URI.create(exec2StorageUri + "/fileA.txt"), new ByteArrayInputStream("A".getBytes(StandardCharsets.UTF_8)));

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            false,
            false,
            true,
            tenantId,
            namespace,
            flowId,
            null,
            ZonedDateTime.now().plusHours(1),
            null,
            100
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(2);
        // deleteByPrefix() returns both deleted files and directory entries (3 entries for execution1, 2 entries for execution2)
        assertThat(purge.getStoragesCount()).isEqualTo(5);
        assertThat(storageInterface.exists(tenantId, namespace, URI.create(exec1StorageUri + "/file1.txt"))).isFalse();
        assertThat(storageInterface.exists(tenantId, namespace, URI.create(exec1StorageUri + "/file2.txt"))).isFalse();
        assertThat(storageInterface.exists(tenantId, namespace, URI.create(exec2StorageUri + "/fileA.txt"))).isFalse();
    }

    @Test
    void purgeShouldAccumulateSearchableOutputsAcrossBatches() throws Exception {
        String tenantId = TestsUtils.randomTenant();
        String namespace = "io.kestra.test";
        String flowId = "purge-searchable-batches";

        State state = new State().withState(State.Type.RUNNING).withState(State.Type.SUCCESS);

        Execution execution1 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flowId)
            .namespace(namespace)
            .flowRevision(1)
            .build();
        executionRepository.save(execution1);
        searchableDataRepository.save(new SearchableData(tenantId, execution1.getId(), "key1", "value1"));
        searchableDataRepository.save(new SearchableData(tenantId, execution1.getId(), "key2", "value2"));

        Execution execution2 = Execution.builder()
            .id(IdUtils.create())
            .tenantId(tenantId)
            .state(state)
            .flowId(flowId)
            .namespace(namespace)
            .flowRevision(1)
            .build();
        executionRepository.save(execution2);
        searchableDataRepository.save(new SearchableData(tenantId, execution2.getId(), "key3", "value3"));
        searchableDataRepository.save(new SearchableData(tenantId, execution2.getId(), "key4", "value4"));

        ExecutionService.PurgeResult purge = executionService.purge(
            true,
            false,
            false,
            false,
            tenantId,
            namespace,
            flowId,
            null,
            ZonedDateTime.now().plusHours(1),
            null,
            1
        );

        assertThat(purge.getExecutionsCount()).isEqualTo(2);
        assertThat(purge.getSearchableOutputsCount()).isEqualTo(4);
        assertThat(searchableDataRepository.findById(tenantId, execution1.getId(), "key1")).isEmpty();
        assertThat(searchableDataRepository.findById(tenantId, execution1.getId(), "key2")).isEmpty();
        assertThat(searchableDataRepository.findById(tenantId, execution2.getId(), "key3")).isEmpty();
        assertThat(searchableDataRepository.findById(tenantId, execution2.getId(), "key4")).isEmpty();
    }
}
