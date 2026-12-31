package io.kestra.core.runners;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.lang3.RandomStringUtils;
import org.slf4j.Logger;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.google.common.base.CaseFormat;
import com.google.common.collect.ImmutableMap;

import io.kestra.core.assets.AssetEmitContext;
import io.kestra.core.assets.AssetManagerFactory;
import io.kestra.core.encryption.EncryptionConfig;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.Plugin;
import io.kestra.core.models.assets.AssetsDeclaration;
import io.kestra.core.models.assets.TriggerAssetsDeclaration;
import io.kestra.core.models.executions.AbstractMetricEntry;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.State;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.common.EncryptedString;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.plugins.PluginConfigurations;
import io.kestra.core.queues.QueueException;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.storages.Storage;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.core.utils.VersionProvider;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Nullable;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;
import lombok.With;

import static io.kestra.core.utils.MapUtils.mergeWithNullableValues;
import static io.kestra.core.utils.Rethrow.throwFunction;

/**
 * Default and mutable implementation of {@link RunContext}.
 */
public class DefaultRunContext extends RunContext {
    /** The only variables that can hold an {@link EncryptedString}, so the only ones worth walking on read. */
    private static final Set<String> SECRET_BEARING_VARIABLES = Set.of("inputs", "outputs", "trigger");

    /** {@code execution} is not one of them: the notification templates are rendered with the execution they report on. */
    private static final Set<String> NON_REPLACEABLE_VARIABLES = Set.of("flow", RunVariables.SECRET_CONSUMER_VARIABLE_NAME);

    // Prefix kept when shortening an over-long dynamic-taskrun id; leaves room for "-" + a 5-digit hash
    // suffix so the result stays within Task.ID_MAX_LENGTH (250 + 1 + 5 = 256) while staying collision-safe.
    private static final int TASK_ID_TRUNCATED_PREFIX_LENGTH = 250;

    // Injected manually inside init(ApplicationContext), which RunContextFactory never calls: an accessor must handle a service that is still null
    private ApplicationContext applicationContext;
    private VariableRenderer variableRenderer;
    private MetricRegistry meterRegistry;
    private VersionProvider version;
    private KVStoreService kvStoreService;
    private AssetManagerFactory assetManagerFactory;
    private Optional<String> secretKey;
    private WorkingDir workingDir;
    private Validator validator;
    private LocalPath localPath;
    private SDK sdk;
    private Checkpoints checkpoints;
    private Traces traces;

    private Map<String, Object> variables;
    private boolean decryptVariables = true;
    private Map<String, Object> decryptedVariables;
    private final List<AbstractMetricEntry<?>> metrics = new ArrayList<>(4); // init to 4 to save memory as tasks usually produce few metrics if any
    private RunContextLogger logger;
    private final List<WorkerTaskResult> dynamicWorkerTaskResult = new ArrayList<>(0); // init to 0 to save memory: this is used by only one task
    private String triggerExecutionId;
    private Storage storage;
    private Map<String, Object> pluginConfiguration;
    private List<String> secretOutputs;
    private volatile String traceParent;

    // those are only used to validate dynamic properties inside the RunContextProperty
    private Task task;
    private AbstractTrigger trigger;

    private volatile AssetEmitter assetEmitter;
    private AssetEmitContext assetEmitContext;

    private final AtomicBoolean isInitialized = new AtomicBoolean(false);

    /**
     * Creates a new {@link DefaultRunContext} instance.
     */
    public DefaultRunContext() {
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @JsonIgnore
    public String getTriggerExecutionId() {
        if (this.triggerExecutionId == null) {
            throw new IllegalStateException("triggerExecutionId is not defined");
        }
        return triggerExecutionId;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @JsonInclude
    public Map<String, Object> getVariables() {
        if (!decryptVariables) {
            return variables;
        }
        if (decryptedVariables == null) {
            decryptedVariables = decryptSecretSubtrees(variables);
        }
        return decryptedVariables;
    }

    /**
     * Returns the variables exactly as they were built, with secret values still encrypted. Callers serializing this
     * run context across a process boundary must use this instead of {@link #getVariables()} so that no plaintext
     * secret is ever written to a queue.
     */
    @JsonIgnore
    Map<String, Object> rawVariables() {
        return variables;
    }

    /**
     * Decrypts the three subtrees that can hold an {@link EncryptedString}, registering every value it decrypts with
     * the logger so the secret is masked in this run context's logs from the moment it is first read.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> decryptSecretSubtrees(Map<String, Object> variables) {
        // an absent key is not a reason to skip: Secret unwraps the value and warns, which is how a run context
        // with no encryption configured has always exposed an EncryptedString
        if (variables == null || secretKey == null) {
            return variables;
        }

        Map<String, Object> decrypted = null;
        final Secret secret = new Secret(secretKey, this::logger, this::usedSecretOutput);
        for (String key : SECRET_BEARING_VARIABLES) {
            if (variables.get(key) instanceof Map<?, ?> subtree) {
                if (decrypted == null) {
                    decrypted = new HashMap<>(variables);
                }
                decrypted.put(key, secret.decrypt((Map<String, Object>) subtree));
            }
        }
        return decrypted == null ? variables : decrypted;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @JsonInclude
    public String getTraceParent() {
        return traceParent;
    }

    @Override
    public void setTraceParent(String traceParent) {
        this.traceParent = traceParent;

        // add it inside variables if not already present to be available in expressions
        if (traceParent != null && !this.variables.containsKey("trace")) {
            this.variables = ImmutableMap.<String, Object> builder()
                .putAll(this.variables)
                .put("trace", Map.of("parent", traceParent))
                .build();
            this.decryptedVariables = null;
        }
    }

    @JsonIgnore
    Task getTask() {
        return task;
    }

    @JsonIgnore
    AbstractTrigger getTrigger() {
        return trigger;
    }

    void init(final ApplicationContext applicationContext) {
        if (isInitialized.compareAndSet(false, true)) {
            this.applicationContext = applicationContext;

            // init beans
            if (this.workingDir == null) {
                // we only init the workingDir if not already init for the WorkingDirectory task to keep the same working directory
                this.workingDir = applicationContext.getBean(WorkingDirFactory.class).createWorkingDirectory();
            }
            this.variableRenderer = applicationContext.getBean(VariableRenderer.class);
            this.meterRegistry = applicationContext.getBean(MetricRegistry.class);
            this.version = applicationContext.getBean(VersionProvider.class);
            this.kvStoreService = applicationContext.getBean(KVStoreService.class);
            this.secretKey = applicationContext.getBean(EncryptionConfig.class).asOptional();
            this.validator = applicationContext.getBean(Validator.class);
            this.localPath = applicationContext.getBean(LocalPathFactory.class).createLocalPath(this);
            this.assetManagerFactory = applicationContext.getBean(AssetManagerFactory.class);
            this.sdk = applicationContext.getBean(RunContextSDKFactory.class).create(applicationContext, this);
            this.checkpoints = applicationContext.getBean(RunContextCheckpointsFactory.class).create(this);
            this.traces = applicationContext.getBean(RunContextTracesFactory.class).create(applicationContext, this);
        }
    }

    void setVariables(final Map<String, Object> variables) {
        this.variables = Collections.unmodifiableMap(variables);
        this.decryptedVariables = null;
    }

    void setStorage(final Storage storage) {
        this.storage = storage;
    }

    void setLogger(final RunContextLogger logger) {
        this.logger = logger;

        // this is used when a run context is re-hydrated so we need to add again the decrypted SECRET flow outputs
        if (!ListUtils.isEmpty(secretOutputs)) {
            secretOutputs.forEach(logger::usedSecret);
        }
    }

    boolean hasSecrets() {
        return logger.hasSecrets();
    }

    String maskSecrets(final String data) {
        return logger.maskSecrets(data);
    }

    /**
     * Registers a value to be masked in this run context's logs, and records it in {@link #secretOutputs}.
     * Makes a defensive copy of the list, since {@link #clone()} may share it with another run context.
     */
    void usedSecretOutput(final String secret) {
        logger.usedSecret(secret);
        List<String> updated = new ArrayList<>(ListUtils.emptyOnNull(secretOutputs));
        updated.add(secret);
        secretOutputs = updated;
    }

    void setPluginConfiguration(final Map<String, Object> pluginConfiguration) {
        this.pluginConfiguration = pluginConfiguration;
    }

    void setTriggerExecutionId(final String triggerExecutionId) {
        this.triggerExecutionId = triggerExecutionId;
    }

    void setTask(final Task task) {
        this.task = task;
    }

    void setAssetEmitContext(final AssetEmitContext assetEmitContext) {
        this.assetEmitContext = assetEmitContext;
    }

    /**
     * Returns an emitter for the assets declared under the task's {@code assets}, sent on behalf of its task run in the given state.
     * Only the worker writes declared assets, so unlike {@link #assets()} this is not on {@link RunContext}.
     */
    public AssetEmitter assets(Declared declared) {
        return assetManagerFactory.declared(this, assetEmitContext, declared.state(), declared.endDate(), declared.alreadyUsed());
    }

    public void finishAssets(State.Type state, AssetEmit used) {
        if (assetEmitContext != null) {
            assetManagerFactory.finish(this, assetEmitContext, state, used);
        }
    }

    void setTrigger(final AbstractTrigger trigger) {
        this.trigger = trigger;
    }

    /**
     * {@inheritDoc}
     */
    @SuppressWarnings("MethodDoesntCallSuperMethod")
    @Override
    public DefaultRunContext clone() {
        DefaultRunContext runContext = new DefaultRunContext();
        runContext.variables = new HashMap<>(this.variables);
        runContext.workingDir = this.workingDir;
        runContext.logger = this.logger;
        runContext.storage = this.storage;
        runContext.pluginConfiguration = this.pluginConfiguration;
        runContext.secretOutputs = this.secretOutputs;
        runContext.decryptVariables = this.decryptVariables;
        runContext.assetEmitContext = this.assetEmitContext;
        if (isInitialized.get()) {
            //Inject all services
            runContext.init(applicationContext);
        }
        return runContext;
    }

    @Override
    public RunContext cloneForPlugin(Plugin plugin) {
        PluginConfigurations pluginConfigurations = applicationContext.getBean(PluginConfigurations.class);
        DefaultRunContext runContext = clone();
        runContext.pluginConfiguration = pluginConfigurations.getConfigurationByPluginTypeOrAliases(plugin.getType(), plugin.getClass());
        return runContext;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String render(String inline) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, getVariables());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Object renderTyped(String inline) throws IllegalVariableEvaluationException {
        return variableRenderer.renderTyped(inline, getVariables());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Object renderTyped(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return variableRenderer.renderTyped(inline, mergeVariables(variables));
    }

    @Override
    public <T> RunContextProperty<T> render(Property<T> inline) {
        return new RunContextProperty<>(inline, this);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String render(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, mergeVariables(variables));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<String> render(List<String> inline) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, getVariables());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<String> render(List<String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, mergeVariables(variables));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> render(Set<String> inline) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, getVariables());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> render(Set<String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, mergeVariables(variables));
    }

    @Override
    public Map<String, Object> render(Map<String, Object> inline) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, getVariables());
    }

    @Override
    public Map<String, Object> render(Map<String, Object> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        return variableRenderer.render(inline, mergeVariables(variables));
    }

    @Override
    public Map<String, String> renderMap(Map<String, String> inline) throws IllegalVariableEvaluationException {
        return renderMap(inline, Collections.emptyMap());
    }

    @Override
    public Map<String, String> renderMap(Map<String, String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException {
        if (inline == null) {
            return null;
        }

        Map<String, Object> allVariables = mergeVariables(variables);
        Map<String, String> rendered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : inline.entrySet()) {
            String renderedKey = this.render(entry.getKey(), allVariables);
            if (renderedKey == null) {
                throw new IllegalVariableEvaluationException("Unable to render map: key rendered to null");
            }
            String renderedValue = this.render(entry.getValue(), allVariables);
            if (renderedValue != null) {
                rendered.put(renderedKey, renderedValue);
            }
        }
        return rendered;
    }

    @Override
    public <T> void validate(T bean) {
        Validator theValidator = validator != null ? validator : applicationContext.getBean(Validator.class);
        Set<ConstraintViolation<T>> violations = theValidator.validate(bean);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String decrypt(String encrypted) throws GeneralSecurityException {
        return new Secret(secretKey, this::logger).decrypt(encrypted);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String encrypt(String plaintext) throws GeneralSecurityException {
        return new Secret(secretKey, this::logger).encrypt(plaintext);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Logger logger() {
        return logger.get();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public URI logFileURI() {
        if (logger.getLogFile() != null) {
            try {
                logger.closeLogFile();
                String logName = "log-" + RandomStringUtils.secure().nextAlphanumeric(5).toLowerCase() + ".txt";
                Path logFile = this.workingDir.createFile(logName);
                try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(logFile))) {
                    Files.copy(logger.getLogFile().toPath(), out);
                }
                URI logFileURI = this.storage.putFile(logFile.toFile());
                if (!logger.getLogFile().delete()) {
                    logger().warn("Unable to delete the log file {}", logger.getLogFile().toPath());
                }
                return logFileURI;
            } catch (Exception e) {
                logger().warn("Failed to upload log file to storage", e);
                if (isInterrupted(e)) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        return null;
    }

    private static boolean isAbortedException(Throwable t) {
        if (t == null) {
            return false;
        }
        String className = t.getClass().getName();
        return "software.amazon.awssdk.core.exception.AbortedException".equals(className) ||
            "com.amazonaws.AbortedException".equals(className);
    }

    private static boolean isInterrupted(Throwable e) {
        return e instanceof InterruptedException ||
            e.getCause() instanceof InterruptedException ||
            isAbortedException(e) ||
            isAbortedException(e.getCause());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Storage storage() {
        return storage;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<AbstractMetricEntry<?>> metrics() {
        return this.metrics;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public <T> RunContext metric(AbstractMetricEntry<T> metricEntry) {
        int index = this.metrics.indexOf(metricEntry);

        if (index >= 0) {
            @SuppressWarnings("unchecked")
            AbstractMetricEntry<T> current = (AbstractMetricEntry<T>) this.metrics.get(index);
            current.increment(metricEntry.getValue());
        } else {
            this.metrics.add(metricEntry);
        }

        try {
            // FIXME there seems to be a bug as the metric name is never used
            metricEntry.register(this.meterRegistry, this.metricPrefix(), metricEntry.getDescription(), this.metricsTags());
        } catch (IllegalArgumentException e) {
            // https://github.com/micrometer-metrics/micrometer/issues/877
            // https://github.com/micrometer-metrics/micrometer/issues/2399
            if (!e.getMessage().contains("Collector already registered")) {
                throw e;
            }
        }

        return this;
    }

    /**
     * Adds the given variables to the ones of this run context, which keeps its own {@link #NON_REPLACEABLE_VARIABLES}.
     */
    private Map<String, Object> mergeVariables(Map<String, Object> additionalVariables) {
        Map<String, Object> ownVariables = getVariables();
        Map<String, Object> merged = mergeWithNullableValues(ownVariables, decryptVariables(additionalVariables));
        NON_REPLACEABLE_VARIABLES.stream()
            .filter(ownVariables::containsKey)
            .forEach(name -> merged.put(name, ownVariables.get(name)));
        return merged;
    }

    private Map<String, Object> decryptVariables(Map<String, Object> variables) {
        if (secretKey.isPresent()) {
            final Secret secret = new Secret(secretKey, logger, logger::usedSecret);
            return secret.decrypt(variables);
        }
        return variables;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> metricsTags() {
        ImmutableMap.Builder<String, String> builder = ImmutableMap.builder();

        if (this.variables.containsKey("flow")) {
            var flowVars = ((Map<String, String>) this.variables.get("flow"));
            builder
                .put(MetricRegistry.TAG_FLOW_ID, flowVars.get("id"))
                .put(MetricRegistry.TAG_NAMESPACE_ID, flowVars.get("namespace"));
            if (flowVars.containsKey("tenantId")) {
                builder.put(MetricRegistry.TAG_TENANT_ID, flowVars.get("tenantId"));
            }
        }

        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private String metricPrefix() {
        if (!this.variables.containsKey("task")) {
            return null;
        }

        List<String> values = new ArrayList<>(Arrays.asList(((Map<String, String>) this.variables.get("task")).get("type").split("\\.")));
        String clsName = values.removeLast();
        values.add(CaseFormat.UPPER_CAMEL.to(CaseFormat.LOWER_UNDERSCORE, clsName));

        return String.join(".", values);
    }

    @Override
    public void dynamicWorkerResult(List<WorkerTaskResult> workerTaskResults) {
        workerTaskResults.forEach(result -> dynamicWorkerTaskResult.add(boundTaskId(result)));
    }

    @Override
    public List<WorkerTaskResult> dynamicWorkerResults() {
        return dynamicWorkerTaskResult;
    }

    @Override
    public void dynamicWorkerResult(WorkerTaskResult workerTaskResult, List<DynamicTaskRunLog> logs) {
        WorkerTaskResult bounded = boundTaskId(workerTaskResult);
        this.dynamicWorkerTaskResult.add(bounded);

        if (logs != null && !logs.isEmpty() && bounded.getTaskRun() != null) {
            this.logger.emitDynamicTaskRunLogs(bounded.getTaskRun(), logs);
        }
    }

    /**
     * Bounds a dynamic taskrun's task id to {@link Task#ID_MAX_LENGTH} at the single point where plugins hand
     * dynamic taskruns to the framework. Dynamic taskruns (only dbt produces them) carry a runtime-generated
     * task id that can exceed the fixed-width {@code task_id} DB column; bounding it here keeps every downstream
     * consumer — the emitted logs and the persisted taskrun alike — within the column, and logs once at debug
     * naming the full id so the truncation is not silent (this is expected behaviour, not a problem).
     * <p>
     * An execution holds many task ids, so a plain front-truncation could collapse two long ids sharing a
     * prefix into one; a stable short hash of the full id is appended to keep distinct taskruns distinct.
     */
    private WorkerTaskResult boundTaskId(WorkerTaskResult workerTaskResult) {
        TaskRun taskRun = workerTaskResult.getTaskRun();
        if (taskRun == null || taskRun.getTaskId() == null || taskRun.getTaskId().length() <= Task.ID_MAX_LENGTH) {
            return workerTaskResult;
        }

        String fullTaskId = taskRun.getTaskId();
        String suffix = String.format("%05d", Math.floorMod(fullTaskId.hashCode(), 100_000));
        String boundedTaskId = fullTaskId.substring(0, TASK_ID_TRUNCATED_PREFIX_LENGTH) + "-" + suffix;

        this.logger.logger().debug(
            "Task id '{}' exceeds {} characters and was truncated to '{}' for storage.",
            fullTaskId, Task.ID_MAX_LENGTH, boundedTaskId
        );

        return workerTaskResult.withTaskRun(taskRun.toBuilder().taskId(boundedTaskId).build());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public WorkingDir workingDir() {
        return workingDir;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void cleanup() {
        try {
            workingDir.cleanup();
        } catch (IOException ex) {
            logger().warn("Unable to cleanup worker task", ex);
        }

        if (logger != null) {
            logger.resetMDC();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @SuppressWarnings("unchecked")
    public TaskRunInfo taskRunInfo() {
        Optional<Map<String, Object>> maybeTaskRunMap = Optional.ofNullable(this.getVariables().get("taskrun"))
            .map(Map.class::cast);
        Optional<Map<String, Object>> maybeTaskMap = Optional.ofNullable(this.getVariables().get("task"))
            .map(Map.class::cast);
        Optional<Map<String, Object>> maybeExecutionMap = Optional.ofNullable(this.getVariables().get("execution"))
            .map(Map.class::cast);
        return new TaskRunInfo(
            maybeExecutionMap.map(m -> (String) m.get("id")).orElse(null),
            maybeTaskMap.map(m -> (String) m.get("id")).orElse(null),
            maybeTaskRunMap.map(m -> (String) m.get("id")).orElse(null),
            maybeTaskRunMap.map(m -> (String) m.get("value")).orElse(null)
        );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @SuppressWarnings("unchecked")
    public FlowInfo flowInfo() {
        Map<String, Object> flow = (Map<String, Object>) this.getVariables().get("flow");
        // normally only tests should not have the flow variable
        return flow == null ? new FlowInfo(null, null, null, null) : FlowInfo.from(flow);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<T> pluginConfiguration(final String name) {
        Objects.requireNonNull(name, "Cannot get plugin configuration from null name");
        return Optional.ofNullable((T) pluginConfiguration.get(name));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Map<String, Object> pluginConfigurations() {
        return pluginConfiguration;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String version() {
        return (version != null ? version : applicationContext.getBean(VersionProvider.class)).getVersion();
    }

    @Override
    public KVStore namespaceKv(String namespace) {
        return kvStoreService.get(this.flowInfo().tenantId(), namespace, this.flowInfo().namespace());
    }

    @Override
    public AclChecker acl() {
        return new AclCheckerImpl(this.applicationContext, flowInfo());
    }

    @Override
    public AssetEmitter assets() throws IllegalVariableEvaluationException {
        if (this.assetEmitter == null) {
            synchronized (this) {
                if (this.assetEmitter == null) {
                    this.assetEmitter = new DynamicTaskRunAssetEmitter(
                        assetManagerFactory.of(
                            this,
                            assetEmitContext,
                            Optional.ofNullable(task).map(Task::getAssets).map(AssetsDeclaration::getEnableAuto)
                                .or(() -> Optional.ofNullable(trigger).map(AbstractTrigger::getAssets).map(TriggerAssetsDeclaration::getEnableAuto))
                                .flatMap(throwFunction(enableAuto -> render(enableAuto).as(Boolean.class)))
                                .orElse(true)
                        ),
                        Optional.ofNullable(assetEmitContext).map(AssetEmitContext::taskRunId).orElse(null)
                    );
                }
            }
        }

        return this.assetEmitter;
    }

    /**
     * Sends what the task emitted on behalf of the dynamic task runs it registered, with those task runs as the executor receives them.
     * Called once the attempt ends with a result, since the dynamic task runs only reach the executor with it.
     */
    public void emitAssetsOfDynamicTaskRuns() {
        if (this.assetEmitter instanceof DynamicTaskRunAssetEmitter emitter) {
            emitter.send(this.dynamicWorkerTaskResult, logger());
        }
    }

    /**
     * @return the emitter of this run context, empty when nothing asked for one, so nothing was emitted
     */
    public Optional<AssetEmitter> assetsIfCreated() {
        return Optional.ofNullable(this.assetEmitter);
    }

    @Override
    public LocalPath localPath() {
        return localPath != null ? localPath : applicationContext.getBean(LocalPathFactory.class).createLocalPath(this);
    }

    @Override
    public InputAndOutput inputAndOutput() {
        return new InputAndOutputImpl(this.applicationContext, this);
    }

    @Override
    public SDK sdk() {
        return sdk != null ? sdk : applicationContext.getBean(RunContextSDKFactory.class).create(applicationContext, this);
    }

    @Override
    public Checkpoints checkpoints() {
        return checkpoints != null ? checkpoints : applicationContext.getBean(RunContextCheckpointsFactory.class).create(this);
    }

    @Override
    public Traces traces() {
        return traces != null ? traces : applicationContext.getBean(RunContextTracesFactory.class).create(applicationContext, this);
    }


    @SuppressWarnings("unchecked")
    @Override
    public Map<String, Object> currentOutput() {
        Map<?, ?> allOutputs = (Map<?, ?>) variables.get("outputs");
        Map<?, ?> outputs = (Map<?, ?>) MapUtils.emptyOnNull(allOutputs).get(taskRunInfo().taskId());
        List<Map<?, ?>> parents = (List<Map<?, ?>>) variables.get("parents");
        if (!ListUtils.isEmpty(parents) && !MapUtils.isEmpty(outputs)) {
            Collections.reverse(parents);
            for (Map<?, ?> parent : parents) {
                Map<?, ?> taskrun = (Map<?, ?>) parent.get("taskrun");
                if (taskrun != null) {
                    outputs = (Map<?, ?>) outputs.get(taskrun.get("value"));
                }
            }
        }
        Map<?, ?> taskrun = (Map<?, ?>) variables.get("taskrun");

        return taskrun.get("value") == null ? (Map<String, Object>) outputs : (Map<String, Object>) outputs.get(taskrun.get("value"));
    }

    /**
     * Get access to Kestra internal services.
     * WARNING: this should only be used for very specific needs, plugins should try to avoid using an Kestra internal service.
     */
    public Services services() {
        return new Services(this.applicationContext);
    }

    /**
     * Get a task configuration property from the underlying application context.
     * A task property is a property under the 'kestra.tasks' configuration root.
     *
     * @throws IllegalArgumentException if a property is not inside the 'kestra.tasks' configuration root.
     */
    public <T> Optional<T> getTaskProperty(String name, Class<T> clazz) {
        if (!name.startsWith("kestra.tasks.")) {
            throw new IllegalArgumentException("A plugin can only access configuration properties from the 'kestra.tasks' root property");
        }
        return this.applicationContext.getProperty(name, clazz);
    }

    /**
     * Builder class for constructing new {@link DefaultRunContext} objects.
     */
    @NoArgsConstructor
    @AllArgsConstructor
    @With
    public static class Builder {
        private ApplicationContext applicationContext;
        private VariableRenderer variableRenderer;
        private StorageInterface storageInterface;
        private MetricRegistry meterRegistry;
        private Map<String, Object> variables;
        private boolean decryptVariables = true;
        private List<WorkerTaskResult> dynamicWorkerResults;
        private Map<String, Object> pluginConfiguration;
        private Optional<String> secretKey = Optional.empty();
        private WorkingDir workingDir;
        private Storage storage;
        private String triggerExecutionId;
        private RunContextLogger logger;
        private KVStoreService kvStoreService;
        private AssetManagerFactory assetManagerFactory;
        private Task task;
        private AbstractTrigger trigger;

        /**
         * Builds the new {@link DefaultRunContext} object.
         *
         * @return a new {@link DefaultRunContext} object.
         */
        public DefaultRunContext build() {
            DefaultRunContext context = new DefaultRunContext();
            context.applicationContext = applicationContext;
            context.variableRenderer = variableRenderer;
            context.meterRegistry = meterRegistry;
            context.variables = variables;
            context.decryptVariables = decryptVariables;
            context.pluginConfiguration = Optional.ofNullable(pluginConfiguration).map(ImmutableMap::copyOf).orElse(ImmutableMap.of());
            context.logger = logger;
            context.secretKey = secretKey;
            context.workingDir = workingDir;
            context.storage = storage;
            context.triggerExecutionId = triggerExecutionId;
            context.kvStoreService = kvStoreService;
            context.assetManagerFactory = assetManagerFactory;
            context.task = task;
            context.trigger = trigger;
            return context;
        }
    }

    /**
     * @param alreadyUsed the ids of the assets whose usage this task run already recorded, which are only linked and written again
     */
    public record Declared(State.Type state, @Nullable Instant endDate, Set<String> alreadyUsed) {
    }

    /**
     * Holds the emits made on behalf of dynamic task runs until {@link #emitAssetsOfDynamicTaskRuns()}, so they never name a task run the executor may never receive.
     */
    private static final class DynamicTaskRunAssetEmitter implements AssetEmitter {
        private final AssetEmitter delegate;
        @Nullable
        private final String taskRunId;
        private final List<Map.Entry<String, AssetEmit>> held = new CopyOnWriteArrayList<>();

        private DynamicTaskRunAssetEmitter(AssetEmitter delegate, @Nullable String taskRunId) {
            this.delegate = delegate;
            this.taskRunId = taskRunId;
        }

        @Override
        public void emit(AssetEmit assetEmit) throws QueueException {
            delegate.emit(assetEmit);
        }

        @Override
        public void emitFor(TaskRun dynamicTaskRun, AssetEmit assetEmit) {
            if (taskRunId != null && !taskRunId.equals(dynamicTaskRun.getParentTaskRunId())) {
                throw new IllegalArgumentException(
                    "Cannot emit assets on behalf of task run '%s': it is not a dynamic task run of the emitting task run.".formatted(dynamicTaskRun.getId())
                );
            }
            held.add(Map.entry(dynamicTaskRun.getId(), assetEmit));
        }

        @Override
        public List<AssetEmit> emitted() {
            return delegate.emitted();
        }

        @Override
        public List<String> failures() {
            return delegate.failures();
        }

        @Override
        public List<String> lockRefusals() {
            return delegate.lockRefusals();
        }

        private void send(List<WorkerTaskResult> registered, Logger logger) {
            Map<String, TaskRun> registeredById = new HashMap<>();
            registered.stream().map(WorkerTaskResult::getTaskRun).filter(Objects::nonNull).forEach(taskRun -> registeredById.put(taskRun.getId(), taskRun));
            try {
                for (Map.Entry<String, AssetEmit> emit : held) {
                    TaskRun dynamicTaskRun = registeredById.get(emit.getKey());
                    if (dynamicTaskRun == null) {
                        logger.warn("The assets emitted on behalf of task run '{}' are dropped because the task never registered it as a dynamic task run.", emit.getKey());
                        continue;
                    }
                    try {
                        delegate.emitFor(dynamicTaskRun, emit.getValue());
                    } catch (UnsupportedOperationException e) {
                        logger.debug("Asset emission is not supported in this edition, the assets of the dynamic task runs are skipped.");
                        return;
                    } catch (Exception e) {
                        logger.warn("Unable to send the assets emitted on behalf of task run '{}'.", emit.getKey(), e);
                    }
                }
            } finally {
                held.clear();
            }
        }
    }
}
