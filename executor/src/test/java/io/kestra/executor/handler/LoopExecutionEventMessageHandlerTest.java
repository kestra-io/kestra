package io.kestra.executor.handler;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import io.kestra.core.exceptions.InternalException;
import io.kestra.core.killswitch.EvaluationType;
import io.kestra.core.killswitch.KillSwitchService;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.LoopExecutionEvent;
import io.kestra.core.models.executions.LoopRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.KVMetadataStateStore;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.InternalKVStore;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.executor.ExecutorContext;
import io.kestra.plugin.core.execution.Fail;
import io.kestra.plugin.core.flow.Loop;
import io.kestra.plugin.core.log.Log;

import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@MicronautTest
class LoopExecutionEventMessageHandlerTest {
    @Inject
    private LoopExecutionEventMessageHandler handler;

    @Inject
    private ExecutionRepositoryInterface executionRepository;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private TaskOutputService taskOutputService;

    @Inject
    KillSwitchService killSwitchService;

    @Inject
    private DispatchQueueInterface<LogEntry> logQueue;

    @Inject
    private KVMetadataStateStore kvMetadataStateStore;

    @Inject
    private StorageInterface storageInterface;

    @MockBean(KillSwitchService.class)
    KillSwitchService killSwitchService() {
        return mock(KillSwitchService.class);
    }

    @BeforeEach
    void setUp() {
        when(killSwitchService.evaluate(anyString())).thenReturn(EvaluationType.PASS);
    }

    @Test
    void shouldReturnEmptyForNonExistingExecution() {
        // Given
        var execution = Execution.newExecution(loopFlow(), Collections.emptyList());
        var loopRun = new LoopRun(execution, "loop", "taskrun", 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "nonExistingExecution", State.Type.SUCCESS, null, null, null);

        // When
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isEmpty();
    }

    @Test
    void shouldIgnoreTheIterationOfALoopTaskRunTheExecutionNoLongerHolds() {
        // Given: the Loop task run was removed, as a WorkingDirectory holding it runs again
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        executionRepository.save(execution);

        // When
        var loopRun = new LoopRun(execution, "loop", IdUtils.create(), 0, null, "a", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, IdUtils.create(), State.Type.KILLED, null, null, null));

        // Then
        assertThat(maybeExecutor).isEmpty();
    }

    @Test
    void shouldTerminateLoopWithSuccessOnLastIteration() throws InternalException {
        // Given
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        // terminatedIteration + 1 = 3 == iterationCount = 3 → terminates with SUCCESS
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 2)
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 2, null, "c", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.SUCCESS, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 3));
    }

    @Test
    void shouldTerminateLoopImmediatelyWhenTransmitFailedIsEnabled() throws InternalException {
        // Given — transmitFailed defaults to true in Loop
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        // When — one iteration fails, loop should terminate immediately
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-execution-id", State.Type.FAILED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        // the failed iteration is still recorded in the per-state count
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1));

        // check that a log was created for the parent execution
        List<LogEntry> matchingLog = TestsUtils.awaitLogs(logs, 1);
        LogEntry errorLog = matchingLog.getFirst();
        assertThat(errorLog.getLevel()).isEqualTo(Level.ERROR);
        assertThat(errorLog.getExecutionId()).isEqualTo(execution.getId());
        assertThat(errorLog.getTaskRunId()).isEqualTo(loopTaskRunId);
        assertThat(errorLog.getMessage()).contains("sub-execution-id").contains("FAILED");
    }

    @Test
    void shouldEmitNextIterationWhenMoreIterationsRemain() throws InternalException {
        // Given
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        // terminatedIteration + 1 = 1 < iterationCount = 3 → emit next, handler returns null
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.SUCCESS, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — handler emits next loop execution and returns empty (null from inner lambda)
        assertThat(maybeExecutor).isEmpty();
    }

    @Test
    void shouldTerminateLoopInKilledWhenAnIterationIsKilled() throws InternalException {
        // Given
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-execution-id", State.Type.KILLED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    @Test
    void shouldIgnoreIterationEventWhenLoopIsAlreadyKilled() throws InternalException {
        // Given
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution).withState(State.Type.KILLED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-execution-id", State.Type.KILLED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isEmpty();
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("KILLED", 1))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 0);
    }

    @Test
    void shouldNotStartNextIterationWhenExecutionIsKilling() throws InternalException {
        // Given
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList()).withState(State.Type.KILLING);
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-execution-id", State.Type.SUCCESS, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then
        assertThat(maybeExecutor).isEmpty();
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 0);
    }

    @Test
    void shouldAccumulateTerminatedIterationsPerStateWhenTransmitFailedIsDisabled() throws InternalException {
        // Given — transmitFailed disabled: a failing iteration is counted per-state instead of
        // immediately terminating the loop
        var flow = flowRepository.create(GenericFlow.of(loopFlow(false)));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        // one iteration already succeeded
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1)
            )
        );

        // When — the second iteration fails
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 1, null, "b", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.FAILED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — the loop keeps running (emits the last iteration) and records both terminal states
        assertThat(maybeExecutor).isEmpty();
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1, "FAILED", 1));
    }

    @Test
    void shouldReturnEmptyWhenSubExecutionKillSwitched() {
        // Given — sub execution is kill-switched
        var execution = Execution.newExecution(loopFlow(), Collections.emptyList());
        var loopRun = new LoopRun(execution, "loop", "taskrun", 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-exec-1", State.Type.SUCCESS, null, null, null);
        when(killSwitchService.evaluate("sub-exec-1")).thenReturn(EvaluationType.IGNORE);

        // When
        Optional<ExecutorContext> result = handler.handle(message);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldReturnEmptyWhenParentExecutionKillSwitched() {
        // Given — sub execution passes but parent is kill-switched
        var execution = Execution.newExecution(loopFlow(), Collections.emptyList());
        var loopRun = new LoopRun(execution, "loop", "taskrun", 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, "sub-exec-1", State.Type.SUCCESS, null, null, null);
        when(killSwitchService.evaluate(execution.getId())).thenReturn(EvaluationType.IGNORE);

        // When
        Optional<ExecutorContext> result = handler.handle(message);

        // Then
        assertThat(result).isEmpty();
    }

    @Test
    void shouldFailOnlyThisExecutionWhenLoopValuesShrinkBetweenIterations() throws InternalException, IOException {
        // Given — a loop whose 'values' is re-resolved from a KV that a child task can mutate;
        // it initially resolves to 3 elements (matching the saved iterationCount), then a
        // concurrent/child change shrinks it to 1 element before the next iteration is picked.
        String tenant = TestsUtils.randomTenant(this.getClass().getSimpleName());
        String namespace = "namespace";
        KVStore kv = new InternalKVStore(tenant, namespace, storageInterface, kvMetadataStateStore);
        kv.put("items", new KVValueAndMetadata(null, List.of("a", "b", "c")));

        var flow = flowRepository.create(GenericFlow.of(loopFlowWithKvValues(tenant, namespace)));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        // terminatedIteration + 1 = 1 < iterationCount = 3 → the handler will try to start iteration 1
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // The source shrinks before the handler re-resolves 'values' for the next iteration
        kv.put("items", new KVValueAndMetadata(null, List.of("a")));

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.SUCCESS, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — fails only this execution, does not throw and crash the whole instance
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldFailExecutionWhenRestartedMessageArrivesButExecutionIsNotPaused() throws InternalException {
        // Given — a running (not paused) execution receives a RESTARTED loop event
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.RESTARTED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — the execution is failed instead of being resumed
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(taskRun.lastAttempt().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldFailExecutionWhenBreakWhenCannotBeEvaluated() throws InternalException {
        // Given — breakWhen is a Pebble expression that fails to evaluate (unknown function)
        var logTask = Log.builder().id("log").type(Log.class.getName()).message("Hello").build();
        var flow = flowRepository.create(GenericFlow.of(loopFlowWithBreakWhen(logTask, true, "{{ unknownFunction(item.value) }}")));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        // terminatedIteration + 1 = 1 < iterationCount = 3 → the handler evaluates breakWhen before emitting the next iteration
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.SUCCESS, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — fails only this execution, does not throw and crash the whole instance
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldTerminateLoopWithSuccessWhenBreakWhenTriggersOnFailedIteration() throws InternalException {
        // Given — transmitFailed disabled, breakWhen stops the loop as soon as an iteration fails
        var failTask = Fail.builder().id("fail").type(Fail.class.getName()).build();
        var flow = flowRepository.create(GenericFlow.of(loopFlowWithBreakWhen(failTask, false, "{{ iteration.state == 'FAILED' }}")));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When — the first iteration fails
        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var message = new LoopExecutionEvent(loopRun, execution.getId(), State.Type.FAILED, null, null, null);
        var maybeExecutor = handler.handle(message);

        // Then — the loop ends in SUCCESS: 1 sub-execution ran (and failed), the 2 remaining iterations are skipped
        assertThat(maybeExecutor).isPresent();
        var taskRun = maybeExecutor.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1, "SKIPPED", 2));
    }

    @Test
    void shouldWaitForRunningIterationsWhenBreakWhenTriggers() throws InternalException {
        // Given: 3 iterations, 2 running concurrently, breakWhen triggers on the first one
        var logTask = Log.builder().id("log").type(Log.class.getName()).message("Hello").build();
        var flow = flowRepository.create(GenericFlow.of(loopFlowWithBreakWhen(logTask, true, "{{ item.index == 0 }}")));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 2,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap()
            )
        );

        // When: the first iteration succeeds and triggers the break while the second one is still running
        var firstRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var firstResult = handler.handle(new LoopExecutionEvent(firstRun, "sub-execution-0", State.Type.SUCCESS, null, null, null));

        // Then: the loop is not terminated and the never-started iteration is skipped
        assertThat(firstResult).isEmpty();
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 1)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1, "SKIPPED", 1));

        // When: the running iteration fails
        var secondRun = new LoopRun(execution, "loop", loopTaskRunId, 1, null, "b", null, false);
        var secondResult = handler.handle(new LoopExecutionEvent(secondRun, "sub-execution-1", State.Type.FAILED, null, null, null));

        // Then: the loop ends once, in FAILED, without evaluating breakWhen again
        assertThat(secondResult).isPresent();
        var taskRun = secondResult.get().getExecution().findTaskRunByTaskRunId(loopTaskRunId);
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1, "SKIPPED", 1, "FAILED", 1));
    }

    @Test
    void shouldKeepLoopFailedWhenAnIterationEndsAfterTheFailure() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution, State.Type.FAILED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1, "SUCCESS", 1)
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 2, null, "c", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-2", State.Type.SUCCESS, null, null, null));

        assertThat(maybeExecutor).isEmpty();
        assertThat(
            executionRepository.findById(execution.getTenantId(), execution.getId()).orElseThrow()
                .findTaskRunByTaskRunId(loopTaskRunId).getState().getCurrent()
        ).isEqualTo(State.Type.FAILED);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 0)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1, "SUCCESS", 2));
    }

    @Test
    void shouldNotStartAnotherIterationWhenTheLoopAlreadyFailed() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution, State.Type.FAILED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1)
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 1, null, "b", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-1", State.Type.SUCCESS, null, null, null));

        assertThat(maybeExecutor).isEmpty();
        assertThat(
            executionRepository.findById(execution.getTenantId(), execution.getId()).orElseThrow()
                .findTaskRunByTaskRunId(loopTaskRunId).getState().getCurrent()
        ).isEqualTo(State.Type.FAILED);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 0)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1, "SUCCESS", 1));
    }

    @Test
    void shouldLogEveryFailedIterationWhenTheLoopAlreadyFailed() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution, State.Type.FAILED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1, "SUCCESS", 1)
            )
        );
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 2, null, "c", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-2", State.Type.FAILED, null, null, null));

        assertThat(maybeExecutor).isEmpty();
        assertThat(
            executionRepository.findById(execution.getTenantId(), execution.getId()).orElseThrow()
                .findTaskRunByTaskRunId(loopTaskRunId).getState().getCurrent()
        ).isEqualTo(State.Type.FAILED);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 2, "SUCCESS", 1));
        assertThat(TestsUtils.awaitLogs(logs, 1).getFirst().getMessage()).contains("sub-execution-2").contains("FAILED");
    }

    @Test
    void shouldCountAnIterationOnceWhenItsTerminalEventIsDeliveredTwice() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 3,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap(),
                Loop.IN_FLIGHT_ITERATIONS_OUTPUT, List.of(List.of(0, 2))
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var event = new LoopExecutionEvent(loopRun, "sub-execution-0", State.Type.SUCCESS, null, null, null);
        handler.handle(event);
        handler.handle(event);

        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 2)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1))
            .containsEntry(Loop.IN_FLIGHT_ITERATIONS_OUTPUT, List.of(List.of(1, 2)));
    }

    @Test
    void shouldNotEndTheLoopWhenAnIterationThatAlreadyEndedReportsAgain() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 2),
                Loop.IN_FLIGHT_ITERATIONS_OUTPUT, List.of(List.of(2, 2))
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-0", State.Type.SUCCESS, null, null, null));

        assertThat(maybeExecutor).isEmpty();
        assertThat(
            executionRepository.findById(execution.getTenantId(), execution.getId()).orElseThrow()
                .findTaskRunByTaskRunId(loopTaskRunId).getState().getCurrent()
        ).isEqualTo(State.Type.RUNNING);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 1)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 2));
    }

    @Test
    void shouldTrackTheNextIterationAsInFlightWhenItStarts() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 1,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Collections.emptyMap(),
                Loop.IN_FLIGHT_ITERATIONS_OUTPUT, List.of(List.of(0, 0))
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-0", State.Type.SUCCESS, null, null, null));

        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 1)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 1))
            .containsEntry(Loop.IN_FLIGHT_ITERATIONS_OUTPUT, List.of(List.of(1, 1)));
    }

    @Test
    void shouldReplaceTheCountedStateWhenAnIterationRunsAgainAfterTheLoopEnded() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution, State.Type.FAILED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 3,
                Loop.RUNNING_ITERATIONS_OUTPUT, 0,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 2, "FAILED", 1),
                Loop.IN_FLIGHT_ITERATIONS_OUTPUT, Collections.emptyList()
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 1, null, "b", null, false);
        var maybeExecutor = handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-1", State.Type.SUCCESS, null, null, State.Type.FAILED));

        assertThat(maybeExecutor).isEmpty();
        assertThat(
            executionRepository.findById(execution.getTenantId(), execution.getId()).orElseThrow()
                .findTaskRunByTaskRunId(loopTaskRunId).getState().getCurrent()
        ).isEqualTo(State.Type.FAILED);
        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.RUNNING_ITERATIONS_OUTPUT, 0)
            .containsEntry(Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("SUCCESS", 3));
    }

    @Test
    void shouldReplaceTheOutputsOfAnIterationThatRunsAgain() throws InternalException {
        var flow = flowRepository.create(GenericFlow.of(loopFlow()));
        var execution = Execution.newExecution(flow, Collections.emptyList());
        String loopTaskRunId = IdUtils.create();
        var loopTaskRun = loopTaskRun(loopTaskRunId, execution, State.Type.FAILED);
        executionRepository.save(execution.withTaskRunList(List.of(loopTaskRun)));
        taskOutputService.saveOutputs(
            loopTaskRun, Map.of(
                Loop.ITERATION_COUNT_OUTPUT, 1,
                Loop.RUNNING_ITERATIONS_OUTPUT, 0,
                Loop.TERMINATED_ITERATIONS_OUTPUT, Map.of("FAILED", 1),
                Loop.IN_FLIGHT_ITERATIONS_OUTPUT, Collections.emptyList(),
                Loop.OUTPUTS_OUTPUT, List.of(Map.of("item", Map.of("value", "a", "iteration", 0), "outputs", Map.of("result", "old")))
            )
        );

        var loopRun = new LoopRun(execution, "loop", loopTaskRunId, 0, null, "a", null, false);
        handler.handle(new LoopExecutionEvent(loopRun, "sub-execution-0", State.Type.SUCCESS, Map.of("result", "new"), null, State.Type.FAILED));

        assertThat(taskOutputService.getOutputs(loopTaskRun))
            .containsEntry(Loop.OUTPUTS_OUTPUT, List.of(Map.of("item", Map.of("value", "a", "iteration", 0), "outputs", Map.of("result", "new"))));
    }

    private Flow loopFlow() {
        return loopFlow(true);
    }

    private Flow loopFlowWithKvValues(String tenant, String namespace) {
        var logTask = Log.builder().id("log").type(Log.class.getName()).message("Hello").build();
        var loopTask = Loop.builder()
            .id("loop")
            .type(Loop.class.getName())
            .values("{{ kv('items') }}")
            .tasks(List.of(logTask))
            .transmitFailed(true)
            .build();
        return Flow.builder()
            .tenantId(tenant)
            .namespace(namespace)
            .id(IdUtils.create())
            .tasks(List.of(loopTask))
            .build();
    }

    private Flow loopFlowWithBreakWhen(Task task, boolean transmitFailed, String breakWhen) {
        var loopTask = Loop.builder()
            .id("loop")
            .type(Loop.class.getName())
            .values(List.of("a", "b", "c"))
            .tasks(List.of(task))
            .transmitFailed(transmitFailed)
            .breakWhen(Property.ofExpression(breakWhen))
            .build();
        return Flow.builder()
            .tenantId(TestsUtils.randomTenant(this.getClass().getSimpleName()))
            .namespace("namespace")
            .id(IdUtils.create())
            .tasks(List.of(loopTask))
            .build();
    }

    private Flow loopFlow(boolean transmitFailed) {
        var logTask = Log.builder().id("log").type(Log.class.getName()).message("Hello").build();
        var loopTask = Loop.builder()
            .id("loop")
            .type(Loop.class.getName())
            .values(List.of("a", "b", "c"))
            .tasks(List.of(logTask))
            .transmitFailed(transmitFailed)
            .build();
        return Flow.builder()
            .tenantId(TestsUtils.randomTenant(this.getClass().getSimpleName()))
            .namespace("namespace")
            .id(IdUtils.create())
            .tasks(List.of(loopTask))
            .build();
    }

    private TaskRun loopTaskRun(String id, Execution execution) {
        return loopTaskRun(id, execution, State.Type.RUNNING);
    }

    private TaskRun loopTaskRun(String id, Execution execution, State.Type state) {
        return TaskRun.builder()
            .id(id)
            .tenantId(execution.getTenantId())
            .executionId(execution.getId())
            .namespace(execution.getNamespace())
            .flowId(execution.getFlowId())
            .taskId("loop")
            .state(new State().withState(state))
            .attempts(
                List.of(
                    TaskRunAttempt.builder()
                        .state(new State().withState(state))
                        .build()
                )
            )
            .build();
    }
}
