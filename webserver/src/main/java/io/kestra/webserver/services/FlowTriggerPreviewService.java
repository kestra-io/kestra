package io.kestra.webserver.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InputOutputValidationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.FlowWithException;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.triggers.TimeWindow;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.FlowMetaStores;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.FlowService;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.PebbleUtil;
import io.kestra.plugin.core.trigger.Flow.Dependency;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Computes the flows a normal execution would start through their Flow trigger, without starting any.
 * The guards mirror the executor's {@code FlowTriggerService}: a guard added there has to be added here too.
 */
@Singleton
public class FlowTriggerPreviewService {
    private final FlowMetaStoreInterface flowMetaStore;
    private final FlowRepositoryInterface flowRepository;
    private final FlowService flowService;
    private final ConditionService conditionService;
    private final RunContextFactory runContextFactory;
    private final ExecutionOutputService executionOutputService;
    private final FlowInputOutput flowInputOutput;
    private final ExecutionDepthConfiguration executionDepthConfiguration;

    @Inject
    public FlowTriggerPreviewService(
        FlowMetaStoreInterface flowMetaStore,
        FlowRepositoryInterface flowRepository,
        FlowService flowService,
        ConditionService conditionService,
        RunContextFactory runContextFactory,
        ExecutionOutputService executionOutputService,
        FlowInputOutput flowInputOutput,
        ExecutionDepthConfiguration executionDepthConfiguration) {
        this.flowMetaStore = Objects.requireNonNull(flowMetaStore);
        this.flowRepository = Objects.requireNonNull(flowRepository);
        this.flowService = Objects.requireNonNull(flowService);
        this.conditionService = Objects.requireNonNull(conditionService);
        this.runContextFactory = Objects.requireNonNull(runContextFactory);
        this.executionOutputService = Objects.requireNonNull(executionOutputService);
        this.flowInputOutput = Objects.requireNonNull(flowInputOutput);
        this.executionDepthConfiguration = Objects.requireNonNull(executionDepthConfiguration);
    }

    /**
     * Previews the Flow triggers of the flows the current user can read. Only an execution that is terminated or
     * paused is evaluated, as no Flow trigger listens to an execution stopped anywhere else.
     */
    public Preview preview(Execution execution) throws InternalException {
        List<Listener> listeners = listeners(execution);
        int listenerCount = (int) listeners.stream().map(listener -> listener.flow().uidWithoutRevision()).distinct().count();

        State.Type state = execution.getState().getCurrent();
        boolean evaluated = state.isTerminated() || state.isPaused();
        boolean tooDeep = execution.getMetadata().executionDepthOrZero() + 1 > executionDepthConfiguration.maxDepth();
        if (!evaluated || tooDeep || listeners.isEmpty()) {
            return new Preview(evaluated, listenerCount, List.of());
        }

        RunContext runContext = runContextFactory.of(null, execution);
        Map<String, Object> outputs = executionOutputService.getOutputs(execution);

        List<PreviewFlow> flows = listeners.stream()
            .flatMap(listener -> match(listener, execution, runContext).map(match -> previewFlow(listener, match, execution, outputs)).stream())
            .sorted(Comparator.comparing(PreviewFlow::outcome).thenComparing(PreviewFlow::namespace).thenComparing(PreviewFlow::flowId).thenComparing(PreviewFlow::triggerId))
            .toList();
        return new Preview(true, listenerCount, flows);
    }

    private List<Listener> listeners(Execution execution) {
        Map<String, Boolean> readable = new HashMap<>();
        return flowMetaStore.allLastVersion().stream()
            .filter(flow -> Objects.equals(flow.getTenantId(), execution.getTenantId()))
            .filter(flow -> !flow.isDisabled() && !flow.isDraft() && !(flow instanceof FlowWithException))
            .filter(flow -> flowService.removeUnwanted(flow, execution))
            .flatMap(flow -> ListUtils.emptyOnNull(flow.getTriggers()).stream()
                .filter(Predicate.not(AbstractTrigger::isDisabled))
                .filter(io.kestra.plugin.core.trigger.Flow.class::isInstance)
                .map(io.kestra.plugin.core.trigger.Flow.class::cast)
                .filter(trigger -> listensTo(trigger, execution))
                .map(trigger -> new Listener(flow, trigger)))
            .filter(listener -> flowService.findNamespaceBlockingFlowTrigger(listener.flow(), execution).isEmpty())
            // the repository read applies the current user's access, which the meta store does not
            .filter(listener -> readable.computeIfAbsent(
                listener.flow().uidWithoutRevision(),
                uid -> flowRepository.findById(listener.flow().getTenantId(), listener.flow().getNamespace(), listener.flow().getId()).isPresent()
            ))
            .toList();
    }

    private static boolean listensTo(io.kestra.plugin.core.trigger.Flow trigger, Execution execution) {
        List<Dependency> dependencies = ListUtils.emptyOnNull(trigger.getDependsOn());
        return dependencies.isEmpty() || dependencies.stream().anyMatch(dependency -> targets(dependency, execution));
    }

    private static boolean targets(Dependency dependency, Execution execution) {
        return (dependency.getNamespace() == null || dependency.getNamespace().equals(execution.getNamespace()))
            && (dependency.getFlowId() == null || dependency.getFlowId().equals(execution.getFlowId()));
    }

    private Optional<Match> match(Listener listener, Execution execution, RunContext runContext) {
        io.kestra.plugin.core.trigger.Flow trigger = listener.trigger();
        if (!trigger.getStates().contains(execution.getState().getCurrent())) {
            return Optional.empty();
        }
        try {
            if (!conditionService.isTriggerConditionMet(trigger, runContext)) {
                return Optional.empty();
            }
        } catch (IllegalVariableEvaluationException e) {
            return Optional.empty();
        }

        List<Dependency> dependencies = ListUtils.emptyOnNull(trigger.getDependsOn());
        if (dependencies.isEmpty()) {
            return Optional.of(new Match(Outcome.WOULD_START, List.of()));
        }

        List<Dependency> unmet = dependencies.stream().filter(dependency -> !isMet(dependency, listener.flow(), execution, runContext)).toList();
        int met = dependencies.size() - unmet.size();
        if (met == 0) {
            return Optional.empty();
        }

        int required = switch (trigger.getMode()) {
            case ALL -> dependencies.size();
            case ANY -> 1;
            case AT_LEAST -> trigger.getMinSatisfied();
        };
        if (met < required) {
            return Optional.of(new Match(Outcome.MAY_START, unmet.stream().map(dependency -> new WaitsFor(dependency.getNamespace(), dependency.getFlowId())).toList()));
        }
        // a daily window or deadline only lets the trigger start at some hours, which one run cannot tell
        boolean timeBound = trigger.getWindow() != null
            && List.of(TimeWindow.Type.DAILY_TIME_DEADLINE, TimeWindow.Type.DAILY_TIME_WINDOW).contains(trigger.getWindow().toTimeWindow().getType());
        return Optional.of(new Match(timeBound ? Outcome.MAY_START : Outcome.WOULD_START, List.of()));
    }

    private boolean isMet(Dependency dependency, Flow flow, Execution execution, RunContext runContext) {
        try {
            return conditionService.isConditionMet(dependency.asCondition(), flow, execution, runContext);
        } catch (InternalException | RuntimeException e) {
            return false;
        }
    }

    private PreviewFlow previewFlow(Listener listener, Match match, Execution execution, Map<String, Object> outputs) {
        Flow flow = listener.flow();
        io.kestra.plugin.core.trigger.Flow trigger = listener.trigger();
        Map<String, Object> triggerInputs = MapUtils.emptyOnNull(trigger.getInputs());

        if (Outcome.MAY_START == match.outcome()) {
            // the values come from every flow the trigger waits for, so only what the trigger declares is known
            List<PreviewInput> declared = triggerInputs.entrySet().stream()
                .map(entry -> new PreviewInput(entry.getKey(), null, expression(entry.getValue()) == null ? entry.getValue() : null, InputSource.TRIGGER, expression(entry.getValue()), null))
                .toList();
            return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), Outcome.MAY_START, match.waitsFor(), declared);
        }

        List<PreviewInput> inputs;
        try {
            inputs = resolveInputs(flow, trigger, triggerInputs, execution, outputs);
        } catch (Exception e) {
            return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), Outcome.WOULD_FAIL, List.of(), List.of());
        }
        boolean failing = inputs.stream().anyMatch(input -> input.error() != null);
        return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), failing ? Outcome.WOULD_FAIL : Outcome.WOULD_START, List.of(), inputs);
    }

    private List<PreviewInput> resolveInputs(Flow flow, io.kestra.plugin.core.trigger.Flow trigger, Map<String, Object> triggerInputs, Execution execution, Map<String, Object> outputs) {
        Flow resolved = FlowMetaStores.findForRuntimeOrRaw(flowMetaStore, flow).flow();
        Map<String, Object> triggerOutputs = MapUtils.isEmpty(outputs) ? null : outputs;
        RunContext runContext = runContextFactory.of(resolved, execution);
        Execution created = trigger.newExecution(runContext, resolved, execution, triggerOutputs);

        Map<String, Object> variables = io.kestra.plugin.core.trigger.Flow.inputVariables(triggerOutputs);
        Map<String, Object> rendered = new LinkedHashMap<>();
        Map<String, String> renderErrors = new LinkedHashMap<>();
        triggerInputs.forEach((id, value) -> {
            try {
                Map<String, Object> entry = Collections.singletonMap(id, value);
                rendered.putAll(variables.isEmpty() ? runContext.render(entry) : runContext.render(entry, variables));
            } catch (IllegalVariableEvaluationException e) {
                renderErrors.put(id, e.getMessage());
            }
        });

        List<PreviewInput> inputs = new ArrayList<>();
        for (InputAndValue resolvedInput : flowInputOutput.resolveTriggerInputsMasked(resolved, created, rendered, runContext)) {
            if (!resolvedInput.enabled()) {
                continue;
            }
            Input<?> input = resolvedInput.input();
            String key = triggerKey(input.getId(), triggerInputs);
            String renderError = key == null ? null : renderErrors.remove(key);
            InputSource source = key != null ? InputSource.TRIGGER : resolvedInput.isDefault() ? InputSource.DEFAULT : InputSource.NONE;
            String error = renderError != null ? renderError : errorOf(resolvedInput);
            Object value = renderError != null || Type.SECRET == input.getType() ? null : resolvedInput.value();
            inputs.add(new PreviewInput(input.getId(), input.getType(), value, source, key == null ? null : expression(triggerInputs.get(key)), error));
        }
        // an expression that fails on an input the flow does not declare still fails the creation
        renderErrors.forEach((id, error) -> inputs.add(new PreviewInput(id, null, null, InputSource.TRIGGER, expression(triggerInputs.get(id)), error)));
        return inputs;
    }

    /** The trigger input feeding the given input, a nested FORM leaf being fed by its root key. */
    private static String triggerKey(String inputId, Map<String, Object> triggerInputs) {
        if (triggerInputs.containsKey(inputId)) {
            return inputId;
        }
        int dot = inputId.indexOf('.');
        return dot > 0 && triggerInputs.containsKey(inputId.substring(0, dot)) ? inputId.substring(0, dot) : null;
    }

    private static String errorOf(InputAndValue input) {
        if (input.exceptions() == null || input.exceptions().isEmpty()) {
            return null;
        }
        return input.exceptions().stream().map(InputOutputValidationException::getMessage).collect(Collectors.joining(" "));
    }

    private static String expression(Object value) {
        return value instanceof String string && PebbleUtil.containsOpeningBlockDelimiter(string) ? string : null;
    }

    private record Listener(Flow flow, io.kestra.plugin.core.trigger.Flow trigger) {
    }

    private record Match(Outcome outcome, List<WaitsFor> waitsFor) {
    }

    public enum Outcome {
        WOULD_START,
        MAY_START,
        WOULD_FAIL
    }

    public enum InputSource {
        TRIGGER,
        DEFAULT,
        NONE
    }

    /**
     * @param evaluated false when the execution stopped where no Flow trigger listens, {@code flows} is then empty.
     * @param listeners the number of readable flows whose Flow trigger listens to the flow of the execution.
     */
    public record Preview(boolean evaluated, int listeners, List<PreviewFlow> flows) {
    }

    public record PreviewFlow(String namespace, String flowId, String triggerId, Outcome outcome, List<WaitsFor> waitsFor, List<PreviewInput> inputs) {
    }

    public record WaitsFor(String namespace, String flowId) {
    }

    public record PreviewInput(String id, Type type, Object value, InputSource source, String expression, String error) {
    }
}
