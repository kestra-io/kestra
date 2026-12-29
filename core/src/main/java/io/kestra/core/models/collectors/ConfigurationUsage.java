package io.kestra.core.models.collectors;

import io.micronaut.context.ApplicationContext;
import lombok.Getter;
import lombok.experimental.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

@SuperBuilder
@Getter
@Jacksonized
public class ConfigurationUsage {
    private final String repositoryType;
    private final String queueType;
    private final String storageType;
    private final String secretType;
    private final String logDataStoreType;
    private final Boolean javaSecurityEnabled;
    private final Boolean tracingEnabled;
    private final String kestraTracesLevel;

    // TODO: Once kestra-io/kestra-ee#588 is done, we should target the proper property instead
    public static ConfigurationUsage of(String tenantId, ApplicationContext applicationContext) {
        return ConfigurationUsage.of(applicationContext);
    }

    public static ConfigurationUsage of(ApplicationContext applicationContext) {
        return ConfigurationUsage.builder()
            .repositoryType(applicationContext.getProperty("kestra.repository.type", String.class).orElse(null))
            .queueType(applicationContext.getProperty("kestra.queue.type", String.class).orElse(null))
            .storageType(applicationContext.getProperty("kestra.storage.type", String.class).orElse(null))
            .secretType(applicationContext.getProperty("kestra.secret.type", String.class).orElse(null))
            .logDataStoreType(applicationContext.getProperty("kestra.logs.type", String.class).orElse(null))
            .javaSecurityEnabled(applicationContext.getProperty("kestra.ee.java-security.enabled", Boolean.class).orElse(null))
            .tracingEnabled(applicationContext.getProperty("micronaut.otel.enabled", Boolean.class).orElse(false))
            .kestraTracesLevel(applicationContext.getProperty("kestra.traces.root", String.class).orElse(null))
            .build();
    }
}
