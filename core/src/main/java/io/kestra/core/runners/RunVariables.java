package io.kestra.core.runners;

import java.security.GeneralSecurityException;
import java.util.*;
import java.util.function.Consumer;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.flows.Input;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.flows.input.SecretInput;
import io.kestra.core.models.property.PropertyContext;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.utils.ListUtils;
import io.kestra.plugin.core.trigger.Schedule;

import lombok.AllArgsConstructor;
import lombok.With;

/**
 * Class for building {@link RunContext} variables.
 */
public final class RunVariables {
    public static final String SECRET_CONSUMER_VARIABLE_NAME = "addSecretConsumer";
    public static final String FIXTURE_FILES_KEY = "io.kestra.datatype:test_fixtures_files";
    public static final String ENVS = "envs";

    /**
     * Creates an immutable map representation of the given {@link Task}.
     *
     * @param task The TaskRun from which to create variables.
     * @return a new immutable {@link Map}.
     */
    static Map<String, Object> of(final Task task) {
        return Map.of(
            "id", task.getId(),
            "type", task.getType()
        );
    }

    public static Map<String, Object> executionFormattedOutputMap(TaskRun taskRun) {
        return Optional.ofNullable(taskRun.getOutputs())
            .map(
                o -> Map.of(
                    "outputs",
                    (Object) Map.of(
                        taskRun.getTaskId(),
                        Optional.ofNullable(taskRun.getValue())
                            .map(v -> Map.of(v, (Object) o))
                            .orElse(o)
                    )
                )
            ).orElse(Collections.emptyMap());
    }

    /**
     * Creates an immutable map representation of the given {@link TaskRun}.
     *
     * @param taskRun The TaskRun from which to create variables.
     * @return a new immutable {@link Map}.
     */
    static Map<String, Object> of(final TaskRun taskRun) {
        ImmutableMap.Builder<String, Object> builder = ImmutableMap.<String, Object> builder()
            .put("id", taskRun.getId())
            .put("startDate", taskRun.getState().getStartDate())
            .put("attemptsCount", taskRun.getAttempts() == null ? 0 : taskRun.getAttempts().size());

        if (taskRun.getParentTaskRunId() != null) {
            builder.put("parentId", taskRun.getParentTaskRunId());
        }

        if (taskRun.getValue() != null) {
            builder.put("value", taskRun.getValue());
        }

        if (taskRun.getIteration() != null) {
            builder.put("iteration", taskRun.getIteration());
        }

        return builder.build();
    }

    /**
     * Creates an immutable map representation of the given {@link FlowInterface}.
     *
     * @param flow The flow from which to create variables.
     * @return a new immutable {@link Map}.
     */
    static Map<String, Object> of(final FlowInterface flow) {
        ImmutableMap.Builder<String, Object> builder = ImmutableMap.builder();
        builder.put("id", flow.getId())
            .put("namespace", flow.getNamespace());

        Optional.ofNullable(flow.getRevision())
            .ifPresent(revision -> builder.put("revision", revision));

        Optional.ofNullable(flow.getTenantId())
            .ifPresent(tenantId -> builder.put("tenantId", tenantId));

        return builder.build();
    }

    /**
     * Creates an immutable map representation of the given {@link AbstractTrigger}.
     *
     * @param trigger The trigger from which to create variables.
     * @return a new immutable {@link Map}.
     */
    static Map<String, Object> of(final AbstractTrigger trigger) {
        return Map.of(
            "id", trigger.getId(),
            "type", trigger.getType()
        );
    }

    /**
     * Builder interface for construction run variables.
     */
    public interface Builder {

        Builder withFlow(FlowInterface flow);

        Builder withInputs(Map<String, Object> inputs);

        Builder withTask(Task task);

        Builder withExecution(Execution execution);

        Builder withTaskRun(TaskRun taskRun);

        Builder withDecryptVariables(boolean decryptVariables);

        Builder withVariables(Map<String, Object> variables);

        Builder withTrigger(AbstractTrigger trigger);

        Builder withEnvs(Map<String, ?> envs);

        Builder withGlobals(Map<?, ?> globals);

        Builder withSecretInputs(List<String> secretInputs);

        Builder withKestraConfiguration(KestraConfiguration kestraConfiguration);

        /**
         * Builds the immutable map of run variables.
         *
         * @param logger The {@link RunContextLogger logger}
         * @return The immutable map of variables.
         */
        Map<String, Object> build(RunContextLogger logger, PropertyContext propertyContext);
    }

    public record KestraConfiguration(String environment, String url) {
    }

    /**
     * Default builder class for constructing variables.
     */
    @AllArgsConstructor
    @With
    public static class DefaultBuilder implements RunVariables.Builder {

        protected FlowInterface flow;
        protected Task task;
        protected Execution execution;
        protected TaskRun taskRun;
        protected AbstractTrigger trigger;
        protected boolean decryptVariables = true;
        protected Map<String, Object> variables;
        protected Map<String, Object> inputs;
        protected Map<String, ?> envs;
        protected Map<?, ?> globals;
        private final Optional<String> secretKey;
        private List<String> secretInputs;
        private KestraConfiguration kestraConfiguration;

        public DefaultBuilder() {
            this(Optional.empty());
        }

        public DefaultBuilder(final Optional<String> secretKey) {
            this.secretKey = secretKey;
        }

        // Note: for performance reason, cloning maps should be avoided as much as possible.
        @Override
        public Map<String, Object> build(final RunContextLogger logger, final PropertyContext propertyContext) {
            ImmutableMap.Builder<String, Object> builder = ImmutableMap.builder();

            builder.put(ENVS, envs != null ? envs : Map.of());
            builder.put("globals", globals != null ? globals : Map.of());

            // Flow
            if (flow != null) {
                builder.put("flow", RunVariables.of(flow));
            }

            // Task
            if (task != null) {
                builder.put("task", RunVariables.of(task));
            }

            // TaskRun
            if (taskRun != null) {
                builder.put("taskrun", RunVariables.of(taskRun));
            }

            // Trigger
            if (trigger != null) {
                builder.put("trigger", RunVariables.of(trigger));
            }

            // Parents
            if (taskRun != null && execution != null) {
                List<Map<String, Object>> parents = execution.parents(taskRun);
                builder.put("parents", parents);
                if (!parents.isEmpty()) {
                    builder.put("parent", parents.getFirst());
                }
            }

            // Execution
            if (execution != null) {
                ImmutableMap.Builder<String, Object> executionMap = ImmutableMap.builder();

                executionMap.put("id", execution.getId());

                if (execution.getState() != null) { // can occur in tests
                    executionMap.put("state", execution.getState().getCurrent());
                }

                Optional.ofNullable(execution.getState()).map(State::getStartDate)
                    .ifPresent(startDate -> executionMap.put("startDate", startDate));

                Optional.ofNullable(execution.getOriginalId())
                    .ifPresent(originalId -> executionMap.put("originalId", originalId));

                if (execution.getOutputs() != null) {
                    executionMap.put("outputs", execution.getOutputs());
                }

                builder.put("execution", executionMap.build());

                if (execution.getTaskRunList() != null) {
                    Map<String, Object> outputs = execution.outputs();
                    if (decryptVariables) {
                        final Secret secret = new Secret(secretKey, logger);
                        outputs = secret.decrypt(outputs);
                    }
                    builder.put("outputs", outputs);

                    Map<String, Object> tasksMap = new HashMap<>();

                    execution.getTaskRunList().forEach(taskRun ->
                    {
                        if (taskRun.getState() != null) {
                            if (taskRun.getValue() == null) {
                                tasksMap.put(taskRun.getTaskId(), Map.of("state", taskRun.getState().getCurrent()));
                            } else {
                                if (tasksMap.containsKey(taskRun.getTaskId())) {
                                    @SuppressWarnings("unchecked")
                                    Map<String, Object> taskRunMap = (Map<String, Object>) tasksMap.get(taskRun.getTaskId());
                                    taskRunMap.put(taskRun.getValue(), Map.of("state", taskRun.getState().getCurrent()));
                                    tasksMap.put(taskRun.getTaskId(), taskRunMap);
                                } else {
                                    Map<String, Object> taskRunMap = new HashMap<>();
                                    taskRunMap.put(taskRun.getValue(), Map.of("state", taskRun.getState().getCurrent()));
                                    tasksMap.put(taskRun.getTaskId(), taskRunMap);
                                }
                            }
                        }
                    });

                    builder.put("tasks", tasksMap);
                }

                // Inputs
                Map<String, Object> inputs = this.inputs == null ? new HashMap<>() : new HashMap<>(this.inputs);
                if (execution.getInputs() != null) {
                    inputs.putAll(execution.getInputs());
                    if (decryptVariables && flow != null && flow.getInputs() != null) {
                        // if some inputs are of type secret, we decode them
                        final Secret secret = new Secret(secretKey, logger);
                        // Expand FORM inputs so SECRET children are decoded by their dotted path; decodeInput already
                        // navigates the nested inputs map for dotted ids.
                        for (Input<?> input : flow.resolvableInputs()) {
                            if (input instanceof SecretInput) {
                                decodeInput(secret, input.getId(), inputs);
                            }
                        }
                    }
                }

                if (flow != null && flow.getInputs() != null) {
                    // Create a new PropertyContext with 'flow' variables which are required by some pebble expressions.
                    PropertyContextWithVariables context = new PropertyContextWithVariables(propertyContext, Map.of("flow", RunVariables.of(flow)));

                    // we add default inputs value from the flow if not already set, this will be useful for triggers.
                    // FORM inputs are expanded to dotted leaves so a grouped child's default nests under its form key.
                    flow.resolvableInputs().stream()
                        .filter(input -> input.getDefaults() != null && !containsNested(inputs, input.getId()))
                        .forEach(input ->
                        {
                            try {
                                putNested(inputs, input.getId(), FlowInputOutput.resolveDefaultValue(input, context));
                            } catch (IllegalVariableEvaluationException e) {
                                // Silent catch, if an input depends on another input, or a variable that is populated at runtime / input filling time, we can't resolve it here.
                            }
                        });
                }

                if (!inputs.isEmpty()) {
                    builder.put("inputs", inputs);

                    // if a secret input is used, add it to the list of secrets to mask on the logger
                    if (logger != null && !ListUtils.isEmpty(secretInputs)) {
                        for (String secretInput : secretInputs) {
                            Object secretValue = getNested(inputs, secretInput);
                            if (secretValue != null) {
                                String secret;
                                // if decryption is disabled, secret input would be still a map of type and encrypted value
                                if (!decryptVariables) {
                                    secret = ((Map<String, String>) secretValue).get("value");
                                } else {
                                    secret = (String) secretValue;
                                }
                                if (secret != null) {
                                    logger.usedSecret(secret);
                                }
                            }
                        }
                    }
                }

                if (execution.getTrigger() != null && execution.getTrigger().getVariables() != null) {
                    Map<String, Object> outputs = execution.getTrigger().getVariables();
                    if (decryptVariables) {
                        final Secret secret = new Secret(secretKey, logger);
                        outputs = secret.decrypt(outputs);
                    }
                    // tells which trigger set these variables, copied so that the execution's own ones are not mutated
                    outputs = new HashMap<>(outputs);
                    outputs.put("_context", Map.of("id", execution.getTrigger().getId(), "type", execution.getTrigger().getType()));
                    builder.put("trigger", outputs);

                    // temporal hack to add back the `schedule`variables
                    // will be removed in 2.0
                    if (Schedule.class.getName().equals(execution.getTrigger().getType())) {
                        // add back its variables inside the `schedule` variables
                        builder.put("schedule", execution.getTrigger().getVariables());
                    }
                }

                if (execution.getLabels() != null) {
                    builder.put("labels", Label.toNestedMap(execution.getLabels()));
                }

                if (flow == null) {
                    FlowInterface flowFromExecution = GenericFlow.builder()
                        .id(execution.getFlowId())
                        .tenantId(execution.getTenantId())
                        .revision(execution.getFlowRevision())
                        .namespace(execution.getNamespace())
                        .build();
                    builder.put("flow", RunVariables.of(flowFromExecution));
                }
            } else if (flow != null) {
                // if the execution is null, we should add flow labels
                // this is useful for triggers that don't have an execution
                builder.put("labels", Label.toNestedMap(flow.getLabels()));
            }

            // variables
            Optional.ofNullable(execution)
                .map(Execution::getVariables)
                .or(() -> Optional.ofNullable(flow).map(FlowInterface::getVariables))
                .map(HashMap::new)
                .ifPresent(variables ->
                {
                    Object fixtureFiles = variables.remove(FIXTURE_FILES_KEY);
                    builder.put("vars", ImmutableMap.copyOf(variables));

                    if (fixtureFiles != null) {
                        builder.put("files", fixtureFiles);
                    }
                });

            // Kestra configuration
            if (kestraConfiguration != null) {
                Map<String, String> kestra = HashMap.newHashMap(2);
                if (kestraConfiguration.environment() != null) {
                    kestra.put("environment", kestraConfiguration.environment());
                }
                if (kestraConfiguration.url() != null) {
                    kestra.put("url", kestraConfiguration.url());
                }
                builder.put("kestra", kestra);
            }

            // adds any additional variables
            if (variables != null) {
                builder.putAll(variables);
            }

            if (logger != null && (variables == null || !variables.containsKey(RunVariables.SECRET_CONSUMER_VARIABLE_NAME))) {
                builder.put(RunVariables.SECRET_CONSUMER_VARIABLE_NAME, (Consumer<String>) logger::usedSecret);
            }

            return builder.build();
        }

        @SuppressWarnings("unchecked")
        private void decodeInput(Secret secret, String id, Map<String, Object> inputs) {
            if (inputs == null) {
                return;
            }

            // find the input value that can be nested in case the input has a '.' in it.
            if (id.indexOf('.') > -1) {
                String nestedId = id.substring(0, id.indexOf('.'));
                String restOfId = id.substring(id.indexOf('.') + 1);
                Object nested = inputs.get(nestedId);
                if (nested instanceof Map<?, ?> nestedMap) {
                    decodeInput(secret, restOfId, (Map<String, Object>) nestedMap);
                }
            } else if (inputs.containsKey(id)) {
                Object value = inputs.get(id);
                if (value instanceof Map<?, ?> encryptedString) {
                    try {
                        String decoded = secret.decrypt((String) encryptedString.get("value"));
                        inputs.put(id, decoded);
                    } catch (GeneralSecurityException e) {
                        throw new RuntimeException(e);
                    }
                }
                // if the value is already a String (e.g. already decrypted), leave it as-is
            }
        }

        /**
         * Nested-aware containsKey for a dotted id (e.g. {@code environment.region}): walks the nested input map and
         * returns true only when every segment resolves down to the leaf key.
         */
        @SuppressWarnings("unchecked")
        private boolean containsNested(Map<String, Object> inputs, String id) {
            int dot = id.indexOf('.');
            if (dot < 0) {
                return inputs.containsKey(id);
            }
            Object child = inputs.get(id.substring(0, dot));
            return child instanceof Map<?, ?> map && containsNested((Map<String, Object>) map, id.substring(dot + 1));
        }

        /**
         * Nested-aware get for a dotted id (e.g. {@code credentials.api_key}): walks the nested input map and returns
         * the leaf value, or {@code null} if any segment is missing or not a map.
         */
        @SuppressWarnings("unchecked")
        private Object getNested(Map<String, Object> inputs, String id) {
            int dot = id.indexOf('.');
            if (dot < 0) {
                return inputs.get(id);
            }
            Object child = inputs.get(id.substring(0, dot));
            return child instanceof Map<?, ?> map ? getNested((Map<String, Object>) map, id.substring(dot + 1)) : null;
        }

        /**
         * Nested-aware put for a dotted id: creates intermediate maps as needed so a FORM child default lands under its
         * form key (mirrors {@link io.kestra.core.utils.MapUtils#flattenToNestedMap(Map)}).
         */
        @SuppressWarnings("unchecked")
        private void putNested(Map<String, Object> inputs, String id, Object value) {
            int dot = id.indexOf('.');
            if (dot < 0) {
                inputs.put(id, value);
                return;
            }
            String head = id.substring(0, dot);
            Object child = inputs.get(head);
            if (!(child instanceof Map)) {
                child = new HashMap<String, Object>();
                inputs.put(head, child);
            }
            putNested((Map<String, Object>) child, id.substring(dot + 1), value);
        }
    }

    private RunVariables() {
    }

    private record PropertyContextWithVariables(
        PropertyContext delegate,
        Map<String, Object> variables) implements PropertyContext {

        @Override
        public String render(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
            return delegate.render(inline, variables.isEmpty() ? this.variables : variables);
        }

        @Override
        public Map<String, Object> render(Map<String, Object> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
            return delegate.render(inline, variables.isEmpty() ? this.variables : variables);
        }
    }
}
