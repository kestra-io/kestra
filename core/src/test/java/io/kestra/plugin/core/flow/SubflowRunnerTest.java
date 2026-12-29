package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import io.kestra.core.executor.command.Create;
import io.kestra.core.executor.command.ExecutionCommand;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionId;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.queues.*;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.ExecutionEventType;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.FollowExecutionEvent;
import io.kestra.core.runners.TestRunnerUtils;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.context.annotation.Property;
import io.micronaut.data.model.Pageable;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest(startRunner = true)
@Property(name = "kestra.execution.depth.max-depth", value = "3")
class SubflowRunnerTest {

    @Inject
    private TestRunnerUtils runnerUtils;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    @Inject
    private FlowService flowService;

    @Inject
    protected BroadcastQueueInterface<FlowInterface> flowQueue;

    @Inject
    protected BroadcastQueueInterface<FollowExecutionEvent> executionEventQueue;

    @Inject
    protected DispatchQueueInterface<ExecutionCommand> executionCommandQueue;

    @Inject
    private TaskOutputService taskOutputService;

    @Inject
    private DispatchQueueInterface<LogEntry> logQueue;

    @Test
    @LoadFlows({ "flows/valids/subflow-select-expression-child.yaml", "flows/valids/subflow-select-expression-parent.yaml" })
    void shouldSkipSelectExpressionWhenSubflowPassesCustomValue() throws QueueException, TimeoutException {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-select-expression-parent");

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-select-expression-child.yaml", "flows/valids/subflow-select-expression-parent-no-value.yaml" })
    void shouldFailWhenSubflowPassesNoValueForSelectWithSubflowExpression() throws QueueException, TimeoutException {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-select-expression-parent-no-value");

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-inherited-labels-child.yaml", "flows/valids/subflow-inherited-labels-parent.yaml" })
    void inheritedLabelsAreOverridden() throws QueueException, TimeoutException, io.kestra.core.exceptions.InternalException {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-inherited-labels-parent");

        assertThat(parentExecution.getLabels()).containsExactlyInAnyOrder(
            new Label(Label.CORRELATION_ID, parentExecution.getId()),
            new Label("parentFlowLabel1", "value1"),
            new Label("parentFlowLabel2", "value2")
        );

        String childExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("launch").getFirst()).get("executionId");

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
    void subflowOutputWithoutWait() throws QueueException, TimeoutException, InterruptedException, io.kestra.core.exceptions.InternalException {
        AtomicReference<Execution> childExecution = new AtomicReference<>();
        CountDownLatch countDownLatch = new CountDownLatch(1);
        QueueSubscriber<FollowExecutionEvent> closing = executionEventQueue.subscriber().subscribe(either ->
        {
            if (either.isLeft() && either.getLeft().flowId().equals("subflow-child-with-output") && either.getLeft().eventType() == ExecutionEventType.TERMINATED) {
                childExecution.set(executionRepository.findById(either.getLeft().tenantId(), either.getLeft().executionId()).orElseThrow());
                countDownLatch.countDown();
            }
        });

        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-parent-no-wait");
        String childExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("subflow").getFirst()).get("executionId");
        assertThat(childExecutionId).isNotBlank();
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(1);

        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
        assertThat(childExecution.get().getId()).isEqualTo(childExecutionId);
        assertThat(childExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(childExecution.get().getTaskRunList()).hasSize(1);
        closing.close();
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-parent-retry.yaml", "flows/valids/subflow-to-retry.yaml" })
    void subflowOutputWithWait() throws QueueException, TimeoutException {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-parent-retry");
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(5);

        Supplier<List<Execution>> terminatedChildren = () -> executionRepository
            .findByFlowId(MAIN_TENANT, "io.kestra.tests", "subflow-to-retry", Pageable.UNPAGED)
            .stream()
            .filter(e -> e.getTrigger() != null && parentExecution.getId().equals(e.getTrigger().getVariables().get("executionId")))
            .filter(e -> e.getState().isTerminated())
            .toList();
        await().atMost(Duration.ofSeconds(10)).until(() -> terminatedChildren.get().size() == 4);

        // we should have 4 executions, two in SUCCESS and two in FAILED
        List<Execution> childExecution = terminatedChildren.get();
        assertThat(childExecution.stream().filter(e -> e.getState().getCurrent() == State.Type.SUCCESS).count()).isEqualTo(2);
        assertThat(childExecution.stream().filter(e -> e.getState().getCurrent() == State.Type.FAILED).count()).isEqualTo(2);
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
        Execution parentExecution = runnerUtils.runOne(
            MAIN_TENANT, "io.kestra.tests", "subflow-nullable-input-parent",
            null, (f, e) -> Map.of("integerValue", "")
        );

        // Then — parent reaches SUCCESS
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        String childExecutionId = (String) taskOutputService.getOutputs(
            parentExecution.findTaskRunsByTaskId("subflow").getFirst()
        ).get("executionId");
        assertThat(childExecutionId).isNotBlank();

        Execution childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId).orElseThrow();

        // Then — child also reaches SUCCESS with null input
        assertThat(childExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-parent.yaml", "flows/valids/subflow-child.yaml", "flows/valids/subflow-grand-child.yaml" })
    void subflowShouldTransmitKind() throws QueueException, io.kestra.core.exceptions.InternalException {
        Flow parent = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "subflow-parent").orElseThrow();
        String executionId = IdUtils.create();
        executionCommandQueue.emit(
            Create.of(new ExecutionId(parent.getTenantId(), parent.getNamespace(), parent.getId(), executionId, parent.getRevision()))
                .withKind(ExecutionKind.TEST)
        );

        Execution parentExecution = runnerUtils.awaitFlowExecution(
            e -> executionId.equals(e.getId()) && e.getState().isTerminated(),
            MAIN_TENANT, "io.kestra.tests", "subflow-parent"
        );
        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(parentExecution.getTaskRunList()).hasSize(1);
        String childExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("subflow").getFirst()).get("executionId");
        assertThat(childExecutionId).isNotBlank();

        Optional<Execution> childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId);
        assertTrue(childExecution.isPresent());
        assertThat(childExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(childExecution.get().getTaskRunList()).hasSize(1);
        String grandChildExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("subflow").getFirst()).get("executionId");
        assertThat(grandChildExecutionId).isNotBlank();

        Optional<Execution> grandChildExecution = executionRepository.findById(MAIN_TENANT, grandChildExecutionId);
        assertTrue(grandChildExecution.isPresent());
        assertThat(grandChildExecution.get().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(grandChildExecution.get().getTaskRunList()).hasSize(1);
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-inherited-labels-child.yaml", "flows/valids/subflow-templated-label-key-parent.yaml" })
    void shouldFailTheTaskWhenALabelKeyRendersToASystemLabel() throws Exception {
        AtomicReference<LogEntry> logEntry = new AtomicReference<>();
        CountDownLatch countDownLatch = new CountDownLatch(1);
        logQueue.addListener(left ->
        {
            if ("subflow-templated-label-key-parent".equals(left.getFlowId()) && "launch".equals(left.getTaskId()) && left.getMessage().startsWith("System labels")) {
                logEntry.set(left);
                countDownLatch.countDown();
            }
        });

        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-templated-label-key-parent", null, (flow, execution) -> Map.of("prefix", "system"));

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(parentExecution.findTaskRunsByTaskId("launch").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(executionRepository.findAllByTriggerExecutionId(MAIN_TENANT, parentExecution.getId()).collectList().block()).isEmpty();
        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
        assertThat(logEntry.get().getMessage()).isEqualTo("System labels can only be set by Kestra itself, offending label: system.owner=platform.");
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-inherited-labels-child.yaml", "flows/valids/subflow-templated-label-key-parent.yaml" })
    void shouldSetALabelWhoseTemplatedKeyIsNotASystemLabel() throws Exception {
        Execution parentExecution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-templated-label-key-parent");

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        String childExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("launch").getFirst()).get("executionId");
        Execution childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId).orElseThrow();
        assertThat(childExecution.getLabels()).contains(new Label("team.owner", "platform"));
    }

    @Test
    void shouldFailRatherThanRecurseForeverWhenTwoFlowsSubflowEachOther() throws QueueException, TimeoutException {
        // Given two flows that Subflow-call each other. FlowService.create() now rejects this shape (see FlowServiceTest),
        // so the pair is seeded directly through the repository and flow queue, bypassing that save-time check.
        String flowAId = IdUtils.create();
        String flowBId = IdUtils.create();
        Flow flowA = Flow.builder()
            .id(flowAId)
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.tests")
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace("io.kestra.tests").flowId(flowBId).build()))
            .build();
        Flow flowB = Flow.builder()
            .id(flowBId)
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.tests")
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace("io.kestra.tests").flowId(flowAId).build()))
            .build();
        flowRepository.create(GenericFlow.of(flowA));
        flowRepository.create(GenericFlow.of(flowB));
        flowQueue.emit(flowA);
        flowQueue.emit(flowB);
        await().atMost(Duration.ofSeconds(10)).until(
            () -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowAId))
                && flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(flowBId))
        );

        // When
        Execution execution = runnerUtils.runOne(flowA, null);

        // Then the chain is stopped rather than left to recurse forever
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldFailWhenPinnedRevisionBelongsToADeletedFlow() throws Exception {
        String childId = IdUtils.create();
        FlowWithSource child = flowService.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: io.kestra.tests
            tasks:
              - id: return
                type: io.kestra.plugin.core.debug.Return
                format: hello
            """.formatted(childId)));
        FlowWithSource parent = flowService.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: io.kestra.tests
            tasks:
              - id: call
                type: io.kestra.plugin.core.flow.Subflow
                namespace: io.kestra.tests
                flowId: %s
                revision: 1
            """.formatted(IdUtils.create(), childId)));
        assertThat(runnerUtils.runOne(parent, null).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.findLatestRevision(MAIN_TENANT, "io.kestra.tests", childId).isPresent());

        flowService.delete(child);
        await().atMost(Duration.ofSeconds(10)).until(() -> flowMetaStore.findLatestRevision(MAIN_TENANT, "io.kestra.tests", childId).isEmpty());

        assertThat(runnerUtils.runOne(parent, null).getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldRunDraftOnlyChildWhenPlaygroundRunCallsItWithoutRevision() throws Exception {
        FlowWithSource draftParent = createDraftParentCallingDraftOnlyChild();

        Execution parentExecution = runAndAwait(draftParent, ExecutionKind.PLAYGROUND);

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        String childExecutionId = (String) taskOutputService.getOutputs(parentExecution.findTaskRunsByTaskId("call").getFirst()).get("executionId");
        Execution childExecution = executionRepository.findById(MAIN_TENANT, childExecutionId).orElseThrow();
        assertThat(childExecution.getKind()).isEqualTo(ExecutionKind.PLAYGROUND);
        assertThat(childExecution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    void shouldNotFindDraftOnlyChildWhenNormalRunCallsItWithoutRevision() throws Exception {
        FlowWithSource draftParent = createDraftParentCallingDraftOnlyChild();

        Execution parentExecution = runAndAwait(draftParent, null);

        assertThat(parentExecution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    private FlowWithSource createDraftParentCallingDraftOnlyChild() throws Exception {
        String childId = IdUtils.create();
        Flow child = Flow.builder()
            .id(childId)
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.tests")
            .tasks(List.of(Return.builder().id("return").type(Return.class.getName()).format(io.kestra.core.models.property.Property.ofValue("draft")).build()))
            .build();
        Flow parent = Flow.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.tests")
            .tasks(List.of(Subflow.builder().id("call").type(Subflow.class.getName()).namespace("io.kestra.tests").flowId(childId).build()))
            .build();
        FlowWithSource draftChild = flowRepository.create(GenericFlow.of(child).toBuilder().draft(true).build());
        FlowWithSource draftParent = flowRepository.create(GenericFlow.of(parent).toBuilder().draft(true).build());
        flowQueue.emit(draftChild);
        flowQueue.emit(draftParent);
        await().atMost(Duration.ofSeconds(10)).until(
            () -> flowMetaStore.findLatestRevision(MAIN_TENANT, "io.kestra.tests", childId).isPresent()
                && flowMetaStore.findLatestRevision(MAIN_TENANT, "io.kestra.tests", parent.getId()).isPresent()
        );
        return draftParent;
    }

    private Execution runAndAwait(FlowWithSource flow, ExecutionKind kind) throws QueueException {
        String executionId = IdUtils.create();
        executionCommandQueue.emit(
            Create.of(new ExecutionId(MAIN_TENANT, flow.getNamespace(), flow.getId(), executionId, flow.getRevision())).withKind(kind)
        );
        return runnerUtils.awaitFlowExecution(
            e -> executionId.equals(e.getId()) && e.getState().isTerminated(),
            MAIN_TENANT, flow.getNamespace(), flow.getId()
        );
    }

    @Test
    @LoadFlows({ "flows/valids/subflow-secret-output-parent.yaml", "flows/valids/subflow-secret-output-child.yaml" })
    void shouldMaskSecretWhenParentLogsSubflowSecretOutput() throws QueueException, TimeoutException, InterruptedException, io.kestra.core.exceptions.InternalException {
        // Given — a listener on the log queue for the parent's `log` task
        AtomicReference<LogEntry> logEntry = new AtomicReference<>();
        CountDownLatch countDownLatch = new CountDownLatch(1);
        logQueue.addListener(left ->
        {
            if (left.getFlowId().equals("subflow-secret-output-parent") && left.getTaskId().equals("log")) {
                logEntry.set(left);
                countDownLatch.countDown();
            }
        });

        // When — the parent flow logs a SECRET-typed output produced by its subflow
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "subflow-secret-output-parent");

        // Then — the parent's log task masks the decrypted secret instead of printing it in plaintext
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertTrue(countDownLatch.await(10, TimeUnit.SECONDS));
        assertThat(logEntry.get()).isNotNull();
        assertThat(logEntry.get().getMessage()).isEqualTo("secret is ******");
    }
}
