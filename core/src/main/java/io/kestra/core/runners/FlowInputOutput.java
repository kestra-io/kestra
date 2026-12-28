package io.kestra.core.runners;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.encryption.EncryptionConfig;
import io.kestra.core.encryption.EncryptionService;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InputOutputValidationException;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.flows.input.ItemTypeInterface;
import io.kestra.core.models.flows.input.MultiselectInput;
import io.kestra.core.models.flows.input.SecretInput;
import io.kestra.core.models.flows.input.SelectInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.property.PropertyContext;
import io.kestra.core.models.property.URIFetcher;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.LabelService;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.TypeConverter;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.constraints.NotNull;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * Service class for manipulating Flow's Inputs and Outputs.
 */
@Singleton
public class FlowInputOutput {

    private static final ObjectMapper ION_MAPPER = JacksonMapper.ofIon();
    private static final ObjectMapper YAML_MAPPER = JacksonMapper.ofYaml();

    private final StorageInterface storageInterface;
    private final Optional<String> secretKey;
    private final Provider<RunContextFactory> runContextFactory; // Lazy init: avoid circular dependency error.
    private final ReusableInputsExpander reusableInputsExpander;
    private final LocalPathFactory localPathFactory;

    @Inject
    public FlowInputOutput(
        StorageInterface storageInterface,
        Provider<RunContextFactory> runContextFactory,
        EncryptionConfig encryptionConfig,
        ReusableInputsExpander reusableInputsExpander,
        LocalPathFactory localPathFactory) {
        this.storageInterface = storageInterface;
        this.runContextFactory = runContextFactory;
        this.secretKey = encryptionConfig.asOptional();
        this.reusableInputsExpander = reusableInputsExpander;
        this.localPathFactory = localPathFactory;
    }

    /**
     * Validate all the inputs of a given execution of a flow.
     *
     * @param inputs The Flow's inputs.
     * @param execution The Execution.
     * @param data The Execution's inputs data.
     * @return The list of {@link InputAndValue}.
     */
    public Mono<List<InputAndValue>> validateExecutionInputs(final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Publisher<CompletedPart> data) {
        if (ListUtils.isEmpty(inputs))
            return Mono.just(Collections.emptyList());

        return readData(inputs, execution, data, false)
            .map(inputData -> resolveInputs(inputs, flow, execution, inputData, false));
    }

    /**
     * Reads all the inputs of a given execution of a flow.
     *
     * @param flow The Flow.
     * @param execution The Execution.
     * @param data The Execution's inputs data.
     * @return The Map of typed inputs.
     */
    public Mono<Map<String, Object>> readExecutionInputs(final FlowInterface flow,
        final Execution execution,
        final Publisher<CompletedPart> data) {
        return this.readExecutionInputs(flow.getInputs(), flow, execution, data);
    }

    /**
     * Reads all the inputs of a given flow without requiring a pre-built execution.
     * Files are stored under the provided {@code executionId} so storage paths match the execution
     * that will be created from the returned inputs.
     *
     * @param flow The Flow.
     * @param executionId The ID that will be assigned to the execution.
     * @param data The execution's inputs data.
     * @return The Map of typed inputs.
     */
    public Mono<Map<String, Object>> readExecutionInputs(
        final FlowInterface flow,
        final String executionId,
        final Publisher<CompletedPart> data) {
        return readExecutionInputs(flow, executionId, null, data);
    }

    /**
     * Same as {@link #readExecutionInputs(FlowInterface, String, Publisher)}, rendering inputs against the
     * labels the created execution will carry: the flow's own merged with the given contributed ones.
     *
     * @param flow The Flow.
     * @param executionId The ID that will be assigned to the execution.
     * @param contributed The labels contributed by whoever starts the execution.
     * @param data The execution's inputs data.
     * @return The Map of typed inputs.
     */
    public Mono<Map<String, Object>> readExecutionInputs(
        final FlowInterface flow,
        final String executionId,
        @Nullable final List<Label> contributed,
        final Publisher<CompletedPart> data) {
        return readExecutionInputs(flow, minimalExecution(flow, executionId, contributed), data);
    }

    /**
     * Reads all the inputs of a given execution of a flow.
     *
     * @param inputs The Flow's inputs
     * @param execution The Execution.
     * @param data The Execution's inputs data.
     * @return The Map of typed inputs.
     */
    public Mono<Map<String, Object>> readExecutionInputs(final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Publisher<CompletedPart> data) {
        return readData(inputs, execution, data, true).map(inputData -> this.readExecutionInputs(inputs, flow, execution, inputData));
    }

    private Mono<Map<String, Object>> readData(List<Input<?>> rawInputs, Execution execution, Publisher<CompletedPart> data, boolean uploadFiles) {
        // Inline reusable-inputs references, then flatten FORMs so FILE part matching works against dotted leaf ids.
        final List<Input<?>> inputs = Input.expandToLeaves(reusableInputsExpander.expand(execution.getTenantId(), execution.getNamespace(), rawInputs));
        return Flux.from(data)
            .publishOn(Schedulers.boundedElastic()).<Map.Entry<String, Object>> handle((input, sink) ->
            {
                if (input instanceof CompletedFileUpload fileUpload) {
                    boolean oldStyleInput = false;
                    if ("files".equals(fileUpload.getName())) {
                        // we are maybe in an old-style usage of the input, let's check if there is an input named after the filename
                        oldStyleInput = inputs.stream().anyMatch(i -> i.getId().equals(fileUpload.getFilename()));
                    }
                    if (oldStyleInput) {
                        var runContext = runContextFactory.get().of(null, execution);
                        runContext.logger().warn(
                            "Using a deprecated way to upload a FILE input. You must set the input 'id' as part name and set the name of the file using the regular 'filename' part attribute."
                        );
                    }
                    String inputId = oldStyleInput ? fileUpload.getFilename() : fileUpload.getName();
                    String fileName = oldStyleInput ? FileInput.DEFAULT_EXTENSION : fileUpload.getFilename();
                    // An input not declared at all is left to the "undeclared input" warning below rather than rejected here.
                    boolean acceptsFile = ListUtils.emptyOnNull(inputs).stream()
                        .filter(i -> i.getId().equals(inputId))
                        .findFirst()
                        .map(i -> acceptsFileUpload(i.getType()))
                        .orElse(true);

                    if (!uploadFiles || !acceptsFile) {
                        URI from = URI.create(
                            "kestra://" + StorageContext
                                .forInput(execution, inputId, fileName)
                                .getContextStorageURI()
                        );
                        fileUpload.discard();
                        sink.next(Map.entry(inputId, new UploadedFile(from.toString())));
                    } else {
                        try {
                            final String fileExtension = FileInput.DEFAULT_EXTENSION;

                            String prefix = StringUtils.leftPad(fileName + "_", 3, "_");
                            File tempFile = File.createTempFile(prefix, fileExtension);
                            try (
                                var inputStream = fileUpload.getInputStream();
                                var outputStream = new FileOutputStream(tempFile)
                            ) {
                                inputStream.transferTo(outputStream);
                                URI from = storageInterface.from(execution, inputId, fileName, tempFile);
                                sink.next(Map.entry(inputId, new UploadedFile(from.toString())));
                            } finally {
                                if (!tempFile.delete()) {
                                    tempFile.deleteOnExit();
                                }
                            }
                        } catch (IOException e) {
                            fileUpload.discard();
                            sink.error(e);
                        }
                    }
                } else {
                    try {
                        sink.next(Map.entry(input.getName(), new String(input.getBytes())));
                    } catch (IOException e) {
                        sink.error(e);
                    }
                }
            })
            .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    private static boolean acceptsFileUpload(Type type) {
        return type == Type.FILE;
    }

    /**
     * Marks a value read from a multipart file part, so {@link #resolveInputs} can tell it apart
     * from user-typed text before it reaches {@link #parseType}, without ever leaking the wrapper
     * into a resolved input's value.
     */
    private record UploadedFile(String uri) {
    }

    public Map<String, Object> readExecutionInputs(
        final FlowInterface flow,
        final String executionId,
        final Map<String, ?> data) {
        return readExecutionInputs(flow.getInputs(), flow, minimalExecution(flow, executionId, null), data);
    }

    /**
     * Utility method for retrieving types inputs for a flow.
     *
     * @param flow The Flow.
     * @param execution The Execution.
     * @param data The Execution's inputs data.
     * @return The Map of typed inputs.
     */
    public Map<String, Object> readExecutionInputs(
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return readExecutionInputs(flow.getInputs(), flow, execution, data);
    }

    private Map<String, Object> readExecutionInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        Map<String, Object> resolved = this.resolveInputs(inputs, flow, execution, data, true, true)
            .stream()
            .filter(InputAndValue::enabled)
            .map(it ->
            {
                //TODO check to return all exception at-once.
                if (it.exceptions() != null && !it.exceptions().isEmpty()) {
                    throw InputOutputValidationException.merge(it.exceptions());
                }
                return new AbstractMap.SimpleEntry<>(it.input().getId(), it.value());
            })
            .collect(HashMap::new, (m, v) -> m.put(v.getKey(), v.getValue()), HashMap::putAll);
        if (resolved.size() < data.size()) {
            RunContext runContext = runContextFactory.get().of(flow, execution);
            for (var inputKey : data.keySet()) {
                if (!resolved.containsKey(inputKey)) {
                    runContext.logger().warn(
                        "Input {} was provided for workflow {}.{} but isn't declared in the workflow inputs",
                        inputKey,
                        flow.getNamespace(),
                        flow.getId()
                    );
                }
            }
        }
        return MapUtils.flattenToNestedMap(resolved);
    }

    /**
     * Utility method for retrieving types inputs.
     *
     * @param inputs The Flow's inputs
     * @param execution The Execution.
     * @param data The Execution's inputs data.
     * @return The Map of typed inputs.
     */
    public List<InputAndValue> resolveInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return resolveInputs(inputs, flow, execution, data, true);
    }

    public List<InputAndValue> resolveInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final boolean decryptSecrets) {
        return resolveInputs(inputs, flow, execution, data, decryptSecrets, false);
    }

    private List<InputAndValue> resolveInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final boolean decryptSecrets,
        final boolean forExecution) {
        if (inputs == null) {
            return Collections.emptyList();
        }

        // Inline reusable-inputs references, then flatten FORMs into dotted-id leaves so resolution runs on a flat
        // list and the nested payload reassembles via flattenToNestedMap. Idempotent on leaves.
        final List<Input<?>> leafInputs = Input.expandToLeaves(reusableInputsExpander.expand(execution.getTenantId(), execution.getNamespace(), inputs));

        final Map<String, ResolvableInput> resolvableInputMap = Collections.unmodifiableMap(
            leafInputs.stream()
                .map(input -> ResolvableInput.of(input, data.get(input.getId())))
                .collect(Collectors.toMap(it -> it.get().input().getId(), Function.identity(), (o1, o2) -> o1, LinkedHashMap::new))
        );

        // Inputs are always rendered with the real secret values (e.g. `secret('X') | length` must be right), the
        // secrets used are then masked in what is returned, as it is done for logs, unless they must be decrypted.
        final Map<String, Object> nullDefaults = nullDefaultInputs(flow);
        final DefaultRunContext runContext = (DefaultRunContext) runContextFactory.get().of(flow, execution, vars -> vars.withInputs(MapUtils.flattenToNestedMap(nullDefaults)));
        final InputRendering rendering = new InputRendering(runContext, nullDefaults);

        resolvableInputMap.values().forEach(input -> resolveInputValue(input, flow, execution, resolvableInputMap, rendering, forExecution));

        List<InputAndValue> resolved = resolvableInputMap.values().stream().map(ResolvableInput::get).toList();
        if (decryptSecrets || !runContext.hasSecrets()) {
            return resolved;
        }
        return resolved.stream().map(it -> maskSecrets(it, runContext::maskSecrets)).toList();
    }

    /**
     * Masks the secret values used while resolving an input in everything that is returned for display: the value,
     * the rendered input and the error messages.
     * <p>
     * The rendered options of a SELECT or MULTISELECT are deliberately left as is: they are the values a user submits,
     * so masking them would make the field unusable when an {@code expression} returns a secret (see #12045).
     */
    @SuppressWarnings("unchecked")
    private static InputAndValue maskSecrets(final InputAndValue inputAndValue, final UnaryOperator<String> masker) {
        Input<?> input = inputAndValue.input();
        Map<String, Object> serialized = JacksonMapper.toMap(input);
        Map<String, Object> toMask = new HashMap<>(serialized);
        boolean hasOptions = input instanceof SelectInput || input instanceof MultiselectInput;
        Object options = hasOptions ? toMask.remove("values") : null;
        Map<String, Object> masked = (Map<String, Object>) mask(toMask, masker);
        if (hasOptions && options != null) {
            masked.put("values", options);
        }
        if (!serialized.equals(masked)) {
            input = (Input<?>) JacksonMapper.toMap(masked, input.getClass());
        }

        Set<InputOutputValidationException> exceptions = inputAndValue.exceptions() == null ? null
            : inputAndValue.exceptions().stream()
                .map(e -> new InputOutputValidationException((String) mask(e.getMessage(), masker), e.isRenderError()))
                .collect(Collectors.toSet());

        return new InputAndValue(input, mask(inputAndValue.value(), masker), inputAndValue.enabled(), inputAndValue.isDefault(), exceptions);
    }

    private static Object mask(final Object object, final UnaryOperator<String> masker) {
        if (object instanceof String string) {
            return masker.apply(string);
        } else if (object instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(mask(key, masker), mask(value, masker)));
            return result;
        } else if (object instanceof Collection<?> collection) {
            return collection.stream().map(element -> mask(element, masker)).toList();
        }
        return object;
    }

    /**
     * The run context shared by all the inputs of a resolution, and the inputs that have a default, set to
     * {@code null} until they are resolved: {@link RunVariables} would otherwise render all the defaults when
     * building the run context, which could fail on a Pebble expression.
     */
    private record InputRendering(RunContext runContext, Map<String, Object> nullDefaults) {
        Map<String, Object> variablesFor(final Map<String, InputAndValue> dependencies) {
            Map<String, Object> flatInputs = new HashMap<>(nullDefaults);
            dependencies.forEach((id, dependency) -> flatInputs.put(id, dependency.value()));
            return Map.of("inputs", MapUtils.flattenToNestedMap(flatInputs));
        }
    }

    private Map<String, Object> nullDefaultInputs(final FlowInterface flow) {
        // FORM inputs are expanded to dotted leaves first, and defaults are injected into the flat map
        // before nesting so they end up under the form key (e.g. inputs.environment.region).
        Map<String, Object> nullDefaults = new HashMap<>();
        for (Input<?> input : flow == null ? List.<Input<?>>of() : flow.resolvableInputs(reusableInputsExpander)) {
            if (input.getDefaults() != null) {
                nullDefaults.put(input.getId(), null);
            }
        }
        return nullDefaults;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private InputAndValue resolveInputValue(
        final @NotNull ResolvableInput resolvable,
        final FlowInterface flow,
        final @NotNull Execution execution,
        final @NotNull Map<String, ResolvableInput> inputs,
        final @NotNull InputRendering rendering,
        final boolean forExecution) {

        // return immediately if the input is already resolved
        if (resolvable.isResolved())
            return resolvable.get();

        Input<?> input = resolvable.get().input();

        try {
            // Resolve all input dependencies and check whether input is enabled
            final Map<String, InputAndValue> dependencies = resolveAllDependentInputs(input, flow, execution, inputs, rendering, forExecution);
            // Note: Secrets are always decrypted here because they can be part of expressions used to render inputs such as SELECT & MULTI_SELECT.
            final RunContext runContext = rendering.runContext();
            final Map<String, Object> variables = rendering.variablesFor(dependencies);

            boolean isInputEnabled = dependencies.isEmpty() ||
                dependencies.values().stream().allMatch(it -> it.enabled() && it.value() != null);

            final Optional<String> dependsOnCondition = Optional.ofNullable(input.getDependsOn()).map(DependsOn::condition);
            if (dependsOnCondition.isPresent() && isInputEnabled) {
                try {
                    isInputEnabled = Boolean.TRUE.equals(runContext.renderTyped(dependsOnCondition.get(), variables));
                } catch (IllegalVariableEvaluationException e) {
                    resolvable.resolveWithError(
                        InputOutputValidationException.of("Invalid condition: " + e.getMessage())
                    );
                    isInputEnabled = false;
                }
            }

            // return immediately if the input is not enabled
            if (!isInputEnabled) {
                resolvable.resolveWithEnabled(false);
                return resolvable.get();
            }

            // render input (e.g. a SELECT's dynamic `expression` values). A failure here means the field
            // itself can't be rendered, so flag it as a render error so the UI can surface it eagerly.
            // When creating an execution with a custom value allowed, the list is not needed: the value is accepted as is.
            boolean skipRendering = forExecution
                && input instanceof RenderableInput renderable
                && Boolean.TRUE.equals(renderable.getAllowCustomValue())
                && resolvable.get().value() != null;
            try {
                if (!skipRendering) {
                    input = RenderableInput.mayRenderInput(input, expression ->
                    {
                        try {
                            return runContext.renderTyped(expression, variables);
                        } catch (IllegalVariableEvaluationException e) {
                            throw new RuntimeException(e.getMessage(), e);
                        }
                    });
                }
            } catch (Exception e) {
                resolvable.resolveWithError(InputOutputValidationException.ofRenderError(e.getMessage(), input));
                return resolvable.get();
            }
            resolvable.setInput(input);

            // Reject a file upload bound to an input that doesn't accept one.
            if (resolvable.isFromFileUpload() && !acceptsFileUpload(input.getType())) {
                resolvable.resolveWithError(InputOutputValidationException.of(
                    "A file upload is only accepted by an input of type FILE, but this input is of type %s.".formatted(input.getType()),
                    input
                ));
                return resolvable.get();
            }

            Object value = resolvable.get().value();

            // Pebble renders a null reference as ""; treat "" as absent for non-text types.
            if (value instanceof String s && s.isEmpty() && !isTextType(input.getType())) {
                value = null;
            }

            // resolve default if needed; a `defaults` that is a Pebble expression (e.g. subflow()/secret())
            // can itself fail to render — that is also a broken field, so flag it as a render error.
            if (value == null && input.getDefaults() != null) {
                try {
                    value = resolveDefaultValue(input, runContext, variables);
                } catch (Exception e) {
                    resolvable.resolveWithError(InputOutputValidationException.ofRenderError(e.getMessage(), input));
                    return resolvable.get();
                }
                resolvable.isDefault(true);
            }

            // validate and parse input value
            if (value == null) {
                if (input.getRequired()) {
                    resolvable.resolveWithError(InputOutputValidationException.of("Missing required input:" + input.getId()));
                } else {
                    resolvable.resolveWithValue(null);
                }
            } else {
                var parsedInput = parseData(execution, input, value);
                try {
                    parsedInput.ifPresent(parsed -> ((Input) resolvable.get().input()).validate(parsed.getValue()));
                    parsedInput.ifPresent(typed -> resolvable.resolveWithValue(typed.getValue()));
                } catch (ConstraintViolationException e) {
                    Input<?> finalInput = input;
                    Set<InputOutputValidationException> exceptions = e.getConstraintViolations().stream()
                        .map(c -> InputOutputValidationException.of(c.getMessage(), finalInput))
                        .collect(Collectors.toSet());
                    resolvable.resolveWithError(exceptions);
                }
            }
        } catch (IllegalArgumentException | ConstraintViolationException e) {
            resolvable.resolveWithError(InputOutputValidationException.of(e.getMessage(), input));
        } catch (Exception e) {
            resolvable.resolveWithError(InputOutputValidationException.of(e.getMessage()));
        }

        return resolvable.get();
    }

    public static Object resolveDefaultValue(Input<?> input, PropertyContext renderer) throws IllegalVariableEvaluationException {
        return resolveDefaultValue(input, renderer, Map.of());
    }

    private static Object resolveDefaultValue(Input<?> input, PropertyContext renderer, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return switch (input.getType()) {
            case STRING, SELECT, SECRET, EMAIL -> resolveDefaultPropertyAs(input, renderer, variables, String.class);
            case INT -> resolveDefaultPropertyAs(input, renderer, variables, Integer.class);
            case FLOAT -> resolveDefaultPropertyAs(input, renderer, variables, Float.class);
            case BOOL -> resolveDefaultPropertyAs(input, renderer, variables, Boolean.class);
            case DATETIME -> resolveDefaultPropertyAs(input, renderer, variables, Instant.class);
            case DATE -> resolveDefaultPropertyAs(input, renderer, variables, LocalDate.class);
            case TIME -> resolveDefaultPropertyAs(input, renderer, variables, LocalTime.class);
            case DURATION -> resolveDefaultPropertyAs(input, renderer, variables, Duration.class);
            case FILE, URI -> resolveDefaultPropertyAs(input, renderer, variables, URI.class);
            case JSON, ION, YAML -> resolveDefaultPropertyAs(input, renderer, variables, Object.class);
            case ARRAY -> resolveDefaultPropertyAsList(input, renderer, variables, Object.class);
            case MULTISELECT -> resolveDefaultPropertyAsList(input, renderer, variables, String.class);
            case FORM, REUSABLE_INPUTS -> throw new IllegalStateException("FORM and REUSABLE_INPUTS inputs must be expanded before resolution");
        };
    }

    /**
     * Returns {@code true} for input types that treat an empty string as a valid value.
     * All other types (INT, FLOAT, BOOL, DATE/TIME variants, DURATION, JSON, ION, YAML, URI, FILE,
     * ARRAY, MULTISELECT) cannot be meaningfully parsed from {@code ""} and should treat it as absent.
     * FORM inputs are always expanded before reaching this point, so they are intentionally omitted.
     */
    private static boolean isTextType(Type type) {
        return type == Type.STRING || type == Type.SELECT
            || type == Type.EMAIL || type == Type.SECRET;
    }

    @SuppressWarnings("unchecked")
    private static <T> Object resolveDefaultPropertyAs(Input<?> input, PropertyContext renderer, Map<String, Object> variables, Class<T> clazz) throws IllegalVariableEvaluationException {
        return Property.as((Property<T>) input.getDefaults().skipCache(), renderer, clazz, variables);
    }

    @SuppressWarnings("unchecked")
    private static <T> Object resolveDefaultPropertyAsList(Input<?> input, PropertyContext renderer, Map<String, Object> variables, Class<T> clazz) throws IllegalVariableEvaluationException {
        return Property.asList((Property<List<T>>) input.getDefaults().skipCache(), renderer, clazz, variables);
    }

    private Map<String, InputAndValue> resolveAllDependentInputs(final Input<?> input, final FlowInterface flow, final Execution execution, final Map<String, ResolvableInput> inputs,
        final InputRendering rendering,
        final boolean forExecution) {
        return Optional.ofNullable(input.getDependsOn())
            .map(DependsOn::inputs)
            .stream()
            .flatMap(Collection::stream)
            .filter(id -> !id.equals(input.getId()))
            .map(inputs::get)
            .filter(Objects::nonNull) // input may declare unknown or non-necessary dependencies. Let's ignore.
            .map(it -> resolveInputValue(it, flow, execution, inputs, rendering, forExecution))
            .collect(Collectors.toMap(it -> it.input().getId(), Function.identity()));
    }

    public Map<String, Object> typedOutputs(
        final FlowInterface flow,
        final Execution execution,
        final Map<String, Object> in) {
        return typedOutputs(flow.getOutputs(), execution, in);
    }

    public Map<String, Object> typedOutputs(List<Output> outputs, Execution execution, Map<String, Object> in) {
        if (outputs == null) {
            return Map.of();
        }

        Map<String, Object> results = outputs
            .stream()
            .map(output ->
            {
                Object current = in == null ? null : in.get(output.getId());
                try {
                    if (current == null) {
                        if ( Boolean.FALSE.equals(output.getRequired())) {
                            return Optional.of(new AbstractMap.SimpleEntry<>(output.getId(), null));
                        }
                        else {
                            throw InputOutputValidationException.of("Output '" + output.getId() + "' is required", output);
                        }
                    }
                    return parseData(execution, output, current);
                } catch (IllegalArgumentException | ConstraintViolationException e) {
                    throw InputOutputValidationException.of(e.getMessage(), output);
                } catch (Exception e) {
                    throw InputOutputValidationException.of(e.getMessage());
                }
            })
            .filter(Optional::isPresent)
            .map(Optional::get)
            .collect(HashMap::new, (map, entry) -> map.put(entry.getKey(), entry.getValue()), Map::putAll);

        // Ensure outputs are compliant with tasks outputs.
        return JacksonMapper.toMap(results);
    }

    private Optional<AbstractMap.SimpleEntry<String, Object>> parseData(
        final Execution execution,
        final Data data,
        final Object current) throws Exception {
        if (data.getType() == null) {
            return Optional.of(new AbstractMap.SimpleEntry<>(data.getId(), current));
        }

        final Type elementType = data instanceof ItemTypeInterface itemTypeInterface ? itemTypeInterface.getItemType() : null;

        return Optional.of(
            new AbstractMap.SimpleEntry<>(
                data.getId(),
                parseType(execution, data.getType(), data.getId(), elementType, current, data)
            )
        );
    }

    /**
     * Coerces a scalar input value to its typed form for {@code type}, returning empty for types whose parsing needs
     * execution-time infrastructure (FILE, SECRET) or structural/document handling (URI, ARRAY, MULTISELECT, JSON,
     * ION, YAML, FORM, REUSABLE_INPUTS). Shared by input resolution ({@link #parseType}) and save-time flow validation
     * so both coerce a literal identically.
     */
    public static Optional<Object> parseScalarInputValue(Type type, Object current) {
        return Optional.ofNullable(switch (type) {
            case STRING, EMAIL, SELECT -> current.toString();
            case INT -> TypeConverter.toInteger(current);
            case FLOAT -> TypeConverter.toFloat(current);
            case BOOL -> {
                if (current instanceof Boolean b) {
                    yield b;
                }

                if (!(current instanceof String s &&
                    (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")))) {
                    throw new IllegalArgumentException("Unable to parse `" + current + "` as a boolean");
                }

                yield TypeConverter.toBoolean(current);
            }
            case DATETIME -> TypeConverter.toInstant(current);
            case DATE -> TypeConverter.toLocalDate(current);
            case TIME -> TypeConverter.toLocalTime(current);
            case DURATION -> TypeConverter.toDuration(current);
            case FILE, URI, SECRET, JSON, ION, YAML, ARRAY, MULTISELECT, FORM, REUSABLE_INPUTS -> null;
        });
    }

    private Object parseType(Execution execution, Type type, String id, Type elementType, Object current, Data data) throws Exception {
        try {
            return switch (type) {
                case STRING, EMAIL, SELECT, INT, FLOAT, BOOL, DATETIME, DATE, TIME, DURATION ->
                    parseScalarInputValue(type, current).orElseThrow();
                case SECRET -> {
                    if (secretKey.isEmpty()) {
                        throw new Exception("Unable to use a `SECRET` input/output as encryption is not configured");
                    }
                    if (data instanceof SecretInput secretInput) {
                        secretInput.validate(current.toString());
                    }
                    String encrypted = EncryptionService.encrypt(secretKey.get(), current.toString());
                    yield EncryptedString.from(encrypted);
                }
                case FILE -> {
                    URI uri = URI.create(current.toString().replace(File.separator, "/"));

                    if (URIFetcher.supports(uri)) {
                        yield uri;
                    } else {
                        File requestedFile = new File(current.toString());
                        // Read through LocalPath so allowed-paths is enforced and the stream is opened on the
                        // path it validated, not on the one we were given, which a symlink swap could re-point.
                        try (InputStream authorized = localPathFactory.createLocalPath().get(requestedFile.toURI())) {
                            yield storageInterface.put(
                                execution.getTenantId(),
                                execution.getNamespace(),
                                StorageContext.forInput(execution, id, requestedFile.getName()).getContextStorageURI(),
                                authorized
                            );
                        } catch (NoSuchFileException e) {
                            throw new IllegalArgumentException("The file '" + requestedFile + "' does not exist.", e);
                        } catch (InvalidPathException e) {
                            throw new IllegalArgumentException("The file '%s' does not have a valid path.".formatted(requestedFile), e);
                        } catch (SecurityException e) {
                            // The original message holds the absolute path, which discloses the working directory of the server when the given path is relative.
                            throw new IllegalArgumentException(
                                "The file '%s' is not authorized. Its path must be allowed inside the Kestra configuration using the `%s` property.".formatted(requestedFile, LocalPath.ALLOWED_PATHS_CONFIG), e
                            );
                        }
                    }
                }
                case JSON -> (current instanceof Map || current instanceof Collection<?>) ? current : JacksonMapper.toObject(current.toString());
                case ION -> (current instanceof Map || current instanceof Collection<?>) ? current : ION_MAPPER.readValue(current.toString(), JacksonMapper.OBJECT_TYPE_REFERENCE);
                case YAML -> (current instanceof Map || current instanceof Collection<?>) ? current : YAML_MAPPER.readValue(current.toString(), JacksonMapper.OBJECT_TYPE_REFERENCE);
                case URI -> {
                    URI uri = java.net.URI.create(current.toString());
                    if (uri.getScheme() == null) {
                        throw new IllegalArgumentException("Invalid URI format.");
                    }
                    yield current.toString();
                }
                case ARRAY, MULTISELECT -> {
                    List<?> asList;
                    if (current instanceof List<?> list) {
                        asList = list;
                    } else {
                        asList = JacksonMapper.toList(((String) current));
                    }

                    if (elementType != null) {
                        // recursively parse the elements only once
                        yield asList.stream()
                            .map(throwFunction(element ->
                            {
                                try {
                                    return parseType(execution, elementType, id, null, element, data);
                                } catch (Throwable e) {
                                    throw new IllegalArgumentException("Unable to parse array element as `" + elementType + "` on `" + element + "`", e);
                                }
                            }))
                            .toList();
                    } else {
                        yield asList;
                    }
                }
                case FORM, REUSABLE_INPUTS -> throw new IllegalStateException("FORM and REUSABLE_INPUTS inputs must be expanded before resolution");
            };
        } catch (IllegalArgumentException | ConstraintViolationException e) {
            throw e;
        } catch (Throwable e) {
            throw new Exception(" errors:\n```\n" + e.getMessage() + "\n```");
        }
    }

    private static Execution minimalExecution(FlowInterface flow, String executionId, @Nullable List<Label> contributed) {
        return Execution.builder()
            .id(executionId)
            .tenantId(flow.getTenantId())
            .namespace(flow.getNamespace())
            .flowId(flow.getId())
            .flowRevision(flow.getRevision())
            .state(new State())
            .variables(flow.getVariables())
            .labels(LabelService.forExecution(flow, contributed, executionId))
            .build();
    }

    /**
     * Mutable wrapper to hold a flow's input, and it's resolved value.
     */
    private static class ResolvableInput implements Supplier<InputAndValue> {
        /**
         * The flow's inputs.
         */
        private InputAndValue input;
        /**
         * Specify whether the input's value is resoled.
         */
        private boolean isResolved;
        /**
         * Whether the raw value came from a multipart file part, as opposed to user-typed text.
         */
        private final boolean fromFileUpload;

        public static ResolvableInput of(@NotNull final Input<?> input, @Nullable final Object value) {
            if (value instanceof UploadedFile(String uri)) {
                return new ResolvableInput(new InputAndValue(input, uri), false, true);
            }
            return new ResolvableInput(new InputAndValue(input, value), false, false);
        }

        private ResolvableInput(InputAndValue input, boolean isResolved, boolean fromFileUpload) {
            this.input = input;
            this.isResolved = isResolved;
            this.fromFileUpload = fromFileUpload;
        }

        @Override
        public InputAndValue get() {
            return input;
        }

        public void isDefault(boolean isDefault) {
            this.input = new InputAndValue(this.input.input(), this.input.value(), this.input.enabled(), isDefault, this.input.exceptions());
        }

        public void setInput(final Input<?> input) {
            this.input = new InputAndValue(input, this.input.value(), this.input.enabled(), this.input.isDefault(), this.input.exceptions());
        }

        public void resolveWithEnabled(boolean enabled) {
            this.input = new InputAndValue(this.input.input(), input.value(), enabled, this.input.isDefault(), this.input.exceptions());
            markAsResolved();
        }

        public void resolveWithValue(@Nullable Object value) {
            this.input = new InputAndValue(this.input.input(), value, this.input.enabled(), this.input.isDefault(), this.input.exceptions());
            markAsResolved();
        }

        public void resolveWithError(@Nullable Set<InputOutputValidationException> exception) {
            this.input = new InputAndValue(this.input.input(), this.input.value(), this.input.enabled(), this.input.isDefault(), exception);
            markAsResolved();
        }

        private void resolveWithError(@Nullable InputOutputValidationException exception) {
            resolveWithError(Collections.singleton(exception));
        }

        private void markAsResolved() {
            this.isResolved = true;
        }

        public boolean isResolved() {
            return isResolved;
        }

        public boolean isFromFileUpload() {
            return fromFileUpload;
        }
    }
}
