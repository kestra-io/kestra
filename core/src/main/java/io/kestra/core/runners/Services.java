package io.kestra.core.runners;

import java.util.Optional;

import io.kestra.core.docs.JsonSchemaGenerator;
import io.kestra.core.events.EventAttachmentStorage;
import io.kestra.core.events.EventSchemaValidator;
import io.kestra.core.models.ServerType;
import io.kestra.core.models.tasks.runners.TaskLogLineMatcher;
import io.kestra.core.runners.configuration.ExecutionDepthConfiguration;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.trace.TracerFactory;
import io.kestra.core.utils.UriProvider;

import io.micrometer.observation.ObservationRegistry;
import io.micronaut.context.ApplicationContext;

/**
 * Provides access to Kestra internal services beans.
 * Must only be called when absolutely necessary.
 * Not part of the official plugin API, so it may be changed without notice.
 */
public class Services {
    private final ApplicationContext applicationContext;
    private final boolean isWorker;

    Services(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
        this.isWorker = applicationContext.getProperty("kestra.server-type", String.class).map(p -> p.equals(ServerType.WORKER.name())).orElse(false);
    }

    /**
     * Provides access to the {@link TracerFactory} bean.
     */
    public TracerFactory tracerFactory() {
        return applicationContext.getBean(TracerFactory.class);
    }

    /**
     * Provides access to the {@link UriProvider} bean from.
     */
    public UriProvider uriProvider() {
        return applicationContext.getBean(UriProvider.class);
    }

    /**
     * Provides access to the {@link TaskLogLineMatcher} bean.
     */
    public TaskLogLineMatcher taskLogLineMatcher() {
        return applicationContext.getBean(TaskLogLineMatcher.class);
    }

    /**
     * Provides access to the {@link ObservationRegistry} bean.
     */
    public Optional<ObservationRegistry> observationRegistry() {
        return applicationContext.findBean(ObservationRegistry.class);
    }

    /**
     * Provides access to the {@link KVStoreService} bean.
     */
    public KVStoreService kvStoreService() {
        return applicationContext.getBean(KVStoreService.class);
    }

    /**
     * Provides access to the {@link JsonSchemaGenerator} bean.
     */
    public JsonSchemaGenerator jsonSchemaGenerator() {
        return applicationContext.getBean(JsonSchemaGenerator.class);
    }

    /**
     * Provides access to the {@link ExecutionDepthConfiguration} bean.
     */
    public ExecutionDepthConfiguration executionDepthConfiguration() {
        return applicationContext.getBean(ExecutionDepthConfiguration.class);
    }

    /**
     * Provides access to the {@link EventAttachmentStorage} bean.
     */
    public EventAttachmentStorage eventAttachmentStorage() {
        return applicationContext.getBean(EventAttachmentStorage.class);
    }

    /**
     * Provides access to the {@link EventSchemaValidator} bean.
     */
    public EventSchemaValidator eventSchemaValidator() {
        return applicationContext.getBean(EventSchemaValidator.class);
    }

    /**
     * Provides access to additional services which are not covered by individual methods.
     * WARNING: this method throws inside the Worker and should only be used if nothing else could be done.
     * CRITICAL: This method may be removed in 2.0 and is considered as a transition API.
     */
    public <T> T additionalService(Class<T> clazz) {
        if (isWorker) {
            throw new RuntimeException("Services.additionalService() cannot be used inside the Worker");
        }
        return this.applicationContext.getBean(clazz);
    }
}
