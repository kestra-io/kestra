package io.kestra.core.operations;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.NotificationService;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.server.CoreAsyncOperationType;
import io.kestra.core.server.Service;
import io.kestra.core.server.ServiceInstance;
import io.kestra.core.server.ServiceLivenessStore;
import io.kestra.core.server.ServiceType;
import io.kestra.core.utils.EchoWorkerOperation;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.worker.WorkerQueues;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@KestraTest(startRunner = true, startSystemWorker = true)
class WorkerOperationServiceTest {
    private static final OperationScope.Tenant SCOPE = new OperationScope.Tenant("main");
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Inject
    private WorkerOperationService workerOperationService;

    @Inject
    private ServiceLivenessStore serviceLivenessStore;

    @Inject
    private NotificationService notificationService;

    @Inject
    private NotificationItemRepositoryInterface notificationItemRepository;

    @Test
    void shouldAnswerFromTheTargetedWorker() {
        String workerId = await().atMost(TIMEOUT).until(this::runningWorkerId, Optional::isPresent).orElseThrow();

        OperationResult<UntypedOutput> result = submitAndAwait(
            new WorkerOperationService.Request(new OperationScope.Instance(), ping("hello"), TIMEOUT, null, workerId)
        );

        EchoWorkerOperation.Output output = outputOf(result, EchoWorkerOperation.Output.class);
        assertThat(output.workerId()).isEqualTo(workerId);
        assertThat(output.message()).isEqualTo("hello");
    }

    @Test
    void shouldAnswerFromTheSystemWorker() {
        OperationResult<UntypedOutput> result = submitAndAwait(
            new WorkerOperationService.Request(SCOPE, ping("system"), TIMEOUT, WorkerQueues.SYSTEM_ID, null)
        );

        EchoWorkerOperation.Output output = outputOf(result, EchoWorkerOperation.Output.class);
        assertThat(output.workerGroupId()).isEqualTo(WorkerQueues.SYSTEM_ID);
        assertThat(output.message()).isEqualTo("system");
    }

    @Test
    void shouldRejectATimeoutAboveTheMaximum() {
        assertThatThrownBy(() -> workerOperationService.submit(IdUtils.create(), new WorkerOperationService.Request(SCOPE, ping("long"), Duration.ofHours(1), null, null)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private OperationResult<UntypedOutput> submitAndAwait(WorkerOperationService.Request request) {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, request.scope().tenantId(), operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId));

        workerOperationService.submit(operationId, request);

        return await().atMost(TIMEOUT).until(
            () -> notificationItemRepository.findByOperationId(request.scope().tenantId(), operationId).getFirst(),
            item -> NotificationItemOutcome.PENDING != item.getOutcome()
        ).getResult();
    }

    private Optional<String> runningWorkerId() {
        return serviceLivenessStore.findAllInstancesInState(Service.ServiceState.RUNNING).stream()
            .filter(instance -> instance.is(ServiceType.WORKER))
            .map(ServiceInstance::uid)
            .findFirst();
    }

    private static UntypedOperation ping(String message) {
        return UntypedOperation.of(EchoWorkerOperation.class.getName(), new EchoWorkerOperation.Spec(message, null));
    }

    private static <T extends io.kestra.core.operations.OperationOutput> T outputOf(OperationResult<UntypedOutput> result, Class<T> type) {
        assertThat(result).isInstanceOf(OperationResult.Succeeded.class);
        return ((OperationResult.Succeeded<UntypedOutput>) result).output().as(type);
    }
}
