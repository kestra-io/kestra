package io.kestra.core.models.operations;

import java.util.List;

import jakarta.annotation.Nullable;

/**
 * The worker running an operation.
 */
public interface WorkerInfo {

    String id();

    /**
     * @return the name the worker is configured with, or {@code null} when it has none.
     */
    @Nullable
    String name();

    /**
     * @return the worker group, or {@code null} for the default one.
     */
    @Nullable
    String groupId();

    List<InstalledPlugin> plugins();

    /**
     * @param name the artifact name, {@code core} for the plugins shipped with Kestra.
     */
    record InstalledPlugin(String name, @Nullable String group, @Nullable String version) {
    }
}
