package io.kestra.core.migration;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

import io.kestra.core.server.ServerConfig;
import io.kestra.core.server.Service.ServiceState;
import io.kestra.core.utils.VersionProvider;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Stops a migration that an older version cannot run alongside, for instance one rewriting keys the older
 * version would keep computing the old way, while a service of another version is still running.
 */
@Slf4j
@Singleton
public class OtherVersionGuard {
    static final String SKIP_PROPERTY = "kestra.migration.skip-version-check";

    private final String currentVersion;
    private final Duration livenessTimeout;
    private final boolean skip;

    @Inject
    public OtherVersionGuard(
        final VersionProvider versionProvider,
        final ServerConfig serverConfig,
        @Property(name = SKIP_PROPERTY, defaultValue = "false") final boolean skip) {
        this(versionProvider.getVersion(), serverConfig.liveness().timeout(), skip);
    }

    OtherVersionGuard(final String currentVersion, final Duration livenessTimeout, final boolean skip) {
        this.currentVersion = currentVersion;
        this.livenessTimeout = livenessTimeout;
        this.skip = skip;
    }

    /**
     * Only logs a warning when {@code kestra.migration.skip-version-check} is set.
     *
     * @param instances the persisted service instances, as their JSON trees
     * @throws MigrationBlockedException if a running service of another version sent a heartbeat within the liveness timeout
     */
    public void ensureNoOtherVersionRunning(final String scriptId, final List<JsonNode> instances) {
        Instant heartbeatThreshold = Instant.now().minus(livenessTimeout);

        List<String> running = instances.stream()
            .filter(instance -> !ServiceState.fromString(instance.path("state").asText()).hasCompletedTermination())
            .filter(instance -> instance.hasNonNull("updatedAt") && Instant.parse(instance.get("updatedAt").asText()).isAfter(heartbeatThreshold))
            .filter(instance -> !currentVersion.equals(instance.path("server").path("version").asText(null)))
            .map(instance -> "%s '%s' (version %s)".formatted(
                instance.path("type").asText(),
                instance.path("id").asText(),
                instance.path("server").path("version").asText("unknown")
            ))
            .toList();

        if (running.isEmpty()) {
            return;
        }
        if (!skip) {
            throw new MigrationBlockedException(scriptId, running, livenessTimeout);
        }
        log.warn(
            "Running migration '{}' because '{}' is set, although services of another Kestra version look like they are still running: {}. "
                + "Any of them that is really running can corrupt the migrated data.",
            scriptId, SKIP_PROPERTY, String.join(", ", running)
        );
    }
}
