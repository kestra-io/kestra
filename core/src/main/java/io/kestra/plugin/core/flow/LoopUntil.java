package io.kestra.plugin.core.flow;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.hierarchies.AbstractGraph;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.hierarchies.RelationType;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.FlowableUtils;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.GraphUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.TruthUtils;
import io.kestra.core.utils.TypeConverter;

import io.swagger.v3.oas.annotations.media.Schema;
import org.hibernate.validator.constraints.time.DurationMin;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Repeat tasks until a condition becomes true.",
    description = """
        Runs the child tasks in a loop, evaluating `condition` after each iteration. Condition is rendered and coerced to boolean; loop stops when true or when `maxIterations`/`maxDuration` in `checkFrequency` are hit (optionally failing via `failOnMaxReached`).

        Iteration count and outputs are available under `outputs.loop.*` for conditions or downstream use."""
)
@Plugin(
    examples = {
        @Example(
            full = true,
            title = "Run a task until it returns a specific value. Note how you don't need to take care of incrementing the iteration count. The task will loop and keep track of the iteration outputs behind the scenes — you only need to specify the exit condition for the loop.",
            code = """
                id: loop_until
                namespace: company.team

                tasks:
                  - id: loop
                    type: io.kestra.plugin.core.flow.LoopUntil
                    condition: "{{ outputs.return.values.result == '4' }}"
                    tasks:
                      - id: return
                        type: io.kestra.plugin.core.output.OutputValues
                        values:
                          result: "{{ outputs.loop.iterationCount }}"
                """
        )
    },
    aliases = "io.kestra.plugin.core.flow.WaitFor"
)
public class LoopUntil extends AbstractBranch<LoopUntil.Output> implements StatefulTask {
    private static final int INITIAL_LOOP_VALUE = 1;

    @NotNull
    @Schema(
        title = "The condition expression that should evaluate to `true` or `false`",
        description = "Boolean coercion allows 0, -0, null and '' to evaluate to false; all other values will evaluate to true."
    )
    private Property<String> condition;

    @Schema(
        title = "If set to `true`, the task run will end in a failed state once the `maxIterations` or `maxDuration` are reached."
    )
    @Builder.Default
    private Property<Boolean> failOnMaxReached = Property.ofValue(false);

    @Schema(
        title = "Check the frequency configuration"
    )
    @Builder.Default
    @PluginProperty
    @Valid
    private CheckFrequency checkFrequency = CheckFrequency.builder().build();

    @Override
    public AbstractGraph tasksTree(Execution execution, TaskRun taskRun, List<String> parentValues) throws IllegalVariableEvaluationException {
        GraphCluster subGraph = new GraphCluster(this, taskRun, parentValues, RelationType.SEQUENTIAL);

        GraphUtils.sequential(
            subGraph,
            this.getTasks(),
            this.errors,
            this._finally,
            taskRun,
            execution
        );

        return subGraph;
    }

    @Override
    public List<NextTaskRun> resolveNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        return FlowableUtils.resolveWaitForNext(
            execution,
            this.childTasks(runContext, parentTaskRun),
            FlowableUtils.resolveTasks(this.getErrors(), parentTaskRun),
            FlowableUtils.resolveTasks(this.getFinally(), parentTaskRun),
            parentTaskRun
        );
    }

    public Instant nextExecutionDate(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (!this.reachedMaximums(runContext, execution, parentTaskRun, false)) {
            String continueLoop = runContext.render(this.condition).as(String.class).orElse(null);
            if (!TruthUtils.isTruthy(continueLoop)) {
                return Instant.now().plus(runContext.render(this.getCheckFrequency().getInterval()).as(Duration.class).orElseThrow());
            }
        }

        return null;
    }

    private boolean reachedMaximums(RunContext runContext, Execution execution, TaskRun parentTaskRun, Boolean printLog) throws IllegalVariableEvaluationException {
        Logger logger = runContext.logger();

        if (!this.childTaskRunExecuted(execution, parentTaskRun)) {
            return false;
        }

        Integer iterationCount = Optional.ofNullable(runContext.currentOutput())
            .map(out -> (Integer) out.get("iterationCount"))
            .orElse(0);

        Optional<Integer> maxIterations = runContext.render(this.getCheckFrequency().getMaxIterations()).as(Integer.class);
        if (maxIterations.isPresent() && iterationCount >= maxIterations.get()) {
            if (printLog) {
                logger.warn("Max iterations reached");
            }
            return true;
        }
        Optional<Instant> maxDurationDate = this.maxDurationDate(runContext, parentTaskRun);
        if (maxDurationDate.isPresent() && maxDurationDate.get().isBefore(Instant.now())) {
            if (printLog) {
                logger.warn("Max duration reached");
            }

            return true;
        }

        return false;
    }

    /**
     * The date at which {@code checkFrequency.maxDuration} is reached, measured from the last creation of the task run.
     * The executor uses it to end the loop even when a child task run never terminates.
     */
    public Optional<Instant> maxDurationDate(RunContext runContext, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        Optional<Duration> maxDuration = runContext.render(this.getCheckFrequency().getMaxDuration()).as(Duration.class);
        if (maxDuration.isEmpty()) {
            return Optional.empty();
        }

        return parentTaskRun.getState()
            .getHistories()
            .reversed()
            .stream()
            .filter(history -> history.getState().isCreated())
            .findFirst()
            .map(history -> history.getDate().plus(maxDuration.get()));
    }

    @Override
    public Optional<State.Type> resolveState(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        boolean childTaskExecuted = this.childTaskRunExecuted(execution, parentTaskRun);
        if (childTaskExecuted && nextExecutionDate(runContext, execution, parentTaskRun) != null) {
            return Optional.empty();
        }

        if (
            childTaskExecuted
                && this.reachedMaximums(runContext, execution, parentTaskRun, true)
                && Boolean.TRUE.equals(runContext.render(this.failOnMaxReached).as(Boolean.class).orElseThrow())
        ) {
            return Optional.of(State.Type.FAILED);
        }

        return FlowableUtils.resolveState(
            execution,
            this.childTasks(runContext, parentTaskRun),
            FlowableUtils.resolveTasks(this.getErrors(), parentTaskRun),
            FlowableUtils.resolveTasks(this.getFinally(), parentTaskRun),
            parentTaskRun,
            runContext,
            isAllowFailure(),
            isAllowWarning()
        );
    }

    public boolean childTaskRunExecuted(Execution execution, TaskRun parentTaskRun) {
        if (execution.getTaskRunList() == null) {
            return false;
        }
        return execution
            .getTaskRunList()
            .stream()
            .filter(
                t -> t.getParentTaskRunId() != null
                    && t.getParentTaskRunId().equals(parentTaskRun.getId())
                    && t.getState().isTerminatedNoFail()
            ).count() == tasks.size();

    }

    @Override
    public LoopUntil.Output outputs(RunContext runContext) throws IllegalVariableEvaluationException {
        Map<String, Object> outputs = runContext.currentOutput();
        if (!MapUtils.isEmpty(outputs)) {
            return Output.builder().iterationCount((Integer) outputs.get("iterationCount")).build();
        }
        return Output.builder()
            .iterationCount(INITIAL_LOOP_VALUE)
            .build();
    }

    public LoopUntil.Output outputs(Map<String, Object> previousOutput) throws IllegalVariableEvaluationException {
        String value = String.valueOf(
            Optional.ofNullable(previousOutput)
                .map(outputs -> outputs.get("iterationCount"))
                .orElse("0")
        );

        return Output.builder()
            .iterationCount(TypeConverter.toInteger(value) + 1)
            .build();
    }

    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        private Integer iterationCount;
    }

    @SuperBuilder(toBuilder = true)
    @Getter
    @NoArgsConstructor
    public static class CheckFrequency {
        @Schema(
            title = "Maximum count of iterations",
            description = "If not set, defines an unlimited number of iterations."
        )
        private Property<@Positive Integer> maxIterations;

        @Schema(
            title = "Maximum duration of the task",
            description = "If not set, defines an unlimited maximum duration of iterations."
        )
        private Property<@DurationMin(millis = 1, message = "must be a positive duration") Duration> maxDuration;

        @Schema(
            title = "Interval between each iteration"
        )
        @NotNull
        @Builder.Default
        private Property<@DurationMin(millis = 1, message = "must be a positive duration") Duration> interval = Property.ofValue(Duration.ofMinutes(1));
    }
}
