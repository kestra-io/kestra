package io.kestra.worker.processors;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.kestra.core.assets.AssetManagerFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.assets.Asset;
import io.kestra.core.models.assets.AssetIdentifier;
import io.kestra.core.models.assets.AssetsDeclaration;
import io.kestra.core.models.assets.Custom;
import io.kestra.core.models.assets.External;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.executions.TaskRunAttempt;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.AssetFailureBehavior;
import io.kestra.core.models.tasks.Output;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.RunnableTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.VoidOutput;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import io.kestra.core.models.tasks.retrys.Constant;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.runners.AssetEmit;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.RunContextInitializer;
import io.kestra.core.runners.RunContextLoggerFactory;
import io.kestra.core.runners.Worker;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.runners.WorkerTaskData;
import io.kestra.core.runners.WorkerTaskResult;
import io.kestra.core.runners.WorkingDirFactory;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.server.ServerConfig;
import io.kestra.core.trace.Tracer;
import io.kestra.core.trace.TracerFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.core.worker.WorkerGroups;
import io.kestra.worker.WorkerSecurityService;
import io.kestra.worker.queues.InMemoryWorkerQueue;
import io.kestra.worker.queues.WorkerQueue;
import io.kestra.worker.services.ExecutionKilledManager;

import io.micrometer.core.instrument.Timer;
import io.micronaut.test.annotation.MockBean;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import jakarta.inject.Inject;
import jakarta.validation.constraints.Min;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Component-level tests for {@link WorkerTaskProcessor}'s behavior when the worker is shutting down,
 * covering the regression from <a href="https://github.com/kestra-io/kestra/issues/17124">#17124</a>:
 * a task that fails on its own during the termination grace period must still have its terminal
 * result emitted, while a task the shutdown actually interrupted is deferred for resubmission.
 */
@KestraTest
class WorkerTaskProcessorTest {
    private static final String EXECUTOR_TRACE_PARENT = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";


    @Inject
    private WorkingDirFactory workingDirFactory;

    @Inject
    private ServerConfig serverConfig;

    @Inject
    private MetricRegistry metricRegistry;

    @Inject
    private WorkerSecurityService workerSecurityService;

    @Inject
    private TracerFactory tracerFactory;

    @Inject
    private RunContextInitializer runContextInitializer;

    @Inject
    private RunContextLoggerFactory runContextLoggerFactory;

    @Inject
    private ExecutionKilledManager executionKilledManager;

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private DispatchQueueInterface<LogEntry> logQueue;

    @Inject
    private AssetManagerFactory assetManagerFactory;

    @MockBean(AssetManagerFactory.class)
    AssetManagerFactory assetManagerFactory() {
        return new RecordingAssetManagerFactory();
    }

    @BeforeEach
    void resetAssets() {
        recorded().declaredEmits.clear();
        recorded().refusal = null;
        recorded().lockRefusal = null;
        recorded().backendUnreachableAtFinish = false;
        recorded().backendUnreachableAtStart = false;
        recorded().refuseOnlyAtStart = false;
        recorded().runtimeRefusal = null;
    }

    @Test
    void shouldKeepTheLockedOutputsOfAnAttemptInterruptedByShutdownForItsResubmission() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        processor.signalShutdownInterrupt();
        processor.stop();
        WorkerTask workerTask = failingTaskDeclaringAnOutput();

        processor.process(workerTask);

        assertThat(recorded().of(workerTask.getTaskRun().getId())).first().satisfies(declaredEmit -> assertThat(declaredEmit.emit().lock()).isTrue());
        assertThat(recorded().finished).doesNotContainKey(workerTask.getTaskRun().getId());
    }

    @Test
    void shouldRecordTaskDurationWithoutQueueTime() throws Exception {
        // Given a task that has been waiting in the queue for an hour
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask failing = failingWorkerTask();
        State queuedAnHourAgo = new State(State.Type.CREATED, List.of(new State.History(State.Type.CREATED, Instant.now().minus(Duration.ofHours(1)))));
        WorkerTask workerTask = failing.withTaskRun(failing.getTaskRun().toBuilder().state(queuedAnHourAgo).build());

        // When the worker processes it
        processor.process(workerTask);

        // Then only the time spent in the worker is recorded
        Timer timer = metricRegistry.find(MetricRegistry.METRIC_WORKER_TASK_DURATION).tag(MetricRegistry.TAG_FLOW_ID, workerTask.getTaskRun().getFlowId()).timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.getId().getTag(MetricRegistry.TAG_ATTEMPT_COUNT)).isEqualTo("1");
        assertThat(timer.totalTime(TimeUnit.SECONDS)).isLessThan(60);
    }

    @Test
    void shouldTagMetricsWithTheNumberOfTheAttemptBeingRun() throws Exception {
        // Given a task run that already went through one failed attempt
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask failing = failingWorkerTask();
        TaskRun retried = failing.getTaskRun().withAttempts(List.of(TaskRunAttempt.builder().state(new State().withState(State.Type.FAILED)).build()));
        WorkerTask workerTask = failing.withTaskRun(retried);

        // When the worker runs the retry
        processor.process(workerTask);

        // Then the metrics carry attempt 2
        Timer timer = metricRegistry.find(MetricRegistry.METRIC_WORKER_TASK_DURATION).tag(MetricRegistry.TAG_FLOW_ID, workerTask.getTaskRun().getFlowId()).timer();
        assertThat(timer).isNotNull();
        assertThat(timer.getId().getTag(MetricRegistry.TAG_ATTEMPT_COUNT)).isEqualTo("2");
    }

    @Test
    void shouldEmitFailedResultWhenTaskFailsOnItsOwnDuringShutdownDrain() throws Exception {
        // Given a processor in the graceful drain window (stopped) that did NOT interrupt the task
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        processor.stop();

        // When the task reaches a FAILED state on its own during the drain window
        processor.process(failingWorkerTask());

        // Then its terminal FAILED result is emitted, not silently dropped
        List<WorkerTaskResult> results = drain(resultQueue);
        assertThat(results)
            .as("a genuine failure during the drain window must be emitted, not dropped (#17124)")
            .anyMatch(result -> result.getTaskRun().getState().isFailed());
    }

    @Test
    void shouldDropFailedResultWhenTaskWasInterruptedByShutdown() throws Exception {
        // Given a processor whose task is forcibly interrupted by the shutdown
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        processor.signalShutdownInterrupt();
        processor.stop();

        // When the interrupted task ends in a failed state
        processor.process(failingWorkerTask());

        // Then no terminal result is emitted (it will be resubmitted) — only the RUNNING preamble
        List<WorkerTaskResult> results = drain(resultQueue);
        assertThat(results)
            .as("an interrupted task's failure must be deferred for resubmission, not reported")
            .noneMatch(result -> result.getTaskRun().getState().isFailed());
    }

    @Test
    void shouldSetTheTraceParentOfTheRunContextToTheWorkerSpanWhenTheTaskRuns() throws Exception {
        // Given
        WorkerTaskProcessor processor = newProcessor(new InMemoryWorkerQueue<>(100), new RecordingTracer());

        // When
        processor.process(capturingTraceParentWorkerTask());

        // Then what the task starts is a child of the worker span, not of the executor span it was dispatched from
        assertThat(CapturesTraceParent.TRACE_PARENT.get()).isEqualTo(RecordingTracer.WORKER_TRACE_PARENT).isNotEqualTo(EXECUTOR_TRACE_PARENT);
    }

    @Test
    void shouldKeepDeclaredInputsWhenOutputsCannotBeRendered() throws Exception {
        // Given a task whose declared outputs cannot be rendered, while its declared inputs can
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        // When the task runs
        processor.process(unrenderableOutputsWorkerTask());

        // Then the inputs are still emitted, and the unrendered outputs only show up in the state
        List<WorkerTaskResult> results = drain(resultQueue);
        TaskRun taskRun = results.getLast().getTaskRun();
        assertThat(recorded().of(taskRun.getId()))
            .as("a failing output must not discard the declared inputs")
            .allSatisfy(declaredEmit ->
            {
                assertThat(declaredEmit.emit().inputs()).extracting(AssetIdentifier::id).containsExactly("declared-input");
                assertThat(declaredEmit.emit().outputs()).isEmpty();
            })
            .isNotEmpty();
        assertThat(taskRun.getState().getCurrent())
            .as("a partially emitted declaration is still an emission failure, escalated per assetFailureBehavior")
            .isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldKeepOnlyTheSystemMetadataOfTheRootPropertiesInDeclaredOutputs() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        ProducesValue task = ProducesValue.builder()
            .type(ProducesValue.class.getName())
            .id("asset_task")
            .assets(new AssetsDeclaration(
                Property.ofValue(false),
                null,
                declaredOutputs(List.of(Map.of(
                    "id", "vm", "type", "custom", "status", "active", "owner", "team-infra",
                    "metadata", Map.of("region", "eu", "system.plannedBy", "forged", "system.addresses", List.of("10.0.0.5"), "system.tools", List.of("Pulumi"))
                ))),
                Property.ofValue(AssetFailureBehavior.WARN)
            ))
            .build();

        processor.process(workerTaskFor(task));

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().of(taskRun.getId())).hasSize(2).allSatisfy(emit ->
            assertThat(emit.emit().outputs().getFirst().getMetadata())
                .containsEntry("region", "eu")
                .containsEntry(Asset.OWNER_METADATA_KEY, "team-infra")
                .doesNotContainKeys("system.plannedBy", Asset.ADDRESSES_METADATA_KEY, Asset.TOOLS_METADATA_KEY)
        );
        assertThat(recorded().of(taskRun.getId()).getLast().emit().outputs().getFirst().getMetadata()).containsEntry(Asset.STATUS_METADATA_KEY, "active");
    }

    @Test
    void shouldDefaultInputNamespaceButLeaveOutputNamespaceNullWhenNotDeclared() throws Exception {
        // Given a task declaring an input and an output that carry no namespace
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        // When the task runs
        processor.process(namespacelessAssetsWorkerTask());

        // Then the input inherits the flow's namespace, but the output namespace is left null so
        // Asset#toUpdated can keep the stored asset's own namespace instead of defaulting it here
        List<WorkerTaskResult> results = drain(resultQueue);
        TaskRun taskRun = results.getLast().getTaskRun();
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        assertThat(recorded().of(taskRun.getId()).getLast().emit())
            .satisfies(emit ->
            {
                assertThat(emit.inputs()).extracting(AssetIdentifier::namespace).containsExactly("io.kestra.unit-test");
                assertThat(emit.outputs()).extracting(Asset::getNamespace).containsExactly((String) null);
            });
    }

    @Test
    void shouldEmitDeclaredAssetsWhenTheTaskStartsAndAgainWhenItEnds() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(outputsReferencingTaskOutputsWorkerTask());

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(taskRun.getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        List<RecordingAssetManagerFactory.DeclaredEmit> emits = recorded().of(taskRun.getId());
        assertThat(emits).hasSize(2);

        RecordingAssetManagerFactory.DeclaredEmit start = emits.getFirst();
        assertThat(start.state()).isEqualTo(State.Type.RUNNING);
        assertThat(start.alreadyUsed()).isEmpty();
        assertThat(start.emit().inputs()).extracting(AssetIdentifier::id).containsExactly("declared-input");
        assertThat(start.emit().outputs()).extracting(Asset::getId).containsExactly("static-output", "output-from-task-outputs");
        assertThat(start.emit().outputs().getFirst().getMetadata()).containsEntry("region", "eu").doesNotContainKeys("value", Asset.STATUS_METADATA_KEY);
        assertThat(start.emit().outputs().getLast().getDisplayName()).isNull();
        assertThat(start.emit().lock()).isTrue();

        RecordingAssetManagerFactory.DeclaredEmit end = emits.getLast();
        assertThat(end.state()).isEqualTo(State.Type.SUCCESS);
        assertThat(end.alreadyUsed()).containsExactlyInAnyOrder("declared-input", "static-output", "output-from-task-outputs");
        assertThat(end.emit().inputs()).extracting(AssetIdentifier::id).containsExactly("declared-input", "produced-source");
        assertThat(end.emit().outputs()).extracting(Asset::getId).containsExactly("static-output", "output-from-task-outputs", "produced-host");
        assertThat(end.emit().outputs().getFirst().getMetadata())
            .containsEntry("value", "produced")
            .containsEntry(Asset.STATUS_METADATA_KEY, "active");
        assertThat(end.emit().lock()).isFalse();
        assertThat(recorded().finishes.get(taskRun.getId())).satisfies(finish ->
        {
            assertThat(finish.state()).isEqualTo(State.Type.SUCCESS);
            assertThat(finish.startDate()).isEqualTo(start.startDate());
            assertThat(finish.used().inputs()).extracting(AssetIdentifier::id).containsExactly("declared-input", "produced-source");
            assertThat(finish.used().outputs()).extracting(Asset::getId).containsExactly("static-output", "output-from-task-outputs", "produced-host");
        });
    }

    @Test
    void shouldSendTheLineageOfTheAssetsAPluginEmittedWhenItsAttemptEnds() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        EmitsWhileRunning task = EmitsWhileRunning.builder()
            .type(EmitsWhileRunning.class.getName())
            .id("emitting_task")
            .assets(new AssetsDeclaration(Property.ofValue(true), null, null, null))
            .build();

        processor.process(workerTaskFor(task));

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().finishes.get(taskRun.getId())).satisfies(finish ->
        {
            assertThat(finish.state()).isEqualTo(State.Type.SUCCESS);
            assertThat(finish.used().outputs()).extracting(Asset::getId).containsExactly("emitted");
        });
    }

    @Test
    void shouldSendTheAssetsEmittedForADynamicTaskRunWithTheTaskRunTheExecutorReceives() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask workerTask = workerTaskFor(EmitsForADynamicTaskRun.builder().type(EmitsForADynamicTaskRun.class.getName()).id("dynamic_task").build());

        processor.process(workerTask);

        TaskRun registered = drain(resultQueue).getLast().getDynamicTaskRuns().getFirst();
        assertThat(recorded().emittedFor.get(workerTask.getTaskRun().getId())).singleElement().satisfies(emittedFor ->
        {
            assertThat(emittedFor.dynamicTaskRun().getId()).isEqualTo(registered.getId());
            assertThat(emittedFor.dynamicTaskRun().getTaskId()).isEqualTo(registered.getTaskId()).hasSizeLessThanOrEqualTo(Task.ID_MAX_LENGTH);
            assertThat(emittedFor.emit().outputs()).extracting(Asset::getId).containsExactly("model");
        });
    }

    @Test
    void shouldFailATaskThatEmitsAssetsOnBehalfOfATaskRunItDidNotCreate() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask workerTask = workerTaskFor(EmitsForADynamicTaskRun.builder().type(EmitsForADynamicTaskRun.class.getName()).id("dynamic_task").parentTaskRunId("another-task-run").build());

        processor.process(workerTask);

        assertThat(drain(resultQueue).getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().emittedFor).doesNotContainKey(workerTask.getTaskRun().getId());
    }

    @Test
    void shouldNotSendTheAssetsEmittedForADynamicTaskRunOfAnAttemptInterruptedForItsResubmission() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        processor.signalShutdownInterrupt();
        processor.stop();
        WorkerTask workerTask = workerTaskFor(EmitsForADynamicTaskRun.builder().type(EmitsForADynamicTaskRun.class.getName()).id("dynamic_task").fail(true).build());

        processor.process(workerTask);

        assertThat(recorded().emittedFor).doesNotContainKey(workerTask.getTaskRun().getId());
    }

    @Test
    void shouldReleaseTheLockedOutputsWhenAnAttemptFails() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(failingTaskDeclaringAnOutput());

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().finished).containsEntry(taskRun.getId(), State.Type.FAILED);
    }

    @Test
    void shouldKeepTheLockedOutputsOfAFailedAttemptThatWillBeRetried() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask workerTask = failingTaskDeclaringAnOutput(Constant.builder().interval(Duration.ofSeconds(1)).maxAttempts(3).build());

        processor.process(workerTask);

        assertThat(recorded().of(workerTask.getTaskRun().getId())).first().satisfies(declaredEmit -> assertThat(declaredEmit.emit().lock()).isTrue());
        assertThat(recorded().finished).doesNotContainKey(workerTask.getTaskRun().getId());
    }

    @Test
    void shouldReleaseTheLockedOutputsWhenTheEmitAtStartThrows() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().backendUnreachableAtStart = true;

        processor.process(outputsReferencingTaskOutputsWorkerTask());

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().finished).containsKey(taskRun.getId());
    }

    @Test
    void shouldFailTheTaskWhenItsLockedOutputsCouldNotBeReleased() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().backendUnreachableAtFinish = true;

        processor.process(outputsReferencingTaskOutputsWorkerTask(AssetFailureBehavior.IGNORE));

        assertThat(drain(resultQueue).getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldFailTheTaskWithoutRunningItWhenAnotherOwnerLockedItsOutputsAndBehaviorIsFail() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().lockRefusal = "static-output: the asset is locked by another execution";

        processor.process(outputsReferencingTaskOutputsWorkerTask(AssetFailureBehavior.FAIL));

        WorkerTaskResult result = drain(resultQueue).getLast();
        assertThat(result.getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(result.getOutputs()).isNullOrEmpty();
        assertThat(recorded().of(result.getTaskRun().getId())).singleElement().satisfies(declaredEmit -> assertThat(declaredEmit.emit().lock()).isTrue());
        assertThat(recorded().finished).containsEntry(result.getTaskRun().getId(), State.Type.FAILED);
    }

    @Test
    void shouldRunTheTaskAndApplyAssetFailureBehaviorWhenAnotherOwnerLockedItsOutputs() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().lockRefusal = "static-output: the asset is locked by another execution";

        processor.process(outputsReferencingTaskOutputsWorkerTask(AssetFailureBehavior.WARN));

        WorkerTaskResult result = drain(resultQueue).getLast();
        assertThat(result.getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
        assertThat(result.getOutputs()).isNotEmpty();
    }

    @Test
    void shouldReleaseTheAssetsAPluginLockedWhenItsAttemptEnds() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        LocksAnAsset task = LocksAnAsset.builder()
            .type(LocksAnAsset.class.getName())
            .id("locking_plugin")
            .assets(new AssetsDeclaration(Property.ofValue(true), null, null, null))
            .build();

        processor.process(workerTaskFor(task));

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().finished).containsEntry(taskRun.getId(), State.Type.SUCCESS);
    }

    @Test
    void shouldNeitherWriteNorLockAnythingForATaskWithNoAssetsBlock() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(failingWorkerTask());

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().of(taskRun.getId())).isEmpty();
        assertThat(recorded().finished).doesNotContainKey(taskRun.getId());
    }

    @Test
    void shouldApplyAssetFailureBehaviorWhenAnEmitIsRefused() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().refusal = "static-output: the asset is locked by another execution";

        processor.process(outputsReferencingTaskOutputsWorkerTask());

        assertThat(drain(resultQueue).getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldApplyAssetFailureBehaviorWhenOnlyTheEmitAtStartIsRefused() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().refusal = "static-output: the asset is locked by another execution";
        recorded().refuseOnlyAtStart = true;

        processor.process(outputsReferencingTaskOutputsWorkerTask());

        assertThat(drain(resultQueue).getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldApplyAssetFailureBehaviorWhenAnAssetEmittedWhileRunningIsRefused() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        recorded().runtimeRefusal = "emitted: the asset is locked by another execution";
        EmitsWhileRunning task = EmitsWhileRunning.builder()
            .type(EmitsWhileRunning.class.getName())
            .id("emitting_task")
            .assets(new AssetsDeclaration(Property.ofValue(true), null, null, null))
            .build();

        processor.process(workerTaskFor(task));

        assertThat(drain(resultQueue).getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldGiveTheAssetsTheExecutionKindOfTheTaskRunWhenItIsATest() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        WorkerTask workerTask = outputsReferencingTaskOutputsWorkerTask();
        workerTask.setExecutionKind(ExecutionKind.TEST);

        processor.process(workerTask);

        TaskRun taskRun = drain(resultQueue).getLast().getTaskRun();
        assertThat(recorded().of(taskRun.getId())).isNotEmpty().allSatisfy(declaredEmit -> assertThat(declaredEmit.executionKind()).isEqualTo(ExecutionKind.TEST));
    }

    @Test
    void shouldKeepSuccessWhenAssetEmissionFailsAndBehaviorIsIgnore() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetEmissionFailureWorkerTask(AssetFailureBehavior.IGNORE));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        // state is unchanged, but the failed asset emission is still surfaced to the user
        LogEntry escalationLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage().contains("assetFailureBehavior"));
        assertThat(escalationLog).isNotNull();
        assertThat(escalationLog.getMessage()).contains("not changed").contains("IGNORE");
    }

    @Test
    void shouldClampToWarningWhenAssetFailureBehaviorIsFailAndAllowFailureIsSet() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(assetEmissionFailureWorkerTask(AssetFailureBehavior.FAIL, true, false));

        List<WorkerTaskResult> results = drain(resultQueue);
        // allowFailure applies uniformly to a FAILED state, whether genuine or escalated by assetFailureBehavior
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldClampToSuccessWhenAssetFailureBehaviorIsWarnAndAllowWarningIsSet() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetEmissionFailureWorkerTask(AssetFailureBehavior.WARN, false, true));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        // allowWarning has final say: a WARNING escalated purely from assetFailureBehavior is clamped down
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.SUCCESS);
        // the final state (SUCCESS) alone can't tell escalation-then-clamp apart from no escalation at
        // all — the log line is what actually proves assetFailureBehavior ran
        LogEntry escalationLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage().contains("assetFailureBehavior"));
        assertThat(escalationLog).isNotNull();
        assertThat(escalationLog.getMessage()).contains("SUCCESS").contains("WARNING").contains("WARN");
    }

    @Test
    void shouldNotEscalateWhenTaskAlreadyFailedOnItsOwn() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(taskFailsAndAssetEmissionFailsWorkerTask(AssetFailureBehavior.WARN));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        // a task that already terminated in error on its own is not touched by assetFailureBehavior
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        LogEntry escalationLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage().contains("assetFailureBehavior"));
        assertThat(escalationLog).isNotNull();
        assertThat(escalationLog.getMessage()).contains("not changed");
    }

    @Test
    void shouldClampToWarningWhenTaskAlreadyFailedOnItsOwnAndAllowFailureIsSet() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(taskFailsAndAssetEmissionFailsWorkerTask(AssetFailureBehavior.FAIL, true));

        List<WorkerTaskResult> results = drain(resultQueue);
        // a genuine pre-existing failure is untouched by assetFailureBehavior (apply() no-ops on an already
        // terminated-in-error state), so allowFailure still applies its ordinary softening here
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    @Test
    void shouldFailTaskWhenAssetEmissionFailsAndBehaviorIsFail() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetEmissionFailureWorkerTask(AssetFailureBehavior.FAIL));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        // the user must be able to tell FAILED came from the asset emission, not the task's own logic
        LogEntry escalationLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage().contains("assetFailureBehavior"));
        assertThat(escalationLog).isNotNull();
        assertThat(escalationLog.getMessage()).contains("SUCCESS").contains("FAILED").contains("FAIL");
    }

    @Test
    void shouldWarnTaskWhenAssetEmissionFailsAndBehaviorIsWarn() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetEmissionFailureWorkerTask(AssetFailureBehavior.WARN));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
        LogEntry escalationLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage().contains("assetFailureBehavior"));
        assertThat(escalationLog).isNotNull();
        assertThat(escalationLog.getMessage()).contains("SUCCESS").contains("WARNING").contains("WARN");
    }

    // kestra-ee#10347: a declared asset with no id fails only its own task, outright rather than per
    // assetFailureBehavior, since a malformed declaration cannot succeed on a retry or a later execution.
    @Test
    void shouldFailTaskWhenAssetOutputHasNoId() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetOutputMissingIdWorkerTask(AssetFailureBehavior.WARN));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().of(taskRunId)).isEmpty();
        LogEntry errorLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage() != null && log.getMessage().startsWith("Invalid asset declaration"));
        assertThat(errorLog).isNotNull();
        assertThat(errorLog.getMessage()).contains("assets.outputs[0].id").contains("must not be blank");
    }

    @Test
    void shouldFailTaskWhenAssetOutputHasMalformedTtl() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetOutputMalformedTtlWorkerTask());

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().of(taskRunId)).isEmpty();
        LogEntry errorLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage() != null && log.getMessage().startsWith("Invalid asset declaration"));
        assertThat(errorLog).isNotNull();
        assertThat(errorLog.getMessage()).contains("assets.outputs[0].ttl").contains("must be a UTC timestamp");
    }

    @Test
    void shouldFailTaskWhenAssetInputHasNoId() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetInputMissingIdWorkerTask(AssetFailureBehavior.WARN));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().of(taskRunId)).isEmpty();
        LogEntry errorLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage() != null && log.getMessage().startsWith("Invalid asset declaration"));
        assertThat(errorLog).isNotNull();
        assertThat(errorLog.getMessage()).contains("assets.inputs[0].id").contains("must not be blank");
    }

    @Test
    void shouldFailTaskWhenAssetOutputHasNoIdEvenWhenBehaviorIsIgnore() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        // IGNORE would otherwise silently drop a soft asset-emission failure (see
        // shouldKeepSuccessWhenAssetEmissionFailsAndBehaviorIsIgnore); a malformed declaration
        // must not be swallowed the same way — this is the exact regression the issue reports.
        processor.process(assetOutputMissingIdWorkerTask(AssetFailureBehavior.IGNORE));

        List<WorkerTaskResult> results = drain(resultQueue);
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
    }

    @Test
    void shouldNotRewriteAKilledTaskWhenItsAssetDeclarationIsInvalid() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        // pre-kill so the callable reports KILLED; the asset block still runs on the way out
        processor.kill();

        processor.process(assetOutputMissingIdWorkerTask(AssetFailureBehavior.WARN));

        List<WorkerTaskResult> results = drain(resultQueue);
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.KILLED);
    }

    // validate() re-checks the whole task bean, so an unrelated invalid field throws from the asset
    // render too. That is not a malformed declaration and must keep going through assetFailureBehavior.
    @Test
    void shouldNotReportAnUnrelatedTaskViolationAsAnInvalidAssetDeclaration() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);

        processor.process(unrelatedViolationWithValidAssetsWorkerTask());

        List<WorkerTaskResult> results = drain(resultQueue);
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.WARNING);
    }

    // The tests above populate Property.value eagerly, so the violation is visible to the first
    // whole-bean validate. A flow's YAML leaves it null until rendered, so the violation only surfaces
    // mid-attempt, after the task body succeeded — the path a user actually hits.
    @Test
    void shouldFailTaskWhenAssetDeclarationIsOnlyInvalidOnceRendered() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetInputMissingIdFromExpressionWorkerTask(AssetFailureBehavior.IGNORE));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().of(taskRunId)).isEmpty();
        LogEntry errorLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage() != null && log.getMessage().startsWith("Invalid asset declaration"));
        assertThat(errorLog).isNotNull();
        assertThat(errorLog.getMessage()).contains("assets.inputs[0].id").contains("must not be blank");
    }

    @Test
    void shouldFailTaskWhenAssetOutputDeclarationIsOnlyInvalidOnceRendered() throws Exception {
        InMemoryWorkerQueue<WorkerTaskResult> resultQueue = new InMemoryWorkerQueue<>(100);
        WorkerTaskProcessor processor = newProcessor(resultQueue);
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        logQueue.addListener(logs::add);

        processor.process(assetOutputMissingIdFromExpressionWorkerTask(AssetFailureBehavior.IGNORE));

        List<WorkerTaskResult> results = drain(resultQueue);
        String taskRunId = results.getLast().getTaskRun().getId();
        assertThat(results.getLast().getTaskRun().getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(recorded().of(taskRunId)).isEmpty();
        LogEntry errorLog = TestsUtils.awaitLog(logs, log -> taskRunId.equals(log.getTaskRunId()) && log.getMessage() != null && log.getMessage().startsWith("Invalid asset declaration"));
        assertThat(errorLog).isNotNull();
        assertThat(errorLog.getMessage()).contains("assets.outputs[0].id").contains("must not be blank");
    }

    private WorkerTaskProcessor newProcessor(WorkerQueue<WorkerTaskResult> resultQueue) {
        return newProcessor(resultQueue, tracerFactory.getTracer(Worker.class, "WORKER"));
    }

    private WorkerTaskProcessor newProcessor(WorkerQueue<WorkerTaskResult> resultQueue, Tracer tracer) {
        return new WorkerTaskProcessor(
            "test-worker",
            WorkerGroups.DEFAULT_ID,
            serverConfig,
            metricRegistry,
            workerSecurityService,
            tracer,
            runContextInitializer,
            runContextLoggerFactory,
            resultQueue,
            new InMemoryWorkerQueue<>(100),
            executionKilledManager,
            workingDirFactory
        );
    }

    private WorkerTask capturingTraceParentWorkerTask() {
        CapturesTraceParent task = CapturesTraceParent.builder()
            .type(CapturesTraceParent.class.getName())
            .id("capture-task")
            .build();

        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.unit-test")
            .tasks(List.of(task))
            .build();

        Execution execution = TestsUtils.mockExecution(flow, Map.of());
        RunContext runContext = runContextFactory.of(Map.of("key", "value"));
        runContext.setTraceParent(EXECUTOR_TRACE_PARENT);

        return WorkerTask.builder()
            .data(WorkerTaskData.from(runContext))
            .task(task)
            .taskRun(TaskRun.of(execution, ResolvedTask.of(task)))
            .build();
    }

    private WorkerTask failingWorkerTask() {
        AlwaysFail task = AlwaysFail.builder()
            .type(AlwaysFail.class.getName())
            .id("fail-task")
            .build();

        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.unit-test")
            .tasks(List.of(task))
            .build();

        Execution execution = TestsUtils.mockExecution(flow, Map.of());
        ResolvedTask resolvedTask = ResolvedTask.of(task);

        return WorkerTask.builder()
            .data(WorkerTaskData.from(runContextFactory.of(Map.of("key", "value"))))
            .task(task)
            .taskRun(TaskRun.of(execution, resolvedTask))
            .build();
    }

    private RecordingAssetManagerFactory recorded() {
        return (RecordingAssetManagerFactory) assetManagerFactory;
    }

    private WorkerTask outputsReferencingTaskOutputsWorkerTask() {
        return outputsReferencingTaskOutputsWorkerTask(AssetFailureBehavior.WARN);
    }

    private WorkerTask outputsReferencingTaskOutputsWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        ProducesValue task = ProducesValue.builder()
            .type(ProducesValue.class.getName())
            .id("asset_task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    declaredInputs(
                        List.of(
                            Map.of("id", "declared-input", "type", "MY_OWN_ASSET_TYPE"),
                            Map.of("id", "{{ outputs.asset_task.value }}-source", "type", "MY_OWN_ASSET_TYPE")
                        )
                    ),
                    declaredOutputs(
                        List.of(
                            Map.of(
                                "id", "static-output", "type", "custom",
                                "metadata", Map.of("region", "eu", "value", "{{ outputs.asset_task.value }}", Asset.STATUS_METADATA_KEY, "active")
                            ),
                            Map.of("id", "output-from-task-outputs", "type", "custom", "displayName", "{{ outputs.asset_task.value }}"),
                            Map.of("id", "{{ outputs.asset_task.value }}-host", "type", "custom")
                        )
                    ),
                    Property.ofValue(assetFailureBehavior)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    @SuppressWarnings("unchecked")
    private static Property<List<AssetIdentifier>> declaredInputs(List<Map<String, Object>> inputs) {
        return JacksonMapper.ofJson().convertValue(inputs, Property.class);
    }

    @SuppressWarnings("unchecked")
    private static Property<List<Asset>> declaredOutputs(List<Map<String, Object>> outputs) {
        return JacksonMapper.ofJson().convertValue(outputs, Property.class);
    }

    private WorkerTask unrenderableOutputsWorkerTask() {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of(new AssetIdentifier(null, "io.kestra.unit-test", "declared-input", "MY_OWN_ASSET_TYPE"))),
                    // rendered value is a plain string, not JSON, so binding it as List<Asset> fails
                    Property.ofExpression("{{ 'not-json' }}"),
                    Property.ofValue(AssetFailureBehavior.WARN)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask namespacelessAssetsWorkerTask() {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of(new AssetIdentifier(null, null, "declared-input", "MY_OWN_ASSET_TYPE"))),
                    Property.ofValue(List.<Asset> of(External.builder().id("declared-output").build())),
                    Property.ofValue(AssetFailureBehavior.WARN)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetEmissionFailureWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        return assetEmissionFailureWorkerTask(assetFailureBehavior, false, false);
    }

    private WorkerTask assetEmissionFailureWorkerTask(AssetFailureBehavior assetFailureBehavior, boolean allowFailure, boolean allowWarning) {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-task")
            .allowFailure(allowFailure)
            .allowWarning(allowWarning)
            // rendered value is a plain string, not JSON, so binding it as List<AssetIdentifier> fails
            .assets(new AssetsDeclaration(Property.ofValue(false), Property.ofExpression("{{ 'not-json' }}"), Property.ofValue(List.of()), Property.ofValue(assetFailureBehavior)))
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetOutputMissingIdWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-output-missing-id-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of()),
                    Property.ofValue(List.of(Custom.builder().namespace("io.kestra.tests").type("custom").build())),
                    Property.ofValue(assetFailureBehavior)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetOutputMalformedTtlWorkerTask() {
        Custom asset = Custom.builder().id("asset-with-bad-ttl").namespace("io.kestra.tests").type("custom").build();
        asset.setTtl("2026-09-15");
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-output-malformed-ttl-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of()),
                    Property.ofValue(List.of(asset)),
                    Property.ofValue(AssetFailureBehavior.WARN)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetInputMissingIdFromExpressionWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-input-missing-id-expression-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofExpression("{{ '[{\"namespace\":\"io.kestra.tests\",\"type\":\"custom\"}]' }}"),
                    Property.ofValue(List.of()),
                    Property.ofValue(assetFailureBehavior)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetOutputMissingIdFromExpressionWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-output-missing-id-expression-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of()),
                    Property.ofExpression("{{ '[{\"type\":\"io.kestra.core.models.assets.Custom\",\"namespace\":\"io.kestra.tests\"}]' }}"),
                    Property.ofValue(assetFailureBehavior)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask assetInputMissingIdWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        AssetEmissionFailure task = AssetEmissionFailure.builder()
            .type(AssetEmissionFailure.class.getName())
            .id("asset-input-missing-id-task")
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of(new AssetIdentifier(null, "io.kestra.tests", null, "custom"))),
                    Property.ofValue(List.of()),
                    Property.ofValue(assetFailureBehavior)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask unrelatedViolationWithValidAssetsWorkerTask() {
        UnrelatedViolation task = UnrelatedViolation.builder()
            .type(UnrelatedViolation.class.getName())
            .id("unrelated-violation-task")
            .count(Property.ofExpression("{{ 5 }}"))
            .assets(
                new AssetsDeclaration(
                    Property.ofValue(false),
                    Property.ofValue(List.of()),
                    Property.ofValue(List.of()),
                    Property.ofValue(AssetFailureBehavior.WARN)
                )
            )
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask taskFailsAndAssetEmissionFailsWorkerTask(AssetFailureBehavior assetFailureBehavior) {
        return taskFailsAndAssetEmissionFailsWorkerTask(assetFailureBehavior, false);
    }

    private WorkerTask taskFailsAndAssetEmissionFailsWorkerTask(AssetFailureBehavior assetFailureBehavior, boolean allowFailure) {
        AlwaysFail task = AlwaysFail.builder()
            .type(AlwaysFail.class.getName())
            .id("failing-asset-task")
            .allowFailure(allowFailure)
            // rendered value is a plain string, not JSON, so binding it as List<AssetIdentifier> fails
            .assets(new AssetsDeclaration(Property.ofValue(false), Property.ofExpression("{{ 'not-json' }}"), Property.ofValue(List.of()), Property.ofValue(assetFailureBehavior)))
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask failingTaskDeclaringAnOutput() {
        return failingTaskDeclaringAnOutput(null);
    }

    private WorkerTask failingTaskDeclaringAnOutput(AbstractRetry retry) {
        AlwaysFail task = AlwaysFail.builder()
            .type(AlwaysFail.class.getName())
            .id("failing-output-task")
            .retry(retry)
            .assets(new AssetsDeclaration(Property.ofValue(false), null, declaredOutputs(List.of(Map.of("id", "declared-output", "type", "custom"))), null))
            .build();

        return workerTaskFor(task);
    }

    private WorkerTask workerTaskFor(Task task) {
        Flow flow = Flow.builder()
            .id(IdUtils.create())
            .tenantId(MAIN_TENANT)
            .namespace("io.kestra.unit-test")
            .tasks(List.of(task))
            .build();

        Execution execution = TestsUtils.mockExecution(flow, Map.of());
        ResolvedTask resolvedTask = ResolvedTask.of(task);

        return WorkerTask.builder()
            .data(WorkerTaskData.from(runContextFactory.of(Map.of("key", "value"))))
            .task(task)
            .taskRun(TaskRun.of(execution, resolvedTask))
            .build();
    }

    private static List<WorkerTaskResult> drain(WorkerQueue<WorkerTaskResult> queue) throws InterruptedException {
        List<WorkerTaskResult> results = new ArrayList<>();
        WorkerTaskResult result;
        while ((result = queue.poll(Duration.ZERO)) != null) {
            results.add(result);
        }
        return results;
    }

    /**
     * A task that records the trace parent its run context holds while it runs.
     */
    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class CapturesTraceParent extends Task implements RunnableTask<VoidOutput> {
        static final AtomicReference<String> TRACE_PARENT = new AtomicReference<>();

        @Override
        public VoidOutput run(RunContext runContext) {
            TRACE_PARENT.set(runContext.getTraceParent());
            return null;
        }
    }

    /**
     * A tracer that makes a fixed worker span current around the job, like the default one does with the span it starts.
     */
    private static final class RecordingTracer implements Tracer {
        private static final String WORKER_TRACE_PARENT = "00-0af7651916cd43dd8448eb211c80319c-00f067aa0ba902b7-01";

        @Override
        public <V> V inCurrentContext(RunContext runContext, String spanName, Attributes additionalAttributes, Callable<V> callable) {
            Span span = Span.wrap(SpanContext.create("0af7651916cd43dd8448eb211c80319c", "00f067aa0ba902b7", TraceFlags.getSampled(), TraceState.getDefault()));
            try (Scope ignored = span.makeCurrent()) {
                return callable.call();
            }
        }

        @Override
        public <V> V inCurrentContext(RunContext runContext, String spanName, Callable<V> callable) {
            return inCurrentContext(runContext, spanName, null, callable);
        }

        @Override
        public <V> V inCurrentContext(Execution execution, String spanName, Callable<V> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V> V inCurrentContext(Execution execution, String spanName, Attributes additionalAttributes, Callable<V> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V> V inNewContext(Execution execution, String spanName, Callable<V> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V> V inNewContext(Execution execution, String spanName, Attributes additionalAttributes, Callable<V> callable) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A task that always fails on its own (throws when run), modeling e.g. a script container exiting
     * non-zero. Constructed and executed directly by the processor, so no plugin registration is needed.
     */
    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class AlwaysFail extends Task implements RunnableTask<VoidOutput> {
        @Override
        public VoidOutput run(RunContext runContext) {
            throw new RuntimeException("simulated task failure during shutdown drain");
        }
    }

    /**
     * A task that succeeds on its own, so only its asset declaration decides the outcome. Constructed and
     * executed directly by the processor, so no plugin registration is needed.
     */
    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class AssetEmissionFailure extends Task implements RunnableTask<VoidOutput> {
        @Override
        public VoidOutput run(RunContext runContext) {
            // null, not new VoidOutput(): the empty bean has no properties and Jackson's
            // FAIL_ON_EMPTY_BEANS would blow up when the processor serializes the output to a map
            return null;
        }
    }

    /**
     * A task that succeeds but leaves an invalid value on an unrelated property, by rendering it without
     * going through the validating {@code RunContextProperty}. The asset render's whole-bean validate
     * then reports that violation, which is not a malformed asset declaration.
     */
    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class UnrelatedViolation extends Task implements RunnableTask<VoidOutput> {
        private Property<@Min(10) Integer> count;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            Property.as(this.count, runContext, Integer.class);
            return null;
        }
    }

    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class LocksAnAsset extends Task implements RunnableTask<VoidOutput> {
        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            Asset asset = JacksonMapper.ofJson().convertValue(Map.of("id", "plugin-locked", "type", "custom"), Asset.class);
            runContext.assets().emit(new AssetEmit(List.of(), List.of(asset), true));
            return null;
        }
    }

    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class ProducesValue extends Task implements RunnableTask<ProducesValue.ValueOutput> {
        @Override
        public ValueOutput run(RunContext runContext) {
            return ValueOutput.builder().value("produced").build();
        }

        @Builder
        @Getter
        public static class ValueOutput implements Output {
            private final String value;
        }
    }

    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class EmitsWhileRunning extends Task implements RunnableTask<VoidOutput> {
        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            runContext.assets().emit(new AssetEmit(List.of(), List.of(Custom.builder().id("emitted").type("custom").build())));
            return null;
        }
    }

    @SuperBuilder
    @Getter
    @NoArgsConstructor
    public static class EmitsForADynamicTaskRun extends Task implements RunnableTask<VoidOutput> {
        @Builder.Default
        private boolean fail = false;

        private String parentTaskRunId;

        @Override
        public VoidOutput run(RunContext runContext) throws Exception {
            String parentTaskRunId = this.parentTaskRunId != null ? this.parentTaskRunId : runContext.render("{{ taskrun.id }}");
            TaskRun model = dynamicTaskRun(parentTaskRunId, "model." + "x".repeat(Task.ID_MAX_LENGTH));
            runContext.assets().emitFor(model, new AssetEmit(List.of(), List.of(Custom.builder().id("model").type("custom").build())));
            runContext.dynamicWorkerResult(List.of(WorkerTaskResult.builder().taskRun(model).build()));
            runContext.assets().emitFor(dynamicTaskRun(parentTaskRunId, "never.registered"), new AssetEmit(List.of(), List.of(Custom.builder().id("ghost").type("custom").build())));
            if (fail) {
                throw new IllegalStateException("The task failed.");
            }
            return null;
        }

        private static TaskRun dynamicTaskRun(String parentTaskRunId, String taskId) {
            return TaskRun.builder()
                .id(IdUtils.create())
                .namespace("io.kestra.unit-test")
                .flowId("flow")
                .executionId("execution")
                .taskId(taskId)
                .parentTaskRunId(parentTaskRunId)
                .state(new State().withState(State.Type.SUCCESS))
                .build();
        }
    }
}
