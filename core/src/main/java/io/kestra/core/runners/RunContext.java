package io.kestra.core.runners;

import java.net.URI;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import io.kestra.core.encryption.EncryptionService;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.Plugin;
import io.kestra.core.models.executions.AbstractMetricEntry;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.property.PropertyContext;
import io.kestra.core.storages.StateStore;
import io.kestra.core.storages.Storage;
import io.kestra.core.storages.kv.KVStore;

@JsonSerialize(using = RunContextSerializer.class)
public abstract class RunContext implements PropertyContext {

    /**
     * Returns the trigger execution id attached to this context.
     *
     * @return the string id.
     * @throws IllegalStateException if trigger execution id is defined.
     */
    @JsonIgnore
    public abstract String getTriggerExecutionId();

    /**
     * Returns an immutable {@link Map} containing all the variables attached to this context.
     *
     * @return The map variables.
     */
    @JsonInclude
    public abstract Map<String, Object> getVariables();

    /**
     * Returns the list of inputs of type SECRET.
     */
    @JsonInclude
    public abstract List<String> getSecretInputs();

    /**
     * OpenTelemetry trace parent
     */
    @JsonInclude
    public abstract String getTraceParent();

    public abstract void setTraceParent(String traceParent);

    public abstract String render(String inline) throws IllegalVariableEvaluationException;

    public abstract Object renderTyped(String inline) throws IllegalVariableEvaluationException;

    public abstract Object renderTyped(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    public abstract String render(String inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    public abstract <T> RunContextProperty<T> render(Property<T> inline);

    public abstract List<String> render(List<String> inline) throws IllegalVariableEvaluationException;

    public abstract List<String> render(List<String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    public abstract Set<String> render(Set<String> inline) throws IllegalVariableEvaluationException;

    public abstract Set<String> render(Set<String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    public abstract Map<String, Object> render(Map<String, Object> inline) throws IllegalVariableEvaluationException;

    public abstract Map<String, Object> render(Map<String, Object> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    public abstract Map<String, String> renderMap(Map<String, String> inline) throws IllegalVariableEvaluationException;

    public abstract Map<String, String> renderMap(Map<String, String> inline, Map<String, Object> variables) throws IllegalVariableEvaluationException;

    /**
     * Validate a bean using Jakarta Bean Validation.
     */
    public abstract <T> void validate(T bean);

    public abstract String decrypt(String encrypted) throws GeneralSecurityException;

    /**
     * Encrypt a plaintext string using the {@link EncryptionService} and the default encryption key.
     * If the key is not configured, it will log a WARNING and return the plaintext string as is.
     */
    public abstract String encrypt(String plaintext) throws GeneralSecurityException;

    /**
     * Gets the {@link Logger} attached to this {@link RunContext}.
     *
     * @return the {@link Logger}.
     */
    public abstract Logger logger();

    /**
     * Reports a lifecycle step of a multi-step task (e.g. a batch job or a runner that launches
     * an external resource) so UIs following the execution live can track progress. Emitted as a
     * regular INFO log line carrying a typed {@code step} token, so it rides the existing log
     * queue and follow-logs SSE — no separate channel or endpoint needed. {@code step} is an
     * opaque, plugin-defined identifier (e.g. {@code "pod.created"}); {@code message} is the
     * human-readable text shown in the log console.
     */
    public void emitProgress(String step, String message) {
        logger().atInfo().addKeyValue(RunContextLogger.PROGRESS_KEY, step).log(message);
    }

    /**
     * Same as {@link #emitProgress(String, String)}, but backdates the log entry to a real
     * event time known only after the fact (e.g. a Kubernetes condition's {@code lastTransitionTime})
     * instead of the moment this method is called, using the same override {@code RunContextLogger}
     * already applies for {@link io.kestra.core.models.tasks.runners.TaskLogLineMatcher}.
     */
    public void emitProgress(String step, String message, Instant timestamp) {
        logger().atInfo()
            .addKeyValue(RunContextLogger.PROGRESS_KEY, step)
            .addKeyValue(RunContextLogger.ORIGINAL_TIMESTAMP_KEY, timestamp)
            .log(message);
    }

    /**
     * Gets the log file URI inside the internal storage.
     * Only populated if the task or trigger is configured to log o a file.<br>
     *
     * Warning: this method can be called only once for an attempt.
     */
    public abstract URI logFileURI();

    // for serialization backward-compatibility
    @JsonIgnore
    public abstract URI getStorageOutputPrefix();

    /**
     * Gets access to the Kestra's internal storage.
     *
     * @return a {@link Storage} object.
     */
    public abstract Storage storage();

    public abstract List<AbstractMetricEntry<?>> metrics();

    public abstract <T> RunContext metric(AbstractMetricEntry<T> metricEntry);

    public abstract void dynamicWorkerResult(List<WorkerTaskResult> workerTaskResults);

    public abstract List<WorkerTaskResult> dynamicWorkerResults();

    /**
     * Registers a dynamically-generated taskrun together with the log lines to attach to it, in a
     * single call — the way plugins surface logs under the sub-taskruns they create at runtime
     * (these taskruns are synthesized after their underlying work has finished, so their logs are
     * already available at registration time).
     * <p>
     * The logs ride with the taskrun being registered, so they can only ever target that taskrun;
     * their execution, tenant, namespace, flow and attempt are taken from this context (a plugin
     * cannot target another execution or tenant) and secrets are masked. The default registers the
     * taskrun and drops the logs, so runtimes that don't support per-taskrun logs (and older ones)
     * still show the taskrun rather than failing the task.
     */
    public void dynamicWorkerResult(WorkerTaskResult workerTaskResult, List<DynamicTaskRunLog> logs) {
        this.dynamicWorkerResult(List.of(workerTaskResult));
    }

    /**
     * Gets access to the working directory.
     *
     * @return The {@link WorkingDir}.
     */
    public abstract WorkingDir workingDir();

    /**
     * Cleanup any temporary resources, files created through this context.
     * Also reset logs MDC so the logger should not be used after this point.
     */
    public abstract void cleanup();

    /**
     * @deprecated use flowInfo().tenantId() instead
     */
    @Deprecated(forRemoval = true)
    public abstract String tenantId();

    public abstract TaskRunInfo taskRunInfo();

    public abstract FlowInfo flowInfo();

    /**
     * Returns the value of the specified configuration property for the plugin type
     * associated to the current task or trigger.
     *
     * @param name the configuration property name.
     * @param <T> the type of the configuration property value.
     * @return the {@link Optional} configuration property value.
     */
    public abstract <T> Optional<T> pluginConfiguration(String name);

    /**
     * Returns a map containing all the static configuration properties for the plugin type
     * associated to the current task or trigger.
     *
     * @return an unmodifiable map of key/value properties.
     */
    public abstract Map<String, Object> pluginConfigurations();

    /**
     * Gets the version of Kestra.
     *
     * @return the string version.
     */
    public abstract String version();

    /**
     * Gets access to the Key-Value store for the given namespace.
     *
     * @return The {@link KVStore}.
     */
    public abstract KVStore namespaceKv(String namespace);

    /**
     * @deprecated use #namespaceKv(String) instead
     */
    @Deprecated(since = "1.1.0", forRemoval = true)
    public StateStore stateStore() {
        return new StateStore(this, true);
    }

    /**
     * Get access to local paths of the host machine.
     */
    public abstract LocalPath localPath();

    public record TaskRunInfo(String executionId, String taskId, String taskRunId, Object value) {

    }

    public record FlowInfo(String tenantId, String namespace, String id, Integer revision) {
        public static FlowInfo from(Map<String, Object> flowInfoMap) {
            return new FlowInfo(
                (String) flowInfoMap.get("tenantId"),
                (String) flowInfoMap.get("namespace"),
                (String) flowInfoMap.get("id"),
                (Integer) flowInfoMap.get("revision")
            );
        }
    }

    /**
     * @deprecated there is no legitimate use case of this method outside the run context internal self-usage, so it should not be part of the interface
     */
    @Deprecated(since = "1.2.0", forRemoval = true)
    public abstract boolean isInitialized();

    /**
     * Get access to the ACL checker.
     * Plugins are responsible for using the ACL checker when they access restricted resources, for example,
     * when Namespace ACLs are used (EE).
     */
    public abstract AclChecker acl();

    /**
     * Get access to the Assets handler.
     */
    public abstract AssetEmitter assets() throws IllegalVariableEvaluationException;

    /**
     * Clone this run context for a specific plugin.
     * 
     * @return a new run context with the plugin configuration of the given plugin.
     */
    public abstract RunContext cloneForPlugin(Plugin plugin);

    /**
     * @return an InputAndOutput that can be used to work with inputs and outputs.
     */
    public abstract InputAndOutput inputAndOutput();

    /**
     * Get access to the SDK handler which allows to interact easily with the Kestra API via the SDK.
     */
    public abstract SDK sdk();
    /**
     * Get access to the traces handler (OpenTelemetry, Tracer and span creation helper).
     */
    public abstract Traces traces();
}
