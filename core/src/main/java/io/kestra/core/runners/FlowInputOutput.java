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
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.encryption.EncryptionConfig;
import io.kestra.core.encryption.EncryptionService;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.exceptions.InputOutputValidationException;
import io.kestra.core.models.Label;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.flows.*;
import io.kestra.core.models.flows.input.AssetInput;
import io.kestra.core.models.flows.input.FileInput;
import io.kestra.core.models.flows.input.InputAndValue;
import io.kestra.core.models.flows.input.ItemTypeInterface;
import io.kestra.core.models.flows.input.MultiselectInput;
import io.kestra.core.models.flows.input.SecretInput;
import io.kestra.core.models.flows.input.SelectInput;
import io.kestra.core.models.flows.input.TableInput;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.property.PropertyContext;
import io.kestra.core.models.property.URIFetcher;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.models.validations.ManualConstraintViolation;
import io.kestra.core.searchable.SearchableData;
import io.kestra.core.searchable.SearchableDataRepositoryInterface;
import io.kestra.core.searchable.SearchableDataUtils;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.services.LabelService;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.PebbleUtil;
import io.kestra.core.utils.TypeConverter;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolation;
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
    private final SearchableDataRepositoryInterface searchableDataRepository;
    private final AssetInputResolver assetInputResolver;

    @Inject
    public FlowInputOutput(
        StorageInterface storageInterface,
        Provider<RunContextFactory> runContextFactory,
        EncryptionConfig encryptionConfig,
        ReusableInputsExpander reusableInputsExpander,
        LocalPathFactory localPathFactory,
        SearchableDataRepositoryInterface searchableDataRepository,
        AssetInputResolver assetInputResolver) {
        this.storageInterface = storageInterface;
        this.runContextFactory = runContextFactory;
        this.secretKey = encryptionConfig.asOptional();
        this.reusableInputsExpander = reusableInputsExpander;
        this.localPathFactory = localPathFactory;
        this.searchableDataRepository = searchableDataRepository;
        this.assetInputResolver = assetInputResolver;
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
        return validateInputs(inputs, flow, execution, data, false);
    }

    /** Validates Pause resume values and renders descriptions without exposing decrypted secrets. */
    public Mono<List<InputAndValue>> validateResumeInputs(final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Publisher<CompletedPart> data) {
        return validateInputs(inputs, flow, execution, data, true);
    }

    private Mono<List<InputAndValue>> validateInputs(final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Publisher<CompletedPart> data,
        final boolean renderDescriptions) {
        if (ListUtils.isEmpty(inputs))
            return Mono.just(Collections.emptyList());

        return withRequestContext(
            readData(inputs, execution, data, false),
            inputData -> resolveInputs(inputs, flow, execution, inputData, false, renderDescriptions, false)
        );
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
        return withRequestContext(readData(inputs, execution, data, true), inputData -> this.readExecutionInputs(inputs, flow, execution, inputData));
    }

    // The multipart read hops to another thread, which loses the request and its user, which the asset ACL of an ASSET input relies on.
    private static <T, R> Mono<R> withRequestContext(Mono<T> mono, Function<T, R> mapper) {
        PropagatedContext requestContext = PropagatedContext.getOrEmpty();
        return mono.map(value ->
        {
            try (PropagatedContext.Scope ignored = requestContext.propagate()) {
                return mapper.apply(value);
            }
        });
    }

    private Mono<Map<String, Object>> readData(List<Input<?>> rawInputs, Execution execution, Publisher<CompletedPart> data, boolean uploadFiles) {
        // Inline reusable-inputs references, then flatten FORMs so FILE part matching works against dotted leaf ids.
        final List<Input<?>> inputs = Input.expandToLeaves(reusableInputsExpander.expand(execution.getTenantId(), execution.getNamespace(), rawInputs));
        // Micronaut 5 passes a literal null, rather than an empty publisher, when the multipart body is absent.
        return (data == null ? Flux.<CompletedPart> empty() : Flux.from(data))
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
                        // Releases the part now it has been read.
                        IOUtils.closeQuietly(fileUpload);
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
                            IOUtils.closeQuietly(fileUpload);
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
        return readExecutionInputs(flow, executionId, null, data);
    }

    /**
     * Same as {@link #readExecutionInputs(FlowInterface, String, Map)}, rendering inputs against the labels
     * the created execution will carry: the flow's own merged with the given contributed ones.
     */
    public Map<String, Object> readExecutionInputs(
        final FlowInterface flow,
        final String executionId,
        @Nullable final List<Label> contributed,
        final Map<String, ?> data) {
        return readExecutionInputs(flow.getInputs(), flow, minimalExecution(flow, executionId, contributed), data);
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

    /**
     * Indexes the searchable inputs of an execution. A failure is logged and doesn't fail the execution, which is then not searchable.
     */
    private void saveSearchableData(final FlowInterface flow, final Execution execution, final List<SearchableData> searchableData) {
        if (searchableData.isEmpty()) {
            return;
        }

        try {
            searchableDataRepository.saveBatch(searchableData);
        } catch (Exception e) {
            runContextFactory.get().of(flow, execution).logger()
                .error("Failed to index the searchable inputs of the execution '{}', they will not be searchable: {}", execution.getId(), e.getMessage(), e);
        }
    }

    /**
     * Reads the given inputs of an execution from already parsed values, such as the onResume inputs of a paused task.
     *
     * @throws InputOutputValidationException if a value is invalid
     */
    public Map<String, Object> readExecutionInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return readExecutionInputs(inputs, flow, execution, data, _ ->
        {
        });
    }

    /**
     * @param beforeIndexing called with the typed inputs once they are all valid and before the searchable ones are
     *        indexed, so a caller that rejects the execution by throwing leaves no orphan rows
     */
    public Map<String, Object> readExecutionInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final Consumer<Map<String, Object>> beforeIndexing) {
        List<SearchableData> searchableData = new ArrayList<>();
        Map<String, Object> resolved = this.resolveInputs(inputs, flow, execution, data, true, false, true)
            .stream()
            .filter(InputAndValue::enabled)
            .peek(it ->
            {
                //TODO check to return all exception at-once.
                if (it.exceptions() != null && !it.exceptions().isEmpty()) {
                    throw InputOutputValidationException.merge(it.exceptions());
                }
            })
            .map(it ->
            {
                if (Boolean.TRUE.equals(it.input().getSearchable())) {
                    RunContext runContext = runContextFactory.get().of(flow, execution);
                    try {
                        searchableData.addAll(SearchableDataUtils.toSearchableData(runContext.logger(), execution, it.input(), it.value()));
                    } catch (Exception e) {
                        runContext.logger()
                            .error("Failed to index the searchable input '{}' of the execution '{}', it will not be searchable: {}", it.input().getId(), execution.getId(), e.getMessage(), e);
                    }
                }

                return new AbstractMap.SimpleEntry<>(it.input().getId(), it.value());
            })
            .collect(HashMap::new, (m, v) -> m.put(v.getKey(), v.getValue()), HashMap::putAll);
        Map<String, Object> typed = MapUtils.flattenToNestedMap(resolved);
        beforeIndexing.accept(typed);
        // saved only once every input is valid, so a rejected execution leaves no orphan rows
        saveSearchableData(flow, execution, searchableData);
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
        return typed;
    }

    /**
     * Resolves, in one pass and without indexing anything, the typed inputs a new execution would carry, defaults
     * included, and what makes them invalid.
     */
    public TypedInputs resolveTypedInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        Resolution resolution = resolve(inputs, flow, execution, data, false, false, null);
        Map<String, Object> values = new HashMap<>();
        resolution.plain().stream()
            .filter(InputAndValue::enabled)
            .forEach(it -> values.put(it.input().getId(), it.value()));
        List<String> errors = resolution.masked().stream()
            .filter(it -> it.exceptions() != null)
            .flatMap(it -> it.exceptions().stream())
            .map(Throwable::getMessage)
            .toList();
        return new TypedInputs(MapUtils.flattenToNestedMap(values), errors);
    }

    /**
     * @param values the typed inputs, secrets in plain text: never return them to a client
     * @param errors why the given inputs are invalid, secrets masked
     */
    public record TypedInputs(Map<String, Object> values, List<String> errors) {
    }

    /**
     * Resolves inputs with secrets MASKED: SAFE to return to a client (API, UI, MCP, logs).
     * Never use resolveInputsWithPlainTextSecrets for anything that leaves the server.
     */
    public List<InputAndValue> resolveInputsMasked(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return resolveInputs(inputs, flow, execution, data, false, false, false);
    }

    /**
     * Resolves inputs with secrets DECRYPTED in plain text: UNSAFE to return to a client.
     * Only for server-side use that needs the real values, e.g. building the actual execution.
     */
    public List<InputAndValue> resolveInputsWithPlainTextSecrets(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return resolveInputs(inputs, flow, execution, data, true, false, false);
    }

    public List<InputAndValue> resolveInputsMasked(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final VariableRenderer renderer) {
        return resolveInputs(inputs, flow, execution, data, false, false, true, renderer);
    }

    /** Resolves Pause resume form defaults and descriptions with secrets masked. */
    public List<InputAndValue> resolveResumeInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data) {
        return resolveInputs(inputs, flow, execution, data, false, true, false);
    }

    private List<InputAndValue> resolveInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final boolean decryptSecrets,
        final boolean renderDescriptions,
        final boolean forExecution) {
        return resolveInputs(inputs, flow, execution, data, decryptSecrets, renderDescriptions, forExecution, null);
    }

    private List<InputAndValue> resolveInputs(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final boolean decryptSecrets,
        final boolean renderDescriptions,
        final boolean forExecution,
        final @Nullable VariableRenderer renderer) {
        Resolution resolution = resolve(inputs, flow, execution, data, renderDescriptions, forExecution, renderer);
        return decryptSecrets ? resolution.plain() : resolution.masked();
    }

    private record Resolution(List<InputAndValue> plain, @Nullable DefaultRunContext runContext) {
        private List<InputAndValue> masked() {
            if (runContext == null || !runContext.hasSecrets()) {
                return plain;
            }
            return plain.stream().map(it -> maskSecrets(it, runContext::maskSecrets)).toList();
        }
    }

    private Resolution resolve(
        final List<Input<?>> inputs,
        final FlowInterface flow,
        final Execution execution,
        final Map<String, ?> data,
        final boolean renderDescriptions,
        final boolean forExecution,
        final @Nullable VariableRenderer renderer) {
        if (inputs == null) {
            return new Resolution(Collections.emptyList(), null);
        }

        // Inline reusable-inputs references, then flatten FORMs into dotted-id leaves so resolution runs on a flat
        // list and the nested payload reassembles via flattenToNestedMap. Idempotent on leaves.
        final List<Input<?>> leafInputs = Input.expandToLeaves(reusableInputsExpander.expand(execution.getTenantId(), execution.getNamespace(), inputs));

        final Map<String, ResolvableInput> resolvableInputMap = Collections.unmodifiableMap(
            leafInputs.stream()
                .map(input -> ResolvableInput.of(input, data.get(input.getId())))
                .collect(Collectors.toMap(it -> it.get().input().getId(), Function.identity(), (o1, o2) -> o1, LinkedHashMap::new))
        );

        // Unless a renderer is given, inputs are rendered with the real secret values (e.g. `secret('X') | length` must be
        // right), the secrets used are then masked in what is returned, as it is done for logs, unless they must be decrypted.
        final Map<String, Object> nullDefaults = nullDefaultInputs(flow);
        final Function<RunVariables.Builder, RunVariables.Builder> withNullDefaults = vars -> vars.withInputs(MapUtils.flattenToNestedMap(nullDefaults));
        final DefaultRunContext runContext = (DefaultRunContext) (renderer == null
            ? runContextFactory.get().of(flow, execution, withNullDefaults)
            : runContextFactory.get().of(flow, execution, withNullDefaults, false, renderer));
        final InputRendering rendering = new InputRendering(runContext, nullDefaults, renderer != null);

        resolvableInputMap.values().forEach(input -> resolveInputValue(input, flow, execution, resolvableInputMap, rendering, renderDescriptions, forExecution));

        return new Resolution(resolvableInputMap.values().stream().map(ResolvableInput::get).toList(), runContext);
    }

    /**
     * Masks the secret values used while resolving an input in everything that is returned for display: the value,
     * the rendered input (e.g. a description) and the error messages.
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
                .map(e -> new InputOutputValidationException((String) mask(e.getMessage(), masker), e.isRenderError(), e.getPath(), (String) mask(e.getDetail(), masker)))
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

    /** Whether a preview leaves this value unread: a local path for a FILE input, an ARRAY of FILE items or a TABLE FILE column. */
    public static boolean hasUnreadLocalFile(final Input<?> input, @Nullable final Object raw) {
        Object value = raw instanceof String json && (input instanceof TableInput || input instanceof ItemTypeInterface) ? jsonListOrSelf(json) : raw;
        if (input instanceof TableInput table && value instanceof List<?> rows) {
            return rows.stream().anyMatch(
                row -> row instanceof Map<?, ?> cells
                    && ListUtils.emptyOnNull(table.getColumns()).stream().anyMatch(column -> hasUnreadLocalFile(column, cells.get(column.getId())))
            );
        }
        Type itemType = input instanceof ItemTypeInterface items ? items.getItemType() : null;
        if (Type.FILE == itemType && value instanceof Collection<?> items) {
            return items.stream().anyMatch(FlowInputOutput::isLocalPath);
        }
        return Type.FILE == input.getType() && isLocalPath(value);
    }

    private static boolean isLocalPath(@Nullable final Object value) {
        return value instanceof String path && !URIFetcher.supports(path);
    }

    private static Object jsonListOrSelf(final String json) {
        try {
            return JacksonMapper.toList(json);
        } catch (JsonProcessingException e) {
            return json;
        }
    }

    /**
     * The run context shared by all the inputs of a resolution, and the inputs that have a default, set to
     * {@code null} until they are resolved: {@link RunVariables} would otherwise render all the defaults when
     * building the run context, which could fail on a Pebble expression.
     */
    private record InputRendering(RunContext runContext, Map<String, Object> nullDefaults, boolean preview) {
        String renderErrorMessage(final Exception e) {
            if (!preview) {
                return e.getMessage();
            }
            StringJoiner messages = new StringJoiner(" ");
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause.getMessage() != null) {
                    messages.add(cause.getMessage());
                }
            }
            return messages.toString();
        }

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
        for (Input<?> input : flow == null ? List.<Input<?>> of() : flow.resolvableInputs(reusableInputsExpander)) {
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
        final boolean renderDescriptions,
        final boolean forExecution) {

        // return immediately if the input is already resolved
        if (resolvable.isResolved())
            return resolvable.get();

        Input<?> input = resolvable.get().input();

        try {
            // Resolve all input dependencies and check whether input is enabled
            final Map<String, InputAndValue> dependencies = resolveAllDependentInputs(input, flow, execution, inputs, rendering, renderDescriptions, forExecution);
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
                resolvable.resolveWithError(InputOutputValidationException.ofRenderError(rendering.renderErrorMessage(e), input));
                return resolvable.get();
            }
            if (renderDescriptions && input.getDescription() != null && PebbleUtil.containsOpeningBlockDelimiter(input.getDescription())) {
                try {
                    input = input.withDescription(runContext.render(input.getDescription(), variables));
                } catch (IllegalVariableEvaluationException ignored) {
                    // Descriptions can contain literal Pebble examples with unavailable variables.
                }
            }
            if (input instanceof TableInput table && !ListUtils.isEmpty(table.getFilters()) && table.getDefaults() != null) {
                try {
                    input = table.withMatchingDefaults(resolveDefaultValue(table, runContext, variables) instanceof List<?> rows ? rows : List.of());
                } catch (Exception e) {
                    resolvable.resolveWithError(InputOutputValidationException.ofRenderError(rendering.renderErrorMessage(e), input));
                    return resolvable.get();
                }
            }
            resolvable.setInput(input);

            // Reject a file upload bound to an input that doesn't accept one.
            if (resolvable.isFromFileUpload() && !acceptsFileUpload(input.getType())) {
                resolvable.resolveWithError(
                    InputOutputValidationException.of(
                        "A file upload is only accepted by an input of type FILE, but this input is of type %s.".formatted(input.getType()),
                        input
                    )
                );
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
                    if (input instanceof TableInput table && value instanceof List<?> rows) {
                        value = table.matchingRows(rows);
                    }
                } catch (Exception e) {
                    resolvable.resolveWithError(InputOutputValidationException.ofRenderError(rendering.renderErrorMessage(e), input));
                    return resolvable.get();
                }
                resolvable.isDefault(true);
            }

            if (rendering.preview() && hasUnreadLocalFile(input, value)) {
                resolvable.resolveWithValue(value);
                return resolvable.get();
            }

            // validate and parse input value
            if (value == null) {
                if (input.getRequired()) {
                    resolvable.resolveWithError(InputOutputValidationException.of("Missing required input: " + input.getId()));
                } else {
                    resolvable.resolveWithValue(null);
                }
            } else {
                try {
                    var parsedInput = parseData(execution, input, input.getType(), value);
                    parsedInput.ifPresent(parsed -> ((Input) resolvable.get().input()).validate(parsed.getValue()));
                    if (!resolvable.get().isDefault() && input instanceof TableInput table && parsedInput.isPresent() && parsedInput.get().getValue() instanceof List<?> rows) {
                        table.validateSubmittedRows(rows);
                    }
                    parsedInput.ifPresent(typed -> resolvable.resolveWithValue(typed.getValue()));
                } catch (ConstraintViolationException e) {
                    Input<?> finalInput = input;
                    Set<InputOutputValidationException> exceptions = e.getConstraintViolations().stream()
                        .map(c -> InputOutputValidationException.of(c.getMessage(), finalInput, pathOf(c, finalInput)))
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

    /**
     * The violation's property path when it points inside the value ({@code id.a[0].b}), null when it is about the
     * input as a whole. Bean-validation violations on the input's own fields are not value locations, so the path is
     * only kept when it continues past the id with a {@code .} or a {@code [}.
     */
    private static String pathOf(ConstraintViolation<?> violation, Input<?> input) {
        String path = violation.getPropertyPath().toString();
        String id = input.getId();

        if (!path.startsWith(id) || path.length() == id.length()) {
            return null;
        }

        char next = path.charAt(id.length());
        return next == '.' || next == '[' ? path : null;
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
            case TABLE -> resolveDefaultPropertyAsList(input, renderer, variables, Object.class);
            case ASSET -> Boolean.TRUE.equals(((AssetInput) input).getMultiple())
                ? resolveDefaultPropertyAsList(input, renderer, variables, String.class)
                : resolveDefaultPropertyAs(input, renderer, variables, String.class);
            case FORM, REUSABLE_INPUTS -> throw new IllegalStateException("FORM and REUSABLE_INPUTS inputs must be expanded before resolution");
        };
    }

    /**
     * Returns {@code true} for input types that treat an empty string as a valid value.
     * All other types (INT, FLOAT, BOOL, DATE/TIME variants, DURATION, JSON, ION, YAML, URI, FILE,
     * ARRAY, MULTISELECT) cannot be meaningfully parsed from {@code ""} and should treat it as absent.
     * FORM inputs are always expanded before reaching this point, so they are intentionally omitted.
     */
    public static boolean isTextType(Type type) {
        return type == Type.STRING || type == Type.SELECT
            || type == Type.EMAIL || type == Type.SECRET;
    }

    @SuppressWarnings("unchecked")
    private static <T> Object resolveDefaultPropertyAs(Input<?> input, PropertyContext renderer, Map<String, Object> variables, Class<T> clazz) throws IllegalVariableEvaluationException {
        return Property.as((Property<T>) input.getDefaults(), renderer, clazz, variables);
    }

    @SuppressWarnings("unchecked")
    private static <T> Object resolveDefaultPropertyAsList(Input<?> input, PropertyContext renderer, Map<String, Object> variables, Class<T> clazz) throws IllegalVariableEvaluationException {
        return Property.asList((Property<List<T>>) input.getDefaults(), renderer, clazz, variables);
    }

    private Map<String, InputAndValue> resolveAllDependentInputs(final Input<?> input, final FlowInterface flow, final Execution execution, final Map<String, ResolvableInput> inputs,
        final InputRendering rendering, final boolean renderDescriptions, final boolean forExecution) {
        return Optional.ofNullable(input.getDependsOn())
            .map(DependsOn::inputs)
            .stream()
            .flatMap(Collection::stream)
            .filter(id -> !id.equals(input.getId()))
            .map(inputs::get)
            .filter(Objects::nonNull) // input may declare unknown or non-necessary dependencies. Let's ignore.
            .map(it -> resolveInputValue(it, flow, execution, inputs, rendering, renderDescriptions, forExecution))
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
                        if (Boolean.FALSE.equals(output.getRequired())) {
                            return Optional.of(new AbstractMap.SimpleEntry<>(output.getId(), null));
                        } else {
                            throw InputOutputValidationException.of("Output '" + output.getId() + "' is required", output);
                        }
                    }
                    return parseData(execution, output, output.getType() == null ? null : output.getType().parsedAs(), current);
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
        final Type type,
        final Object current) throws Exception {
        if (type == null) {
            return Optional.of(new AbstractMap.SimpleEntry<>(data.getId(), current));
        }

        final Type elementType = data instanceof ItemTypeInterface itemTypeInterface ? itemTypeInterface.getItemType() : null;

        return Optional.of(
            new AbstractMap.SimpleEntry<>(
                data.getId(),
                parseType(execution, type, data.getId(), elementType, current, data)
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

                if (
                    !(current instanceof String s &&
                        (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")))
                ) {
                    throw new IllegalArgumentException("Unable to parse `" + current + "` as a boolean");
                }

                yield TypeConverter.toBoolean(current);
            }
            case DATETIME -> TypeConverter.toInstant(current);
            case DATE -> TypeConverter.toLocalDate(current);
            case TIME -> TypeConverter.toLocalTime(current);
            case DURATION -> TypeConverter.toDuration(current);
            case FILE, URI, SECRET, JSON, ION, YAML, ARRAY, MULTISELECT, TABLE, FORM, REUSABLE_INPUTS, ASSET -> null;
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
                                "The file '%s' is not authorized. Its path must be allowed inside the Kestra configuration using the `%s` property."
                                    .formatted(requestedFile, LocalPath.ALLOWED_PATHS_CONFIG),
                                e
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
                case TABLE -> parseTable(execution, (TableInput) data, current);
                case ASSET -> assetInputResolver.resolve(execution, data instanceof AssetInput assetInput ? assetInput : null, current);
                case FORM, REUSABLE_INPUTS -> throw new IllegalStateException("FORM and REUSABLE_INPUTS inputs must be expanded before resolution");
            };
        } catch (IllegalArgumentException | ConstraintViolationException e) {
            throw e;
        } catch (Throwable e) {
            throw new Exception(" errors:\n```\n" + e.getMessage() + "\n```");
        }
    }

    private List<Map<String, Object>> parseTable(Execution execution, TableInput table, Object current) throws Exception {
        List<?> rows = current instanceof List<?> list ? list : JacksonMapper.toList(current.toString());

        Set<ConstraintViolation<?>> violations = new LinkedHashSet<>();
        List<Map<String, Object>> parsed = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Object value = rows.get(i);
            if (!(value instanceof Map<?, ?> map)) {
                violations.add(violation("expected an object", table, table.getId() + "[" + i + "]", value));
                continue;
            }
            parsed.add(parseRecord(execution, table.getColumns(), map, table.getId() + "[" + i + "]", violations));
        }
        if (!violations.isEmpty()) {
            throw ManualConstraintViolation.toConstraintViolationException(violations);
        }
        return parsed;
    }

    /**
     * Coerces and validates one record against its typed fields, a {@code TABLE} row against the table columns.
     * Every failing field is reported into {@code violations}, so a caller can surface all of them at once, with
     * {@code path} + the field id as its property path ({@code disks[1].size_gb}), which is where the value sits inside
     * the input.
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private Map<String, Object> parseRecord(Execution execution, List<Input<?>> fields, Map<?, ?> row, String path, Set<ConstraintViolation<?>> violations) {
        Map<String, Object> record = new LinkedHashMap<>();
        Set<String> declared = fields.stream().map(Input::getId).collect(Collectors.toSet());
        row.keySet().stream()
            .map(String::valueOf)
            .filter(key -> !declared.contains(key))
            .forEach(key -> violations.add(violation("it is not declared", fields.getFirst(), path + "." + key, row.get(key))));
        for (Input<?> field : fields) {
            String propertyPath = path + "." + field.getId();
            Object value = row.get(field.getId());
            if (value instanceof String s && s.isEmpty() && !isTextType(field.getType())) {
                value = null;
            }
            if (value == null) {
                if (Boolean.TRUE.equals(field.getRequired())) {
                    violations.add(violation("missing required value", field, propertyPath, null));
                } else {
                    record.put(field.getId(), null);
                }
                continue;
            }
            try {
                Type itemType = field instanceof ItemTypeInterface item ? item.getItemType() : null;
                Object parsed = parseType(execution, field.getType(), field.getId(), itemType, value, field);
                ((Input) field).validate(parsed);
                record.put(field.getId(), parsed);
            } catch (ConstraintViolationException e) {
                Object invalid = value;
                e.getConstraintViolations().forEach(c -> violations.add(violation(c.getMessage(), field, propertyPath, invalid)));
            } catch (Exception e) {
                violations.add(violation(e.getMessage(), field, propertyPath, value));
            }
        }
        return record;
    }

    private static ConstraintViolation<?> violation(String message, Input<?> input, String propertyPath, Object invalidValue) {
        return ManualConstraintViolation.of(message, input, Input.class, propertyPath, invalidValue);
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
