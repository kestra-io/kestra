package io.kestra.core.runners;

import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.assets.AssetManagerFactory;
import io.kestra.core.contexts.configuration.KestraConfiguration;
import io.kestra.core.encryption.EncryptionConfig;
import io.kestra.core.exceptions.InternalException;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.metrics.MetricRegistry;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowInterface;
import io.kestra.core.models.property.PropertyContext;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.plugins.PluginConfigurations;
import io.kestra.core.services.ExecutionOutputService;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.services.TaskOutputService;
import io.kestra.core.storages.InternalStorage;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.StorageContext;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.KVBackend;
import io.kestra.core.utils.ListUtils;

import io.micronaut.context.ApplicationContext;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;

@Singleton
public class RunContextFactory {
    @Inject
    protected ApplicationContext applicationContext;

    @Inject
    protected PluginConfigurations pluginConfigurations;

    @Inject
    protected VariableRenderer variableRenderer;

    @Inject
    protected SecureVariableRendererFactory secureVariableRendererFactory;

    @Inject
    protected StorageInterface storageInterface;

    @Inject
    protected NamespaceService namespaceService;

    @Inject
    protected KVBackend kvBackend;

    @Inject
    protected MetricRegistry metricRegistry;

    @Inject
    protected RunContextCache runContextCache;

    @Inject
    protected WorkingDirFactory workingDirFactory;

    @Inject
    protected EncryptionConfig encryptionConfig;

    @Inject
    protected KestraConfiguration kestraConfiguration;

    @Inject
    protected RunContextLoggerFactory runContextLoggerFactory;

    @Inject
    protected KVStoreService kvStoreService;

    @Inject
    protected NamespaceFactory namespaceFactory;

    @Inject
    protected AssetManagerFactory assetManagerFactory;

    // Late injection: both read a repository, which a worker does not have, and a worker only ever
    // builds a run context from variables — never from an execution.
    @Inject
    protected Provider<TaskOutputService> taskOutputServiceProvider;

    @Inject
    protected Provider<ExecutionOutputService> executionOutputServiceProvider;

    @Inject
    protected Provider<RunContextInitializer> runContextInitializerProvider;

    // hacky
    public RunContextInitializer initializer() {
        return runContextInitializerProvider.get();
    }

    public RunContext of(FlowInterface flow, Execution execution) {
        return of(flow, execution, Function.identity());
    }

    public RunContext of(FlowInterface flow, Execution execution, boolean decryptVariable) {
        return of(flow, execution, Function.identity(), decryptVariable);
    }

    public RunContext of(FlowInterface flow, Execution execution, Function<RunVariables.Builder, RunVariables.Builder> runVariableModifier) {
        return of(flow, execution, runVariableModifier, true);
    }

    public RunContext of(FlowInterface flow, Execution execution, Function<RunVariables.Builder, RunVariables.Builder> runVariableModifier, boolean decryptVariables) {
        return of(flow, execution, runVariableModifier, decryptVariables, decryptVariables ? this.variableRenderer : secureVariableRendererFactory.createOrGet());
    }

    public RunContext of(FlowInterface flow, Execution execution, Function<RunVariables.Builder, RunVariables.Builder> runVariableModifier, boolean decryptVariables, VariableRenderer variableRenderer) {
        RunContextLogger runContextLogger = runContextLoggerFactory.create(execution);

        RunVariables.Builder runVariablesBuilder = runVariableModifier.apply(
            newRunVariablesBuilder()
                .withFlow(flow)
                .withExecution(execution)
                .withOutputs(taskOutputServiceProvider.get().computeOutputs(execution))
                .withExecutionOutputs(executionOutputs(flow, execution))
        );
        Map<String, Object> variables = runVariablesBuilder.build(runContextLogger, PropertyContext.create(variableRenderer));

        return newBuilder()
            // Logger
            .withLogger(runContextLogger)
            // Execution
            .withPluginConfiguration(Map.of())
            .withStorage(new InternalStorage(runContextLogger.logger(), StorageContext.forExecution(execution), storageInterface, namespaceService, namespaceFactory, StorageContext.triggeringExecutionPrefix(variables), kvBackend))
            .withVariableRenderer(variableRenderer)
            .withVariables(variables)
            .withDecryptVariables(decryptVariables)
            .build();
    }

    public RunContext of(FlowInterface flow, Task task, Execution execution, TaskRun taskRun) {
        return this.of(flow, task, execution, taskRun, true);
    }

    public RunContext of(FlowInterface flow, Task task, Execution execution, TaskRun taskRun, boolean decryptVariables) {
        return this.of(flow, task, execution, taskRun, decryptVariables, this.variableRenderer);
    }

    public RunContext of(FlowInterface flow, Task task, Execution execution, TaskRun taskRun, boolean decryptVariables, VariableRenderer variableRenderer) {
        RunContextLogger runContextLogger = runContextLoggerFactory.create(taskRun, task, execution.getKind());

        RunVariables.Builder runVariablesBuilder = newRunVariablesBuilder()
            .withFlow(flow)
            .withTask(task)
            .withExecution(execution)
            .withOutputs(taskOutputServiceProvider.get().computeOutputs(execution))
            .withExecutionOutputs(executionOutputs(flow, execution))
            .withTaskRun(taskRun);
        Map<String, Object> variables = runVariablesBuilder.build(runContextLogger, PropertyContext.create(variableRenderer));

        return newBuilder()
            // Logger
            .withLogger(runContextLogger)
            // Task
            .withPluginConfiguration(pluginConfigurations.getConfigurationByPluginTypeOrAliases(task.getType(), task.getClass()))
            .withStorage(new InternalStorage(runContextLogger.logger(), StorageContext.forTask(taskRun), storageInterface, namespaceService, namespaceFactory, StorageContext.triggeringExecutionPrefix(variables), kvBackend))
            .withVariables(variables)
            .withDecryptVariables(decryptVariables)
            .withTask(task)
            .withVariableRenderer(variableRenderer)
            .build();
    }

    public RunContext of(FlowInterface flow, AbstractTrigger trigger) {
        RunContextLogger runContextLogger = runContextLoggerFactory.create(flow, trigger);
        return newBuilder()
            // Logger
            .withLogger(runContextLogger)
            // Task
            .withPluginConfiguration(pluginConfigurations.getConfigurationByPluginTypeOrAliases(trigger.getType(), trigger.getClass()))
            .withVariables(
                newRunVariablesBuilder()
                    .withFlow(flow)
                    .withTrigger(trigger)
                    .build(runContextLogger, PropertyContext.create(this.variableRenderer))
            )
            .withTrigger(trigger)
            .build();
    }

    public RunContext of(final FlowInterface flow, final Map<String, Object> variables) {
        RunContextLogger runContextLogger = new RunContextLogger();
        return newBuilder()
            .withLogger(runContextLogger)
            .withStorage(new InternalStorage(runContextLogger.logger(), StorageContext.forFlow(flow), storageInterface, namespaceService, namespaceFactory, null, kvBackend))
            .withVariables(
                newRunVariablesBuilder()
                    .withFlow(flow)
                    .withVariables(variables)
                    .build(runContextLogger, PropertyContext.create(this.variableRenderer))
            )
            .build();
    }

    /**
     * @deprecated still used by plugin tests; tests use {@code TestRunContextFactory} and production code uses {@link #forTenant(String, Map)}.
     */
    @Deprecated(since = "2.2.0", forRemoval = true)
    @VisibleForTesting
    public RunContext of(final Map<String, Object> variables) {
        return of((Task) null, variables);
    }

    /**
     * @deprecated still used by plugin tests; tests use {@code TestRunContextFactory} and production code uses {@link #forTenant(String, Task, Map)}.
     */
    @Deprecated(since = "2.2.0", forRemoval = true)
    @VisibleForTesting
    public RunContext of(final Task task, final Map<String, Object> variables) {
        Object tenantId = variables.get("flow") instanceof Map<?, ?> flow ? flow.get("tenantId") : null;
        return forTenant(Optional.ofNullable(tenantId).map(Object::toString).orElse(MAIN_TENANT), task, variables);
    }

    /** Creates a run context that is not bound to a flow, on the storage of the given tenant. */
    public RunContext forTenant(final String tenantId, final Map<String, Object> variables) {
        return forTenant(tenantId, (Task) null, variables);
    }

    /** Creates a run context for a task that is not bound to a flow, on the storage of the given tenant. */
    public RunContext forTenant(final String tenantId, final Task task, final Map<String, Object> variables) {
        if (tenantId == null) {
            throw new IllegalArgumentException("A tenant id is required to create a run context.");
        }

        RunContextLogger runContextLogger = new RunContextLogger();
        return newBuilder()
            .withLogger(runContextLogger)
            .withStorage(
                new InternalStorage(
                    runContextLogger.logger(),
                    new StorageContext() {
                        @Override
                        public URI getContextStorageURI() {
                            return URI.create("");
                        }

                        @Override
                        public String getTenantId() {
                            return tenantId;
                        }

                        @SuppressWarnings("unchecked")
                        @Override
                        public String getNamespace() {
                            var namespace = ((Map<String, Object>) variables.getOrDefault("flow", Map.of())).get("namespace");
                            return Optional.ofNullable(namespace).map(Object::toString).orElse(null);
                        }
                    },
                    storageInterface,
                    namespaceService,
                    namespaceFactory
                )
            )
            .withVariables(variables)
            .withTask(task)
            .build();
    }

    /**
     * @deprecated still used by plugin tests; tests use {@code TestRunContextFactory} and production code uses {@link #forTenant(String, Map)}.
     */
    @Deprecated(since = "2.2.0", forRemoval = true)
    @VisibleForTesting
    public RunContext of() {
        return of(Map.of());
    }

    /**
     * Loads the flow-level outputs of an execution. For a loop sub-execution, the outputs of the root execution are
     * used because it is the execution exposed inside the run variables.
     *
     * @return the execution outputs or null if no outputs are defined in the flow or already computed in the execution
     */
    private Map<String, Object> executionOutputs(FlowInterface flow, Execution execution) {
        // fast path for no outputs defined in the flow
        if (flow != null && ListUtils.isEmpty(flow.getOutputs())) {
            return null;
        }

        Execution realExecution = execution == null ? null : execution.rootExecution();

        try {
            return executionOutputServiceProvider.get().getOutputs(realExecution);
        } catch (InternalException e) {
            throw new KestraRuntimeException(e);
        }
    }

    private DefaultRunContext.Builder newBuilder() {
        return new DefaultRunContext.Builder()
            // inject mandatory services and config
            .withApplicationContext(applicationContext) // TODO - ideally application should not be injected here
            .withMeterRegistry(metricRegistry)
            .withVariableRenderer(this.variableRenderer)
            .withStorageInterface(storageInterface)
            .withSecretKey(encryptionConfig.asOptional())
            .withWorkingDir(workingDirFactory.createWorkingDirectory())
            .withKvStoreService(kvStoreService)
            .withAssetManagerFactory(assetManagerFactory);
    }

    protected RunVariables.Builder newRunVariablesBuilder() {
        return new RunVariables.DefaultBuilder(encryptionConfig.asOptional())
            .withEnvs(runContextCache.getEnvVars())
            .withGlobals(runContextCache.getGlobalVars())
            .withKestraConfiguration(
                new RunVariables.KestraConfiguration(
                    kestraConfiguration.environment() != null ? kestraConfiguration.environment().name() : null,
                    kestraConfiguration.url()
                )
            );
    }
}
