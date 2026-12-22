package io.kestra.plugin.core.event;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.kestra.core.events.ExternalEvents;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.validations.ModelValidator;
import io.kestra.core.runners.ExecutionDelay;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.plugin.core.debug.Return;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest
class WaitForEventTest {
    private static final String WAIT_TASK_RUN_ID = "waitTaskRun";
    private static final Duration TIMEOUT = Duration.ofHours(1);
    private static final Map<String, Object> EVENT = Map.of("type", "com.acme.order.shipped", "subject", "order-1");

    @Inject
    private RunContextFactory runContextFactory;

    @Inject
    private ModelValidator modelValidator;

    @Test
    void shouldPauseWhenChildrenFinishedWithoutEvent() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        TaskRun waitTaskRun = waitTaskRun(State.Type.RUNNING);
        Execution execution = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(wait.resolveState(runContext(null), execution, waitTaskRun)).contains(State.Type.PAUSED);
        assertThat(wait.resolveNexts(runContext(null), execution, waitTaskRun)).isEmpty();
    }

    @Test
    void shouldPauseWhenNoChildTasks() throws Exception {
        WaitForEvent wait = waitForEvent();
        TaskRun waitTaskRun = waitTaskRun(State.Type.RUNNING);
        Execution execution = execution(waitTaskRun);

        assertThat(wait.resolveState(runContext(null), execution, waitTaskRun)).contains(State.Type.PAUSED);
    }

    @Test
    void shouldSucceedWhenEventRecordedBeforeChildrenFinished() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        TaskRun waitTaskRun = waitTaskRun(State.Type.RUNNING);
        RunContext runContext = runContext(false);

        Execution running = execution(waitTaskRun, childTaskRun("a", State.Type.RUNNING));
        assertThat(wait.resolveState(runContext, running, waitTaskRun)).isEmpty();

        Execution finished = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));
        assertThat(wait.resolveState(runContext, finished, waitTaskRun)).contains(State.Type.SUCCESS);
        assertThat(wait.outputs(runContext).getEvent()).isEqualTo(EVENT);
    }

    @Test
    void shouldFailWhenFailOnEventRecorded() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        TaskRun waitTaskRun = waitTaskRun(State.Type.RUNNING);
        Execution execution = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(wait.resolveState(runContext(true), execution, waitTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldSucceedWhenResumedWithEvent() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        TaskRun waitTaskRun = resumedTaskRun();
        Execution execution = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(wait.resolveState(runContext(false), execution, waitTaskRun)).contains(State.Type.SUCCESS);
    }

    @Test
    void shouldFailWhenResumedWithoutEvent() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        TaskRun waitTaskRun = resumedTaskRun();
        Execution execution = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));

        assertThat(wait.resolveState(runContext(null), execution, waitTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldFailWithoutRenderingSubjectAgainWhenTimedOut() throws Exception {
        WaitForEvent wait = withOn(WaitForEvent.On.builder().types(List.of("com.acme.order.shipped")).subject(Property.ofExpression("{{ outputs.missing.value }}")).build());
        TaskRun waitTaskRun = resumedTaskRun();

        assertThat(wait.resolveState(runContext(null), execution(waitTaskRun), waitTaskRun)).contains(State.Type.FAILED);
    }

    @Test
    void shouldStoreRenderedSubjectWhenCreated() throws Exception {
        WaitForEvent wait = withOn(WaitForEvent.On.builder().types(List.of("com.acme.order.shipped")).subject(Property.ofExpression("order-{{ taskrun.id }}")).build());

        assertThat(wait.created(null, null, waitTaskRun(State.Type.CREATED), runContext(null))).isEqualTo(Map.of(WaitForEvent.OUTPUT_SUBJECT, "order-" + WAIT_TASK_RUN_ID));
    }

    @Test
    void shouldRejectSubjectLongerThanLimitWhenCreated() {
        WaitForEvent wait = withOn(WaitForEvent.On.builder().types(List.of("com.acme.order.shipped")).subject(Property.ofValue("x".repeat(251))).build());

        assertThatThrownBy(() -> wait.created(null, null, waitTaskRun(State.Type.CREATED), runContext(null)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The subject of the WaitForEvent task 'wait' is 251 characters long, but a subject cannot exceed 250 characters.");
    }

    @Test
    void shouldRejectBlankSubjectWhenCreated() {
        WaitForEvent wait = withOn(WaitForEvent.On.builder().types(List.of("com.acme.order.shipped")).subject(Property.ofExpression("{{ ' ' }}")).build());

        assertThatThrownBy(() -> wait.created(null, null, waitTaskRun(State.Type.CREATED), runContext(null)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The subject of the WaitForEvent task 'wait' rendered to an empty value, but a subject is required to receive an event.");
    }

    @Test
    void shouldRunErrorsWhenResumedWithoutEvent() throws Exception {
        WaitForEvent wait = waitForEvent(child("a")).toBuilder().errors(List.of(child("onError"))).build();
        TaskRun waitTaskRun = resumedTaskRun();
        Execution execution = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));

        List<NextTaskRun> nexts = wait.resolveNexts(runContext(null), execution, waitTaskRun);

        assertThat(nexts).extracting(next -> next.getTask().getId()).containsExactly("onError");
        assertThat(wait.resolveState(runContext(null), execution, waitTaskRun)).isEmpty();
    }

    @Test
    void shouldRunChildrenSequentiallyWhenRunning() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"), child("b"));
        TaskRun waitTaskRun = waitTaskRun(State.Type.RUNNING);

        List<NextTaskRun> first = wait.resolveNexts(runContext(null), execution(waitTaskRun), waitTaskRun);
        assertThat(first).extracting(next -> next.getTask().getId()).containsExactly("a");

        Execution running = execution(waitTaskRun, childTaskRun("a", State.Type.RUNNING));
        assertThat(wait.resolveNexts(runContext(null), running, waitTaskRun)).isEmpty();

        Execution afterFirst = execution(waitTaskRun, childTaskRun("a", State.Type.SUCCESS));
        List<NextTaskRun> second = wait.resolveNexts(runContext(null), afterFirst, waitTaskRun);
        assertThat(second).extracting(next -> next.getTask().getId()).containsExactly("b");
    }

    @Test
    void shouldReturnTimeoutDelayWhenPaused() throws Exception {
        WaitForEvent wait = waitForEvent(child("a"));
        Instant pausedAt = Instant.now();
        TaskRun pausedTaskRun = taskRun(
            new State.History(State.Type.CREATED, pausedAt.minus(Duration.ofMinutes(10))),
            new State.History(State.Type.RUNNING, pausedAt.minus(Duration.ofMinutes(10))),
            new State.History(State.Type.PAUSED, pausedAt)
        );

        Optional<ExecutionDelay> delay = wait.pauseDelay(pausedTaskRun, runContext(null));

        assertThat(delay).isPresent();
        assertThat(delay.get().getDate()).isBetween(Instant.now().plus(TIMEOUT).minusSeconds(1), Instant.now().plus(TIMEOUT));
        assertThat(delay.get().getState()).isEqualTo(State.Type.FAILED);
        assertThat(delay.get().getDelayType()).isEqualTo(ExecutionDelay.DelayType.RESUME_FLOW);
        assertThat(delay.get().getTaskRunId()).isEqualTo(WAIT_TASK_RUN_ID);
    }

    @Test
    void shouldRejectReservedOrMissingConfigurationWhenValidated() {
        assertThat(modelValidator.isValid(waitForEvent())).isEmpty();
        assertThat(modelValidator.isValid(withOn(on(List.of("com.acme.order.*"), List.of("com.acme.order.cancelled"))))).isEmpty();
        assertThat(modelValidator.isValid(withOn(on(List.of("kestra.flow.created"), null)))).isPresent();
        assertThat(modelValidator.isValid(withOn(on(List.of("com.acme.order.shipped"), List.of("kestra.flow.failed"))))).isPresent();
        assertThat(modelValidator.isValid(withOn(on(List.of("Not A Type"), null)))).isPresent();
        assertThat(modelValidator.isValid(withOn(on(List.of(), null)))).isPresent();
        assertThat(modelValidator.isValid(waitForEvent().toBuilder().timeout(null).build())).isPresent();
    }

    @Test
    void shouldValidateExternalTenantsWhenValidated() {
        assertThat(modelValidator.isValid(withOn(onExternal(List.of("sales", "partner_*"))))).isEmpty();
        assertThat(modelValidator.isValid(withOn(onExternal(List.of("Not A Tenant"))))).isPresent();
        assertThat(modelValidator.isValid(withOn(onExternal(List.of())))).isPresent();
    }

    private static WaitForEvent.On onExternal(List<String> tenants) {
        return WaitForEvent.On.builder()
            .types(List.of("com.acme.order.shipped"))
            .subject(Property.ofValue("order-1"))
            .external(ExternalEvents.builder().tenants(tenants).build())
            .build();
    }

    private static WaitForEvent waitForEvent(Task... tasks) {
        return WaitForEvent.builder()
            .id("wait")
            .type(WaitForEvent.class.getName())
            .on(on(List.of("com.acme.order.shipped"), List.of("com.acme.order.cancelled")))
            .timeout(Property.ofValue(TIMEOUT))
            .tasks(tasks.length == 0 ? null : List.of(tasks))
            .build();
    }

    private static WaitForEvent withOn(WaitForEvent.On on) {
        return waitForEvent().toBuilder().on(on).build();
    }

    private static WaitForEvent.On on(List<String> types, List<String> failOn) {
        return WaitForEvent.On.builder()
            .types(types)
            .failOn(failOn)
            .subject(Property.ofValue("order-1"))
            .build();
    }

    private static Task child(String id) {
        return Return.builder().id(id).type(Return.class.getName()).format(Property.ofValue(id)).build();
    }

    private static TaskRun waitTaskRun(State.Type current) {
        Instant now = Instant.now();
        return taskRun(new State.History(State.Type.CREATED, now), new State.History(current, now));
    }

    private static TaskRun resumedTaskRun() {
        Instant now = Instant.now();
        return taskRun(
            new State.History(State.Type.CREATED, now),
            new State.History(State.Type.RUNNING, now),
            new State.History(State.Type.PAUSED, now),
            new State.History(State.Type.RUNNING, now)
        );
    }

    private static TaskRun taskRun(State.History... histories) {
        return TaskRun.builder()
            .id(WAIT_TASK_RUN_ID)
            .executionId("execution")
            .namespace("io.kestra.tests")
            .flowId("wait-for-event")
            .taskId("wait")
            .state(new State(histories[histories.length - 1].getState(), new ArrayList<>(List.of(histories))))
            .build();
    }

    private static TaskRun childTaskRun(String taskId, State.Type state) {
        return TaskRun.builder()
            .id(taskId + "TaskRun")
            .executionId("execution")
            .namespace("io.kestra.tests")
            .flowId("wait-for-event")
            .taskId(taskId)
            .parentTaskRunId(WAIT_TASK_RUN_ID)
            .state(new State(state))
            .build();
    }

    private static Execution execution(TaskRun... taskRuns) {
        return Execution.builder()
            .id("execution")
            .namespace("io.kestra.tests")
            .flowId("wait-for-event")
            .state(new State(State.Type.RUNNING))
            .taskRunList(new ArrayList<>(List.of(taskRuns)))
            .build();
    }

    private RunContext runContext(Boolean failed) {
        Map<String, Object> outputs = new HashMap<>();
        if (failed != null) {
            outputs.put(WaitForEvent.OUTPUT_EVENT, EVENT);
            outputs.put(WaitForEvent.OUTPUT_FAILED, failed);
        }
        return runContextFactory.of(
            Map.of(
                "task", Map.of("id", "wait"),
                "taskrun", Map.of("id", WAIT_TASK_RUN_ID),
                "outputs", Map.of("wait", outputs)
            )
        );
    }
}
