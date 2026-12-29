package io.kestra.core.runners;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.micronaut.core.annotation.Nullable;

/**
 * Wire-format for the execution context sent with a {@link WorkerTask}.
 * <p>
 * Carries the variables map (minus keys the worker reconstructs locally),
 * plus metadata needed to initialize a {@link RunContext} on the worker side.
 *
 * @param variables The variables map, stripped of worker-reconstructed keys. Secret values are still encrypted.
 * @param traceParent OpenTelemetry trace parent for distributed tracing.
 * @param taskOutputs When set, the variables hold no outputs and the worker loads them on demand from this reference.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record WorkerTaskData(
    @JsonInclude(value = JsonInclude.Include.ALWAYS, content = JsonInclude.Include.ALWAYS) Map<String, Object> variables,
    @Nullable String traceParent,
    @Nullable TaskOutputsReference taskOutputs) implements WorkerRunContextData {

    static final String OUTPUTS_VARIABLE = "outputs";

    /**
     * Keys excluded from the wire format — the worker reconstructs them locally.
     */
    static final Set<String> WORKER_RECONSTRUCTED_KEYS = Stream.concat(
        Stream.of("task", "taskrun"),
        COMMON_RECONSTRUCTED_KEYS.stream()
    ).collect(Collectors.toUnmodifiableSet());

    /**
     * Creates a {@link WorkerTaskData} from a full {@link RunContext}, stripping
     * keys that the worker can reconstruct locally.
     *
     * @param runContext the RunContext to extract wire data from
     * @return a new WorkerTaskData suitable for serialization
     */
    public static WorkerTaskData from(RunContext runContext) {
        if (WorkerRunContextData.rawVariables(runContext).get(OUTPUTS_VARIABLE) instanceof LazyLoadingOutputMap lazyOutputs) {
            TaskOutputsReference reference = lazyOutputs.reference();
            if (reference != null) {
                return new WorkerTaskData(
                    WorkerRunContextData.filterVariables(runContext, Stream.concat(WORKER_RECONSTRUCTED_KEYS.stream(), Stream.of(OUTPUTS_VARIABLE)).collect(Collectors.toSet())),
                    runContext.getTraceParent(),
                    reference
                );
            }
        }
        return new WorkerTaskData(WorkerRunContextData.filterVariables(runContext, WORKER_RECONSTRUCTED_KEYS), runContext.getTraceParent());
    }

    public WorkerTaskData(Map<String, Object> variables, @Nullable String traceParent) {
        this(variables, traceParent, null);
    }

    /**
     * Returns the same data with the outputs loaded into the variables, for a worker that cannot load them by itself.
     */
    public WorkerTaskData withLoadedOutputs(Function<TaskOutputsReference, Map<String, Object>> loader) {
        if (taskOutputs == null) {
            return this;
        }
        Map<String, Object> withOutputs = new HashMap<>(variables);
        withOutputs.put(OUTPUTS_VARIABLE, loader.apply(taskOutputs));
        return new WorkerTaskData(withOutputs, traceParent);
    }
}
