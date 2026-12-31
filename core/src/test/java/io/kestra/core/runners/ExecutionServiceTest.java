package io.kestra.core.runners;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.checkpoint.Checkpoint;
import io.kestra.core.debug.Breakpoint;
import io.kestra.core.events.CrudEvent;
import io.kestra.core.events.ExecutionResumedEvent;
import io.kestra.core.executor.command.Create;
import io.kestra.core.junit.annotations.ExecuteFlow;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionId;
import io.kestra.core.models.executions.ExecutionOutput;
import io.kestra.core.models.executions.ExecutionTrigger;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.input.IntInput;
import io.kestra.core.queues.QueueException;
import io.kestra.core.repositories.CheckpointRepositoryInterface;
import io.kestra.core.repositories.ExecutionOutputRepositoryInterface;
import io.kestra.core.repositories.ExecutionRepositoryInterface;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.repositories.TaskOutputRepositoryInterface;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.serializers.YamlParser;
import io.kestra.core.services.ExecutionService;
import io.kestra.core.services.FlowService;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.core.flow.PausableTask;
import io.kestra.plugin.core.flow.Pause;

import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.data.model.Pageable;
import io.micronaut.http.MediaType;
import io.micronaut.http.multipart.CompletedAttribute;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.multipart.FormFieldMetadata;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Slf4j
@KestraTest(startRunner = true)
class ExecutionServiceTest {

    public static final String TENANT_1 = "tenant1";
    public static final String TENANT_2 = "tenant2";
    public static final String TENANT_3 = "tenant3";

    @Inject
    ExecutionService executionService;

    @Inject
    FlowRepositoryInterface flowRepository;

    @Inject
    FlowService flowService;

    @Inject
    TaskOutputService taskOutputService;

    @Inject
    TaskOutputRepositoryInterface taskOutputRepository;

    @Inject
    ExecutionOutputRepositoryInterface executionOutputRepository;

    @Inject
    CheckpointRepositoryInterface checkpointRepository;

    @Inject
    SearchableDataRepositoryInterface searchableDataRepository;

    @Inject
    KVStoreService kvStoreService;

    @Inject
    ExecutionRepositoryInterface executionRepository;

    @Inject
    LogDataStoreInterface logRepository;

    @Inject
    TestRunnerUtils runnerUtils;

    @BeforeEach
    void resetResumeEvents() {
        ResumeEventListener.reset();
    }

    @Test
    @LoadFlows({ "flows/valids/restart_last_failed.yaml" })
    void restartSimple() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart_last_failed");
        assertThat(execution.getTaskRunList()).hasSize(3);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.restart(execution, flow, null);

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(3);
        assertThat(restart.getTaskRunList().get(2).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList().get(2).getState().getHistories()).hasSize(5);
        assertThat(restart.getId()).isEqualTo(execution.getId());
        assertThat(restart.getTaskRunList().get(2).getId()).isEqualTo(execution.getTaskRunList().get(2).getId());
        assertThat(restart.getLabels()).contains(new Label(Label.RESTARTED, "true"));
    }

    @Test
    @LoadFlows(value = { "flows/valids/restart_last_failed.yaml" }, tenantId = TENANT_1)
    void restartSimpleRevision() throws Exception {
        Execution execution = runnerUtils.runOne(TENANT_1, "io.kestra.tests", "restart_last_failed");
        assertThat(execution.getTaskRunList()).hasSize(3);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        String updatedSource = """
            id: restart_last_failed
            namespace: io.kestra.tests

            tasks:
            - id: a
              type: io.kestra.plugin.core.debug.Return
              format: replace
            - id: b
              type: io.kestra.plugin.core.log.Log
              message: "{{ task.id }}"
            - id: c
              type: io.kestra.plugin.core.log.Log
              message: "{{taskrun.attemptsCount == 1 ? 'ok' : ko}}"
            - id: d
              type: io.kestra.plugin.core.log.Log
              message: "{{ task.id }}\"""";
        Flow flow = YamlParser.parse(updatedSource, Flow.class);
        flowRepository.update(
            GenericFlow.of(flow),
            flow
        );

        Execution restart = executionService.restart(execution, flow, 2);

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(3);
        assertThat(restart.getTaskRunList().get(2).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList().get(2).getState().getHistories()).hasSize(5);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getTaskRunList().get(2).getId()).isNotEqualTo(execution.getTaskRunList().get(2).getId());
        assertThat(restart.getLabels()).contains(new Label(Label.RESTARTED, "true"));

        assertThat(taskOutputService.getOutputs(restart.getTaskRunList().get(0))).containsEntry("values", Map.of("value", "kept"));
    }

    @Test
    @LoadFlows({ "flows/valids/replay-loop.yaml" })
    void restartLoop() throws Exception {
        // Given: with the Loop task, parent has only 1_each; loop sub-executions have the child task runs
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-loop", null, (f, e) -> ImmutableMap.of("failed", "FIRST"));
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getTaskRunList()).hasSize(1); // only 1_each in parent; 2_end never reached

        // When
        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.restart(execution, flow, null);

        // Then: 1_each (a Loop task) is marked RESTARTED so the executor re-initialises its sub-executions
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(1);
        assertThat(restart.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getLabels()).contains(new Label(Label.RESTARTED, "true"));
        var subExecutions = executionRepository.findLoopSubExecutions(restart.getTenantId(), restart.getId(), null);
        assertThat(subExecutions).hasSize(3);
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-multiple-failures.yaml" })
    void shouldRestartEveryFailedLoopIteration() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("loop_fix", new KVValueAndMetadata(null, "no"));
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-loop-multiple-failures");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(
            () -> assertThat(executionRepository.findLoopSubExecutions(MAIN_TENANT, execution.getId(), null))
                .hasSize(3)
                .allSatisfy(sub -> assertThat(sub.getState().getCurrent()).isEqualTo(State.Type.FAILED))
        );
        kvStore.put("loop_fix", new KVValueAndMetadata(null, "yes"));

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.restart(execution, flow, null);
        Execution restarted = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(execution.getId()) && e.getMetadata().getAttemptNumber() == restart.getMetadata().getAttemptNumber() && e.getState().isTerminated(),
            restart,
            Duration.ofSeconds(30)
        );

        assertThat(restarted.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionRepository.findLoopSubExecutions(MAIN_TENANT, execution.getId(), null))
            .hasSize(3)
            .allSatisfy(sub -> assertThat(sub.getState().getCurrent()).isEqualTo(State.Type.SUCCESS));
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-values-failure.yaml" })
    void shouldRunLoopAgainWhenRestartedBeforeItStartedAnyIteration() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        String valuesKey = "loop_values_" + IdUtils.create();
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-loop-values-failure", null, (f, e) -> ImmutableMap.of("key", valuesKey));
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(executionRepository.findLoopSubExecutions(MAIN_TENANT, execution.getId(), null)).isEmpty();
        kvStore.put(valuesKey, new KVValueAndMetadata(null, "[\"a\", \"b\"]"));

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.restart(execution, flow, null);
        Execution restarted = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(execution.getId()) && e.getMetadata().getAttemptNumber() == restart.getMetadata().getAttemptNumber() && e.getState().isTerminated(),
            restart,
            Duration.ofSeconds(30)
        );

        assertThat(restarted.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionRepository.findLoopSubExecutions(MAIN_TENANT, execution.getId(), null))
            .hasSize(2)
            .allSatisfy(sub -> assertThat(sub.getState().getCurrent()).isEqualTo(State.Type.SUCCESS));
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-multiple-failures.yaml" })
    void shouldRunLoopAgainWhenReplayedFromTheLoopTask() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("loop_fix", new KVValueAndMetadata(null, "no"));
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-loop-multiple-failures");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        kvStore.put("loop_fix", new KVValueAndMetadata(null, "yes"));

        Flow flow = flowRepository.findByExecution(execution);
        String loopTaskRunId = execution.findTaskRunByTaskIdAndValue("loop", List.of()).getId();
        Execution replay = executionService.replay(execution, flow, loopTaskRunId, null, Optional.empty());
        Execution replayed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );

        assertThat(replayed.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(executionRepository.findLoopSubExecutions(MAIN_TENANT, replay.getId(), null))
            .hasSize(3)
            .allSatisfy(sub -> assertThat(sub.getState().getCurrent()).isEqualTo(State.Type.SUCCESS));
    }

    @Test
    @LoadFlows({ "flows/valids/working-directory.yaml" })
    void restartDynamic() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "working-directory", null, (f, e) -> ImmutableMap.of("failed", "true"));
        assertThat(execution.getTaskRunList()).hasSize(5);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.restart(execution, flow, null);
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);

        // the whole WorkingDirectory runs again, its internal open and close tasks included
        assertThat(restart.getTaskRunList()).extracting(TaskRun::getTaskId).containsExactly("worker");
        assertThat(restart.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList().getFirst().getState().getHistories()).hasSize(4);
        assertThat(restart.getLabels()).contains(new Label(Label.RESTARTED, "true"));
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-failed-child.yaml" })
    void shouldKeepTheDecisionOfAnApprovalWhenRestartingItsFailedChild() throws Exception {
        Execution execution = reviewApproval("restart-approval-failed-child", PausableTask.Decision.Type.APPROVED);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Execution restart = executionService.restart(execution, flowRepository.findByExecution(execution), null);

        TaskRun approval = restart.findTaskRunsByTaskId("approval").getFirst();
        assertThat(approval.getId()).isEqualTo(execution.findTaskRunsByTaskId("approval").getFirst().getId());
        assertThat(taskOutputService.getOutputs(approval)).containsEntry("decision", "APPROVED");
        assertThat(restart.findTaskRunsByTaskId("on_approve").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval.yaml" })
    void shouldAskForANewDecisionWhenReplayingFromAnApprovedApproval() throws Exception {
        Execution execution = reviewApproval("restart-approval", PausableTask.Decision.Type.APPROVED);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Execution replay = executionService.replay(
            execution, flowRepository.findByExecution(execution), execution.findTaskRunsByTaskId("approval").getFirst().getId(), null, Optional.empty()
        );
        Execution paused = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(replay.getId()) && e.getState().isPaused(), replay, Duration.ofSeconds(30));

        assertThat(taskOutputService.getOutputs(paused.findTaskRunsByTaskId("approval").getFirst()).get("decision")).isNull();
        assertThat(paused.findTaskRunsByTaskId("after")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "restart-approval", "replay-approval-cancelled" })
    @LoadFlows({ "flows/valids/restart-approval.yaml", "flows/valids/replay-approval-cancelled.yaml" })
    void shouldStartADeniedApprovalOverWhenReplayingFromItsChild(String flowId) throws Exception {
        Execution execution = reviewApproval(flowId, PausableTask.Decision.Type.DENIED);

        Execution replay = executionService.replay(
            execution, flowRepository.findByExecution(execution), execution.findTaskRunsByTaskId("on_wait").getFirst().getId(), null, Optional.empty()
        );

        assertThat(replay.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-until-max-iterations.yaml" })
    void shouldStartALoopUntilThatReachedItsMaximumOverWhenReplayingFromItsBody() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-loop-until-max-iterations");

        Execution replay = executionService.replay(
            execution, flowRepository.findByExecution(execution), execution.findTaskRunsByTaskId("body").getFirst().getId(), null, Optional.empty()
        );

        assertThat(replay.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-failed-child.yaml" })
    void shouldKeepAnApprovalKilledAfterItsDecisionWhenReplayingFromItsKilledChild() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "restart-approval-failed-child").orElseThrow();
        TaskRun approval = TaskRun.builder().id("approval").taskId("approval").state(new State()).build().run().withStateAndAttempt(State.Type.KILLED);
        TaskRun onApprove = TaskRun.builder().id("on_approve").taskId("on_approve").parentTaskRunId("approval").state(new State()).build().run().withStateAndAttempt(State.Type.KILLED);
        Execution execution = Execution.newExecution(flow, Collections.emptyList()).withTaskRunList(List.of(approval, onApprove)).withState(State.Type.KILLED);

        Execution replay = executionService.replay(execution, flow, "on_approve", null, Optional.empty());

        assertThat(replay.getTaskRunList()).extracting(TaskRun::getTaskId).containsExactly("approval", "on_approve");
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-until-max-iterations.yaml" })
    void shouldKeepALoopUntilKilledBetweenTwoIterationsWhenReplayingFromItsBody() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "restart-loop-until-max-iterations").orElseThrow();
        TaskRun loop = TaskRun.builder().id("loop").taskId("loop").state(new State()).build().run().withStateAndAttempt(State.Type.KILLED);
        TaskRun allowFailure = TaskRun.builder().id("allow_failure").taskId("allow_failure").parentTaskRunId("loop").state(new State()).build().run().withStateAndAttempt(State.Type.WARNING);
        Execution execution = Execution.newExecution(flow, Collections.emptyList()).withTaskRunList(List.of(loop, allowFailure)).withState(State.Type.KILLED);

        Execution replay = executionService.replay(execution, flow, "allow_failure", null, Optional.empty());

        assertThat(replay.getTaskRunList()).extracting(TaskRun::getTaskId).containsExactly("loop", "allow_failure");
    }

    @Test
    @LoadFlows({ "flows/valids/replay-pause-expired-errors.yaml" })
    void shouldRunOnlyTheErrorsTaskOfAnExpiredPauseWhenReplayingFromIt() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-pause-expired-errors");

        Execution replay = executionService.replay(
            execution, flowRepository.findByExecution(execution), execution.findTaskRunsByTaskId("on_error").getFirst().getId(), null, Optional.empty()
        );
        Execution replayed = runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(), replay, Duration.ofSeconds(30));

        assertThat(replayed.findTaskRunsByTaskId("pause")).singleElement().satisfies(pause -> assertThat(pause.getAttempts()).hasSize(2));
        assertThat(replayed.findTaskRunsByTaskId("on_error")).singleElement().satisfies(onError -> assertThat(onError.getAttempts()).hasSize(2));
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-parallel.yaml" })
    void shouldRestartAnApprovalWithoutWaitingForItsRunningSibling() throws Exception {
        Execution execution = reviewApproval("restart-approval-parallel", PausableTask.Decision.Type.DENIED);
        assertThat(execution.getTaskRunList()).allSatisfy(taskRun -> assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.FAILED));

        Execution restart = executionService.restart(execution, flowRepository.findByExecution(execution), null);
        Execution paused = runnerUtils.restartExecution(
            e -> e.getId().equals(execution.getId()) && e.findTaskRunsByTaskId("approval").stream().anyMatch(taskRun -> taskRun.getState().isPaused()), restart
        );

        assertThat(paused.findTaskRunsByTaskId("slow").getFirst().getState().isTerminated()).isFalse();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-failed-child.yaml" })
    void shouldKeepTheApprovalWhenRestartingAfterTheFailureOfItsParent() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "restart-approval-failed-child").orElseThrow();
        Execution execution = failedByParent(flow, "approval", "on_approve", true);

        Execution restart = executionService.restart(execution, flow, null);

        assertThat(restart.getTaskRunList()).extracting(TaskRun::getId).containsExactly("approval", "on_approve");
    }

    @Test
    @LoadFlows({ "flows/valids/restart-pause-expired.yaml" })
    void shouldStartAWaitingPauseOverWhenRestartingAfterTheFailureOfItsParent() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "restart-pause-expired").orElseThrow();
        Execution execution = failedByParent(flow, "pause", "on_pause", false);

        Execution restart = executionService.restart(execution, flow, null);

        assertThat(restart.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-pause-expired.yaml" })
    void shouldStartAnExpiredPauseOverWhenItsOnPauseFailedToo() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "restart-pause-expired").orElseThrow();
        TaskRun pause = TaskRun.builder().id("pause").taskId("pause").state(new State()).build().run()
            .withStateAndAttempt(State.Type.PAUSED).withStateAndAttempt(State.Type.FAILED);
        TaskRun onPause = TaskRun.builder().id("on_pause").taskId("on_pause").parentTaskRunId("pause").state(new State()).build().run().withStateAndAttempt(State.Type.FAILED);
        Execution execution = Execution.newExecution(flow, Collections.emptyList()).withTaskRunList(List.of(pause, onPause)).withState(State.Type.FAILED);

        Execution restart = executionService.restart(execution, flow, null);

        assertThat(restart.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-loop-until-interrupted.yaml" })
    void shouldKeepTheIterationOfALoopUntilWhenRestartingAfterTheFailureOfItsSibling() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-loop-until-interrupted");
        TaskRun loop = execution.findTaskRunsByTaskId("loop").getFirst();
        assertThat(loop.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Execution restart = executionService.restart(execution, flowRepository.findByExecution(execution), null);

        assertThat(restart.findTaskRunsByTaskId("loop")).extracting(TaskRun::getId).containsExactly(loop.getId());
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-invalid-run-if.yaml" })
    void shouldStartAnApprovalOverWhenItFailedBeforeItRan() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "restart-approval-invalid-run-if");
        assertThat(execution.findTaskRunsByTaskId("approval").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Execution restart = executionService.restart(execution, flowRepository.findByExecution(execution), null);

        assertThat(restart.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/restart-approval-failed-child.yaml" })
    void shouldKeepAnApprovalRestartedTwiceWhenItsParentFailedTheSecondTime() throws Exception {
        Execution execution = reviewApproval("restart-approval-failed-child", PausableTask.Decision.Type.APPROVED);
        Flow flow = flowRepository.findByExecution(execution);
        Execution firstRestart = executionService.restart(execution, flow, null);
        Execution failedAgain = firstRestart
            .withTaskRun(firstRestart.findTaskRunsByTaskId("on_approve").getFirst().withStateAndAttempt(State.Type.SUCCESS))
            .withTaskRun(firstRestart.findTaskRunsByTaskId("approval").getFirst().withState(State.Type.FAILED))
            .withState(State.Type.FAILED);

        Execution secondRestart = executionService.restart(failedAgain, flow, null);

        assertThat(secondRestart.getTaskRunList()).extracting(TaskRun::getId).containsExactlyElementsOf(execution.getTaskRunList().stream().map(TaskRun::getId).toList());
    }

    /** The failure of a parent flowable ends its running flowable children without ending their attempt. */
    private static Execution failedByParent(Flow flow, String taskId, String childTaskId, boolean resumed) {
        TaskRun taskRun = TaskRun.builder().id(taskId).taskId(taskId).state(new State()).build().run().withStateAndAttempt(State.Type.PAUSED);
        if (resumed) {
            taskRun = taskRun.withStateAndAttempt(State.Type.RUNNING);
        }
        taskRun = taskRun.withState(State.Type.FAILED);
        TaskRun child = TaskRun.builder().id(childTaskId).taskId(childTaskId).parentTaskRunId(taskId).state(new State()).build().run().withStateAndAttempt(State.Type.SUCCESS);
        return Execution.newExecution(flow, Collections.emptyList()).withTaskRunList(List.of(taskRun, child)).withState(State.Type.FAILED);
    }

    private Execution reviewApproval(String flowId, PausableTask.Decision.Type decision) throws Exception {
        String executionId = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", flowId).getId();
        // a sibling still running would have its state overwritten by the decided execution
        await().atMost(Duration.ofSeconds(15)).until(() -> executionRepository.findById(MAIN_TENANT, executionId).orElseThrow().getTaskRunList().stream()
            .allMatch(taskRun -> taskRun.getState().isPaused() || taskRun.getState().isTerminated() || "parallel".equals(taskRun.getTaskId())));
        Execution paused = executionRepository.findById(MAIN_TENANT, executionId).orElseThrow();
        Execution decided = executionService.decide(
            paused, flowRepository.findByExecution(paused), paused.findTaskRunsByTaskId("approval").getFirst().getId(), new PausableTask.Decision(decision, null), Map.of()
        );
        return runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(executionId) && e.getState().isTerminated(), decided);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void replayFromBeginning() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "minimal");
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, null, null, Optional.empty());

        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getNamespace()).isEqualTo("io.kestra.tests");
        assertThat(restart.getFlowId()).isEqualTo("minimal");

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.CREATED);
        assertThat(restart.getState().getHistories()).hasSize(1);
        assertThat(restart.getState().getHistories().getFirst().getDate(), not(is(execution.getState().getStartDate())));
        assertThat(restart.getTaskRunList()).hasSize(0);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldThrowWhenOverridingOutputsOnAReplayFromTheBeginning() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "minimal");
        Flow flow = flowRepository.findByExecution(execution);
        Map<String, Map<String, Object>> overrides = Map.of(execution.getTaskRunList().getFirst().getId(), Map.of("value", "overridden"));

        assertThatThrownBy(() -> executionService.replay(execution, flow, null, null, Optional.empty(), false, IdUtils.create(), overrides))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("outputs can only be overridden on a replay from a task run");
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldNotCopyReplayedLabelWhenReplayingAnAlreadyReplayedExecution() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "minimal");
        Execution replayedOnce = execution.withLabels(List.of(new Label(Label.REPLAYED, "true")));

        Execution replay = executionService.replay(replayedOnce, flowRepository.findByExecution(execution), null, null, Optional.empty());

        assertThat(replay.getLabels()).contains(new Label(Label.REPLAY, "true"));
        assertThat(replay.getLabels()).extracting(Label::key).doesNotContain(Label.REPLAYED);
    }

    @Test
    @LoadFlows(value = { "flows/valids/logs.yaml" }, tenantId = TENANT_1)
    void replaySimple() throws Exception {
        Execution execution = runnerUtils.runOne(TENANT_1, "io.kestra.tests", "logs");
        assertThat(execution.getTaskRunList()).hasSize(5);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, execution.getTaskRunList().get(1).getId(), null, Optional.empty());

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(2);
        assertThat(restart.getTaskRunList().get(1).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList().get(1).getState().getHistories()).hasSize(5);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getTaskRunList().get(1).getId()).isNotEqualTo(execution.getTaskRunList().get(1).getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @ExecuteFlow("flows/valids/replay-loop.yaml")
    void replayFlowable(Execution execution) throws Exception {
        // Given: with the Loop task, parent has only 2 task runs (1_each + 2_end); loop iterations are sub-executions
        assertThat(execution.getTaskRunList()).hasSize(2);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        var subExecutions = executionRepository.findLoopSubExecutions(execution.getTenantId(), execution.getId(), null);
        assertThat(subExecutions).hasSize(3);

        // When: replay from the task that comes after the Loop (still in the parent execution)
        String replayFrom = execution.findTaskRunsByTaskId("2_end").getFirst().getId();
        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, replayFrom, null, Optional.empty());

        // Then: new parent execution with 1_each kept (SUCCESS) and 2_end restarted
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList()).hasSize(2);
        assertThat(restart.findTaskRunsByTaskId("2_end").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @LoadFlows({ "flows/valids/parallel-nested.yaml" })
    void replayParallel() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "parallel-nested");
        assertThat(execution.getTaskRunList()).hasSize(11);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, execution.findTaskRunByTaskIdAndValue("1-3-2_par", List.of()).getId(), null, Optional.empty());

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(8);
        assertThat(restart.findTaskRunByTaskIdAndValue("1-3-2_par", List.of()).getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(restart.findTaskRunByTaskIdAndValue("1-3-2_par", List.of()).getState().getHistories()).hasSize(4);

        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getTaskRunList().get(1).getId()).isNotEqualTo(execution.getTaskRunList().get(1).getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @ExecuteFlow(value = "flows/valids/loop-nested.yaml", tenantId = TENANT_2)
    void replayEachSeq(Execution execution) throws Exception {
        // Given: loop-nested has 3 levels of nesting; parent has only loop1 task run
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // Navigate to a level-3 sub-execution to find the item task run
        List<Execution> loop1Subs = executionRepository.findLoopSubExecutions(TENANT_2, execution.getId(), null);
        List<Execution> loop2Subs = executionRepository.findLoopSubExecutions(TENANT_2, loop1Subs.getFirst().getId(), null);
        List<Execution> loop3Subs = executionRepository.findLoopSubExecutions(TENANT_2, loop2Subs.getFirst().getId(), null);
        TaskRun itemTaskRun = loop3Subs.getFirst().findTaskRunsByTaskId("item").getFirst();

        // When: replay from item in the deepest sub-execution
        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, itemTaskRun.getId(), null, Optional.empty());

        // Then: returns a new sub-execution with item restarted; parent and parents are successors and are removed
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList()).hasSize(1);
        assertThat(restart.findTaskRunsByTaskId("item").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @ExecuteFlow(value = "flows/valids/loop-nested.yaml", tenantId = TENANT_1)
    void replayEachSeq2(Execution execution) throws Exception {
        // Given: loop-nested has 3 levels of nesting; parent has only loop1 task run
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // Navigate to a level-3 sub-execution to find the parents task run
        List<Execution> loop1Subs = executionRepository.findLoopSubExecutions(TENANT_1, execution.getId(), null);
        List<Execution> loop2Subs = executionRepository.findLoopSubExecutions(TENANT_1, loop1Subs.getFirst().getId(), null);
        List<Execution> loop3Subs = executionRepository.findLoopSubExecutions(TENANT_1, loop2Subs.getFirst().getId(), null);
        TaskRun parentsTaskRun = loop3Subs.getFirst().findTaskRunsByTaskId("parents").getFirst();

        // When: replay from parents — item and parent are predecessors and should be kept
        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, parentsTaskRun.getId(), null, Optional.empty());

        // Then: returns a new sub-execution with item+parent kept in SUCCESS and parents restarted
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList()).hasSize(3);
        assertThat(restart.findTaskRunsByTaskId("item").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(restart.findTaskRunsByTaskId("parent").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(restart.findTaskRunsByTaskId("parents").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @LoadFlows({ "flows/valids/dynamic-task.yaml" })
    void replayWithADynamicTask() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "dynamic-task");
        assertThat(execution.getTaskRunList()).hasSize(3);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, execution.getTaskRunList().get(2).getId(), null, Optional.empty());

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(3);
        assertThat(restart.getTaskRunList().get(2).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList().get(2).getState().getHistories()).hasSize(5);

        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getTaskRunList().get(1).getId()).isNotEqualTo(execution.getTaskRunList().get(1).getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @LoadFlows({ "flows/valids/loop-serial.yaml" })
    void replayEachPara() throws Exception {
        // Given: parent has only the loop task run; item task runs live in sub-executions
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "loop-serial");
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        List<Execution> subExecutions = executionRepository.findLoopSubExecutions(MAIN_TENANT, execution.getId(), null);
        assertThat(subExecutions).hasSize(3);
        TaskRun itemTaskRun = subExecutions.getFirst().findTaskRunsByTaskId("item").getFirst();

        // When: replay from item task run in a sub-execution
        Flow flow = flowRepository.findByExecution(execution);
        Execution restart = executionService.replay(execution, flow, itemTaskRun.getId(), null, Optional.empty());

        // Then: the returned execution is a new sub-execution with item restarted
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getTaskRunList()).hasSize(1);
        assertThat(restart.findTaskRunsByTaskId("item").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getId()).isNotEqualTo(execution.getId());
        assertThat(restart.getLabels()).contains(new Label(Label.REPLAY, "true"));
    }

    @Test
    @LoadFlows(value = { "flows/valids/replay-revision.yaml" }, tenantId = TENANT_1)
    void replayDifferentRevision() throws Exception {
        Execution execution = runnerUtils.runOne(TENANT_1, "io.kestra.tests", "replay-revision");
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        // update the flow with a new source
        FlowWithSource flow = flowRepository.findByExecutionWithSource(execution);
        String newSource = """
            id: replay-revision
            namespace: io.kestra.tests

            variables:
              greeting: "Hello World"

            tasks:
              - id: print
                type: io.kestra.plugin.core.log.Log
                message: "{{ render(vars.greeting) }}"
            """;
        FlowWithSource updated = flowService.update(GenericFlow.fromYaml(flow.getTenantId(), newSource), flow);

        Execution restart = executionService.replay(execution, updated, null, updated.getRevision(), Optional.empty());

        assertThat(restart.getFlowRevision()).isEqualTo(updated.getRevision());
        assertThat(restart.getVariables()).containsEntry("greeting", "Hello World");
    }

    @Test
    @LoadFlows(value = { "flows/valids/replay-moved-task.yaml" }, tenantId = TENANT_1)
    void shouldThrowWhenReplayingATaskThatMovedInTheRequestedRevision() throws Exception {
        Execution execution = runnerUtils.runOne(TENANT_1, "io.kestra.tests", "replay-moved-task");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        String standaloneTaskRunId = execution.findTaskRunsByTaskId("standalone").getFirst().getId();

        // move "standalone" inside "seq" in the new revision
        FlowWithSource flow = flowRepository.findByExecutionWithSource(execution);
        String newSource = """
            id: replay-moved-task
            namespace: io.kestra.tests

            tasks:
              - id: seq
                type: io.kestra.plugin.core.flow.Sequential
                tasks:
                  - id: standalone
                    type: io.kestra.plugin.core.log.Log
                    message: standalone moved inside seq
                  - id: boom
                    type: io.kestra.plugin.core.execution.Fail
            """;
        FlowWithSource updated = flowService.update(GenericFlow.fromYaml(flow.getTenantId(), newSource), flow);

        assertThatThrownBy(() -> executionService.replay(execution, updated, standaloneTaskRunId, updated.getRevision(), Optional.empty()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("standalone");
    }

    @Test
    @LoadFlows(value = { "flows/valids/loop-serial.yaml" }, tenantId = TENANT_1)
    void markAsEachPara() throws Exception {
        // Given
        Execution execution = runnerUtils.runOne(TENANT_1, "io.kestra.tests", "loop-serial");
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getTaskRunList()).hasSize(1); // only the Loop task run in the parent
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        // child task runs live in loop sub-executions, not in the parent
        List<Execution> subExecutions = executionRepository.findLoopSubExecutions(TENANT_1, execution.getId(), null);
        assertThat(subExecutions).hasSize(3);
        TaskRun itemTaskRun = subExecutions.getFirst().findTaskRunsByTaskId("item").getFirst();

        // When: markAs routes to the sub-execution that owns the task run
        Execution restart = executionService.markAs(execution, flow, itemTaskRun.getId(), State.Type.FAILED);

        // Then: the returned execution is the sub-execution with the task run marked
        assertThat(restart.getId()).isEqualTo(subExecutions.getFirst().getId());
        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getMetadata().getAttemptNumber()).isEqualTo(2);
        assertThat(restart.findTaskRunsByTaskId("item").getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void resumePausedToRunning() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause-test");
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        Execution resume = executionService.resume(execution, flow, State.Type.RUNNING, PausableTask.Resumed.now());

        assertThat(resume.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(resume.getState().getHistories()).hasSize(4);

        assertThrows(
            IllegalArgumentException.class,
            () -> executionService.resume(resume, flow, State.Type.RUNNING, PausableTask.Resumed.now())
        );
    }

    @Test
    @LoadFlows({ "flows/valids/pause-dynamic-resume-inputs.yaml" })
    void shouldRenderResumeDescriptionsAndDefaultsWhenExecutionIsPaused() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(
            MAIN_TENANT, "io.kestra.tests", "pause-dynamic-resume-inputs", null, (unused, _unused) -> Map.of("request", "holiday"), null
        );
        Flow flow = flowRepository.findByExecution(execution);
        Pause pause = (Pause) flow.findTaskByTaskId("pause");

        var values = executionService.validateForResume(execution, flow).block();
        assertThat(values).hasSize(3);
        assertThat(values).allSatisfy(value -> assertThat(value.exceptions()).isNull());
        assertThat(values.getFirst().value()).isEqualTo("approve");
        assertThat(values.getFirst().input().getDescription()).isEqualTo("Review holiday");
        assertThat(values.get(1).value()).isEqualTo(0);
        assertThat(values.get(1).input().getDescription()).isEqualTo("Days remaining");
        assertThat(((IntInput) values.get(1).input()).getMax()).isEqualTo(5);
        assertThat(values.get(2).value()).isEqualTo("Approved by reviewer");
        assertThat(values.get(2).input().getDescription()).isEqualTo("Explain your decision");
        assertThat(pause.getInputs().getFirst().getDescription())
            .isEqualTo("{{ outputs.prepare.values.description }} {{ inputs.request }}");

        var submitted = Flux.<CompletedPart> just(
            CompletedAttribute.create(
                new FormFieldMetadata("decision", null, null),
                ReadBufferFactory.getJdkFactory().adapt("reject".getBytes(StandardCharsets.UTF_8))
            )
        );
        var overridden = executionService.validateForResume(execution, flow, submitted).block();
        assertThat(overridden.getFirst().value()).isEqualTo("reject");
        assertThat(overridden.getFirst().isDefault()).isFalse();
        assertThat(overridden.getFirst().input().getDescription()).isEqualTo("Review holiday");

        var defaults = executionService.readInputs(execution, flow, Flux.empty()).block();
        assertThat(defaults).containsEntry("decision", "approve").containsEntry("count", 0);
    }

    @Test
    @LoadFlows(value = { "flows/valids/pause-test.yaml" }, tenantId = TENANT_1)
    void resumePausedToKilling() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(TENANT_1, "io.kestra.tests", "pause-test");
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        Execution resume = executionService.resume(execution, flow, State.Type.KILLING, null);

        assertThat(resume.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(resume.getState().getHistories()).hasSize(4);
    }

    @Test
    @ExecuteFlow(value = "flows/valids/logs.yaml", tenantId = TENANT_2)
    void deleteExecution(Execution execution) throws IOException, TimeoutException {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        Await.until(() -> logRepository.findByExecutionId(execution.getTenantId(), execution.getId(), Level.TRACE).size() == 5, Duration.ofMillis(10), Duration.ofSeconds(5));

        TaskRun taskRun = execution.getTaskRunList().getFirst();
        taskOutputRepository.save(new TaskOutput(taskRun.getId(), execution.getTenantId(), execution.getId(), "test".getBytes(StandardCharsets.UTF_8), null));
        executionOutputRepository.save(new ExecutionOutput(execution.getId(), execution.getTenantId(), "test".getBytes(StandardCharsets.UTF_8), null));
        checkpointRepository.save(new Checkpoint(execution.getTenantId(), execution.getId(), taskRun.getId(), "offset", "42"));
        searchableDataRepository.save(new SearchableData(execution.getTenantId(), execution.getId(), "output", "value"));

        executionService.delete(execution, true, true, true);

        assertThat(executionRepository.findById(execution.getTenantId(), execution.getId())).isEqualTo(Optional.empty());
        assertThat(logRepository.findByExecutionId(execution.getTenantId(), execution.getId(), Level.INFO)).isEmpty();
        assertThat(taskOutputRepository.findByExecution(execution)).isEmpty();
        assertThat(executionOutputRepository.findById(execution.getTenantId(), execution.getId())).isEmpty();
        assertThat(checkpointRepository.findByTaskRun(execution.getTenantId(), execution.getId(), taskRun.getId())).isEmpty();
        assertThat(searchableDataRepository.findByExecutionId(execution.getTenantId(), execution.getId(), Pageable.UNPAGED)).isEmpty();
    }

    @Test
    @ExecuteFlow(value = "flows/valids/logs.yaml", tenantId = TENANT_3)
    void deleteExecutionKeepLogs(Execution execution) throws IOException, TimeoutException {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        Await.until(() -> logRepository.findByExecutionId(execution.getTenantId(), execution.getId(), Level.TRACE).size() == 5, Duration.ofMillis(10), Duration.ofSeconds(5));

        executionService.delete(execution, false, false, false);

        assertThat(executionRepository.findById(execution.getTenantId(), execution.getId())).isEqualTo(Optional.empty());
        assertThat(logRepository.findByExecutionId(execution.getTenantId(), execution.getId(), Level.INFO)).hasSize(4);
    }

    @Test
    @LoadFlows({ "flows/valids/pause_no_tasks.yaml" })
    void shouldKillPausedExecutions() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause_no_tasks");
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        Execution killed = executionService.kill(execution, flow);

        assertThat(killed.getState().getCurrent()).isEqualTo(State.Type.KILLING);
        assertThat(killed.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(killed.getState().getHistories()).hasSize(5);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldHaveWorkToKillOnlyForRunningSubExecutionWhenCascading() {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution parent = Execution.newExecution(flow, Collections.emptyList()).withState(State.Type.SUCCESS);
        executionRepository.save(parent);
        assertThat(executionService.hasWorkToKill(flow, parent, true)).isFalse();

        Execution child = Execution.newExecution(flow, Collections.emptyList())
            .toBuilder()
            .trigger(ExecutionTrigger.builder().id("subflow").type("subflow").variables(Map.of("executionId", parent.getId())).build())
            .build()
            .withState(State.Type.RUNNING);
        executionRepository.save(child);

        assertThat(executionService.hasWorkToKill(flow, parent, true)).isTrue();
        assertThat(executionService.hasWorkToKill(flow, parent, false)).isFalse();
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldKillExecutionSuspendedAtBreakpoint() {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withBreakpoints(List.of(Breakpoint.of("date")))
            .withTaskRunList(List.of(TaskRun.builder().id("taskrun").state(new State(State.Type.BREAKPOINT)).build()))
            .withState(State.Type.BREAKPOINT);

        Execution killed = executionService.kill(execution, flow);

        assertThat(killed.getState().getCurrent()).isEqualTo(State.Type.KILLING);
        assertThat(killed.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.CREATED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-test.yaml" })
    void shouldNotRestartPausedExecution() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause-test");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        Flow flow = flowRepository.findByExecution(execution);

        // a PAUSED execution must be resumed or killed, restarting it would lose the pause information
        IllegalStateException exception = assertThrows(
            IllegalStateException.class,
            () -> executionService.restart(execution, flow, null)
        );

        assertThat(exception.getMessage()).contains("current state is 'PAUSED'");
    }

    @Test
    @ExecuteFlow("flows/valids/failed-first.yaml")
    void shouldRestartAfterChangeTaskState(Execution execution) throws Exception {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getTaskRunList()).hasSize(1);
        assertThat(execution.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        Execution markedAs = executionService.markAs(execution, flow, execution.getTaskRunList().getFirst().getId(), State.Type.SUCCESS);
        assertThat(markedAs.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
    }

    @Test
    @LoadFlows(value = { "flows/valids/pause_no_tasks.yaml" }, tenantId = TENANT_1)
    void killToState() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(TENANT_1, "io.kestra.tests", "pause_no_tasks");
        Flow flow = flowRepository.findByExecution(execution);

        Execution killed = executionService.kill(execution, flow, Optional.of(State.Type.CANCELLED));

        assertThat(killed.getState().getCurrent()).isEqualTo(State.Type.CANCELLED);
        assertThat(killed.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(killed.findTaskRunsByTaskId("pause").getFirst().getAttempts().getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
        assertThat(killed.getState().getHistories()).hasSize(5);
    }

    @Test
    @LoadFlows({ "flows/valids/change-state-errors.yaml" })
    void changeStateWithErrorBranch() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "change-state-errors");
        Flow flow = flowRepository.findByExecution(execution);

        assertThat(execution.getTaskRunList()).hasSize(3);
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Execution restart = executionService.changeTaskRunState(execution, flow, execution.findTaskRunsByTaskId("make_error").getFirst().getId(), State.Type.SUCCESS);

        assertThat(restart.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restart.getMetadata().getAttemptNumber()).isEqualTo(2);
        assertThat(restart.getState().getHistories()).hasSize(4);
        assertThat(restart.getTaskRunList()).hasSize(2);
        assertThat(restart.findTaskRunsByTaskId("make_error").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-sequential-with-error-handler.yaml" })
    void replaySequentialWithErrorHandler() throws Exception {
        // Given: run the flow — failing-task fails, error-handler runs, sequential fails
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-sequential-with-error-handler");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        // task runs: before, sequential, failing-task, error-handler = 4
        assertThat(execution.getTaskRunList()).hasSize(4);

        String sequentialTaskRunId = execution.findTaskRunByTaskIdAndValue("sequential", List.of()).getId();

        // When: replay from the parent Sequential task
        Flow flow = flowRepository.findByExecution(execution);
        Execution replay = executionService.replay(execution, flow, sequentialTaskRunId, null, Optional.empty());

        // Then: the stale error-handler task run must be removed
        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList()).hasSize(2); // before + sequential only
        assertThat(replay.findTaskRunByTaskIdAndValue("sequential", List.of()).getState().getCurrent())
            .isEqualTo(State.Type.RUNNING);
        assertThat(
            replay.getTaskRunList().stream()
                .noneMatch(tr -> tr.getTaskId().equals("error-handler"))
        ).isTrue();

        // And: the replayed execution should terminate (not hang indefinitely in RUNNING)
        Execution result = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    @LoadFlows({ "flows/valids/loop-pause.yaml" })
    void parentExecutionIsPausedWhenLoopIterationIsPaused() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "loop-pause");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        TaskRun loopTaskRun = execution.getTaskRunList().stream()
            .filter(tr -> tr.getTaskId().equals("each_task")).toList().getFirst();
        assertThat(loopTaskRun.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    @LoadFlows({ "flows/valids/loop-pause-concurrent.yaml" })
    void shouldSucceedWhenEveryPausedLoopIterationIsResumed() throws Exception {
        Execution parent = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "loop-pause-concurrent");
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(
            executionRepository.findLoopSubExecutions(MAIN_TENANT, parent.getId(), "each")
        ).hasSize(2).allMatch(sub -> sub.getState().isPaused()));
        List<Execution> subs = executionRepository.findLoopSubExecutions(MAIN_TENANT, parent.getId(), "each");

        resume(subs.get(0));

        // the second iteration is still paused, so the parent must stay paused
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(
            executionRepository.findLoopSubExecutions(MAIN_TENANT, parent.getId(), "each").stream().filter(sub -> sub.getState().isPaused())
        ).hasSize(1));
        Execution stillPaused = executionRepository.findById(MAIN_TENANT, parent.getId()).orElseThrow();
        assertThat(stillPaused.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
        assertThat(stillPaused.findTaskRunsByTaskId("each").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        resume(subs.get(1));
        Execution result = runnerUtils.awaitExecution(e -> e.getId().equals(parent.getId()) && e.getState().isTerminated(), parent, Duration.ofSeconds(30));

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(result.findTaskRunsByTaskId("last")).hasSize(1);
    }

    private void resume(Execution sub) throws Exception {
        Flow flow = flowRepository.findByExecution(sub);
        Execution resumed = executionService.resume(sub, flow, State.Type.RUNNING, PausableTask.Resumed.now());
        runnerUtils.emitAndAwaitExecution(e -> e.getId().equals(sub.getId()) && e.getState().isTerminated(), resumed);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-parallel-loop-pause.yaml" })
    void parentExecutionIsPausedWhenLoopIterationPausesViaFailingSiblingApproval() throws Exception {
        // approvalB's onWait fails after approvalA is already PAUSED, so the PAUSING -> PAUSED transition comes with no PAUSED result in that pass.
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-parallel-loop-pause");

        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.PAUSED);

        TaskRun loopTaskRun = execution.getTaskRunList().stream()
            .filter(tr -> tr.getTaskId().equals("each_task")).toList().getFirst();
        assertThat(loopTaskRun.getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void shouldResumeFromBreakpoint() throws QueueException {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withBreakpoints(List.of(Breakpoint.of("date")))
            .withTaskRunList(
                List.of(
                    TaskRun.builder()
                        .id("taskrun")
                        .state(new State(State.Type.BREAKPOINT))
                        .build()
                )
            )
            .withState(State.Type.BREAKPOINT);

        Execution resumed = executionService.resumeFromBreakpoint(execution, Optional.empty());

        assertThat(resumed.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(resumed.getTaskRunList().getFirst().getState().getCurrent()).isEqualTo(State.Type.CREATED);
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void resumeFromBreakpointShouldThrowWhenNotSuspended() {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withBreakpoints(List.of(Breakpoint.of("date")))
            .withTaskRunList(
                List.of(
                    TaskRun.builder()
                        .id("taskrun")
                        .state(new State(State.Type.BREAKPOINT))
                        .build()
                )
            )
            .withState(State.Type.CREATED);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> executionService.resumeFromBreakpoint(execution, Optional.empty()));
        assertThat(error.getMessage()).isEqualTo("Execution is not suspended at a breakpoint");
    }

    @Test
    @LoadFlows({ "flows/valids/minimal.yaml" })
    void resumeFromBreakpointShouldThrowWhenNoBreakpoints() {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withTaskRunList(
                List.of(
                    TaskRun.builder()
                        .id("taskrun")
                        .state(new State(State.Type.BREAKPOINT))
                        .build()
                )
            )
            .withState(State.Type.BREAKPOINT);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> executionService.resumeFromBreakpoint(execution, Optional.empty()));
        assertThat(error.getMessage()).isEqualTo("Execution is not suspended at a breakpoint");
    }

    @Test
    @ExecuteFlow("flows/valids/minimal.yaml")
    void changeState(Execution execution) {
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(execution.getTaskRunList()).hasSize(1);

        Execution newExecution = executionService.changeState(execution, State.Type.WARNING);
        assertThat(newExecution.getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void unqueue() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withState(State.Type.QUEUED);

        Execution newExecution = executionService.unqueue(execution, State.Type.RUNNING);
        assertThat(newExecution.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void updateLabels() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withState(State.Type.QUEUED);

        List<Label> labels = execution.getLabels();
        labels.add(new Label("test", "test"));
        Execution newExecution = executionService.updateLabels(execution, labels);
        assertThat(newExecution.getLabels()).contains(new Label("test", "test"));
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void createShouldSetOriginalIdToCreateCommandExecutionId() throws Exception {
        // Given
        FlowWithSource flow = flowRepository.findByIdWithSource(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        String executionId = IdUtils.create();
        Create createCommand = Create.of(new ExecutionId(flow.toFlowId(), executionId));

        // When
        Execution execution = executionService.create(createCommand, ProcessedFlow.of(flow));

        // Then
        // originalId must match the provided execution id, not the auto-generated id from newExecution().
        assertThat(execution.getId()).isEqualTo(executionId);
        assertThat(execution.getOriginalId()).isEqualTo(executionId);
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void restartShouldSuccessWhenNoTaskRun() throws Exception {
        // Given
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();
        Execution newExecution = Execution.newExecution(flow, Collections.emptyList())
            .withState(State.Type.FAILED);

        // When
        Execution restarted = executionService.restart(newExecution, flow, null);

        // Then
        assertThat(restarted.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(restarted.getId()).isEqualTo(newExecution.getId());
        assertThat(restarted.getOriginalId()).isEqualTo(newExecution.getId());
        assertThat(restarted.getTaskRunList()).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/replay-kv-flow.yaml" })
    void replayKvFlowRemovesStaleHandlers() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("fail_flag", new KVValueAndMetadata(null, "yes"));

        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-kv-flow");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getTaskRunList()).hasSize(5);

        kvStore.put("fail_flag", new KVValueAndMetadata(null, "no"));

        Flow flow = flowRepository.findByExecution(execution);
        String boomTaskRunId = execution.findTaskRunByTaskIdAndValue("boom", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, boomTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList()).hasSize(2);
        assertThat(replay.findTaskRunByTaskIdAndValue("ok", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("boom", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("on_error"))).isTrue();
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("fin"))).isTrue();
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("afterExecution"))).isTrue();

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        assertThat(completed.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("after")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("fin")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("afterExecution")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().anyMatch(tr -> tr.getTaskId().equals("on_error"))).isFalse();
    }

    @Test
    @LoadFlows({ "flows/valids/replay-handler-scope.yaml" })
    void replayHandlerScopeRemovesStaleHandlers() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-handler-scope");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String boomTaskRunId = execution.findTaskRunByTaskIdAndValue("boom", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, boomTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.findTaskRunByTaskIdAndValue("before", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("upstream", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("upstream_inner", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("upstream_finally", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("guarded", List.of()).getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(replay.findTaskRunByTaskIdAndValue("boom", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("guarded_error"))).isTrue();
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("guarded_finally"))).isTrue();
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("on_error"))).isTrue();
        assertThat(replay.getTaskRunList().stream().noneMatch(tr -> tr.getTaskId().equals("fin"))).isTrue();

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        assertThat(completed.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("guarded_error")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("guarded_finally")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("on_error")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("fin")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("upstream_finally")).count()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-handler-sequence.yaml" })
    void replaySecondHandlerTaskKeepsEarlierHandlerTasks() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-handler-sequence");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String secondErrorTaskRunId = execution.findTaskRunByTaskIdAndValue("second_error", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, secondErrorTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.findTaskRunByTaskIdAndValue("first_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("second_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        TaskRun secondError = completed.findTaskRunByTaskIdAndValue("second_error", List.of());
        assertThat(secondError.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(secondError)).containsEntry("value", "yes");
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("first_error")).count()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-nested-handler-sequence.yaml" })
    void replaySecondNestedHandlerTaskKeepsEarlierHandlerTasks() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-nested-handler-sequence");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String secondErrorTaskRunId = execution.findTaskRunByTaskIdAndValue("second_error", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, secondErrorTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.findTaskRunByTaskIdAndValue("first_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("second_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        TaskRun secondError = completed.findTaskRunByTaskIdAndValue("second_error", List.of());
        assertThat(secondError.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(secondError)).containsEntry("value", "yes");
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("first_error")).count()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-outputs.yaml" })
    void replayCopiesOutputsOfKeptTaskRunsOnly() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-outputs");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(execution.getTaskRunList()).hasSize(4);

        Flow flow = flowRepository.findByExecution(execution);
        String boomTaskRunId = execution.findTaskRunByTaskIdAndValue("boom", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, boomTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList()).hasSize(2);
        TaskRun kept = replay.findTaskRunByTaskIdAndValue("kept", List.of());
        assertThat(taskOutputService.getOutputs(kept)).containsEntry("values", Map.of("carried", "yes"));

        List<TaskOutput> replayOutputs = taskOutputRepository.findByExecution(replay);
        assertThat(replayOutputs).hasSize(1);
        assertThat(replayOutputs.getFirst().taskRunId()).isEqualTo(kept.getId());
    }

    @Test
    @LoadFlows({ "flows/valids/replay-after-execution-sequence.yaml" })
    void replaySecondAfterExecutionTaskKeepsEarlierAfterExecutionTasks() throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-after-execution-sequence");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);

        Flow flow = flowRepository.findByExecution(execution);
        String secondAfterTaskRunId = execution.findTaskRunByTaskIdAndValue("second_after", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, secondAfterTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.findTaskRunByTaskIdAndValue("first_after", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("second_after", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId())
                && e.getState().isTerminated()
                && e.getTaskRunList().stream().anyMatch(tr -> tr.getTaskId().equals("second_after") && tr.getState().isTerminated()),
            replay,
            Duration.ofSeconds(30)
        );
        TaskRun secondAfter = completed.findTaskRunByTaskIdAndValue("second_after", List.of());
        assertThat(secondAfter.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(secondAfter)).containsEntry("value", "yes");
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("first_after")).count()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = { "alert", "cleanup", "notify" })
    @LoadFlows({ "flows/valids/replay-flow-errors.yaml" })
    void shouldKeepMainBranchTaskRunsWhenReplayingFirstFlowHandlerTask(String handlerTaskId) throws Exception {
        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-flow-errors");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String handlerTaskRunId = execution.findTaskRunByTaskIdAndValue(handlerTaskId, List.of()).getId();

        Execution replay = executionService.replay(execution, flow, handlerTaskRunId, null, Optional.empty());

        assertThat(replay.findTaskRunByTaskIdAndValue("fetch", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("fail", List.of()).getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(replay.findTaskRunByTaskIdAndValue(handlerTaskId, List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId())
                && e.getState().isTerminated()
                && e.getTaskRunList().stream().anyMatch(tr -> tr.getTaskId().equals("notify") && tr.getState().isTerminated()),
            replay,
            Duration.ofSeconds(30)
        );
        TaskRun handler = completed.findTaskRunByTaskIdAndValue(handlerTaskId, List.of());
        assertThat(handler.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(taskOutputService.getOutputs(handler)).containsEntry("value", "KR-0412");
        assertThat(completed.getTaskRunList()).extracting(TaskRun::getTaskId)
            .containsExactlyInAnyOrder("fetch", "fail", "alert", "cleanup", "notify");
    }

    @Test
    @LoadFlows({ "flows/valids/replay-kv-flow.yaml" })
    void replayFromFinallyKeepsAlreadyRunErrorHandler() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("fail_flag", new KVValueAndMetadata(null, "yes"));

        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-kv-flow");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String finTaskRunId = execution.findTaskRunByTaskIdAndValue("fin", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, finTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.findTaskRunByTaskIdAndValue("on_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("fin", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("on_error")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("fin")).count()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-kv-flow.yaml" })
    void replayFromAfterExecutionKeepsAlreadyRunHandlers() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("fail_flag", new KVValueAndMetadata(null, "yes"));

        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-kv-flow");
        assertThat(execution.getState().getCurrent()).isEqualTo(State.Type.FAILED);

        Flow flow = flowRepository.findByExecution(execution);
        String afterExecutionTaskRunId = execution.findTaskRunByTaskIdAndValue("afterExecution", List.of()).getId();

        Execution replay = executionService.replay(execution, flow, afterExecutionTaskRunId, null, Optional.empty());

        assertThat(replay.getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
        assertThat(replay.getTaskRunList()).hasSize(5);
        assertThat(replay.findTaskRunByTaskIdAndValue("on_error", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("fin", List.of()).getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(replay.findTaskRunByTaskIdAndValue("afterExecution", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);

        Execution completed = runnerUtils.emitAndAwaitExecution(
            e -> e.getId().equals(replay.getId()) && e.getState().isTerminated(),
            replay,
            Duration.ofSeconds(30)
        );
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("on_error")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("fin")).count()).isEqualTo(1);
        assertThat(completed.getTaskRunList().stream().filter(tr -> tr.getTaskId().equals("afterExecution")).count()).isEqualTo(1);
    }

    @Test
    @LoadFlows({ "flows/valids/replay-kv-flow.yaml" })
    void replayRestartsNonTerminatedCarriedTaskRuns() throws Exception {
        var kvStore = kvStoreService.get(MAIN_TENANT, "io.kestra.tests", null);
        kvStore.put("fail_flag", new KVValueAndMetadata(null, "yes"));

        Execution execution = runnerUtils.runOne(MAIN_TENANT, "io.kestra.tests", "replay-kv-flow");
        Flow flow = flowRepository.findByExecution(execution);
        String boomTaskRunId = execution.findTaskRunByTaskIdAndValue("boom", List.of()).getId();

        Execution stuck = execution.withTaskRunList(
            execution.getTaskRunList().stream()
                .map(taskRun -> taskRun.getTaskId().equals("ok") ? taskRun.withState(State.Type.RUNNING) : taskRun)
                .toList()
        );

        Execution replay = executionService.replay(stuck, flow, boomTaskRunId, null, Optional.empty());

        assertThat(replay.getTaskRunList()).hasSize(2);
        assertThat(replay.findTaskRunByTaskIdAndValue("ok", List.of()).getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void retryFlowableShouldWipeDescendantsAndStartNewAttempt() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();

        TaskRun flowable = TaskRun.builder()
            .id("flowable")
            .taskId("seq1")
            .state(new State(State.Type.RETRYING))
            .attempts(List.of(TaskRunAttempt.builder().state(new State(State.Type.FAILED)).build()))
            .build();

        TaskRun child = TaskRun.builder()
            .id("child")
            .taskId("get_token")
            .parentTaskRunId("flowable")
            .state(new State(State.Type.SUCCESS))
            .build();

        TaskRun grandChild = TaskRun.builder()
            .id("grandchild")
            .taskId("inner")
            .parentTaskRunId("child")
            .state(new State(State.Type.FAILED))
            .build();

        TaskRun unrelated = TaskRun.builder()
            .id("unrelated")
            .taskId("other")
            .state(new State(State.Type.SUCCESS))
            .build();

        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withTaskRunList(List.of(flowable, child, grandChild, unrelated))
            .withState(State.Type.RETRYING);

        Execution result = executionService.retryFlowable(execution, "flowable");

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(result.getTaskRunList())
            .extracting(TaskRun::getId)
            .containsExactlyInAnyOrder("flowable", "unrelated");

        TaskRun restarted = result.findTaskRunByTaskRunId("flowable");
        assertThat(restarted.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(restarted.getAttempts()).hasSize(2);
    }

    @Test
    @LoadFlows("flows/valids/minimal.yaml")
    void retryFlowableShouldGoBackToRunningWhenNoTaskRun() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "minimal").orElseThrow();

        Execution execution = Execution.newExecution(flow, Collections.emptyList())
            .withState(State.Type.RETRYING);

        Execution result = executionService.retryFlowable(execution, "unknown");

        assertThat(result.getState().getCurrent()).isEqualTo(State.Type.RUNNING);
    }

    @Test
    @LoadFlows({ "flows/valids/pause_on_resume.yaml" })
    void shouldPublishTheTaskRunAndMaskedInputsWhenResumingAPause() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause_on_resume");
        Flow flow = flowRepository.findByExecution(execution);
        TaskRun paused = execution.findTaskRunsByTaskId("pause").getFirst();
        Map<String, Object> inputs = executionService.readInputs(
            execution,
            flow,
            Flux.just(
                CompletedAttribute.create(new FormFieldMetadata("asked", null, null), ReadBufferFactory.getJdkFactory().adapt("yes".getBytes(StandardCharsets.UTF_8))),
                CompletedAttribute.create(new FormFieldMetadata("secret_pause", null, null), ReadBufferFactory.getJdkFactory().adapt("s3cr3t".getBytes(StandardCharsets.UTF_8))),
                CompletedFileUpload.ofMemory(new FormFieldMetadata("files", "data", MediaType.TEXT_PLAIN_TYPE), ReadBufferFactory.getJdkFactory().adapt("content".getBytes(StandardCharsets.UTF_8)))
            )
        ).block();

        executionService.resume(execution, flow, State.Type.RUNNING, inputs, PausableTask.Resumed.now("john"));

        ExecutionResumedEvent event = ResumeEventListener.find(execution.getId());
        assertThat(event.getResume().taskRunId()).isEqualTo(paused.getId());
        assertThat(event.getResume().taskId()).isEqualTo("pause");
        assertThat(event.getResume().decision()).isNull();
        assertThat(event.getResume().state()).isEqualTo(State.Type.RUNNING);
        assertThat(event.getResume().inputs())
            .containsEntry("asked", "yes")
            .containsEntry("secret_pause", ExecutionResumedEvent.MASK)
            .containsEntry("data", inputs.get("data"));
        assertThat(inputs.get("data")).isInstanceOf(URI.class).asString().startsWith("kestra://");
    }

    @Test
    @LoadFlows({ "flows/valids/approval-inputs.yaml" })
    void shouldPublishTheDecisionAndInputsWhenDecidingAnApproval() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-inputs", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        executionService.decide(execution, flow, taskRunId, new PausableTask.Decision(PausableTask.Decision.Type.DENIED, "no"), Map.of("reason", "too risky"));

        ExecutionResumedEvent event = ResumeEventListener.find(execution.getId());
        assertThat(event.getResume().taskRunId()).isEqualTo(taskRunId);
        assertThat(event.getResume().taskId()).isEqualTo("approval");
        assertThat(event.getResume().decision()).isEqualTo(PausableTask.Decision.Type.DENIED);
        assertThat(event.getResume().state()).isEqualTo(State.Type.RUNNING);
        assertThat(event.getResume().inputs()).containsExactlyEntriesOf(Map.of("reason", "too risky"));
    }

    @Test
    @LoadFlows({ "flows/valids/pause_on_resume.yaml" })
    void shouldMaskAPlainTextSecretInputWhenResumingAPause() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause_on_resume");
        Flow flow = flowRepository.findByExecution(execution);

        executionService.resume(execution, flow, State.Type.RUNNING, Map.of("asked", "yes", "secret_pause", "s3cr3t"), PausableTask.Resumed.now("john"));

        assertThat(ResumeEventListener.find(execution.getId()).getResume().inputs())
            .containsEntry("asked", "yes")
            .containsEntry("secret_pause", ExecutionResumedEvent.MASK);
    }

    @Test
    @LoadFlows({ "flows/valids/approval-inputs.yaml" })
    void shouldPublishTheCancelledTaskRunWithoutDecisionWhenCancellingAnApproval() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "approval-inputs", null, null, Duration.ofSeconds(30));
        Flow flow = flowRepository.findByExecution(execution);
        String taskRunId = execution.findTaskRunsByTaskId("approval").getFirst().getId();

        executionService.cancelApproval(execution, flow, taskRunId, null, false);

        ExecutionResumedEvent event = ResumeEventListener.find(execution.getId());
        assertThat(event.getResume().taskRunId()).isEqualTo(taskRunId);
        assertThat(event.getResume().taskId()).isEqualTo("approval");
        assertThat(event.getResume().state()).isEqualTo(State.Type.CANCELLED);
        assertThat(event.getResume().decision()).isNull();
        assertThat(event.getResume().inputs()).isNull();
    }

    @Test
    @LoadFlows({ "flows/valids/pause_no_tasks.yaml" })
    void shouldNotPublishAResumeEventWhenKillingAPausedExecution() throws Exception {
        Execution execution = runnerUtils.runOneUntilPaused(MAIN_TENANT, "io.kestra.tests", "pause_no_tasks");
        Flow flow = flowRepository.findByExecution(execution);

        executionService.kill(execution, flow);

        assertThat(ResumeEventListener.events(execution.getId())).isEmpty();
    }

    @Singleton
    public static class ResumeEventListener implements ApplicationEventListener<CrudEvent<Execution>> {
        private static final List<ExecutionResumedEvent> EVENTS = new CopyOnWriteArrayList<>();

        @Override
        public void onApplicationEvent(CrudEvent<Execution> event) {
            if (event instanceof ExecutionResumedEvent resumed) {
                EVENTS.add(resumed);
            }
        }

        static void reset() {
            EVENTS.clear();
        }

        static List<ExecutionResumedEvent> events(String executionId) {
            return EVENTS.stream()
                .filter(event -> executionId.equals(event.getModel().getId()))
                .toList();
        }

        static ExecutionResumedEvent find(String executionId) {
            return events(executionId).stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("No resume event was published for execution '%s'.".formatted(executionId)));
        }
    }

    @Test
    @LoadFlows({ "flows/valids/pause-on-pause-failed-retry.yaml" })
    void shouldNotReopenAResumedPauseWhenRestartingItsFailedOnPause() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "pause-on-pause-failed-retry").orElseThrow();

        Execution restart = executionService.restart(pauseWithFailedOnPause(flow, State.Type.SUCCESS), flow, null);

        assertThat(restart.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(restart.findTaskRunsByTaskId("on_pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.RESTARTED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-on-pause-failed-retry.yaml" })
    void shouldNotKillAWaitingPauseWhenItsOnPauseIsKilled() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "pause-on-pause-failed-retry").orElseThrow();
        Execution execution = pauseWithFailedOnPause(flow, State.Type.PAUSED);

        Execution killed = executionService.killParentTaskruns(execution.findTaskRunsByTaskId("on_pause").getFirst(), execution);

        assertThat(killed.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-on-pause-failed-retry.yaml" })
    void shouldKillAWaitingPauseWithItsOnPauseWhenTheWholeExecutionIsKilled() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "pause-on-pause-failed-retry").orElseThrow();
        Execution execution = pauseWithFailedOnPause(flow, State.Type.PAUSED).withState(State.Type.KILLING);

        Execution killed = executionService.killParentTaskruns(execution.findTaskRunsByTaskId("on_pause").getFirst(), execution);

        assertThat(killed.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    @Test
    @LoadFlows({ "flows/valids/pause-on-pause-failed-retry.yaml" })
    void shouldKeepAWaitingPausePausedWhenItsOnPauseIsMarked() throws Exception {
        Flow flow = flowRepository.findById(MAIN_TENANT, "io.kestra.tests", "pause-on-pause-failed-retry").orElseThrow();

        Execution marked = executionService.markAs(pauseWithFailedOnPause(flow, State.Type.PAUSED), flow, "on_pause", State.Type.SUCCESS);

        assertThat(marked.findTaskRunsByTaskId("pause").getFirst().getState().getCurrent()).isEqualTo(State.Type.PAUSED);
    }

    @Test
    @ExecuteFlow("flows/valids/pause-on-pause-finally.yaml")
    void shouldKeepTheFinallyTasksOfThePauseWhenRetryingItsOnPause(Execution execution) throws Exception {
        Flow flow = flowRepository.findByExecution(execution);

        Execution retried = executionService.retryTask(execution, flow, execution.findTaskRunsByTaskId("on_pause").getFirst().getId());

        assertThat(retried.findTaskRunsByTaskId("clean")).hasSize(1);
    }

    @Test
    @ExecuteFlow("flows/valids/pause-on-pause-finally.yaml")
    void shouldResolveThePauseAgainWhenReplayingFromItsOnPause(Execution execution) throws Exception {
        Flow flow = flowRepository.findByExecution(execution);

        Execution replay = executionService.replay(execution, flow, execution.findTaskRunsByTaskId("on_pause").getFirst().getId(), null, Optional.empty());

        assertThat(replay.getTaskRunList()).extracting(TaskRun::getTaskId, taskRun -> taskRun.getState().getCurrent()).containsExactlyInAnyOrder(
            tuple("sequential", State.Type.RUNNING),
            tuple("pause", State.Type.RUNNING),
            tuple("on_pause", State.Type.RESTARTED)
        );
    }

    private static Execution pauseWithFailedOnPause(Flow flow, State.Type pauseState) {
        TaskRun pause = TaskRun.builder().id("pause").taskId("pause").state(new State()).build().run()
            .withStateAndAttempt(State.Type.PAUSED).withStateAndAttempt(pauseState);
        TaskRun onPause = TaskRun.builder().id("on_pause").taskId("on_pause").parentTaskRunId("pause").state(new State()).build().run().withStateAndAttempt(State.Type.FAILED);
        return Execution.newExecution(flow, Collections.emptyList()).withTaskRunList(List.of(pause, onPause)).withState(State.Type.FAILED);
    }
}
