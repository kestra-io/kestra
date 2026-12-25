package io.kestra.executor.handler;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.SubflowExecutionResult;
import io.kestra.executor.ExecutorContext;

import io.micronaut.test.annotation.MockBean;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@KestraTest
class SubflowExecutionResultMessageHandlerTest {
    @Inject
    private SubflowExecutionResultMessageHandler subflowExecutionResultMessageHandler;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    KillSwitchService killSwitchService;

    @MockBean(KillSwitchService.class)
    KillSwitchService killSwitchService() {
        return mock(KillSwitchService.class);
    }

    @BeforeEach
    void setUp() {
        when(killSwitchService.evaluate(anyString())).thenReturn(EvaluationType.PASS);
        when(killSwitchService.evaluate(any(TaskRun.class))).thenReturn(EvaluationType.PASS);
    }

    @Test
    void shouldReturnEmptyForNonExistingExecution() {
        var subflowExecutionResult = SubflowExecutionResult.builder()
            .executionId("execution")
            .state(State.Type.SUCCESS)
            .parentTaskRun(
                TaskRun.builder()
                    .id("parent")
                    .flowId("flow")
                    .namespace("namespace")
                    .executionId("execution")
                    .build()
            )
            .build();

        var maybeExecutor = subflowExecutionResultMessageHandler.handle(subflowExecutionResult);

        assertThat(maybeExecutor).isEmpty();
    }

    @Test
    void shouldReturnAnExecutorForExistingExecution() {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var parentExecution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(parentExecution);
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);
        var subflowExecutionResult = SubflowExecutionResult.builder()
            .executionId(execution.getId())
            .state(State.Type.SUCCESS)
            .parentTaskRun(
                TaskRun.builder()
                    .id("parent")
                    .flowId(parentExecution.getFlowId())
                    .namespace(parentExecution.getNamespace())
                    .executionId(parentExecution.getId())
                    .build()
            )
            .build();

        var maybeExecutor = subflowExecutionResultMessageHandler.handle(subflowExecutionResult);

        assertThat(maybeExecutor).isPresent();
    }

    @Test
    void shouldReturnEmptyWhenChildExecutionKillSwitched() {
        // Given — child execution is kill-switched
        var parentTaskRun = TaskRun.builder()
            .id("taskrun-1").executionId("parent-exec-1").taskId("task-1")
            .state(new State().withState(State.Type.RUNNING)).build();
        var message = SubflowExecutionResult.builder()
            .executionId("child-exec-1").parentTaskRun(parentTaskRun).build();
        when(killSwitchService.evaluate("child-exec-1")).thenReturn(EvaluationType.IGNORE);

        // When
        Optional<ExecutorContext> result = subflowExecutionResultMessageHandler.handle(message);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldCancelTheParentExecutionWhenItIsCancelKillSwitched() throws Exception {
        var parent = runningParentExecution();
        when(killSwitchService.evaluate(any(TaskRun.class))).thenReturn(EvaluationType.CANCEL);

        Optional<ExecutorContext> result = subflowExecutionResultMessageHandler.handle(subflowResult(parent));

        assertThat(result).isPresent();
        assertThat(result.get().getExecution().getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(result.get().getExecution().getLabels()).contains(new Label(Label.KILL_SWITCH, "cancelled"));
    }

    @Test
    void shouldKillTheParentExecutionWhenItIsKillKillSwitched() throws Exception {
        var parent = runningParentExecution();
        when(killSwitchService.evaluate(any(TaskRun.class))).thenReturn(EvaluationType.KILL);

        Optional<ExecutorContext> result = subflowExecutionResultMessageHandler.handle(subflowResult(parent));

        assertThat(result).isPresent();
        assertThat(result.get().getExecution().getState().getCurrent()).isEqualTo(State.Type.KILLING);
        assertThat(result.get().getExecution().findTaskRunByTaskRunId("taskrun-1").getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(result.get().getExecution().getLabels()).contains(new Label(Label.KILL_SWITCH, "killed"));
    }

    @Test
    void shouldNotActAgainWhenTheKillKillSwitchedParentIsAlreadyKilling() throws Exception {
        var parent = runningParentExecution();
        executionRepository.save(parent.withState(State.Type.KILLING));
        when(killSwitchService.evaluate(any(TaskRun.class))).thenReturn(EvaluationType.KILL);

        Optional<ExecutorContext> result = subflowExecutionResultMessageHandler.handle(subflowResult(parent));

        assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenParentTaskRunKillSwitched() {
        // Given — child passes but parent task run is kill-switched
        var parentTaskRun = TaskRun.builder()
            .id("taskrun-1").executionId("parent-exec-1").taskId("task-1")
            .state(new State().withState(State.Type.RUNNING)).build();
        var message = SubflowExecutionResult.builder()
            .executionId("child-exec-1").parentTaskRun(parentTaskRun).build();
        when(killSwitchService.evaluate(any(TaskRun.class))).thenReturn(EvaluationType.IGNORE);

        // When
        Optional<ExecutorContext> result = subflowExecutionResultMessageHandler.handle(message);

        // Then
        assertThat(result).isEmpty();
    }

    private Execution runningParentExecution() {
        var flow = flowRepository.create(GenericFlow.of(Fixtures.flow()));
        var parent = Execution.newExecution(flow, Collections.emptyList()).withState(State.Type.RUNNING);
        parent = parent.withTaskRunList(List.of(subflowTaskRun(parent, State.Type.RUNNING)));
        executionRepository.save(parent);
        return parent;
    }

    private SubflowExecutionResult subflowResult(Execution parent) {
        return SubflowExecutionResult.builder()
            .executionId("child-exec-1").state(State.Type.SUCCESS).parentTaskRun(subflowTaskRun(parent, State.Type.SUCCESS)).build();
    }

    private TaskRun subflowTaskRun(Execution parent, State.Type state) {
        return TaskRun.builder()
            .id("taskrun-1").executionId(parent.getId()).flowId(parent.getFlowId()).namespace(parent.getNamespace()).taskId("task-1")
            .state(new State().withState(state)).build();
    }
}
