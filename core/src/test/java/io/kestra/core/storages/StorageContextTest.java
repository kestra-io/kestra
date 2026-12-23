package io.kestra.core.storages;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageContextTest {

    @ParameterizedTest
    @ValueSource(strings = { "team.", "team..product", ".team" })
    void shouldRejectNamespaceWithAnEmptySegmentOnPathsMadeOfTheNamespaceAlone(String namespace) {
        StorageContext context = forNamespace(namespace);

        assertThatThrownBy(() -> StorageContext.namespaceFilePrefix(namespace)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(namespace);
        assertThatThrownBy(() -> StorageContext.kvPrefix(namespace)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageContext.namespaceRootUri(namespace)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageContext.executionsRootUri(namespace, "flowid")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> context.getStateStorePrefix("id", false, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> context.getCacheURI("cache", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldStillBuildExecutionScopedPathsForANamespaceWithAnEmptySegment() {
        StorageContext context = forNamespace("team.");

        assertThat(context.getExecutionStorageURI().getPath()).endsWith("/flowid/executions/executionid");
        assertThat(StorageContext.namespaceAsPath("team.")).isEqualTo("team/");
        assertThat(StorageContext.isInNamespaceFiles("team.", context.getExecutionStorageURI())).isFalse();
    }

    private static StorageContext forNamespace(String namespace) {
        return StorageContext.forExecution(
            Execution
                .builder()
                .tenantId("tenantId")
                .id("executionid")
                .namespace(namespace)
                .flowId("flowid")
                .build()
        );
    }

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
        assertThat(context.getExecutionStorageURI("kestra")).isEqualTo(URI.create("kestra://namespace/flowid/executions/executionid"));
        assertThat(context.getExecutionStorageURI("kestra://")).isEqualTo(URI.create("kestra://namespace/flowid/executions/executionid"));
        assertThat(context.getExecutionStorageURI("kestra").getAuthority()).isEqualTo("namespace");
        assertThat(context.getExecutionStorageURI("kestra").getPath()).isEqualTo("/flowid/executions/executionid");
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
    void shouldPercentEncodeSpecialCharactersInInputFileNames() {
        Execution execution = Execution.builder()
            .tenantId("tenantId")
            .id("executionid")
            .namespace("namespace")
            .flowId("flowid")
            .build();
        Map<String, String> fileNames = Map.of(
            "my report.csv", "my%20report.csv",
            "100%.csv", "100%25.csv",
            "[draft].csv", "%5Bdraft%5D.csv",
            "report.csv", "report.csv",
            "résultat.csv", "résultat.csv"
        );

        fileNames.forEach((fileName, encodedFileName) ->
        {
            URI uri = StorageContext.forInput(execution, "input", fileName).getContextStorageURI();

            assertThat(uri).as(fileName).isEqualTo(URI.create("///namespace/flowid/executions/executionid/inputs/input/" + encodedFileName));
            assertThat(uri.getPath()).as(fileName).endsWith("/" + fileName);
        });
    }

    @Test
    void shouldAcceptPathWhenInsideExecutionStorage() {
        Execution execution = execution("io.kestra.tests", "my-flow", "exec1");

        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/my-flow/executions/exec1/tasks/t/out.txt"))).isTrue();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("/io/kestra/tests/my-flow/executions/exec1/out.txt"))).isTrue();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra://io/kestra/tests/my-flow/executions/exec1/tasks/t/out.txt"))).isTrue();
    }

    @Test
    void shouldRejectPathWhenOutsideExecutionStorage() {
        Execution execution = execution("io.kestra.tests", "my-flow", "exec1");

        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/other-flow/executions/exec1/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///other/my-flow/executions/exec1/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra:///io/kestra/tests/my-flow/executions/exec12/out.txt"))).isFalse();
        assertThat(StorageContext.isInExecutionStorage(execution, URI.create("kestra://other/io/kestra/tests/my-flow/executions/exec1/out.txt"))).isFalse();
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
        Map<String, Object> ids = Map.of("namespace", "company.team", "flowId", "My Flow", "executionId", "exec1");

        assertThat(StorageContext.triggeringExecutionPrefix(Map.of("trigger", withContext(ids, "io.kestra.plugin.core.flow.Subflow"))))
            .isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of("trigger", withContext(ids, "io.kestra.plugin.core.trigger.Flow"))))
            .isEqualTo("/company/team/my-flow/executions/exec1/");
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of("trigger", withContext(ids, "io.kestra.plugin.core.trigger.Webhook")))).isNull();
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of("trigger", ids))).isNull();
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of())).isNull();
    }

    @Test
    void shouldComputeTheCanonicalPrefixOfTheTriggeringExecution() {
        Map<String, Object> legacy = Map.of("namespace", "team.", "flowId", "flow", "executionId", "exec1");
        assertThat(StorageContext.triggeringExecutionPrefix(Map.of("trigger", withContext(legacy, "io.kestra.plugin.core.flow.Subflow"))))
            .isEqualTo("/team/flow/executions/exec1/");
    }

    @Test
    void shouldRenderCanonicalUriAndKeepLegacyUriOnTheSamePath() {
        String path = "/namespace/folder/sub/script.py";
        URI canonical = StorageContext.toKestraUri(path);
        URI legacy = URI.create("kestra:///namespace/folder/sub/script.py");

        assertThat(canonical).isEqualTo(URI.create("kestra://namespace/folder/sub/script.py"));
        assertThat(canonical.getAuthority()).isEqualTo("namespace");
        assertThat(canonical.getHost()).isEqualTo("namespace");
        assertThat(canonical.getPath()).isEqualTo("/folder/sub/script.py");
        assertThat(legacy.getAuthority()).isNull();
        assertThat(StorageContext.logicalPath(canonical)).isEqualTo(path);
        assertThat(StorageContext.logicalPath(legacy)).isEqualTo(path);
        assertThat(StorageContext.toKestraUri(legacy)).isEqualTo(canonical);
        assertThat(StorageContext.legacyKestraUri(canonical)).isEqualTo(legacy);

        URI underscore = StorageContext.toKestraUri("/files_by_prefix/folder/file.txt");
        assertThat(underscore).isEqualTo(URI.create("kestra://files_by_prefix/folder/file.txt"));
        assertThat(underscore.getAuthority()).isEqualTo("files_by_prefix");
        assertThat(underscore.getHost()).isNull();
        assertThat(StorageContext.logicalPath(underscore)).isEqualTo("/files_by_prefix/folder/file.txt");

        URI spaced = StorageContext.toKestraUri("/namespace/a b.txt");
        assertThat(spaced.toString()).isEqualTo("kestra://namespace/a%20b.txt");
        assertThat(StorageContext.logicalPath(spaced)).isEqualTo("/namespace/a b.txt");
        assertThat(StorageContext.toKestraUri("/namespace/a+b.txt").toString()).isEqualTo("kestra://namespace/a+b.txt");
        assertThat(StorageContext.toKestraUri("/namespace/report#1.csv").toString()).isEqualTo("kestra://namespace/report%231.csv");
        assertThat(StorageContext.logicalPath(StorageContext.toKestraUri("/namespace/report:ion"))).isEqualTo("/namespace/report:ion");
        assertThat(StorageContext.logicalPath(StorageContext.toKestraUri("/namespace/user@host.txt"))).isEqualTo("/namespace/user@host.txt");

        assertThat(StorageContext.toKestraUri("/")).isEqualTo(URI.create("kestra:///"));
        assertThat(StorageContext.toKestraUri("/namespace/")).isEqualTo(URI.create("kestra://namespace/"));
        assertThat(StorageContext.logicalPath(URI.create("kestra:/namespace/folder/file"))).isEqualTo("/namespace/folder/file");
        assertThat(StorageContext.logicalPath(URI.create("kestra://../etc/passwd"))).isEqualTo("/../etc/passwd");
    }

    @Test
    void shouldRejectKestraUriWithUserInfoOrPort() {
        assertThatThrownBy(() -> StorageContext.logicalPath(URI.create("kestra://namespace:80/file")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageContext.logicalPath(URI.create("kestra://user@namespace/file")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageContext.toKestraUri("/report:ion"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StorageContext.toKestraUri("/user@host/file"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldListCandidateNamespacesFromTheAuthorityOfACanonicalUri() {
        // Given
        URI canonical = URI.create("kestra://company/team/flow/executions/exec/out.ion");

        // When
        var candidates = StorageContext.candidateNamespaces(canonical);

        // Then
        assertThat(candidates).isEqualTo(StorageContext.candidateNamespaces(URI.create("kestra:///company/team/flow/executions/exec/out.ion")));
        assertThat(candidates).startsWith("company", "company.team");
    }

    private static Map<String, Object> withContext(Map<String, Object> ids, String type) {
        Map<String, Object> trigger = new HashMap<>(ids);
        trigger.put("_context", Map.of("id", "trigger", "type", type));
        return trigger;
    }
}
