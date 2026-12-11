package io.kestra.core.services;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.NoMatchingWorkerQueueException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.operations.OperationError;
import io.kestra.core.models.operations.OperationResult;
import io.kestra.core.models.operations.OperationScope;
import io.kestra.core.models.operations.UntypedOperation;
import io.kestra.core.models.operations.UntypedOutput;
import io.kestra.core.models.tasks.WorkerQueueFallback;
import io.kestra.core.models.tasks.WorkerSelector;
import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.NotificationService;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.runners.WorkerQueueRouting;
import io.kestra.core.server.CoreAsyncOperationType;
import io.kestra.core.server.Service;
import io.kestra.core.server.ServiceInstance;
import io.kestra.core.server.ServiceLivenessStore;
import io.kestra.core.server.ServiceType;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.worker.WorkerQueues;
import io.kestra.core.utils.EchoWorkerOperation;

import io.micronaut.test.annotation.MockBean;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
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

        OperationResult<UntypedOutput> result = workerOperationService.submitAndWait(
            new WorkerOperationService.Request(new OperationScope.Instance(), ping("hello"), TIMEOUT, null, workerId)
        );

        EchoWorkerOperation.Output output = outputOf(result, EchoWorkerOperation.Output.class);
        assertThat(output.workerId()).isEqualTo(workerId);
        assertThat(output.message()).isEqualTo("hello");
    }

    @Test
    void shouldAnswerFromTheSystemWorker() {
        OperationResult<UntypedOutput> result = workerOperationService.submitAndWait(
            new WorkerOperationService.Request(SCOPE, ping("system"), TIMEOUT, selector("system"), null)
        );

        EchoWorkerOperation.Output output = outputOf(result, EchoWorkerOperation.Output.class);
        assertThat(output.workerGroupId()).isEqualTo(WorkerQueues.SYSTEM_ID);
        assertThat(output.message()).isEqualTo("system");
    }

    @Test
    void shouldPublishExpiredWhenNoWorkerAnswersAnOperationSubmittedInTheBackground() {
        String operationId = IdUtils.create();
        notificationService.notifyAsyncOperation(null, SCOPE.tenantId(), operationId, CoreAsyncOperationType.EXECUTION_KILL, List.of(operationId));

        workerOperationService.submitInBackground(
            operationId, new WorkerOperationService.Request(SCOPE, ping("nobody"), Duration.ofSeconds(1), selector("unserved"), null)
        );

        await().atMost(TIMEOUT).untilAsserted(
            () -> assertThat(notificationItemRepository.findByOperationId(SCOPE.tenantId(), operationId))
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.getOutcome()).isEqualTo(NotificationItemOutcome.FAILED);
                    assertThat(item.getResult()).isInstanceOf(OperationResult.Expired.class);
                })
        );
    }

    @Test
    void shouldFailAtOnceWhenNoWorkerServesTheSelectedQueue() {
        OperationResult<UntypedOutput> result = workerOperationService.submitAndWait(
            new WorkerOperationService.Request(SCOPE, ping("nobody"), TIMEOUT, selector("unavailable"), null)
        );

        assertThat(result).isInstanceOfSatisfying(
            OperationResult.Failed.class,
            failed -> assertThat(failed.error().code()).isEqualTo(OperationError.Code.NO_WORKER_AVAILABLE)
        );
    }

    @Test
    void shouldFailAtOnceWhenTheSelectorMatchesNoWorkerQueue() {
        OperationResult<UntypedOutput> result = workerOperationService.submitAndWait(
            new WorkerOperationService.Request(SCOPE, ping("nobody"), TIMEOUT, selector("missing"), null)
        );

        assertThat(result).isInstanceOfSatisfying(
            OperationResult.Failed.class,
            failed -> assertThat(failed.error().code()).isEqualTo(OperationError.Code.NO_WORKER_AVAILABLE)
        );
    }

    @MockBean(WorkerQueueService.class)
    WorkerQueueService workerQueueService() {
        return new WorkerQueueService.Default() {
            @Override
            public Optional<WorkerQueueRouting> resolveWorkerQueueForOperation(OperationScope scope, @Nullable WorkerSelector workerSelector)
                throws NoMatchingWorkerQueueException {
                if (workerSelector == null) {
                    return Optional.empty();
                }
                List<String> tags = workerSelector.tags();
                return switch (tags.getFirst()) {
                    case "system" -> Optional.of(WorkerQueueRouting.forSystem());
                    case "unserved" -> Optional.of(new WorkerQueueRouting("no-worker-serves-this-queue", tags, null, WorkerQueueRouting.Disposition.DISPATCH));
                    case "unavailable" -> Optional.of(new WorkerQueueRouting("unavailable", tags, WorkerQueueFallback.FAIL, WorkerQueueRouting.Disposition.FAIL));
                    default -> throw new NoMatchingWorkerQueueException(tags, scope.tenantId(), "operation");
                };
            }
        };
    }

    private Optional<String> runningWorkerId() {
        return serviceLivenessStore.findAllInstancesInState(Service.ServiceState.RUNNING).stream()
            .filter(instance -> instance.is(ServiceType.WORKER))
            .map(ServiceInstance::uid)
            .findFirst();
    }

    private static WorkerSelector selector(String tag) {
        return new WorkerSelector(List.of(tag), null, null);
    }

    private static UntypedOperation ping(String message) {
        return UntypedOperation.of(EchoWorkerOperation.class.getName(), new EchoWorkerOperation.Spec(message, null));
    }

    private static <T extends io.kestra.core.models.operations.OperationOutput> T outputOf(OperationResult<UntypedOutput> result, Class<T> type) {
        assertThat(result).isInstanceOf(OperationResult.Succeeded.class);
        return ((OperationResult.Succeeded<UntypedOutput>) result).output().as(type);
    }
}
