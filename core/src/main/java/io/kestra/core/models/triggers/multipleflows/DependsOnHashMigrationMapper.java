package io.kestra.core.models.triggers.multipleflows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.Hashing;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.MapUtils;
import io.kestra.plugin.core.trigger.Flow;

import lombok.extern.slf4j.Slf4j;

/**
 * Moves the results of a stored condition window to the hashes its Flow trigger now computes, for the uid separator migrations.
 * Both hash formats are frozen here, so that a later change of the trigger does not change what the migrations write.
 */
@Slf4j
public final class DependsOnHashMigrationMapper {
    public static final String CONDITION_ID_PREFIX = "depends_on_";

    private DependsOnHashMigrationMapper() {
    }

    public static boolean hasResults(Map<String, Object> window) {
        return window.get("conditionId") instanceof String conditionId && conditionId.startsWith(CONDITION_ID_PREFIX) &&
            window.get("results") instanceof Map<?, ?> results && !results.isEmpty();
    }

    /**
     * Renames in place the results of {@code window}. A result that matches no dependency of {@code flow} is kept, the trigger ignores it.
     *
     * @param window a stored window for which {@link #hasResults(Map)} is true
     * @param flow the stored definition of the flow that owns the window
     */
    @SuppressWarnings("unchecked")
    public static void rewriteResults(Map<String, Object> window, Map<String, Object> flow) {
        String triggerId = ((String) window.get("conditionId")).substring(CONDITION_ID_PREFIX.length());
        Map<String, String> newHashes = new HashMap<>();
        try {
            for (Map<String, Object> trigger : ListUtils.emptyOnNull((List<Map<String, Object>>) flow.get("triggers"))) {
                if (triggerId.equals(trigger.get("id"))) {
                    for (Object entry : ListUtils.emptyOnNull((List<Object>) trigger.get("dependsOn"))) {
                        Flow.Dependency dependency = JacksonMapper.ofJson().convertValue(entry, Flow.Dependency.class);
                        newHashes.put(legacyHash(dependency), hash(dependency));
                    }
                }
            }
        } catch (RuntimeException e) {
            // a flow can be stored with any content, and losing the progress of one window must not block the upgrade
            log.warn("Cannot read the dependencies of trigger '{}' of flow '{}.{}', its open window may lose its progress.", triggerId, flow.get("namespace"), flow.get("id"), e);
        }

        Map<String, Object> results = new HashMap<>();
        ((Map<String, Object>) window.get("results")).forEach((hash, result) -> results.put(newHashes.getOrDefault(hash, hash), result));
        window.put("results", results);
    }

    private static String legacyHash(Flow.Dependency dependency) {
        return Hashing.hashToString(
            Objects.toString(dependency.getNamespace(), "") + "_" + Objects.toString(dependency.getFlowId(), "") +
                Objects.toString(dependency.getWhen(), "") + states(dependency) + labels(dependency)
        );
    }

    private static String hash(Flow.Dependency dependency) {
        return Hashing.hashToString(
            String.join(
                "|",
                Objects.toString(dependency.getNamespace(), ""),
                Objects.toString(dependency.getFlowId(), ""),
                Objects.toString(dependency.getWhen(), ""),
                states(dependency),
                labels(dependency)
            )
        );
    }

    private static String states(Flow.Dependency dependency) {
        return ListUtils.emptyOnNull(dependency.getStates()).stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    private static String labels(Flow.Dependency dependency) {
        return MapUtils.emptyOnNull(dependency.getLabels()).entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> entry.getKey() + ":" + entry.getValue())
            .collect(Collectors.joining(","));
    }
}
