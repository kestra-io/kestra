package io.kestra.webserver.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InputOutputValidationException;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.Flow;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.Type;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.triggers.TimeWindow;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.runners.FlowInputOutput;
import io.kestra.core.runners.FlowMetaStoreInterface;
import io.kestra.core.runners.FlowMetaStores;
import io.kestra.core.runners.RestrictedVariableRendererFactory;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.runners.VariableRenderer;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.ConditionService;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.FlowService;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.PebbleUtil;
import io.kestra.plugin.core.trigger.Flow.Dependency;

import io.micronaut.core.annotation.Nullable;
import io.pebbletemplates.pebble.error.AttributeNotFoundException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
public class FlowTriggerPreviewService {
    private static final Pattern PEBBLE_UNKNOWN_FUNCTION = Pattern.compile("Function or Macro \\[[^]]+] does not exist");
    private static final String RENDER_FAILED = "The expression could not be evaluated.";

    private final FlowMetaStoreInterface flowMetaStore;
    private final FlowRepositoryInterface flowRepository;
    private final FlowService flowService;
    private final ConditionService conditionService;
    private final RunContextFactory runContextFactory;
    private final ExecutionOutputService executionOutputService;
    private final FlowInputOutput flowInputOutput;
    private final ExecutionDepthConfiguration executionDepthConfiguration;
    private final RestrictedVariableRendererFactory restrictedVariableRendererFactory;

    @Inject
    public FlowTriggerPreviewService(
        FlowMetaStoreInterface flowMetaStore,
        FlowRepositoryInterface flowRepository,
        FlowService flowService,
        ConditionService conditionService,
        RunContextFactory runContextFactory,
        ExecutionOutputService executionOutputService,
        FlowInputOutput flowInputOutput,
        ExecutionDepthConfiguration executionDepthConfiguration,
        RestrictedVariableRendererFactory restrictedVariableRendererFactory) {
        this.flowMetaStore = Objects.requireNonNull(flowMetaStore);
        this.flowRepository = Objects.requireNonNull(flowRepository);
        this.flowService = Objects.requireNonNull(flowService);
        this.conditionService = Objects.requireNonNull(conditionService);
        this.runContextFactory = Objects.requireNonNull(runContextFactory);
        this.executionOutputService = Objects.requireNonNull(executionOutputService);
        this.flowInputOutput = Objects.requireNonNull(flowInputOutput);
        this.executionDepthConfiguration = Objects.requireNonNull(executionDepthConfiguration);
        this.restrictedVariableRendererFactory = Objects.requireNonNull(restrictedVariableRendererFactory);
    }

    public Preview preview(Execution execution) throws InternalException {
        State.Type state = execution.getState().getCurrent();
        if (State.Type.KILLED == state) {
            return new Preview(false, 0, List.of());
        }

        List<Listener> listeners = listeners(execution);
        int listenerCount = (int) listeners.stream().map(listener -> listener.flow().uidWithoutRevision()).distinct().count();

        boolean evaluated = state.isTerminated() || state.isPaused();
        if (!evaluated || executionDepthConfiguration.isExceededByTriggering(execution) || listeners.isEmpty()) {
            return new Preview(evaluated, listenerCount, List.of());
        }

        VariableRenderer renderer = restrictedVariableRendererFactory.createOrGet();
        RunContext runContext = runContextFactory.of(null, execution, Function.identity(), false, renderer);
        Map<String, Object> outputs = executionOutputService.getOutputs(execution);

        List<PreviewFlow> flows = listeners.stream()
            .flatMap(listener -> match(listener, execution, runContext).map(match -> previewFlow(listener, match, execution, outputs, renderer)).stream())
            .sorted(Comparator.comparing(PreviewFlow::outcome).thenComparing(PreviewFlow::namespace).thenComparing(PreviewFlow::flowId).thenComparing(PreviewFlow::triggerId))
            .toList();
        return new Preview(true, listenerCount, flows);
    }

    private List<Listener> listeners(Execution execution) {
        Map<String, Boolean> readable = new HashMap<>();
        return flowMetaStore.allLastVersion().stream()
            .filter(flow -> Objects.equals(flow.getTenantId(), execution.getTenantId()))
            .flatMap(flow -> flowService.flowTriggersReachableBy(flow, execution).stream()
                .filter(trigger -> listensTo(trigger, execution))
                .map(trigger -> new Listener(flow, trigger)))
            .filter(listener -> flowService.findNamespaceBlockingFlowTrigger(listener.flow(), execution).isEmpty())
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
        Verdict when = verdict(listener, () -> conditionService.isTriggerConditionMet(trigger, runContext));
        if (Verdict.UNMET == when) {
            return Optional.empty();
        }

        List<Dependency> dependencies = ListUtils.emptyOnNull(trigger.getDependsOn());
        Map<Dependency, Verdict> verdicts = new LinkedHashMap<>();
        dependencies.forEach(dependency -> verdicts.put(dependency, verdict(listener, () -> conditionService.isConditionMet(dependency.asCondition(), listener.flow(), execution, runContext))));
        List<Dependency> unmet = dependencies.stream().filter(dependency -> Verdict.UNMET == verdicts.get(dependency)).toList();
        int met = dependencies.size() - unmet.size();
        if (!dependencies.isEmpty() && met == 0) {
            return Optional.empty();
        }

        int required = dependencies.isEmpty() ? 0 : switch (trigger.getMode()) {
            case ALL -> dependencies.size();
            case ANY -> 1;
            case AT_LEAST -> trigger.getMinSatisfied();
        };
        if (met < required) {
            return Optional.of(new Match(Outcome.MAY_START, Uncertainty.OTHER_FLOWS, unmet.stream().map(dependency -> new WaitsFor(dependency.getNamespace(), dependency.getFlowId())).toList()));
        }
        if (Verdict.UNKNOWN == when || verdicts.containsValue(Verdict.UNKNOWN)) {
            return Optional.of(new Match(Outcome.MAY_START, Uncertainty.CONDITION, List.of()));
        }
        boolean timeBound = !dependencies.isEmpty() && trigger.getWindow() != null
            && List.of(TimeWindow.Type.DAILY_TIME_DEADLINE, TimeWindow.Type.DAILY_TIME_WINDOW).contains(trigger.getWindow().toTimeWindow().getType());
        return Optional.of(timeBound ? new Match(Outcome.MAY_START, Uncertainty.TIME_WINDOW, List.of()) : new Match(Outcome.WOULD_START, null, List.of()));
    }

    private static Verdict verdict(Listener listener, Condition condition) {
        try {
            return condition.isMet() ? Verdict.MET : Verdict.UNMET;
        } catch (InternalException e) {
            if (isNotRunInPreview(e)) {
                return Verdict.UNKNOWN;
            }
            log.debug("A condition of the Flow trigger '{}' on '{}.{}' could not be evaluated.", listener.trigger().getId(), listener.flow().getNamespace(), listener.flow().getId(), e);
            return Verdict.UNMET;
        } catch (RuntimeException e) {
            return Verdict.UNMET;
        }
    }

    private static boolean isNotRunInPreview(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (isNotRunInPreview(cause.getMessage())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNotRunInPreview(@Nullable String message) {
        return message != null && PEBBLE_UNKNOWN_FUNCTION.matcher(message).find();
    }

    private PreviewFlow previewFlow(Listener listener, Match match, Execution execution, Map<String, Object> outputs, VariableRenderer renderer) {
        Flow flow = listener.flow();
        io.kestra.plugin.core.trigger.Flow trigger = listener.trigger();
        Map<String, Object> triggerInputs = MapUtils.emptyOnNull(trigger.getInputs());

        if (Outcome.MAY_START == match.outcome()) {
            List<PreviewInput> declared = triggerInputs.entrySet().stream()
                .map(entry -> new PreviewInput(entry.getKey(), null, expression(entry.getValue()) == null ? entry.getValue() : null, InputSource.TRIGGER, expression(entry.getValue()), null))
                .toList();
            return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), Outcome.MAY_START, match.uncertainty(), match.waitsFor(), declared);
        }

        List<PreviewInput> inputs;
        try {
            inputs = resolveInputs(flow, trigger, triggerInputs, execution, outputs, renderer);
        } catch (Exception e) {
            log.warn("Unable to preview the inputs the Flow trigger '{}' would give to the flow '{}.{}'.", trigger.getId(), flow.getNamespace(), flow.getId(), e);
            return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), Outcome.WOULD_FAIL, null, List.of(), List.of());
        }
        boolean failing = inputs.stream().anyMatch(input -> input.error() != null);
        return new PreviewFlow(flow.getNamespace(), flow.getId(), trigger.getId(), failing ? Outcome.WOULD_FAIL : Outcome.WOULD_START, null, List.of(), inputs);
    }

    private List<PreviewInput> resolveInputs(Flow flow, io.kestra.plugin.core.trigger.Flow trigger, Map<String, Object> triggerInputs, Execution execution, Map<String, Object> outputs,
        VariableRenderer renderer) {
        Flow resolved = FlowMetaStores.findForRuntimeOrRaw(flowMetaStore, flow).flow();
        Map<String, Object> triggerOutputs = MapUtils.isEmpty(outputs) ? null : outputs;
        RunContext runContext = runContextFactory.of(resolved, execution, Function.identity(), false, renderer);
        Execution created = trigger.newExecution(runContext, resolved, execution, triggerOutputs);

        Map<String, Object> variables = io.kestra.plugin.core.trigger.Flow.inputVariables(triggerOutputs);
        Map<String, Object> rendered = new LinkedHashMap<>();
        Map<String, String> renderErrors = new LinkedHashMap<>();
        Set<String> notPreviewable = new HashSet<>();
        triggerInputs.forEach((id, value) -> {
            try {
                Map<String, Object> entry = Collections.singletonMap(id, value);
                rendered.putAll(variables.isEmpty() ? runContext.render(entry) : runContext.render(entry, variables));
            } catch (IllegalVariableEvaluationException e) {
                if (isNotRunInPreview(e)) {
                    notPreviewable.add(id);
                } else if (e.getCause() == null || e.getCause() instanceof AttributeNotFoundException) {
                    renderErrors.put(id, e.getMessage());
                } else {
                    log.warn("The input '{}' of the Flow trigger '{}' on '{}.{}' could not be rendered.", id, trigger.getId(), flow.getNamespace(), flow.getId(), e);
                    renderErrors.put(id, RENDER_FAILED);
                }
            }
        });

        List<PreviewInput> inputs = new ArrayList<>();
        for (InputAndValue resolvedInput : flowInputOutput.resolveInputsMasked(resolved.getInputs(), resolved, created, rendered, renderer)) {
            if (!resolvedInput.enabled()) {
                continue;
            }
            Input<?> input = resolvedInput.input();
            String key = triggerKey(input.getId(), triggerInputs);
            String triggerExpression = key == null ? null : expression(triggerInputs.get(key));
            InputSource source = key != null ? InputSource.TRIGGER : resolvedInput.isDefault() || input.getDefaults() != null ? InputSource.DEFAULT : InputSource.NONE;
            if (key != null && notPreviewable.remove(key)) {
                inputs.add(new PreviewInput(input.getId(), input.getType(), null, source, triggerExpression, null));
            } else if (key != null && renderErrors.containsKey(key)) {
                inputs.add(new PreviewInput(input.getId(), input.getType(), null, source, triggerExpression, renderErrors.remove(key)));
            } else if (hasRenderError(resolvedInput)) {
                inputs.add(renderFailure(flow, input, source, triggerExpression, resolvedInput));
            } else if (FlowInputOutput.hasUnreadLocalFile(input, resolvedInput.value())) {
                inputs.add(new PreviewInput(input.getId(), input.getType(), null, source, triggerExpression == null ? asText(resolvedInput.value()) : triggerExpression, null));
            } else {
                Object value = Type.SECRET == input.getType() ? null : resolvedInput.value();
                inputs.add(new PreviewInput(input.getId(), input.getType(), value, source, triggerExpression, errorOf(resolvedInput)));
            }
        }
        notPreviewable.forEach(id -> inputs.add(new PreviewInput(id, null, null, InputSource.TRIGGER, expression(triggerInputs.get(id)), null)));
        renderErrors.forEach((id, error) -> inputs.add(new PreviewInput(id, null, null, InputSource.TRIGGER, expression(triggerInputs.get(id)), error)));
        return inputs;
    }

    private static String triggerKey(String inputId, Map<String, Object> triggerInputs) {
        if (triggerInputs.containsKey(inputId)) {
            return inputId;
        }
        int dot = inputId.indexOf('.');
        return dot > 0 && triggerInputs.containsKey(inputId.substring(0, dot)) ? inputId.substring(0, dot) : null;
    }

    private static PreviewInput renderFailure(Flow flow, Input<?> input, InputSource source, @Nullable String triggerExpression, InputAndValue resolvedInput) {
        List<String> messages = resolvedInput.exceptions().stream().filter(InputOutputValidationException::isRenderError).map(InputOutputValidationException::getMessage).toList();
        String expression = triggerExpression != null ? triggerExpression : expression(Objects.toString(input.getDefaults(), null));
        if (messages.stream().anyMatch(FlowTriggerPreviewService::isNotRunInPreview)) {
            return new PreviewInput(input.getId(), input.getType(), null, source, expression, null);
        }
        log.warn("The input '{}' of the flow '{}.{}' could not be rendered: {}", input.getId(), flow.getNamespace(), flow.getId(), String.join(" ", messages));
        return new PreviewInput(input.getId(), input.getType(), null, source, expression, RENDER_FAILED);
    }

    private static boolean hasRenderError(InputAndValue input) {
        return input.exceptions() != null && input.exceptions().stream().anyMatch(InputOutputValidationException::isRenderError);
    }

    private static String errorOf(InputAndValue input) {
        if (input.exceptions() == null || input.exceptions().isEmpty()) {
            return null;
        }
        return input.exceptions().stream().map(InputOutputValidationException::getMessage).collect(Collectors.joining(" "));
    }

    private static String asText(Object value) {
        return value instanceof String text ? text : JacksonMapper.ofJson().valueToTree(value).toString();
    }

    private static String expression(Object value) {
        return value instanceof String string && PebbleUtil.containsOpeningBlockDelimiter(string) ? string : null;
    }

    private record Listener(Flow flow, io.kestra.plugin.core.trigger.Flow trigger) {
    }

    private record Match(Outcome outcome, Uncertainty uncertainty, List<WaitsFor> waitsFor) {
    }

    @FunctionalInterface
    private interface Condition {
        boolean isMet() throws InternalException;
    }

    private enum Verdict {
        MET,
        UNMET,
        UNKNOWN
    }

    public enum Outcome {
        WOULD_START,
        MAY_START,
        WOULD_FAIL
    }

    public enum Uncertainty {
        OTHER_FLOWS,
        CONDITION,
        TIME_WINDOW
    }

    public enum InputSource {
        TRIGGER,
        DEFAULT,
        NONE
    }

    public record Preview(boolean evaluated, int listeners, List<PreviewFlow> flows) {
    }

    public record PreviewFlow(String namespace, String flowId, String triggerId, Outcome outcome, Uncertainty uncertainty, List<WaitsFor> waitsFor, List<PreviewInput> inputs) {
    }

    public record WaitsFor(String namespace, String flowId) {
    }

    public record PreviewInput(String id, Type type, Object value, InputSource source, String expression, String error) {
    }
}
