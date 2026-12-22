package io.kestra.plugin.core.event;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.kestra.core.events.Event;
import io.kestra.core.events.EventTypes;
import io.kestra.core.events.ExternalEvents;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.hierarchies.AbstractGraph;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.hierarchies.GraphTask;
import io.kestra.core.models.hierarchies.RelationType;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.FlowableTask;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.ExecutionDelay;
import io.kestra.core.runners.FlowableUtils;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.DateUtils;
import io.kestra.core.utils.GraphUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.plugin.core.flow.PausableTask;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder(toBuilder = true)
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Wait for an event about a subject.",
    description = """
        Runs the optional `tasks`, then pauses the execution until an event whose subject is `on.subject` and whose type matches `on.types` or `on.failOn` is emitted in the same tenant, or in another tenant that `on.external` accepts.

        A type in `on.types` ends the task in SUCCESS, a type in `on.failOn` ends it in FAILED. An event emitted while `tasks` are still running is kept, and the task ends as soon as they finish. Types are exact, such as `sales.order.shipped`, or prefixes ending with `.*`; types starting with `kestra.` are reserved.

        `timeout` is required and counts from the pause: when no matching event arrives in time, the task fails. Resuming the task manually also ends it in FAILED, since only an event can complete it. Restarting an execution after this task timed out fails the task again immediately rather than waiting again: re-run the flow instead.

        The received event is exposed under `outputs.<task id>.event`, and `outputs.<task id>.failed` tells whether its type matched `on.failOn`; both are null when no event arrived."""
)
@Plugin(
    examples = {
        @Example(
            title = "Ask another flow to ship an order, and wait for its reply on a subject only this execution knows.",
            full = true,
            code = """
                id: order_fulfillment
                namespace: company.sales

                inputs:
                  - id: order_id
                    type: STRING

                tasks:
                  - id: wait_for_shipment
                    type: io.kestra.plugin.core.event.WaitForEvent
                    timeout: PT1H
                    on:
                      types: shipping.order.shipped
                      failOn: shipping.order.rejected
                      subject: "{{ execution.id }}"
                    tasks:
                      - id: request_shipment
                        type: io.kestra.plugin.core.event.Emit
                        event:
                          type: sales.order.ready
                          subject: "{{ execution.id }}"
                          data:
                            orderId: "{{ inputs.order_id }}"

                  - id: log
                    type: io.kestra.plugin.core.log.Log
                    message: "Order shipped with tracking number {{ outputs.wait_for_shipment.event.data.trackingNumber }}"
                """
        ),
        @Example(
            title = "Reply to the request above from the shipping flow, on the subject of the request.",
            full = true,
            code = """
                id: ship_order
                namespace: company.shipping

                tasks:
                  - id: reply
                    type: io.kestra.plugin.core.event.Emit
                    event:
                      type: shipping.order.shipped
                      subject: "{{ trigger.event.subject }}"
                      data:
                        trackingNumber: "TRACK-{{ trigger.event.data.orderId }}"

                triggers:
                  - id: on_order_ready
                    type: io.kestra.plugin.core.trigger.Event
                    on:
                      types: sales.order.ready
                """
        )
    }
)
public class WaitForEvent extends Task implements FlowableTask<WaitForEvent.Output>, PausableTask {
    public static final String OUTPUT_EVENT = "event";
    public static final String OUTPUT_FAILED = "failed";
    public static final String OUTPUT_SUBJECT = "subject";

    @NotNull
    @Valid
    @Schema(title = "The event to wait for.")
    private On on;

    @Schema(
        title = "Tasks executed before the execution pauses.",
        description = "Typically the tasks that send the request whose reply is awaited. An event emitted while they run is not lost."
    )
    @PluginProperty
    private List<@Valid Task> tasks;

    protected List<@Valid Task> errors;

    @JsonProperty("finally")
    @Getter(AccessLevel.NONE)
    protected List<@Valid Task> _finally;

    @Override
    public List<Task> getFinally() {
        return this._finally;
    }

    @AssertTrue(message = "The 'timeout' property is required on a WaitForEvent task.")
    boolean isTimeoutSet() {
        return this.getTimeout() != null;
    }

    @Override
    public AbstractGraph tasksTree(Execution execution, TaskRun taskRun, List<String> parentValues) throws IllegalVariableEvaluationException {
        if (ListUtils.isEmpty(this.tasks) && ListUtils.isEmpty(this.errors) && ListUtils.isEmpty(this._finally)) {
            return new GraphTask(this, taskRun, parentValues, RelationType.SEQUENTIAL);
        }

        GraphCluster subGraph = new GraphCluster(this, taskRun, parentValues, RelationType.SEQUENTIAL);
        GraphUtils.sequential(subGraph, ListUtils.emptyOnNull(this.tasks), this.errors, this._finally, taskRun, execution);
        return subGraph;
    }

    @Override
    public List<Task> allChildTasks() {
        return ListUtils.concat(this.tasks, this.errors, this._finally);
    }

    @Override
    public List<ResolvedTask> childTasks(RunContext runContext, TaskRun parentTaskRun) {
        return ListUtils.emptyOnNull(FlowableUtils.resolveTasks(this.tasks, parentTaskRun));
    }

    @Override
    public List<NextTaskRun> resolveNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (parentTaskRun.getState().getCurrent() == State.Type.PAUSED) {
            return List.of();
        }

        List<ResolvedTask> childTasks = this.childTasks(runContext, parentTaskRun);
        List<ResolvedTask> errorTasks = FlowableUtils.resolveTasks(this.errors, parentTaskRun);
        List<ResolvedTask> finallyTasks = FlowableUtils.resolveTasks(this._finally, parentTaskRun);

        Optional<State.Type> childrenState = this.childrenState(runContext, execution, parentTaskRun);
        if (childrenState.isEmpty()) {
            return FlowableUtils.resolveSequentialNexts(execution, childTasks, errorTasks, null, parentTaskRun);
        }
        if (childrenState.get().isTerminatedInError()) {
            return FlowableUtils.resolveSequentialNexts(execution, childTasks, errorTasks, finallyTasks, parentTaskRun);
        }

        Optional<State.Type> outcome = this.outcome(runContext, parentTaskRun);
        if (outcome.isEmpty()) {
            return List.of();
        }
        return FlowableUtils.resolveSequentialNexts(execution, childTasks, errorTasks, finallyTasks, parentTaskRun, outcome.get());
    }

    @Override
    public Optional<State.Type> resolveState(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        List<ResolvedTask> childTasks = this.childTasks(runContext, parentTaskRun);
        List<ResolvedTask> errorTasks = FlowableUtils.resolveTasks(this.errors, parentTaskRun);
        List<ResolvedTask> finallyTasks = FlowableUtils.resolveTasks(this._finally, parentTaskRun);

        Optional<State.Type> childrenState = this.childrenState(runContext, execution, parentTaskRun);
        if (childrenState.isEmpty()) {
            return Optional.empty();
        }
        if (childrenState.get().isTerminatedInError()) {
            return FlowableUtils.resolveState(execution, childTasks, errorTasks, finallyTasks, parentTaskRun, runContext, this.isAllowFailure(), this.isAllowWarning());
        }

        Optional<State.Type> outcome = this.outcome(runContext, parentTaskRun);
        if (outcome.isEmpty()) {
            return Optional.of(State.Type.PAUSED);
        }

        Optional<State.Type> state = FlowableUtils.resolveState(
            execution,
            childTasks,
            errorTasks,
            finallyTasks,
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning(),
            outcome.get()
        );
        if (state.isPresent() && state.get().isTerminated() && state.get() != State.Type.KILLED && this.event(runContext) == null) {
            this.logTimeout(runContext);
        }
        return state;
    }

    @Override
    public Output outputs(RunContext runContext) {
        Map<String, Object> current = MapUtils.emptyOnNull(runContext.currentOutput());
        Map<String, Object> event = this.event(runContext);
        return Output.builder()
            .subject((String) current.get(OUTPUT_SUBJECT))
            .event(event)
            .failed(event == null ? null : Boolean.TRUE.equals(current.get(OUTPUT_FAILED)))
            .build();
    }

    @Override
    public List<Input<?>> resumeInputs() {
        return List.of();
    }

    @Override
    public Map<String, Object> resumeOutputs(Map<String, Object> inputs, Resumed resumed, @Nullable Decision decision) {
        return Map.of();
    }

    @Override
    public Map<String, Object> created(FlowInterface flow, Execution execution, TaskRun taskRun, RunContext runContext) throws IllegalVariableEvaluationException {
        return Map.of(OUTPUT_SUBJECT, this.renderSubject(runContext));
    }

    /** The rendered {@code on.subject}, which keys the waiter; throws when it is blank or too long to be stored. */
    public String renderSubject(RunContext runContext) throws IllegalVariableEvaluationException {
        String subject = runContext.render(this.on.getSubject()).as(String.class).orElse("");
        if (subject.isBlank()) {
            throw new IllegalArgumentException(
                "The subject of the WaitForEvent task '%s' rendered to an empty value, but a subject is required to receive an event.".formatted(this.getId())
            );
        }
        if (subject.length() > Event.MAX_SUBJECT_LENGTH) {
            throw new IllegalArgumentException(
                "The subject of the WaitForEvent task '%s' is %d characters long, but a subject cannot exceed %d characters.".formatted(
                    this.getId(),
                    subject.length(),
                    Event.MAX_SUBJECT_LENGTH
                )
            );
        }
        return subject;
    }

    @Override
    public State.Type resumedTaskRunState(State.Type newState) {
        return switch (newState) {
            case CANCELLED -> State.Type.CANCELLED;
            case KILLING -> State.Type.KILLED;
            default -> State.Type.RUNNING;
        };
    }

    @Override
    public Optional<ExecutionDelay> pauseDelay(TaskRun taskRun, RunContext runContext) throws IllegalVariableEvaluationException, InternalException {
        Duration timeout = runContext.render(this.getTimeout()).as(Duration.class).orElse(null);
        if (timeout == null) {
            return Optional.empty();
        }

        return Optional.of(
            ExecutionDelay.builder()
                .taskRunId(taskRun.getId())
                .executionId(taskRun.getExecutionId())
                .date(DateUtils.plusOrThrow(taskRun.getState().maxDate(), timeout))
                .state(State.Type.FAILED)
                .delayType(ExecutionDelay.DelayType.RESUME_FLOW)
                .build()
        );
    }

    // finally is held back: it only runs once the event or the timeout ends the task
    private Optional<State.Type> childrenState(RunContext runContext, Execution execution, TaskRun parentTaskRun) {
        return FlowableUtils.resolveSequentialState(
            execution,
            this.childTasks(runContext, parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            null,
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning()
        );
    }

    private Optional<State.Type> outcome(RunContext runContext, TaskRun parentTaskRun) {
        if (this.event(runContext) != null) {
            return Optional.of(Boolean.TRUE.equals(runContext.currentOutput().get(OUTPUT_FAILED)) ? State.Type.FAILED : State.Type.SUCCESS);
        }
        boolean paused = parentTaskRun.getState().getHistories().stream().anyMatch(history -> history.getState() == State.Type.PAUSED);
        return paused ? Optional.of(State.Type.FAILED) : Optional.empty();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> event(RunContext runContext) {
        Map<String, Object> current = runContext.currentOutput();
        return current == null ? null : (Map<String, Object>) current.get(OUTPUT_EVENT);
    }

    private void logTimeout(RunContext runContext) throws IllegalVariableEvaluationException {
        Object subject = MapUtils.emptyOnNull(runContext.currentOutput()).get(OUTPUT_SUBJECT);
        Duration timeout = runContext.render(this.getTimeout()).as(Duration.class).orElse(null);
        runContext.logger().error(
            "No event of type {} was received for subject '{}' within the timeout of {}.",
            this.on.getTypes(),
            subject,
            timeout
        );
    }

    @SuperBuilder
    @NoArgsConstructor
    @Getter
    @ToString
    @EqualsAndHashCode
    public static class On {
        @NotEmpty
        @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
        @Schema(
            title = "The event types that end the task in SUCCESS.",
            description = "Exact types such as `sales.order.shipped`, or prefixes ending with `.*` such as `sales.order.*`. Types starting with `kestra.` are reserved."
        )
        private List<String> types;

        @Nullable
        @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
        @Schema(
            title = "The event types that end the task in FAILED.",
            description = "Same syntax as `types`."
        )
        private List<String> failOn;

        @NotNull
        @Schema(
            title = "The subject of the awaited event.",
            description = "Only an event emitted with this exact subject ends the wait. Use a value the other side cannot guess, such as an execution id."
        )
        private Property<String> subject;

        @Nullable
        @Valid
        @Schema(
            title = "The events of other tenants to accept.",
            description = "Without this block, only events emitted in the same tenant are accepted, even when an Event Share delivers others."
        )
        private ExternalEvents external;

        @AssertTrue(message = "Each type in 'types' and 'failOn' must be a valid event type, optionally ending with '.*', and must not start with 'kestra.'.")
        boolean isTypesValid() {
            return ListUtils.emptyOnNull(types).stream().allMatch(EventTypes::isValidPattern)
                && ListUtils.emptyOnNull(failOn).stream().allMatch(EventTypes::isValidPattern);
        }
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "The rendered subject the task waited on.")
        private final String subject;

        @Schema(title = "The event that ended the wait.")
        private final Map<String, Object> event;

        @Schema(title = "True when the event type matched `on.failOn`.")
        private final Boolean failed;
    }
}
