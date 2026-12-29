package io.kestra.executor;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LoopRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.flow.Loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExecutorCoreTest {
    @Test
    void shouldNotReadTheLoopOutputsWhenTheIterationCarriesItsMode() throws Exception {
        TaskOutputService taskOutputService = mock(TaskOutputService.class);
        Execution parent = parentWithLoopTaskRun();
        TaskRun loopTaskRun = parent.getTaskRunList().getFirst();

        boolean overUri = ExecutorCore.isLoopOverUri(parent.loopExecution(loopTaskRun, 0, null, "a", false, true).getLoopRun(), taskOutputService);
        boolean overValues = ExecutorCore.isLoopOverUri(parent.loopExecution(loopTaskRun, 0, null, "a", false, false).getLoopRun(), taskOutputService);

        assertThat(overUri).isTrue();
        assertThat(overValues).isFalse();
        verifyNoInteractions(taskOutputService);
    }

    @Test
    void shouldReadTheLoopOutputsWhenTheIterationWasCreatedBeforeItCarriedItsMode() throws Exception {
        TaskOutputService taskOutputService = mock(TaskOutputService.class);
        Execution parent = parentWithLoopTaskRun();
        TaskRun loopTaskRun = parent.getTaskRunList().getFirst();
        when(taskOutputService.getOutputs(loopTaskRun)).thenReturn(Map.of(Loop.NEXT_OFFSET_OUTPUT, 12L));
        LoopRun storedBeforeTheMode = new LoopRun(parent, loopTaskRun.getTaskId(), loopTaskRun.getId(), 0, null, "a", List.of(), false);

        assertThat(ExecutorCore.isLoopOverUri(storedBeforeTheMode, taskOutputService)).isTrue();
    }

    private static Execution parentWithLoopTaskRun() {
        String executionId = IdUtils.create();
        TaskRun loopTaskRun = TaskRun.builder()
            .tenantId("tenant")
            .id(IdUtils.create())
            .executionId(executionId)
            .namespace("io.kestra.tests")
            .flowId("loop")
            .taskId("loop")
            .state(new State())
            .build();
        return Execution.builder()
            .tenantId("tenant")
            .id(executionId)
            .namespace("io.kestra.tests")
            .flowId("loop")
            .flowRevision(1)
            .state(new State())
            .taskRunList(List.of(loopTaskRun))
            .build();
    }
}
