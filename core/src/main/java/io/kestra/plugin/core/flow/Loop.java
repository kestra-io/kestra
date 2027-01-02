package io.kestra.plugin.core.flow;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.kestra.core.models.tasks.retrys.AbstractRetry;
import jakarta.validation.constraints.AssertTrue;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.kestra.core.models.property.Property;
import org.apache.commons.lang3.tuple.Pair;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.ExecutionKind;
import io.kestra.core.models.executions.NextTaskRun;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.hierarchies.GraphCluster;
import io.kestra.core.models.hierarchies.RelationType;
import io.kestra.core.models.tasks.ResolvedTask;
import io.kestra.core.runners.FlowableUtils;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.Either;
import io.kestra.core.utils.GraphUtils;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Execute child tasks for each value in a list.",
    description = """
        Renders `values` (list, map, map, URI, or expression) and runs the child task group once per item.
        The current item is available as `item.value`; `item.index` exposes the index; if the values was a map, the key is available as `item.key`.
        It values was an internal storage URI, the loop will perform one iteration per line.

        Control parallelism with `concurrencyLimit` (0 = unlimited, 1 = fully serialized, N = up to N concurrent task groups). To run tasks inside each group in parallel, wrap them in a `Parallel` task.

        Each loop iteration will execute in an isolated context, to access any loop iteration task outputs outside of the loop, you need to define `outputs`."""
)
@Plugin(
    examples = {
        @Example(
            full = true,
            title = """
                The `{{ item.value }}` from the `loop` task is available to all tasks of the loop, even nested.""",
            code = """
                id: for_loop_example
                namespace: company.team

                tasks:
                  - id: loop
                    type: io.kestra.plugin.core.flow.Loop
                    values: ["value 1", "value 2", "value 3"]
                    tasks:
                      - id: before_if
                        type: io.kestra.plugin.core.log.Log
                        message: "Before if {{ item.value }}"
                      - id: if
                        type: io.kestra.plugin.core.flow.If
                        condition: '{{ item.value == "value 2" }}'
                        then:
                          - id: after_if
                            type: io.kestra.plugin.core.log.Log
                            message: "After if {{ item.value }}"
                """
        ),
        @Example(
            full = true,
            title = """
                This flow uses YAML-style array for `values`. The task `loop` iterates over a list of values \
                and executes the `return` child task for each value. The `concurrencyLimit` property is set to 2, \
                so the `return` task will run concurrently for the first two values in the list at first. \
                The `return` task will run for the next two values only after the task runs for the first two values \
                have completed.""",
            code = """
                id: for_each_value
                namespace: company.team

                tasks:
                  - id: for_each
                    type: io.kestra.plugin.core.flow.Loop
                    values:
                      - value 1
                      - value 2
                      - value 3
                      - value 4
                    concurrencyLimit: 2
                    tasks:
                      - id: return
                        type: io.kestra.plugin.core.log.Log
                        message: "{{ task.id }} with value {{ item.value }}"
                """
        ),
        @Example(
            full = true,
            title = """
                This example shows how to run tasks in parallel for each value in the list. \
                All child tasks of the `parallel` task will run in parallel. \
                However, due to the `concurrencyLimit` property set to 2, \
                only two `parallel` task groups will run at any given time.""",
            code = """
                id: parallel_tasks_example
                namespace: company.team

                tasks:
                  - id: for_each
                    type: io.kestra.plugin.core.flow.Loop
                    values: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
                    concurrencyLimit: 2
                    tasks:
                      - id: parallel
                        type: io.kestra.plugin.core.flow.Parallel
                        tasks:
                        - id: log
                          type: io.kestra.plugin.core.log.Log
                          message: Processing {{ item.value }}
                        - id: shell
                          type: io.kestra.plugin.scripts.shell.Commands
                          commands:
                            - sleep {{ item.value }}
                """
        ),
        @Example(
            full = true,
            title = """
                This example demonstrates processing data across nested loops of S3 buckets, years, and months. \
                It generates structured identifiers (e.g., `bucket1_2025_March`) by combining values from each loop level, \
                while accessing parent loop values like years and buckets, which can be useful for partitioned \
                storage paths or time-based datasets. The flow uses dynamic expressions referencing parent context.""",
            code = """
                id: loop_multiple_times
                namespace: company.team

                inputs:
                  - id: s3_buckets
                    type: ARRAY
                    itemType: STRING
                    defaults:
                      - bucket1
                      - bucket2

                  - id: years
                    type: ARRAY
                    itemType: INT
                    defaults:
                      - 2025
                      - 2026

                  - id: months
                    type: ARRAY
                    itemType: STRING
                    defaults:
                      - March
                      - April

                tasks:
                  - id: buckets
                    type: io.kestra.plugin.core.flow.Loop
                    values: "{{inputs.s3_buckets}}"
                    tasks:
                      - id: year
                        type: io.kestra.plugin.core.flow.Loop
                        values: "{{inputs.years}}"
                        tasks:
                          - id: month
                            type: io.kestra.plugin.core.flow.Loop
                            values: "{{inputs.months}}"
                            tasks:
                              - id: full_table_name
                                type: io.kestra.plugin.core.log.Log
                                message: |
                                  Full table name: {{item.parents[1].value }}_{{item.parent.value}}_{{item.value}}
                                  Direct/current loop (months): {{item.value}}
                                  Value of loop one higher up (years): {{item.parents[0].value}}
                                  Further up (table types): {{item.parents[1].value}}
                """
        ),
        @Example(
            full = true,
            title = """
                Collect outputs across iterations. By default, outputs produced inside a loop are not visible to tasks \
                that run after it. Declare an `outputs:` block on the Loop task to surface values explicitly. \
                After the loop, `outputs.loop.outputs` is a list of per-iteration results. Use `loopOutputs()` to extract \
                one field across all iterations as a flat list.""",
            code = """
                id: loop_outputs
                namespace: company.team

                tasks:
                  - id: loop
                    type: io.kestra.plugin.core.flow.Loop
                    values: ["alpha", "beta", "gamma"]
                    fetchType: AUTO
                    outputs:
                      - id: label
                        type: STRING
                        value: "{{ outputs.process.values.result }}"
                    tasks:
                      - id: process
                        type: io.kestra.plugin.core.output.OutputValues
                        values:
                          result: "processed {{ item.value }}"

                  - id: read_outputs
                    type: io.kestra.plugin.core.log.Log
                    message: "All results: {{ loopOutputs(outputs.loop.outputs, 'label') }}"
                """
        ),
    }
)
public class Loop extends AbstractBranch<Loop.Output> {
    public static final String ITERATION_COUNT_OUTPUT = "iterationCount";
    public static final String RUNNING_ITERATIONS_OUTPUT = "runningIterations";
    public static final String TERMINATED_ITERATIONS_OUTPUT = "terminatedIterations";
    public static final String NEXT_OFFSET_OUTPUT = "nextOffset";
    public static final String OUTPUTS_OUTPUT = "outputs";
    // Internal bookkeeping: sub-execution statistics aggregated as task run statistics
    public static final String TASK_RUN_STATISTIC_OUTPUT = "taskRunStatistic";
    // Internal bookkeeping: ids of failed iterations waiting for a RETRY_FLOWABLE restart
    public static final String RETRY_ITERATIONS_OUTPUT = "retryIterations";
    // Internal bookkeeping: iteration id -> number of its failures already handled
    public static final String HANDLED_FAILURES_OUTPUT = "handledFailures";

    private static final ObjectMapper ION_MAPPER = JacksonMapper.ofIon();

    @NotNull
    @PluginProperty(dynamic = true)
    @Schema(
        title = "The list of values for which Kestra will execute a group of tasks",
        description = """
            Values can be defined as:
            - A list of objects, individual objects will be coalesced to strings
            - A string which will be deserialized as a JSON array
            - An ION file URI, each line will be deserialized as an ION object then coalesced to a string""",
        oneOf = { String.class, Object[].class }
    )
    private Object values;

    @NotNull
    @Builder.Default
    @Schema(
        title = "Whether to parse the values as maps / objects",
        description = """
            If set to true, Kestra will parse the values as JSON or ION maps / objects when creating the `item.value` attribute.
            If set to false, Kestra will treat the values as strings.
            """
    )
    private Boolean parseValues = false;

    @NotNull
    @Builder.Default
    @Schema(
        title = "The number of concurrent task groups for each value in the `values` array",
        description = """
            A `concurrencyLimit` of 0 means no limit — all task groups run in parallel.

            A `concurrencyLimit` of 1 means full serialization — only one task group runs at a time, in order.

            A `concurrencyLimit` greater than 1 allows up to the specified number of task groups to run in parallel.
            """
    )
    private Property<Integer> concurrencyLimit = Property.ofValue(0);

    @Builder.Default
    @Schema(
        title = "Flag specifying whether to fail the current task if any loop iteration fails or is killed."
    )
    @PluginProperty
    private Boolean transmitFailed = true;

    @JsonIgnore
    @AssertTrue(message = "RETRY_FLOWABLE on a Loop requires transmitFailed to be true")
    public boolean isRetryFlowableTransmittingFailures() {
        return getRetry() == null
            || getRetry().getBehavior() != AbstractRetry.Behavior.RETRY_FLOWABLE
            || !Boolean.FALSE.equals(transmitFailed);
    }

    @Schema(
        title = "Output values available and exposed outside the loop.",
        description = """
            They can be fetched from the execution context using the `outputs` output of the loop task run.
            The values are in the order in which iterations finished, not the order of `values`: with the default `concurrencyLimit` of 0, \
            iterations run in parallel and the order can change between executions. To match a result to its input, use the iteration index \
            rather than the value, since `values` can contain duplicates: read `item.iteration` from the same entry of the `outputs` output, \
            or include `{{ item.index }}` in the output value."""
    )
    @PluginProperty(dynamic = true)
    @Valid
    private List<io.kestra.core.models.flows.Output> outputs;

    @Schema(
        title = "Specifies how to fetch outputs from loop iterations",
        description = """
            AUTO: check the values, if it comes from an internal storage URI, will resolves to STORE, otherwise, will resolved to FETCH
            FETCH: fetch outputs from loop iterations and make them directly accessible from the execution context
            STORE: store outputs in the internal storage from loop iterations
            """
    )
    @Builder.Default
    @NotNull
    @PluginProperty
    private Loop.FetchType fetchType = FetchType.AUTO;

    @Schema(
        title = "A condition that determines whether the Loop should break its processing.",
        description = """
    A Pebble expression evaluated after each loop iteration. The loop will break and stop processing new iteration only when the expression evaluates to a truthy value (`true`, a non-empty string, a non-zero number).
    Special variables are available:
    - item: the current iteration item variables
    - iteration.executionId: the current iteration execution id
    - iteration.state: the current iteration execution state
    - iteration.outputs: the current iteration execution outputs"""
    )
    private Property<String> breakWhen;

    @Override
    public GraphCluster tasksTree(Execution execution, TaskRun taskRun, List<String> parentValues) throws IllegalVariableEvaluationException {
        GraphCluster subGraph = new GraphCluster(this, taskRun, parentValues, RelationType.DYNAMIC);

        // Loop executes task groups concurrently, not the task inside the group concurrently,
        // so the topology should display it as a sequential.
        GraphUtils.sequential(
            subGraph,
            this.getTasks(),
            this.getErrors(),
            this.getFinally(),
            taskRun,
            execution
        );

        return subGraph;
    }

    @Override
    public Optional<State.Type> resolveState(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (!isMySubExecution(execution, parentTaskRun)) {
            // Not in this loop's own sub-execution — state is managed by the LoopExecutionEventMessageHandler.
            return Optional.empty();
        }

        List<ResolvedTask> childTasks = this.childTasks(runContext, parentTaskRun);

        return FlowableUtils.resolveSequentialState(
            execution,
            childTasks,
            FlowableUtils.resolveTasks(this.getErrors(), parentTaskRun),
            FlowableUtils.resolveTasks(this.getFinally(), parentTaskRun),
            parentTaskRun,
            runContext,
            this.isAllowFailure(),
            this.isAllowWarning()
        );
    }

    @Override
    public List<NextTaskRun> resolveNexts(RunContext runContext, Execution execution, TaskRun parentTaskRun) throws IllegalVariableEvaluationException {
        if (!isMySubExecution(execution, parentTaskRun)) {
            // We are not in this loop's own sub-execution (either we're in the main execution,
            // or in a parent loop's sub-execution), so we don't resolve any next tasks to
            // avoid executing subtasks outside of the dedicated loop iteration execution.
            return Collections.emptyList();
        }

        return FlowableUtils.resolveSequentialNexts(
            execution,
            this.childTasks(runContext, parentTaskRun),
            FlowableUtils.resolveTasks(this.errors, parentTaskRun),
            FlowableUtils.resolveTasks(this._finally, parentTaskRun),
            parentTaskRun
        );
    }

    /**
     * Used by the Executor to compute a loop iteration's output.
     *
     * @param valuesFromUri whether the loop iterates over a storage URI, which {@link FetchType#AUTO} resolves to {@link FetchType#STORE}
     */
    public Map<String, Object> computeIterationOutput(RunContext runContext, Execution execution, boolean valuesFromUri) throws IllegalVariableEvaluationException, IOException {
        var inputAndOutput = runContext.inputAndOutput();
        Map<String, Object> iterationOutputs = inputAndOutput.renderOutputs(this.getOutputs());
        iterationOutputs = inputAndOutput.typedOutputs(this.getOutputs(), execution, iterationOutputs);

        var finalOutputMode = this.getFetchType() == FetchType.AUTO ? (valuesFromUri ? FetchType.STORE : FetchType.FETCH) : this.getFetchType();
        if (finalOutputMode == FetchType.STORE) {
            // store the output and replace it by a URI
            byte[] content = ION_MAPPER.writeValueAsBytes(iterationOutputs);
            Path outputFile = runContext.workingDir().createTempFile(content, ".ion");
            URI outputUri = runContext.storage().putFile(outputFile.toFile());
            return Map.of("uri", outputUri.toString());
        }

        return iterationOutputs;
    }

    // NOTE: this is to document outputs, they are always computed by the executor itself
    @Builder
    @Getter
    public static class Output implements io.kestra.core.models.tasks.Output {
        @Schema(title = "The total number of iterations")
        private Integer iterationCount;

        @Schema(title = "The count of running iterations")
        private Integer runningIterations;

        @Schema(title = "The count of terminated iterations per terminal state")
        private Map<State.Type, Integer> terminatedIterations;

        @Schema(
            title = "The list of loop iteration (task runs) outputs, accessible outside of the loop for subsequent tasks",
            description = "Outputs must first be defined using the `outputs` property. The list is in the order in which iterations finished, not the order of `values`."
        )
        private List<LoopOutput> outputs;
    }

    @Builder
    @Getter
    public static class LoopOutput {
        @Schema(title = "The task run item information")
        private LoopItem item;

        @Schema(title = "The task run outputs")
        private Map<String, Object> outputs;
    }

    @Builder
    @Getter
    public static class LoopItem {
        @Schema(title = "The task run value")
        private String value;

        @Schema(title = "The task run iteration number")
        private Integer iteration;

        @Schema(title = "The task run key, if applicable")
        private String key;
    }

    public boolean isMySubExecution(Execution execution, TaskRun parentTaskRun) {
        return execution.getKind() == ExecutionKind.LOOP &&
            execution.getLoopRun() != null && execution.getLoopRun().taskRunId().equals(parentTaskRun.getId());
    }

    /**
     * Computes initialization data for URI-backed Loop values (ION file mode).
     * Reads the first batch of values and counts the total in a single file pass.
     *
     * @param runContext the run context
     * @param valuesUri the rendered URI pointing to the ION file
     * @return a {@link UriInit} holding totalCount, active limit, first batch of values, and next byte offset
     */
    public UriInit initFromUri(RunContext runContext, String valuesUri) throws IOException, IllegalVariableEvaluationException {
        int concurrencyLimit = renderConcurrencyLimit(runContext);
        int rawLimit = concurrencyLimit == 0 ? Integer.MAX_VALUE : concurrencyLimit;
        var init = FlowableUtils.readAndCountLoopValuesFromUri(runContext, valuesUri, rawLimit);
        int size = init.totalCount();
        int limit = Math.min(concurrencyLimit == 0 ? size : concurrencyLimit, size);
        return new UriInit(size, limit, init.values(), init.nextOffset());
    }

    /**
     * Computes initialization data for in-memory Loop values (list or map mode).
     * Resolves all values eagerly and applies the concurrency limit.
     *
     * @param runContext the run context
     * @return a {@link ValuesInit} holding totalCount, active limit, and resolved values
     */
    public ValuesInit initFromValues(RunContext runContext) throws IllegalVariableEvaluationException {
        var either = FlowableUtils.resolveValues(runContext, this.values);
        int size = either.isLeft() ? either.getLeft().size() : either.getRight().size();
        int concurrencyLimit = renderConcurrencyLimit(runContext);
        int limit = concurrencyLimit == 0 ? size : Math.min(concurrencyLimit, size);
        return new ValuesInit(size, limit, either);
    }

    private int renderConcurrencyLimit(RunContext runContext) throws IllegalVariableEvaluationException {
        int concurrencyLimit = runContext.render(this.concurrencyLimit).skipCache().as(Integer.class).orElse(0);
        if (concurrencyLimit < 0) {
            throw new IllegalVariableEvaluationException("The `concurrencyLimit` of the Loop task must be greater than or equal to 0, but was %d.".formatted(concurrencyLimit));
        }
        return concurrencyLimit;
    }

    /** Holds initialization data computed from a URI-backed ION file. */
    public record UriInit(int totalCount, int limit, List<String> values, long nextOffset) {
    }

    /** Holds initialization data computed from in-memory (list or map) values. */
    public record ValuesInit(int totalCount, int limit, Either<List<String>, List<Pair<String, String>>> values) {
    }

    public enum FetchType {
        AUTO,
        FETCH,
        STORE
    }
}
