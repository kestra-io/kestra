package io.kestra.core.storages;

import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;

import static org.assertj.core.api.Assertions.assertThat;

class StorageContextTest {

    @Test
    void shouldGetValidUriForFlowContext() {
        StorageContext context = StorageContext.forExecution(
            Execution
                .builder()
                .tenantId("tenantId")
                .id("executionid")
                .namespace("namespace")
                .flowId("flowid")
                .build()
        );
        assertThat(context.getFlowStorageURI()).isEqualTo(URI.create("///namespace/flowid"));
    }

    @Test
    void shouldGetValidUriForExecutionContext() {
        StorageContext context = StorageContext.forExecution(
            Execution
                .builder()
                .tenantId("tenantId")
                .id("executionid")
                .namespace("namespace")
                .flowId("flowid")
                .build()
        );
        assertThat(context.getExecutionStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid"));
        assertThat(context.getContextStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid"));
    }

    @Test
    void shouldGetValidUriForExecutionContextWithScheme() {
        StorageContext context = StorageContext.forExecution(
            Execution
                .builder()
                .tenantId("tenantId")
                .id("executionid")
                .namespace("namespace")
                .flowId("flowid")
                .build()
        );
        assertThat(context.getExecutionStorageURI("kestra")).isEqualTo(URI.create("kestra:///namespace/flowid/executions/executionid"));
        assertThat(context.getExecutionStorageURI("kestra://")).isEqualTo(URI.create("kestra:///namespace/flowid/executions/executionid"));
        assertThat(context.getContextStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid"));
    }

    @Test
    void shouldGetValidURIForTaskContext() {
        StorageContext context = StorageContext.forTask(
            "???",
            "namespace",
            "flowid",
            "executionid",
            "taskid",
            "taskrun",
            null
        );

        assertThat(context.getExecutionStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid"));
        assertThat(context.getContextStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid/tasks/taskid/taskrun"));
    }

    @Test
    void shouldGetValidURIForTriggerContext() {
        StorageContext context = StorageContext.forTrigger(
            "???",
            "namespace",
            "flowid",
            "executionid",
            "triggerid"
        );

        assertThat(context.getExecutionStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid"));
        assertThat(context.getContextStorageURI()).isEqualTo(URI.create("///namespace/flowid/executions/executionid/trigger/triggerid"));
    }

    @Test
    void shouldAcceptPathWhenInsideExecutionStorage() {
        Execution execution = execution("io.kestra.tests", "my-flow", "exec1");

        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/my-flow/executions/exec1/tasks/t/out.txt"))).isTrue();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("/io/kestra/tests/my-flow/executions/exec1/out.txt"))).isTrue();
    }

    @Test
    void shouldRejectPathWhenOutsideExecutionStorage() {
        Execution execution = execution("io.kestra.tests", "my-flow", "exec1");

        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/other-flow/executions/exec1/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///other/my-flow/executions/exec1/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/my-flow/executions/exec12/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/my-flow/executions/exec1"))).isFalse();
    }

    private static Execution execution(String namespace, String flowId, String executionId) {
        return Execution.builder().id(executionId).namespace(namespace).flowId(flowId).build();
    }

    @Test
    void shouldGetNamespaceFilePrefix() {
        assertThat(StorageContext.namespaceFilePrefix("io.namespace")).isEqualTo("/io/namespace/_files");
    }

    @Test
    void shouldGetTaskCachePrefix() {
        assertThat(
            StorageContext.forFlow(
                Flow
                    .builder()
                    .tenantId(null)
                    .namespace("namespace")
                    .id("flowid")
                    .build()
            ).getCacheURI("taskid", null)
        ).isEqualTo(URI.create("/namespace/flowid/taskid/cache/cache.zip"));

        assertThat(
            StorageContext.forFlow(
                Flow
                    .builder()
                    .tenantId(null)
                    .namespace("namespace")
                    .id("flowid")
                    .build()
            ).getCacheURI("taskid", "value")
        ).isEqualTo(URI.create("/namespace/flowid/taskid/cache/7d04fd3bbbc0946dc06caf7356fdf051/cache.zip"));
    }

    @Test
    void shouldOnlyTrustTheTriggeringExecutionSetByAFlowOrSubflowTrigger() {
        assertThat(triggeringExecutionPrefix("io.kestra.plugin.core.flow.Subflow")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.plugin.core.trigger.Flow")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.core.models.triggers.types.Flow")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.core.tasks.flows.Flow")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.core.tasks.flows.Subflow")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.plugin.core.flow.ForEachItem$ForEachItemExecutable")).isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(triggeringExecutionPrefix("io.kestra.plugin.core.trigger.Webhook")).isNull();
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of())).isNull();
        // it would otherwise be the prefix of every execution of the flow
        assertThat(triggeringExecutionPrefix("io.kestra.plugin.core.flow.Subflow", ":")).isNull();
    }

    private static String triggeringExecutionPrefix(String type) {
        return triggeringExecutionPrefix(type, "exec1");
    }

    private static String triggeringExecutionPrefix(String type, String executionId) {
        return StorageContext.triggeringExecutionPrefix(
            Map.of("trigger", Map.of("namespace", "company.team", "flowId", "My Flow", "executionId", executionId, "_context", Map.of("id", "trigger", "type", type)))
        );
    }
}
