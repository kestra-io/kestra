package io.kestra.executor.events;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.DeliverEvent;
import io.kestra.core.events.EmittedEvent;
import io.kestra.core.events.Event;
import io.kestra.core.events.EventId;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKilled;
import io.kestra.core.models.executions.ExecutionKilledExecution;
import io.kestra.core.models.executions.TaskOutput;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowWithSource;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.WorkerTask;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.vnodes.VNodes;
import io.kestra.executor.testkit.Executions;
import io.kestra.executor.testkit.ExecutorTestHarness;
import io.kestra.executor.testkit.Flows;
import io.kestra.executor.testkit.Results;
import io.kestra.executor.testkit.ScriptedWorker;
import io.kestra.plugin.core.event.WaitForEvent;

import reactor.core.publisher.Flux;

import static io.kestra.executor.testkit.HarnessAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

class DeliverEventHandlingTest {
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
    private static final Map<String, Object> EVENT = Map.of("type", "com.acme.order.shipped", "subject", "order-1");

    private final ExecutorTestHarness harness = ExecutorTestHarness.create();

    @Test
    void shouldEmitRegistrationWhenWaitForEventCreated() {
        Execution execution = pausedExecution(waitForEvent(Property.ofExpression("order-{{ execution.id }}")));

        List<EmittedEvent> emitted = harness.emittedEventQueue().emitted();
        assertThat(emitted).hasSize(1);
        Event registration = emitted.getFirst().event();
        String subject = "order-" + execution.getId();
        assertThat(registration.type()).isEqualTo(EmittedEvent.WAITER_REGISTERED);
        assertThat(registration.subject()).isEqualTo(subject);
        assertThat(emitted.getFirst().key()).isEqualTo(subject);
        assertThat(registration.tenantId()).isEqualTo(execution.getTenantId());
        assertThat(registration.data())
            .containsEntry("executionId", execution.getId())
            .containsEntry("taskRunId", waitTaskRun(execution).getId())
            .containsEntry("partitionKey", subject)
            .containsEntry("types", List.of("com.acme.order.shipped"))
            .containsEntry("failOn", List.of("com.acme.order.cancelled"))
            .containsEntry("vNode", VNodes.computeVNode(16, subject));
    }

    @Test
    void shouldRegisterWithStoredSubjectWhenSubjectRendersDifferentlyEachTime() throws Exception {
        WaitForEvent waitForEvent = spy(waitForEvent(Property.ofValue("order-1")));
        doReturn("order-first", "order-second").when(waitForEvent).renderSubject(any());
        FlowWithSource flow = Flows.of(waitForEvent);
        Execution execution = Executions.created(flow);
        TaskRun taskRun = TaskRun.of(execution, ResolvedTask.of(waitForEvent));
        execution = execution.toBuilder().taskRunList(new ArrayList<>(List.of(taskRun))).build();

        harness.executorService().pausableCreated(flow, execution, waitForEvent, taskRun, harness.runContextFactory().of(flow, waitForEvent, execution, taskRun));

        Event registration = harness.emittedEventQueue().emitted().getFirst().event();
        assertThat(outputs(taskRun)).containsEntry(WaitForEvent.OUTPUT_SUBJECT, "order-first");
        assertThat(registration.subject()).isEqualTo("order-first");
        assertThat(registration.data()).containsEntry("partitionKey", "order-first").containsEntry("vNode", VNodes.computeVNode(16, "order-first"));
    }

    @Test
    void shouldCompletePausedTaskRunWhenEventDelivered() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));

        harness.step(deliver(execution, false));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.SUCCESS);
        assertThat(outputs(waitTaskRun(execution)))
            .containsEntry(WaitForEvent.OUTPUT_SUBJECT, "order-1")
            .containsEntry(WaitForEvent.OUTPUT_EVENT, EVENT)
            .containsEntry(WaitForEvent.OUTPUT_FAILED, false);
        assertReleased(execution);
    }

    @Test
    void shouldFailPausedTaskRunWhenFailOnDelivered() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));

        harness.step(deliver(execution, true));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.FAILED);
        assertThat(waitTaskRun(execution).getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(outputs(waitTaskRun(execution))).containsEntry(WaitForEvent.OUTPUT_FAILED, true);
    }

    @Test
    void shouldRecordEventWhenTaskRunStillRunning() {
        FlowWithSource flow = Flows.of(waitForEvent(Property.ofValue("order-1")).toBuilder().tasks(List.of(Flows.log("request"))).build());
        harness.registerFlow(flow);
        Execution execution = Executions.created(flow);
        harness.run(execution, task -> null);
        WorkerTask request = (WorkerTask) harness.workerJobEventQueue().emittedMessages().getFirst().job();

        harness.step(deliver(execution, false));
        assertThat(waitTaskRun(execution).getState().getCurrent()).isEqualTo(State.Type.RUNNING);
        assertThat(emittedTypes()).containsExactly(EmittedEvent.WAITER_REGISTERED);
        harness.run(List.of(Results.success(request, T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.SUCCESS);
        assertThat(waitTaskRun(execution).getState().getHistories()).extracting(State.History::getState).doesNotContain(State.Type.PAUSED);
        assertThat(outputs(waitTaskRun(execution))).containsEntry(WaitForEvent.OUTPUT_EVENT, EVENT);
        assertReleased(execution);
    }

    @Test
    void shouldKeepFirstEventWhenSecondDeliveredWhileTaskRunStillRunning() {
        FlowWithSource flow = Flows.of(waitForEvent(Property.ofValue("order-1")).toBuilder().tasks(List.of(Flows.log("request"))).build());
        harness.registerFlow(flow);
        Execution execution = Executions.created(flow);
        harness.run(execution, task -> null);
        WorkerTask request = (WorkerTask) harness.workerJobEventQueue().emittedMessages().getFirst().job();

        harness.step(deliver(execution, false));
        harness.step(deliver(execution, true));
        harness.run(List.of(Results.success(request, T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.SUCCESS);
        assertThat(outputs(waitTaskRun(execution))).containsEntry(WaitForEvent.OUTPUT_FAILED, false);
    }

    @Test
    void shouldIgnoreDeliveryWhenTaskRunTerminated() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));
        harness.step(deliver(execution, false));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        harness.step(deliver(execution, true));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.SUCCESS);
        assertThat(outputs(waitTaskRun(execution))).containsEntry(WaitForEvent.OUTPUT_FAILED, false);
        assertReleased(execution);
    }

    @Test
    void shouldIgnoreDeliveryWhenTaskRunAlreadyResumedWithoutEvent() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")).toBuilder().errors(List.of(Flows.log("handle"))).build());
        harness.tickExecutionDelays(Instant.now().plus(Duration.ofHours(2)));
        harness.run(List.of(), task -> null);
        WorkerTask handle = (WorkerTask) harness.workerJobEventQueue().emittedMessages().getLast().job();
        assertThat(handle.getTaskRun().getTaskId()).isEqualTo("handle");

        harness.step(deliver(execution, false));
        harness.run(List.of(Results.success(handle, T0)), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.FAILED);
        assertThat(outputs(waitTaskRun(execution))).doesNotContainKey(WaitForEvent.OUTPUT_EVENT);
    }

    @Test
    void shouldIgnoreDeliveryWhenTenantDiffers() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));
        DeliverEvent delivery = deliver(execution, false);

        harness.step(new DeliverEvent("other", delivery.namespace(), delivery.flowId(), delivery.executionId(), delivery.taskRunId(), EVENT, false, Instant.now(), EventId.create()));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.PAUSED);
        assertThat(outputs(waitTaskRun(execution))).doesNotContainKey(WaitForEvent.OUTPUT_EVENT);
    }

    @Test
    void shouldEmitReleaseWhenWaitForEventTimesOut() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));

        harness.tickExecutionDelays(Instant.now().plus(Duration.ofHours(2)));
        harness.run(List.of(), ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.FAILED);
        assertReleased(execution);
    }

    @Test
    void shouldEmitReleaseWhenPausedWaitForEventKilled() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));
        doReturn(Flux.empty()).when(harness.executionService()).killSubflowExecutions(any(), any());

        harness.run(
            List.of(ExecutionKilledExecution.builder().state(ExecutionKilled.State.REQUESTED).executionId(execution.getId()).tenantId(execution.getTenantId()).build()),
            ScriptedWorker.succeeding(T0)
        );

        assertThat(harness).hasExecutionInState(execution, State.Type.KILLED);
        assertReleased(execution);
    }

    @Test
    void shouldStillKillExecutionWhenReleasePublishFails() {
        Execution execution = pausedExecution(waitForEvent(Property.ofValue("order-1")));
        doReturn(Flux.empty()).when(harness.executionService()).killSubflowExecutions(any(), any());
        harness.emittedEventQueue().failWith(new IllegalStateException("queue unavailable"));

        harness.run(
            List.of(ExecutionKilledExecution.builder().state(ExecutionKilled.State.REQUESTED).executionId(execution.getId()).tenantId(execution.getTenantId()).build()),
            ScriptedWorker.succeeding(T0)
        );

        assertThat(harness).hasExecutionInState(execution, State.Type.KILLED);
    }

    @Test
    void shouldEmitReleaseWhenChildrenFail() {
        FlowWithSource flow = Flows.of(waitForEvent(Property.ofValue("order-1")).toBuilder().tasks(List.of(Flows.log("request"))).build());
        harness.registerFlow(flow);
        Execution execution = Executions.created(flow);

        harness.run(execution, ScriptedWorker.failing("request", T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.FAILED);
        assertReleased(execution);
    }

    @Test
    void shouldFailTaskRunWhenSubjectExceedsLimit() {
        FlowWithSource flow = Flows.of(waitForEvent(Property.ofValue("x".repeat(251))), Flows.log("after"));
        harness.registerFlow(flow);
        Execution execution = Executions.created(flow);

        harness.run(execution, ScriptedWorker.succeeding(T0));

        assertThat(harness).hasExecutionInState(execution, State.Type.FAILED);
        assertThat(waitTaskRun(execution).getState().getCurrent()).isEqualTo(State.Type.FAILED);
        assertThat(harness.emittedEventQueue().emitted()).isEmpty();
        assertThat(harness.logs()).anySatisfy(
            log -> assertThat(log.getMessage())
                .contains("The subject of the WaitForEvent task 'wait' is 251 characters long, but a subject cannot exceed 250 characters.")
        );
    }

    private Execution pausedExecution(Task waitForEvent) {
        FlowWithSource flow = Flows.of(waitForEvent);
        harness.registerFlow(flow);
        Execution execution = Executions.created(flow);
        harness.run(execution, ScriptedWorker.succeeding(T0));
        assertThat(harness).hasExecutionInState(execution, State.Type.PAUSED);
        return execution;
    }

    private static WaitForEvent waitForEvent(Property<String> subject) {
        return WaitForEvent.builder()
            .id("wait")
            .type(WaitForEvent.class.getName())
            .timeout(Property.ofValue(Duration.ofHours(1)))
            .on(
                WaitForEvent.On.builder()
                    .types(List.of("com.acme.order.shipped"))
                    .failOn(List.of("com.acme.order.cancelled"))
                    .subject(subject)
                    .build()
            )
            .build();
    }

    private DeliverEvent deliver(Execution execution, boolean failed) {
        return new DeliverEvent(
            execution.getTenantId(),
            execution.getNamespace(),
            execution.getFlowId(),
            execution.getId(),
            waitTaskRun(execution).getId(),
            EVENT,
            failed,
            Instant.now(),
            EventId.create()
        );
    }

    private TaskRun waitTaskRun(Execution execution) {
        return harness.executionStateStore().findByIdWithoutAcl(execution.getId()).findTaskRunsByTaskId("wait").getFirst();
    }

    private Map<String, Object> outputs(TaskRun taskRun) {
        return harness.taskOutputRepository().findById(taskRun.getTenantId(), taskRun.getId())
            .map(DeliverEventHandlingTest::read)
            .orElse(Map.of());
    }

    private static Map<String, Object> read(TaskOutput output) {
        try {
            return JacksonMapper.ofIon().readValue(output.value(), JacksonMapper.MAP_TYPE_REFERENCE);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> emittedTypes() {
        return harness.emittedEventQueue().emitted().stream().map(emitted -> emitted.event().type()).toList();
    }

    private void assertReleased(Execution execution) {
        assertThat(emittedTypes()).containsExactly(EmittedEvent.WAITER_REGISTERED, EmittedEvent.WAITER_RELEASED);
        Event release = harness.emittedEventQueue().emitted().getLast().event();
        assertThat(release.subject()).isEqualTo("order-1");
        assertThat(release.producer().taskRunId()).isEqualTo(waitTaskRun(execution).getId());
    }
}
