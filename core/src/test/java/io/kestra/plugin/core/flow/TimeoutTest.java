package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;

import org.junitpioneer.jupiter.RetryingTest;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;

@KestraTest(startRunner = true)
class TimeoutTest {
    @Inject
    FlowRepositoryInterface flowRepository;

    @Inject
    private DispatchQueueInterface<LogEntry> workerTaskLogQueue;

    @Inject
    private TestRunnerUtils runnerUtils;

    @RetryingTest(5) // Flaky on CI but never locally even with 100 repetitions
    void timeout() throws TimeoutException, QueueException {
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        workerTaskLogQueue.addListener(logs::add);

        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.unittest")
            .revision(1)
            .tasks(
                Collections.singletonList(
                    Sleep.builder()
                        .id("test")
                        .type(Sleep.class.getName())
                        .duration(Property.ofValue(Duration.ofSeconds(100)))
                        .timeout(Property.ofValue(Duration.ofMillis(1)))
                        .build()
                )
            )
            .build();

        flowRepository.create(GenericFlow.of(flow));

        Execution execution = runnerUtils.runOne(flow.getTenantId(), flow.getNamespace(), flow.getId());

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        List<LogEntry> matchingLogs = TestsUtils.awaitLogs(logs, logEntry -> logEntry.getMessage().contains("Timeout"), 2);
        assertThat(matchingLogs.size()).isEqualTo(2);
    }
}
