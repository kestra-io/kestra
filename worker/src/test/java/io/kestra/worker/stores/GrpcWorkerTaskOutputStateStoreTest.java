package io.kestra.worker.stores;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.controller.config.WorkerControllersConfiguration;
import io.kestra.controller.grpc.TaskOutputServiceGrpc.TaskOutputServiceBlockingStub;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
@Property(name = "test.context.id", value = "grpc-task-output")
class GrpcWorkerTaskOutputStateStoreTest extends AbstractGrpcMetaStoreTest {

    @Inject
    TaskOutputServiceBlockingStub taskOutputStub;

    @Inject
    TaskOutputRepositoryInterface taskOutputRepository;

    @Inject
    WorkerControllersConfiguration workerControllersConfiguration;

    private GrpcWorkerTaskOutputStateStore grpcWorkerTaskOutputStateStore;

    @Override
    protected void initClientStore() {
        grpcWorkerTaskOutputStateStore = new GrpcWorkerTaskOutputStateStore(taskOutputStub, clientWorkerInfo(), workerControllersConfiguration);
    }

    @Test
    void shouldReturnInlinedAndStoredOutputsOfTheTenantOnly() {
        // Given
        String tenant = TestsUtils.randomTenant();
        TaskOutput inlined = taskOutputRepository.save(new TaskOutput(IdUtils.create(), tenant, "execution", new byte[] { 1, 2 }, null));
        TaskOutput stored = taskOutputRepository.save(new TaskOutput(IdUtils.create(), tenant, "execution", null, "kestra:///file.ion"));
        TaskOutput notAsked = taskOutputRepository.save(new TaskOutput(IdUtils.create(), tenant, "execution", new byte[] { 3 }, null));
        List<String> ids = List.of(inlined.taskRunId(), stored.taskRunId(), IdUtils.create());

        // When
        List<TaskOutput> result = grpcWorkerTaskOutputStateStore.findByIds(tenant, ids);

        // Then
        assertThat(result).usingRecursiveFieldByFieldElementComparator().containsExactlyInAnyOrder(inlined, stored);
        assertThat(result).extracting(TaskOutput::taskRunId).doesNotContain(notAsked.taskRunId());
        assertThat(grpcWorkerTaskOutputStateStore.findByIds(TestsUtils.randomTenant(), ids)).isEmpty();
    }
}
