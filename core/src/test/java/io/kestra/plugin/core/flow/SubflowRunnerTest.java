package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.QueueException;
import io.kestra.core.queues.QueueFactoryInterface;
import io.kestra.core.queues.QueueInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;
import jakarta.inject.Named;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest(startRunner = true)
class SubflowRunnerTest {

    @Inject
    private TestRunnerUtils runnerUtils;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    @Named(QueueFactoryInterface.EXECUTION_NAMED)
    protected QueueInterface<Execution> executionQueue;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    @Test
    @LoadFlows({ "flows/valids/subflow-inherited-labels-child.yaml", "flows/valids/subflow-inherited-labels-parent.yaml" })
    void inheritedLabelsAreOverridden() throws QueueException, TimeoutException {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-inherited-labels-parent");

        assertThat(parentExecution.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, parentExecution.getId()),
            new Label("parentFlowLabel1", "value1"),
            new Label("parentFlowLabel2", "value2")
        );

        String childExecutionId = (String) parentExecution.findTaskRunsByTaskId("launch").getFirst().getOutputs().get("executionId");

        assertThat(childExecutionId).isNotBlank();

        Execution childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId).orElseThrow();

        assertThat(childExecution.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, parentExecution.getId()), // parent's correlation ID
            new Label("childFlowLabel1", "value1"), // defined by the subtask flow
            new Label("childFlowLabel2", "value2"), // defined by the subtask flow
            new Label("launchTaskLabel", "launchFoo"), // added by Subtask
            new Label("parentFlowLabel1", "launchBar"), // overridden by Subtask
            new Label("parentFlowLabel2", "value2") // inherited from the parent flow
        );
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-parent-no-wait.yaml", "flows/valids/subflow-child-with-output.yaml" })
    void subflowOutputWithoutWait() throws QueueException, TimeoutException, InterruptedException {
        AtomicReference<Execution> childExecution = new AtomicReference<>();
        CountDownLatch countDownLatch = new CountDownLatch(1);
        Runnable closing = executionQueue.receive(either ->
        {
            if (either.isLeft() && either.getLeft().getFlowId().equals("subflow-child-with-output") && either.getLeft().getState().isTerminated()) {
                childExecution.set(either.getLeft());
                countDownLatch.countDown();
            }
        });

        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-parent-no-wait");
        String childExecutionId = (String) parentExecution.findTaskRunsByTaskId("subflow").getFirst().getOutputs().get("executionId");
        assertThat(childExecutionId).isNotBlank();
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(1);

        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
        assertThat(childExecution.get().getId()).isEqualTo(childExecutionId);
        assertThat(childExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(childExecution.get().getTaskRunList()).hasSize(1);
        closing.run();
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-parent-retry.yaml", "flows/valids/subflow-to-retry.yaml" })
    void subflowOutputWithWait() throws QueueException, TimeoutException, InterruptedException {
        List<Execution> childExecution = new ArrayList<>();
        CountDownLatch countDownLatch = new CountDownLatch(4);
        Runnable closing = executionQueue.receive(either ->
        {
            if (either.isLeft() && either.getLeft().getFlowId().equals("subflow-to-retry") && either.getLeft().getState().isTerminated()) {
                childExecution.add(either.getLeft());
                countDownLatch.countDown();
            }
        });

        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-parent-retry");
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(5);

        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
        // we should have 4 executions, two in SUCCESS and two in FAILED
        assertThat(childExecution).hasSize(4);
        assertThat(childExecution.stream().filter(e -> e.getState().getCurrent() == State.Type.SUCCESS).count()).isEqualTo(2);
        assertThat(childExecution.stream().filter(e -> e.getState().getCurrent() == State.Type.FAILED).count()).isEqualTo(2);
        closing.run();
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-nullable-input-parent.yaml", "flows/valids/subflow-nullable-input-child.yaml" })
    void shouldPassNullableInputFromParentToSubflow() throws QueueException, TimeoutException, io.kestra.core.exceptions.InternalException {
        // Given — the parent flow has an optional INT input provided as an empty string, reproducing
        // the case where a user leaves an optional input blank in the UI (or the API sends "").
        // The Subflow task forwards it via "{{ inputs.integerValue }}", which Pebble renders to "".
        // Without the fix this fails with "Invalid input for integerValue, For input string: \"\"";
        // with the fix both parent and child should reach SUCCESS.

        // When
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-nullable-input-parent",
            null, (f, e) -> Map.of("integerValue", ""));

        // Then — parent reaches SUCCESS
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        String childExecutionId = (String) parentExecution.findTaskRunsByTaskId("subflow").getFirst().getOutputs().get("executionId");
        assertThat(childExecutionId).isNotBlank();

        Execution childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId).orElseThrow();

        // Then — child also reaches SUCCESS with null input
        assertThat(childExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-parent.yaml", "flows/valids/subflow-child.yaml", "flows/valids/subflow-grand-child.yaml" })
    void subflowShouldTransmitKind() throws QueueException {
        Flow parent = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "subflow-parent").orElseThrow();
        Execution execution = Execution.newExecution(
            parent,
            (f, e) -> Collections.emptyMap(),
            Collections.emptyList(),
            Optional.empty(),
            ExecutionKind.TEST
        );
        executionQueue.emit(execution);

        Execution parentExecution = runnerUtils.awaitExecution(e -> e.getState().isTerminated(), execution);
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(1);
        String childExecutionId = (String) parentExecution.findTaskRunsByTaskId("subflow").getFirst().getOutputs().get("executionId");
        assertThat(childExecutionId).isNotBlank();

        Optional<Execution> childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId);
        assertTrue(childExecution.isPresent());
        assertThat(childExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(childExecution.get().getTaskRunList()).hasSize(1);
        String grandChildExecutionId = (String) parentExecution.findTaskRunsByTaskId("subflow").getFirst().getOutputs().get("executionId");
        assertThat(grandChildExecutionId).isNotBlank();

        Optional<Execution> grandChildExecution = executionRepository.findById(MAIN_TENANT, grandChildExecutionId);
        assertTrue(grandChildExecution.isPresent());
        assertThat(grandChildExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(grandChildExecution.get().getTaskRunList()).hasSize(1);
    }

    @Test
    void shouldFailWhenPinnedRevisionBelongsToADeletedFlow() throws Exception {
        String childId = IdUtils.create();
        FlowWithSource child = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: io.kestra.tests
            tasks:
              - id: return
                type: io.kestra.plugin.core.debug.Return
                format: hello
            """.formatted(childId)));
        FlowWithSource parent = flowRepository.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: io.kestra.tests
            tasks:
              - id: call
                type: io.kestra.plugin.core.flow.Subflow
                namespace: io.kestra.tests
                flowId: %s
                revision: 1
            """.formatted(IdUtils.create(), childId)));
        await().atMost(Duration.ofSeconds(10)).until(() -> isInMetaStore(childId) && isInMetaStore(parent.getId()));
        assertThat(runnerUtils.runOne(parent, null).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        flowRepository.delete(child);
        await().atMost(Duration.ofSeconds(10)).until(() -> !isInMetaStore(childId));

        assertThat(runnerUtils.runOne(parent, null).getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    private boolean isInMetaStore(String flowId) {
        return flowMetaStore.allLastVersion().stream().anyMatch(flow -> flow.getId().equals(flowId));
    }
}
