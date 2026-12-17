package io.kestra.core.runners;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import io.kestra.core.exceptions.DeserializationException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.State.Type;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Singleton
public class FlowTriggerCaseTest {

    public static final String NAMESPACE = "io.kestra.tests.trigger";

    @Inject
    protected TestRunnerUtils runnerUtils;

    @Inject
    private TaskOutputService taskOutputService;

    @Inject
    private ExecutionOutputService executionOutputService;

    @Inject
    private FlowService flowService;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private FlowMetaStoreInterface flowMetaStore;

    public void trigger(String tenantId) throws InterruptedException, TimeoutException, QueueException, io.kestra.core.exceptions.InternalException {
        Execution execution = runnerUtils.runOne(tenantId, NAMESPACE, "trigger-flow");

        assertThat(execution.getTaskRunList().size()).isEqualTo(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Execution flowListenerNoInput = runnerUtils.awaitFlowExecution(
            e -> e.getState().getCurrent().equals(Type.SUCCESS), tenantId, NAMESPACE,
            "trigger-flow-listener-no-inputs"
        );
        Execution flowListener = runnerUtils.awaitFlowExecution(
            e -> e.getState().getCurrent().equals(Type.SUCCESS), tenantId, NAMESPACE,
            "trigger-flow-listener"
        );
        Execution flowListenerNamespace = runnerUtils.awaitFlowExecution(
            e -> e.getState().getCurrent().equals(Type.SUCCESS), tenantId, NAMESPACE,
            "trigger-flow-listener-namespace-condition"
        );

        assertThat(flowListener.getTaskRunList().size()).isEqualTo(1);
        assertThat(flowListener.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(flowListener.getTaskRunList().getFirst()).get("value")).isEqualTo("childs: from parents: " + execution.getId());
        assertThat(flowListener.getTrigger().getVariables().get("executionId")).isEqualTo(execution.getId());
        assertThat(flowListener.getTrigger().getVariables().get("namespace")).isEqualTo(NAMESPACE);
        assertThat(flowListener.getTrigger().getVariables().get("flowId")).isEqualTo("trigger-flow");

        assertThat(flowListenerNoInput.getTaskRunList().size()).isEqualTo(1);
        assertThat(flowListenerNoInput.getTrigger().getVariables().get("executionId")).isEqualTo(execution.getId());
        assertThat(flowListenerNoInput.getTrigger().getVariables().get("namespace")).isEqualTo(NAMESPACE);
        assertThat(flowListenerNoInput.getTrigger().getVariables().get("flowId")).isEqualTo("trigger-flow");
        assertThat(flowListenerNoInput.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        assertThat(flowListenerNamespace.getTaskRunList().size()).isEqualTo(1);
        assertThat(flowListenerNamespace.getTrigger().getVariables().get("namespace")).isEqualTo(NAMESPACE);
        // it will be triggered for 'trigger-flow' or any of the 'trigger-flow-listener*', so we only assert that it's one of them
        assertThat(flowListenerNamespace.getTrigger().getVariables().get("flowId"))
            .satisfiesAnyOf(
                arg -> assertThat(arg).isEqualTo("trigger-flow"),
                arg -> assertThat(arg).isEqualTo("trigger-flow-listener-no-inputs"),
                arg -> assertThat(arg).isEqualTo("trigger-flow-listener")
            );
    }

    public void triggerWithPause(String tenantId) throws TimeoutException, QueueException {
        Execution execution = runnerUtils.runOne(tenantId, "io.kestra.tests.trigger.pause", "trigger-flow-with-pause");

        assertThat(execution.getTaskRunList().size()).isEqualTo(3);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        List<Execution> triggeredExec = runnerUtils.awaitFlowExecutionNumber(
            4,
            tenantId,
            "io.kestra.tests.trigger.pause",
            "trigger-flow-listener-with-pause",
            Duration.ofSeconds(60)
        );

        assertThat(triggeredExec.size()).isEqualTo(4);
        assertThat(triggeredExec).filteredOn(e -> "RUNNING".equals(outputs(e).get("status"))).hasSize(2);
        assertThat(triggeredExec).anyMatch(e -> "PAUSED".equals(outputs(e).get("status")));
        assertThat(triggeredExec).anyMatch(e -> "SUCCESS".equals(outputs(e).get("status")));
    }

    /**
     * Verifies that condition IDs inside a Flow trigger dependsOn are stable across flow updates.
     * <p>
     * When the order of {@code dependsOn} entries is inverted in an updated flow, the state already
     * accumulated for each dependency must be preserved — because each condition ID is a hash of
     * the dependency's content rather than a sequential number.
     * </p>
     */
    public void triggerDependsOnWithStableConditionId() throws TimeoutException, QueueException, FlowProcessingException, DeserializationException, InterruptedException {
        final String namespace = "io.kestra.tests.trigger.stable.condition.id";
        final String listenFlowId = "flow-trigger-stable-condition-id-flow-listen";

        // Given: run flow-a — only one of two conditions satisfied
        Execution executionA = runnerUtils.runOne(MAIN_TENANT, namespace, "flow-trigger-stable-condition-id-flow-a");
        assertThat(executionA.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // Then: the listener trigger must NOT fire yet (flow-b not satisfied)
        assertThrows(
            RuntimeException.class, () -> runnerUtils.awaitFlowExecution(
                e -> e.getState().getCurrent().equals(Type.SUCCESS),
                MAIN_TENANT, namespace, listenFlowId, Duration.ofSeconds(3)
            )
        );

        // When: update the listener flow to invert the conditions order
        FlowWithSource currentListenerFlow = flowRepository.findByIdWithSource(MAIN_TENANT, namespace, listenFlowId).orElseThrow();
        String invertedSource = """
            id: flow-trigger-stable-condition-id-flow-listen
            namespace: io.kestra.tests.trigger.stable.condition.id

            triggers:
              - id: flow
                type: io.kestra.plugin.core.trigger.Flow
                dependsOn:
                  - namespace: io.kestra.tests.trigger.stable.condition.id
                    flowId: flow-trigger-stable-condition-id-flow-b
                    states: [SUCCESS]
                  - namespace: io.kestra.tests.trigger.stable.condition.id
                    flowId: flow-trigger-stable-condition-id-flow-a
                    states: [SUCCESS]

            tasks:
              - id: only
                type: io.kestra.plugin.core.debug.Return
                format: "It works"
            """;
        GenericFlow invertedListenerFlow = GenericFlow.fromYaml(MAIN_TENANT, invertedSource);
        var updated = flowService.update(invertedListenerFlow, currentListenerFlow);

        // the flow metastore is updated async so we wait a little
        await().atMost(Duration.ofSeconds(1))
            .until(() ->
            {
                var metastoreRevision = flowMetaStore.findById(updated.getTenantId(), updated.getNamespace(), updated.getId(), Optional.empty()).map(it -> it.getRevision());
                return metastoreRevision.isPresent() && metastoreRevision.get().equals(updated.getRevision());
            });

        // When: run flow-b only — flow-a's satisfaction was preserved across the inversion
        // Then: the listener trigger MUST fire (both conditions satisfied via stable hashes)
        Execution executionB = runnerUtils.runOne(MAIN_TENANT, namespace, "flow-trigger-stable-condition-id-flow-b");
        assertThat(executionB.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Execution triggerExecution = runnerUtils.awaitFlowExecution(
            e -> e.getState().getCurrent().equals(Type.SUCCESS),
            MAIN_TENANT, namespace, listenFlowId
        );
        assertThat(triggerExecution.getTaskRunList().size()).isEqualTo(1);
    }

    public void triggerPublishedRevisionUnderDraft() throws TimeoutException, QueueException, FlowProcessingException {
        String namespace = "io.kestra.tests.trigger.draft";
        String upstreamId = "upstream-" + IdUtils.create().toLowerCase();
        String listenerId = "listener-" + IdUtils.create().toLowerCase();
        String listenerSource = """
            id: %s
            namespace: %s
            triggers:
              - id: flow
                type: io.kestra.plugin.core.trigger.Flow
                disabled: %s
                dependsOn:
                  - namespace: %s
                    flowId: %s
            tasks:
              - id: only
                type: io.kestra.plugin.core.debug.Return
                format: "It works"
            """;

        FlowWithSource published = flowService.create(
            GenericFlow.fromYaml(MAIN_TENANT, listenerSource.formatted(listenerId, namespace, false, namespace, upstreamId))
        );
        FlowWithSource draft = flowService.update(
            GenericFlow.fromYaml(MAIN_TENANT, listenerSource.formatted(listenerId, namespace, true, namespace, upstreamId)).toBuilder().draft(true).build(),
            published
        );
        // flow events are consumed in order, so the upstream reaching the cache means the draft event was applied
        FlowWithSource upstream = flowService.create(GenericFlow.fromYaml(MAIN_TENANT, """
            id: %s
            namespace: %s
            tasks:
              - id: only
                type: io.kestra.plugin.core.debug.Return
                format: "It works"
            """.formatted(upstreamId, namespace)));

        try {
            await().atMost(Duration.ofSeconds(10))
                .until(() -> flowMetaStore.allLastVersion().stream().anyMatch(f -> f.getId().equals(upstreamId)));

            runnerUtils.runOne(MAIN_TENANT, namespace, upstreamId);

            Execution triggered = runnerUtils.awaitFlowExecution(
                e -> e.getState().getCurrent().equals(Type.SUCCESS), MAIN_TENANT, namespace, listenerId, Duration.ofSeconds(20)
            );
            assertThat(triggered.getFlowRevision()).isEqualTo(published.getRevision());
        } finally {
            flowService.delete(draft);
            flowService.delete(upstream);
        }
    }

    public void triggerWithConcurrencyLimit(String tenantId) throws QueueException, TimeoutException {
        Execution execution1 = runnerUtils.runOneUntilRunning(tenantId, "io.kestra.tests.trigger.concurrency", "trigger-flow-with-concurrency-limit");
        Execution execution2 = runnerUtils.runOne(tenantId, "io.kestra.tests.trigger.concurrency", "trigger-flow-with-concurrency-limit");

        List<Execution> triggeredExec = runnerUtils.awaitFlowExecutionNumber(
            5,
            tenantId,
            "io.kestra.tests.trigger.concurrency",
            "trigger-flow-listener-with-concurrency-limit"
        );

        assertThat(triggeredExec.size()).isEqualTo(5);
        assertThat(triggeredExec.stream().anyMatch(e -> outputs(e).get("status").equals("RUNNING") && outputs(e).get("executionId").equals(execution1.getId()))).isTrue();
        assertThat(triggeredExec.stream().anyMatch(e -> outputs(e).get("status").equals("SUCCESS") && outputs(e).get("executionId").equals(execution1.getId()))).isTrue();
        assertThat(triggeredExec.stream().anyMatch(e -> outputs(e).get("status").equals("QUEUED") && outputs(e).get("executionId").equals(execution2.getId()))).isTrue();
        assertThat(triggeredExec.stream().anyMatch(e -> outputs(e).get("status").equals("RUNNING") && outputs(e).get("executionId").equals(execution2.getId()))).isTrue();
        assertThat(triggeredExec.stream().anyMatch(e -> outputs(e).get("status").equals("SUCCESS") && outputs(e).get("executionId").equals(execution2.getId()))).isTrue();
    }

    private Map<String, Object> outputs(Execution execution) {
        try {
            return executionOutputService.getOutputs(execution);
        } catch (InternalException e) {
            throw new KestraRuntimeException(e);
        }
    }
}
