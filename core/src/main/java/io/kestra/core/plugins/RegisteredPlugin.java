package io.kestra.core.plugins;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.kestra.core.queues.factory.QueueFactoryInterface;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.ObjectUtils;

import io.kestra.core.app.AppBlockInterface;
import io.kestra.core.app.AppPluginInterface;
import io.kestra.core.models.annotations.PluginSubGroup;
import io.kestra.core.models.assets.Asset;
import io.kestra.core.models.assets.AssetExporter;
import io.kestra.core.models.dashboards.DataFilter;
import io.kestra.core.models.dashboards.DataFilterKPI;
import io.kestra.core.models.dashboards.charts.Chart;
import io.kestra.core.models.operations.Operation;
import io.kestra.core.models.policies.RulePluginInterface;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.models.tasks.logs.LogExporter;
import io.kestra.core.models.tasks.runners.TaskRunner;
import io.kestra.core.models.triggers.AbstractTrigger;
import io.kestra.core.models.ui.PluginUiModule;
import io.kestra.core.plugins.endpoint.PluginEndpoint;
import io.kestra.core.preview.FileRenderer;
import io.kestra.core.repositories.LogDataStoreInterface;
import io.kestra.core.secret.SecretPluginInterface;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.SvgSanitizer;

import lombok.*;

import static io.kestra.core.utils.Rethrow.throwFunction;

@AllArgsConstructor
@Getter
@EqualsAndHashCode
@Builder
public class RegisteredPlugin {
    public static final String TASKS_GROUP_NAME = "tasks";
    public static final String TRIGGERS_GROUP_NAME = "triggers";
    public static final String STORAGES_GROUP_NAME = "storages";
    public static final String SECRETS_GROUP_NAME = "secrets";
    public static final String LOG_DATA_STORES_GROUP_NAME = "log-data-stores";
    public static final String TASK_RUNNERS_GROUP_NAME = "task-runners";
    public static final String ASSETS_GROUP_NAME = "assets";
    public static final String ASSETS_EXPORTERS_GROUP_NAME = "asset-exporters";
    public static final String APPS_GROUP_NAME = "apps";
    public static final String APP_BLOCKS_GROUP_NAME = "app-blocks";
    public static final String CHARTS_GROUP_NAME = "charts";
    public static final String DATA_FILTERS_GROUP_NAME = "data-filters";
    public static final String DATA_FILTERS_KPI_GROUP_NAME = "data-filters-kpi";
    public static final String LOG_EXPORTERS_GROUP_NAME = "log-exporters";
    public static final String OPERATIONS_GROUP_NAME = "operations";
    public static final String RULES_GROUP_NAME = "rules";
    public static final String ADDITIONAL_PLUGINS_GROUP_NAME = "additional-plugins";
    public static final String FILE_RENDERERS_GROUP_NAME = "file-renderers";
    public static final String QUEUE_FACTORIES_GROUP_NAME = "queue-factories";

    private final ExternalPlugin externalPlugin;
    private final Manifest manifest;
    private final ClassLoader classLoader;
    private final List<Class<? extends Task>> tasks;
    private final List<Class<? extends AbstractTrigger>> triggers;
    private final List<Class<? extends StorageInterface>> storages;
    private final List<Class<? extends SecretPluginInterface>> secrets;
    private final List<Class<? extends LogDataStoreInterface>> logDataStores;
    private final List<Class<? extends TaskRunner<?>>> taskRunners;
    private final List<Class<? extends Asset>> assets;
    private final List<Class<? extends AssetExporter<?>>> assetExporters;
    private final List<Class<? extends AppPluginInterface>> apps;
    private final List<Class<? extends AppBlockInterface>> appBlocks;
    private final List<Class<? extends Chart<?>>> charts;
    private final List<Class<? extends DataFilter<?, ?>>> dataFilters;
    private final List<Class<? extends DataFilterKPI<?, ?>>> dataFiltersKPI;
    private final List<Class<? extends LogExporter<?>>> logExporters;
    @Builder.Default
    private final List<Class<? extends Operation<?, ?>>> operations = List.of();
    private final List<Class<? extends RulePluginInterface>> rules;
    private final List<Class<? extends AdditionalPlugin>> additionalPlugins;
    private final List<Class<? extends FileRenderer>> fileRenderers;
    // stateless singleton instances, not documented plugin types, so excluded from equality
    @EqualsAndHashCode.Exclude
    private final List<PluginEndpoint> endpoints;
    private final List<Class<? extends QueueFactoryInterface>> queueFactories;
    private final List<String> guides;
    // Map<lowercasealias, <Alias, Class>>
    private final Map<String, Map.Entry<String, Class<?>>> aliases;
    Map<String, List<PluginUiModule>> pluginUiManifest;
    String pluginUiSourceHash;

    public boolean isValid() {
        return !tasks.isEmpty() ||
            !triggers.isEmpty() ||
            !storages.isEmpty() ||
            !secrets.isEmpty() ||
            !logDataStores.isEmpty() ||
            !taskRunners.isEmpty() ||
            !assets.isEmpty() ||
            !assetExporters.isEmpty() ||
            !apps.isEmpty() ||
            !appBlocks.isEmpty() ||
            !charts.isEmpty() ||
            !dataFilters.isEmpty() ||
            !dataFiltersKPI.isEmpty() ||
            !logExporters.isEmpty() ||
            !operations.isEmpty() ||
            !rules.isEmpty() ||
            !additionalPlugins.isEmpty() ||
            !fileRenderers.isEmpty() ||
            !endpoints.isEmpty() ||
            !queueFactories.isEmpty();
    }

    public boolean hasClass(String cls) {
        return allClass()
            .stream()
            .anyMatch(r -> r.getName().equals(cls)) || aliases.containsKey(cls.toLowerCase());
    }

    @SuppressWarnings("rawtypes")
    public Optional<Class> findClass(String cls) {
        return allClass()
            .stream()
            .filter(r -> r.getName().equals(cls))
            .findFirst()
            .or(() -> Optional.ofNullable(aliases.get(cls.toLowerCase()).getValue()));
    }

    @SuppressWarnings("rawtypes")
    public Class baseClass(String cls) {
        if (this.getTasks().stream().anyMatch(r -> r.getName().equals(cls))) {
            return Task.class;
        }

        if (this.getTriggers().stream().anyMatch(r -> r.getName().equals(cls))) {
            return AbstractTrigger.class;
        }

        if (this.getStorages().stream().anyMatch(r -> r.getName().equals(cls))) {
            return StorageInterface.class;
        }

        if (this.getSecrets().stream().anyMatch(r -> r.getName().equals(cls))) {
            return SecretPluginInterface.class;
        }

        if (this.getLogDataStores().stream().anyMatch(r -> r.getName().equals(cls))) {
            return LogDataStoreInterface.class;
        }

        if (this.getTaskRunners().stream().anyMatch(r -> r.getName().equals(cls))) {
            return TaskRunner.class;
        }

        if (this.getCharts().stream().anyMatch(r -> r.getName().equals(cls))) {
            return Chart.class;
        }

        if (this.getDataFilters().stream().anyMatch(r -> r.getName().equals(cls))) {
            return DataFilter.class;
        }

        if (this.getDataFiltersKPI().stream().anyMatch(r -> r.getName().equals(cls))) {
            return DataFilterKPI.class;
        }

        if (this.getAppBlocks().stream().anyMatch(r -> r.getName().equals(cls))) {
            return AppBlockInterface.class;
        }

        if (this.getApps().stream().anyMatch(r -> r.getName().equals(cls))) {
            return AppPluginInterface.class;
        }

        if (this.getAssets().stream().anyMatch(r -> r.getName().equals(cls))) {
            return Asset.class;
        }

        if (this.getAssetExporters().stream().anyMatch(r -> r.getName().equals(cls))) {
            return AssetExporter.class;
        }

        if (this.getLogExporters().stream().anyMatch(r -> r.getName().equals(cls))) {
            return LogExporter.class;
        }

        if (this.getOperations().stream().anyMatch(r -> r.getName().equals(cls))) {
            return Operation.class;
        }

        if (this.getRules().stream().anyMatch(r -> r.getName().equals(cls))) {
            return RulePluginInterface.class;
        }

        if (this.getAdditionalPlugins().stream().anyMatch(r -> r.getName().equals(cls))) {
            return AdditionalPlugin.class;
        }

        if (this.getFileRenderers().stream().anyMatch(r -> r.getName().equals(cls))) {
            return FileRenderer.class;
        }

        if (this.getQueueFactories().stream().anyMatch(r -> r.getName().equals(cls))) {
            return QueueFactoryInterface.class;
        }

        if (this.getAliases().containsKey(cls.toLowerCase())) {
            // This is a quick-win, but it may trigger an infinite loop ... or not ...
            return baseClass(this.getAliases().get(cls.toLowerCase()).getValue().getName());
        }

        throw new IllegalArgumentException("Unable to find base class from '" + cls + "'");
    }

    @SuppressWarnings("rawtypes")
    public List<Class> allClass() {
        return allClassGrouped()
            .entrySet()
            .stream()
            .flatMap(map -> map.getValue().stream())
            .toList();
    }

    @SuppressWarnings("rawtypes")
    public Map<String, List<Class>> allClassGrouped() {
        Map<String, List<Class>> result = new HashMap<>();

        result.put(TASKS_GROUP_NAME, Arrays.asList(this.getTasks().toArray(Class[]::new)));
        result.put(TRIGGERS_GROUP_NAME, Arrays.asList(this.getTriggers().toArray(Class[]::new)));
        result.put(STORAGES_GROUP_NAME, Arrays.asList(this.getStorages().toArray(Class[]::new)));
        result.put(SECRETS_GROUP_NAME, Arrays.asList(this.getSecrets().toArray(Class[]::new)));
        result.put(LOG_DATA_STORES_GROUP_NAME, Arrays.asList(this.getLogDataStores().toArray(Class[]::new)));
        result.put(TASK_RUNNERS_GROUP_NAME, Arrays.asList(this.getTaskRunners().toArray(Class[]::new)));
        result.put(ASSETS_GROUP_NAME, Arrays.asList(this.getAssets().toArray(Class[]::new)));
        result.put(ASSETS_EXPORTERS_GROUP_NAME, Arrays.asList(this.getAssetExporters().toArray(Class[]::new)));
        result.put(APPS_GROUP_NAME, Arrays.asList(this.getApps().toArray(Class[]::new)));
        result.put(APP_BLOCKS_GROUP_NAME, Arrays.asList(this.getAppBlocks().toArray(Class[]::new)));
        result.put(CHARTS_GROUP_NAME, Arrays.asList(this.getCharts().toArray(Class[]::new)));
        result.put(DATA_FILTERS_GROUP_NAME, Arrays.asList(this.getDataFilters().toArray(Class[]::new)));
        result.put(DATA_FILTERS_KPI_GROUP_NAME, Arrays.asList(this.getDataFiltersKPI().toArray(Class[]::new)));
        result.put(LOG_EXPORTERS_GROUP_NAME, Arrays.asList(this.getLogExporters().toArray(Class[]::new)));
        result.put(OPERATIONS_GROUP_NAME, Arrays.asList(this.getOperations().toArray(Class[]::new)));
        result.put(RULES_GROUP_NAME, Arrays.asList(this.getRules().toArray(Class[]::new)));
        result.put(ADDITIONAL_PLUGINS_GROUP_NAME, Arrays.asList(this.getAdditionalPlugins().toArray(Class[]::new)));
        result.put(FILE_RENDERERS_GROUP_NAME, Arrays.asList(this.getFileRenderers().toArray(Class[]::new)));
        result.put(QUEUE_FACTORIES_GROUP_NAME, Arrays.asList(this.getQueueFactories().toArray(Class[]::new)));

        return result;
    }

    public Set<String> subGroupNames() {
        return allClass()
            .stream()
            .map(clazz ->
            {
                var pluginSubGroup = clazz.getPackage().getDeclaredAnnotation(PluginSubGroup.class);

                // some plugins declare subgroup for main plugins
                if (this.group() == null || clazz.getPackageName().length() == this.group().length()) {
                    pluginSubGroup = null;
                }

                if (pluginSubGroup == null) {
                    return null;
                }

                return clazz.getPackageName();
            })
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    }

    public String name() {
        return ObjectUtils.firstNonNull(
            this.getManifest() == null ? "core" : null,
            this.getManifest() != null ? this.getManifest().getMainAttributes().getValue("X-Kestra-Name") : null,
            "core"
        );
    }

    public String path() {
        return ObjectUtils.firstNonNull(
            this.getManifest() != null ? this.getManifest().getMainAttributes().getValue("X-Kestra-Name") : null,
            this.getExternalPlugin() != null ? FilenameUtils.getBaseName(this.getExternalPlugin().getLocation().getPath()) : null,
            "Core"
        );
    }

    public String title() {
        return ObjectUtils.firstNonNull(
            this.getManifest() != null ? this.getManifest().getMainAttributes().getValue("X-Kestra-Title") : null,
            this.getExternalPlugin() != null ? FilenameUtils.getBaseName(this.getExternalPlugin().getLocation().getPath()) : null,
            "Core"
        );
    }

    public String group() {
        return this.getManifest() == null ? null : this.getManifest().getMainAttributes().getValue("X-Kestra-Group");
    }

    public String description() {
        return this.getManifest() == null ? null : this.getManifest().getMainAttributes().getValue("X-Kestra-Description");
    }

    public String license() {
        return this.getManifest() == null ? null : this.getManifest().getMainAttributes().getValue("X-Kestra-License");
    }

    public String longDescription() {
        try (var is = this.getClassLoader().getResourceAsStream("doc/" + this.group() + ".md")) {
            if (is != null) {
                return IOUtils.toString(is, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            // silently fail
        }

        return null;
    }

    public Map<String, String> guides() throws IOException {
        return this.guides
            .stream()
            .map(
                throwFunction(
                    s -> new AbstractMap.SimpleEntry<>(
                        s,
                        IOUtils.toString(Objects.requireNonNull(this.getClassLoader().getResourceAsStream("doc/guides/" + s + ".md")), StandardCharsets.UTF_8)
                    )
                )
            )
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public String version() {
        return this.getManifest() == null ? null : this.getManifest().getMainAttributes().getValue("X-Kestra-Version");
    }

    public String icon(Class<?> cls) {
        return iconAndMonochrome(cls).map(IconAndMonochrome::icon).orElse(null);
    }

    public String icon() {
        return icon("plugin-icon");
    }

    public String icon(String iconName) {
        return iconAndMonochrome(iconName).map(IconAndMonochrome::icon).orElse(null);
    }

    @SneakyThrows
    public Optional<IconAndMonochrome> iconAndMonochrome(Class<?> cls) {
        InputStream resourceAsStream = Stream
            .of(
                this.getClassLoader().getResourceAsStream("icons/" + cls.getName() + ".svg"),
                this.getClassLoader().getResourceAsStream("icons/" + cls.getPackageName() + ".svg")
            )
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);

        return encodeIcon(resourceAsStream);
    }

    @SneakyThrows
    public Optional<IconAndMonochrome> iconAndMonochrome(String iconName) {
        return encodeIcon(this.getClassLoader().getResourceAsStream("icons/" + iconName + ".svg"));
    }

    @SneakyThrows
    private Optional<IconAndMonochrome> encodeIcon(InputStream resourceAsStream) {
        if (resourceAsStream == null) {
            return Optional.empty();
        }

        String svg = SvgSanitizer.sanitize(IOUtils.toString(resourceAsStream, StandardCharsets.UTF_8));
        String base64 = Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));

        return Optional.of(new IconAndMonochrome(base64, svg.contains("currentColor")));
    }

    public record IconAndMonochrome(String icon, boolean monochrome) {
    }

    public long crc32() {
        return Optional.ofNullable(externalPlugin).map(ExternalPlugin::getCrc32).orElse(-1L);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();

        if (this.getExternalPlugin() != null) {
            b.append("Found plugin on path: ").append(this.getExternalPlugin().getLocation()).append(" ");
        } else {
            b.append("Core plugin: ");
        }

        if (!this.getTasks().isEmpty()) {
            b.append("[Tasks: ");
            b.append(this.getTasks().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getTriggers().isEmpty()) {
            b.append("[Triggers: ");
            b.append(this.getTriggers().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getStorages().isEmpty()) {
            b.append("[Storages: ");
            b.append(this.getStorages().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getSecrets().isEmpty()) {
            b.append("[Secrets: ");
            b.append(this.getSecrets().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getLogDataStores().isEmpty()) {
            b.append("[Log Stores: ");
            b.append(this.getLogDataStores().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getTaskRunners().isEmpty()) {
            b.append("[Task Runners: ");
            b.append(this.getTaskRunners().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getAssets().isEmpty()) {
            b.append("[Assets: ");
            b.append(this.getAssets().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getApps().isEmpty()) {
            b.append("[Apps: ");
            b.append(this.getApps().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getAppBlocks().isEmpty()) {
            b.append("[AppBlocks: ");
            b.append(this.getAppBlocks().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getCharts().isEmpty()) {
            b.append("[Charts: ");
            b.append(this.getCharts().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getDataFilters().isEmpty()) {
            b.append("[DataFilters: ");
            b.append(this.getDataFilters().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getDataFiltersKPI().isEmpty()) {
            b.append("[DataFiltersKPI: ");
            b.append(this.getDataFiltersKPI().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getLogExporters().isEmpty()) {
            b.append("[Log Exporters: ");
            b.append(this.getLogExporters().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getRules().isEmpty()) {
            b.append("[Rules: ");
            b.append(this.getRules().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getAdditionalPlugins().isEmpty()) {
            b.append("[Additional Plugins: ");
            b.append(this.getAdditionalPlugins().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getFileRenderers().isEmpty()) {
            b.append("[File Renderers: ");
            b.append(this.getFileRenderers().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getQueueFactories().isEmpty()) {
            b.append("[Queue Factories: ");
            b.append(this.getQueueFactories().stream().map(Class::getName).collect(Collectors.joining(", ")));
            b.append("] ");
        }

        if (!this.getAliases().isEmpty()) {
            b.append("[Aliases: ");
            b.append(
                this.getAliases().values().stream().collect(
                    Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue
                    )
                )
            );
            b.append("] ");
        }

        if (!this.getPluginUiManifest().isEmpty()) {
            b.append("[Plugin UI manifests: ");
            b.append(
                this.getPluginUiManifest().entrySet().stream().collect(
                    Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> entry.getValue().stream().map(Objects::toString).collect(Collectors.joining(","))
                    )
                )
            );
            b.append("] ");
        }

        return b.toString();
    }
}
