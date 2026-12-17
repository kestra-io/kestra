package io.kestra.core.runners;

import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.Storage;
import io.kestra.plugin.core.debug.Return;
import io.kestra.plugin.core.flow.ForEachItem;
import io.kestra.plugin.core.flow.Subflow;

import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class RunContextFactoryTest {

    private static final URI PARENT_FILE = URI.create("kestra:///restricted/parent/executions/parent-exec/tasks/task/run/out.txt");
    private static final URI OTHER_FILE = URI.create("kestra:///restricted/parent/executions/other-exec/tasks/task/run/out.txt");

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private RunContextInitializer runContextInitializer;

    @MockBean(NamespaceService.class)
    NamespaceService namespaceService() {
        NamespaceService namespaceService = mock(NamespaceService.class);
        when(namespaceService.isNamespaceExists(any(), eq("restricted"))).thenReturn(true);
        doThrow(new ResourceAccessDeniedException("Namespace restricted is not allowed."))
            .when(namespaceService).checkAllowedNamespace(any(), eq("restricted"), any(), any());
        return namespaceService;
    }

    @Test
    void shouldOnlyReachTheExecutionThatTriggeredTheCurrentOne() {
        Flow flow = Flow.builder().tenantId(MAIN_TENANT).namespace("company.child").id("child").revision(1).build();
        Task task = Return.builder().id("return").type(Return.class.getName()).format(Property.ofValue("hello")).build();

        for (String type : new String[] { Subflow.class.getName(), ForEachItem.ForEachItemExecutable.class.getName() }) {
            Execution execution = Execution.builder()
                .tenantId(MAIN_TENANT).namespace("company.child").flowId("child").flowRevision(1).id("child-exec").state(new State())
                .trigger(
                    ExecutionTrigger.builder().id("call").type(type)
                        .variables(Map.of("namespace", "restricted", "flowId", "parent", "executionId", "parent-exec"))
                        .build()
                )
                .build();
            TaskRun taskRun = TaskRun.of(execution, ResolvedTask.of(task));

            assertOnlyReachesTheParent(runContextFactory.of(flow, execution).storage());
            assertOnlyReachesTheParent(runContextFactory.of(flow, task, execution, taskRun).storage());

            DefaultRunContext taskRunContext = (DefaultRunContext) runContextFactory.of(flow, task, execution, taskRun);
            WorkerTask workerTask = WorkerTask.builder().task(task).taskRun(taskRun).runContext(taskRunContext).build();
            assertOnlyReachesTheParent(runContextInitializer.forWorker(taskRunContext, workerTask).storage());
        }
    }

    private static void assertOnlyReachesTheParent(Storage storage) {
        assertThat(storage.isFileExist(PARENT_FILE)).isFalse();
        assertThatThrownBy(() -> storage.isFileExist(OTHER_FILE)).isInstanceOf(ResourceAccessDeniedException.class);
    }
}
