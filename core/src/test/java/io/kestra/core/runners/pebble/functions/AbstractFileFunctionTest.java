package io.kestra.core.runners.pebble.functions;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.plugin.core.trigger.Flow;
import io.kestra.plugin.core.trigger.Webhook;

import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@KestraTest
public class AbstractFileFunctionTest {
    private static final String TENANT = "main";

    @Inject
    ReadFileFunction readFileFunction;

    @Test
    void namespaceFromURI() {
        String namespace1 = readFileFunction
            .extractNamespace(URI.create("kestra:///demo/simple-write-oss/executions/4Tnd2zrWGoHGrufwyt738j/tasks/write/2FOeylkRr5tktwIQqFh56w/18316959863401460785.txt"));
        assertThat(namespace1).isEqualTo("demo");
        assertThat(
            readFileFunction.extractNamespace(
                URI.create(
                    "kestra://demo/simple-write-oss/executions/4Tnd2zrWGoHGrufwyt738j/tasks/write/2FOeylkRr5tktwIQqFh56w/18316959863401460785.txt"
                )
            )
        ).isEqualTo(namespace1);

        String namespace2 = readFileFunction
            .extractNamespace(URI.create("kestra:///io/kestra/tests/simple-write-oss/executions/4Tnd2zrWGoHGrufwyt738j/tasks/write/2FOeylkRr5tktwIQqFh56w/18316959863401460785.txt"));
        assertThat(namespace2).isEqualTo("io.kestra.tests");

        assertThrows(
            IllegalArgumentException.class,
            () -> readFileFunction.extractNamespace(URI.create("kestra:///simple-write-oss/executions/4Tnd2zrWGoHGrufwyt738j/tasks/write/2FOeylkRr5tktwIQqFh56w/18316959863401460785.txt"))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> readFileFunction.extractNamespace(URI.create("kestra:///executions/4Tnd2zrWGoHGrufwyt738j/tasks/write/2FOeylkRr5tktwIQqFh56w/18316959863401460785.txt"))
        );
    }

    @Test
    void shouldCheckTheNamespaceTheStorageReachesWhenTheUriSpellsItDifferently() {
        NamespaceService namespaceService = mock(NamespaceService.class);
        StorageInterface storage = mock(StorageInterface.class);
        doThrow(new ResourceAccessDeniedException("Namespace victim is not allowed."))
            .when(namespaceService).checkAllowedNamespace(eq(TENANT), eq("victim"), eq(TENANT), eq("attacker"));
        ReadFileFunction function = function(namespaceService, storage);
        EvaluationContext context = context(Map.of());

        for (String uri : List.of(
            "kestra:///%76ictim/flow/executions/exec/tasks/task/run/out.ion",
            "kestra:///vic:tim/flow/executions/exec/tasks/task/run/out.ion",
            "kestra:///victim//flow/executions/exec/tasks/task/run/out.ion"
        )) {
            assertThatThrownBy(() -> function.execute(Map.of("path", uri), mock(PebbleTemplate.class), context, 1))
                .as(uri)
                .isInstanceOf(ResourceAccessDeniedException.class);
        }
        verifyNoInteractions(storage);
    }

    @Test
    void shouldRejectAParentTraversalThatTheStorageWouldResolve() {
        StorageInterface storage = mock(StorageInterface.class);
        ReadFileFunction function = function(mock(NamespaceService.class), storage);
        Map<String, Object> args = Map.of("path", "kestra:///attacker/flow/executions/attacker-exec/..:/..:/..:/..:/victim/flow/executions/e/tasks/t/r/out.ion");

        assertThatThrownBy(() -> function.execute(args, mock(PebbleTemplate.class), context(Map.of()), 1))
            .isInstanceOf(PebbleException.class)
            .hasCauseInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void shouldOnlyAllowTheParentExecutionFilesForAnExecutionTrigger() throws Exception {
        NamespaceService namespaceService = mock(NamespaceService.class);
        StorageInterface storage = mock(StorageInterface.class);
        doThrow(new ResourceAccessDeniedException("Namespace victim is not allowed."))
            .when(namespaceService).checkAllowedNamespace(eq(TENANT), eq("victim"), eq(TENANT), eq("attacker"));
        when(storage.get(any(), any(), any())).thenReturn(new ByteArrayInputStream("parent output".getBytes()));
        ReadFileFunction function = function(namespaceService, storage);
        Map<String, Object> args = Map.of("path", "kestra:///victim/parent/executions/parent-exec/tasks/task/run/out.ion");
        Map<String, Object> parent = Map.of("namespace", "victim", "flowId", "parent", "executionId", "parent-exec");

        assertThatThrownBy(() -> function.execute(args, mock(PebbleTemplate.class), context(parent), 1))
            .isInstanceOf(ResourceAccessDeniedException.class);
        Map<String, Object> webhook = new HashMap<>(parent);
        webhook.put("_context", Map.of("id", "webhook", "type", Webhook.class.getName()));
        assertThatThrownBy(() -> function.execute(args, mock(PebbleTemplate.class), context(webhook), 1))
            .isInstanceOf(ResourceAccessDeniedException.class);

        Map<String, Object> flowTrigger = new HashMap<>(parent);
        flowTrigger.put("_context", Map.of("id", "on-parent", "type", Flow.class.getName()));
        assertThat(function.execute(args, mock(PebbleTemplate.class), context(flowTrigger), 1)).isEqualTo("parent output");
    }

    @Test
    void shouldReadAnotherExecutionOfItsOwnNamespaceWhenTheNamespaceHasAnEmptySegment() throws Exception {
        NamespaceService namespaceService = mock(NamespaceService.class);
        doThrow(new ResourceAccessDeniedException("Namespace team is not allowed."))
            .when(namespaceService).checkAllowedNamespace(any(), eq("team"), any(), eq("team."));
        StorageInterface storage = mock(StorageInterface.class);
        when(storage.get(any(), any(), any())).thenAnswer(invocation -> new ByteArrayInputStream("content".getBytes()));
        EvaluationContext context = context(Map.of());
        when(context.getVariable("flow")).thenReturn(Map.of("id", "flow", "namespace", "team.", "tenantId", TENANT));

        Object content = function(namespaceService, storage)
            .execute(Map.of("path", "kestra:///team//child/executions/other/tasks/task/run/out.txt"), mock(PebbleTemplate.class), context, 1);

        assertThat(content).isEqualTo("content");
    }

    @Test
    void shouldAcceptTheFilesOfItsOwnExecutionWhenTheNamespaceHasAnEmptySegment() {
        assertThat(readFileFunction.isFileUriValid("team.", "flow", "exec", StorageContext.canonicalPath("/team//flow/executions/exec/inputs/file/in.txt"))).isTrue();
        assertThat(readFileFunction.isFileUriValid("team.", "flow", "exec", StorageContext.canonicalPath("/team//_files/in.txt"))).isTrue();
        assertThat(readFileFunction.isFileUriValid("team.", "flow", "exec", StorageContext.canonicalPath("/team//flow/executions/other/inputs/file/in.txt"))).isFalse();
    }

    static ReadFileFunction function(NamespaceService namespaceService, StorageInterface storage) {
        ReadFileFunction function = new ReadFileFunction();
        function.namespaceService = () -> namespaceService;
        function.storageInterface = () -> storage;
        return function;
    }

    static EvaluationContext context(Map<String, Object> trigger) {
        EvaluationContext context = mock(EvaluationContext.class);
        when(context.getVariable("flow")).thenReturn(Map.of("id", "flow", "namespace", "attacker", "tenantId", TENANT));
        when(context.getVariable("execution")).thenReturn(Map.of("id", "attacker-exec"));
        when(context.getVariable("trigger")).thenReturn(trigger.isEmpty() ? null : trigger);
        return context;
    }

    @Test
    void shouldRejectParentTraversalHiddenInTheAuthority() throws Exception {
        StorageInterface storage = mock(StorageInterface.class);
        when(storage.get(any(), any(), any())).thenReturn(new ByteArrayInputStream("own output".getBytes()));
        ReadFileFunction function = function(mock(NamespaceService.class), storage);
        EvaluationContext context = context(Map.of());

        for (String uri : List.of(
            "kestra://attacker%2Fflow%2Fexecutions%2Fattacker-exec%2F..%2F..%2F..%2Fvictim/secret.txt",
            "kestra://attacker/flow/executions/attacker-exec/tasks/run/../../../../../../victim/flow/executions/e/tasks/t/r/out.ion"
        )) {
            assertThatThrownBy(() -> function.execute(Map.of("path", uri), mock(PebbleTemplate.class), context, 1))
                .as(uri)
                .isInstanceOf(PebbleException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(storage);

        Map<String, Object> own = Map.of("path", "kestra://attacker/flow/executions/attacker-exec/tasks/write/my..file.txt");
        assertThat(function.execute(own, mock(PebbleTemplate.class), context, 1)).isEqualTo("own output");
    }
}
