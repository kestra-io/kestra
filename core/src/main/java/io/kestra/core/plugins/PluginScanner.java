package io.kestra.core.plugins;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

import io.kestra.core.queues.factory.QueueFactoryInterface;
import org.apache.commons.io.IOUtils;

import com.fasterxml.jackson.core.type.TypeReference;

import io.kestra.core.app.AppBlockInterface;
import io.kestra.core.app.AppPluginInterface;
import io.kestra.core.models.Plugin;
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
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.StorageInterface;

import io.swagger.v3.oas.annotations.Hidden;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class PluginScanner {
    ClassLoader parent;

    private static final String UI_MANIFEST_PATH = "plugin-ui/manifest.json";
    private static final String SOURCE_HASH_KEY = "sourceHash";

    public PluginScanner(final ClassLoader parent) {
        this.parent = parent;
    }

    /**
     * Scans the specified top-level plugin directory for plugins.
     *
     * @param pluginPaths the absolute path to a top-level plugin directory.
     */
    public List<RegisteredPlugin> scan(final Path pluginPaths) {
        long start = System.currentTimeMillis();
        List<RegisteredPlugin> scanResult = new PluginResolver(pluginPaths)
            .resolves()
            .parallelStream()
            .map(plugin ->
            {
                log.debug("Loading plugins from path: {}", plugin.getLocation());

                final PluginClassLoader classLoader = PluginClassLoader.of(
                    plugin.getLocation(),
                    plugin.getResources(),
                    this.parent
                );

                log.debug(
                    "Scanning plugins from paths '{}' with classLoader '{}'",
                    Arrays.stream(plugin.getResources()).map(URL::getPath).collect(Collectors.joining("", "\n\t", "")),
                    classLoader
                );

                return scanClassLoader(classLoader, plugin, null);
            })
            .filter(RegisteredPlugin::isValid)
            .toList();

        int nbPlugins = scanResult.stream().mapToInt(registeredPlugin -> registeredPlugin.allClass().size()).sum();
        log.info("Registered {} plugins from {} groups (scan done in {}ms)", nbPlugins, scanResult.size(), System.currentTimeMillis() - start);
        return scanResult;
    }

    /**
     * Scans the main ClassLoader
     */
    public RegisteredPlugin scan() {
        try {
            long start = System.currentTimeMillis();
            Manifest manifest = new Manifest(
                IOUtils.toInputStream(
                    """
                        Manifest-Version: 1.0
                        X-Kestra-Title: core
                        X-Kestra-Group: io.kestra.plugin.core
                        """,
                    StandardCharsets.UTF_8
                )
            );

            RegisteredPlugin corePlugin = scanClassLoader(PluginScanner.class.getClassLoader(), null, manifest);
            log.info("Registered {} core plugins (scan done in {}ms)", corePlugin.allClass().size(), System.currentTimeMillis() - start);
            return corePlugin;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    @SuppressWarnings("unchecked")
    private RegisteredPlugin scanClassLoader(final ClassLoader classLoader,
        final ExternalPlugin externalPlugin,
        Manifest manifest) {
        List<Class<? extends Task>> tasks = new ArrayList<>();
        List<Class<? extends AbstractTrigger>> triggers = new ArrayList<>();
        List<Class<? extends StorageInterface>> storages = new ArrayList<>();
        List<Class<? extends SecretPluginInterface>> secrets = new ArrayList<>();
        List<Class<? extends LogDataStoreInterface>> logDataStores = new ArrayList<>();
        List<Class<? extends TaskRunner<?>>> taskRunners = new ArrayList<>();
        List<Class<? extends Asset>> assets = new ArrayList<>();
        List<Class<? extends AssetExporter<?>>> assetExporters = new ArrayList<>();
        List<Class<? extends AppPluginInterface>> apps = new ArrayList<>();
        List<Class<? extends AppBlockInterface>> appBlocks = new ArrayList<>();
        List<Class<? extends Chart<?>>> charts = new ArrayList<>();
        List<Class<? extends DataFilter<?, ?>>> dataFilters = new ArrayList<>();
        List<Class<? extends DataFilterKPI<?, ?>>> dataFiltersKPI = new ArrayList<>();
        List<Class<? extends LogExporter<?>>> logExporter = new ArrayList<>();
        List<Class<? extends Operation<?, ?>>> operations = new ArrayList<>();
        List<Class<? extends RulePluginInterface>> rules = new ArrayList<>();
        List<Class<? extends AdditionalPlugin>> additionalPlugins = new ArrayList<>();
        List<Class<? extends FileRenderer>> fileRenderers = new ArrayList<>();
        List<PluginEndpoint> endpoints = new ArrayList<>();
        Set<String> endpointNames = new HashSet<>();
        List<Class<? extends QueueFactoryInterface>> queueFactories = new ArrayList<>();
        List<String> guides = new ArrayList<>();
        Map<String, Class<?>> aliases = new HashMap<>();
        Map<String, List<PluginUiModule>> pluginUiManifest = new HashMap<>();

        if (manifest == null) {
            manifest = getManifest(classLoader);
        }

        final ServiceLoader<Plugin> sl = ServiceLoader.load(Plugin.class, classLoader);
        try {
            for (Plugin plugin : sl) {
                if (plugin.getClass().isAnnotationPresent(Hidden.class)) {
                    continue;
                }

                switch (plugin) {
                    case Task task -> {
                        log.debug("Loading Task plugin: '{}'", plugin.getClass());
                        tasks.add(task.getClass());
                    }
                    case AbstractTrigger trigger -> {
                        log.debug("Loading Trigger plugin: '{}'", plugin.getClass());
                        triggers.add(trigger.getClass());
                    }
                    case StorageInterface storage -> {
                        log.debug("Loading Storage plugin: '{}'", plugin.getClass());
                        storages.add(storage.getClass());
                    }
                    case SecretPluginInterface storage -> {
                        log.debug("Loading Secret plugin: '{}'", plugin.getClass());
                        secrets.add(storage.getClass());
                    }
                    case LogDataStoreInterface logDataStore -> {
                        log.debug("Loading LogDataStore plugin: '{}'", plugin.getClass());
                        logDataStores.add(logDataStore.getClass());
                    }
                    case TaskRunner<?> runner -> {
                        log.debug("Loading TaskRunner plugin: '{}'", plugin.getClass());
                        //noinspection unchecked
                        taskRunners.add((Class<? extends TaskRunner<?>>) runner.getClass());
                    }
                    case Asset asset -> {
                        log.debug("Loading Asset plugin: '{}'", plugin.getClass());
                        assets.add(asset.getClass());
                    }
                    case AssetExporter<?> assetExporter -> {
                        log.debug("Loading AssetExporter plugin: '{}'", plugin.getClass());
                        //noinspection unchecked
                        assetExporters.add((Class<? extends AssetExporter<?>>) assetExporter.getClass());
                    }
                    case AppPluginInterface app -> {
                        log.debug("Loading App plugin: '{}'", plugin.getClass());
                        apps.add(app.getClass());
                    }
                    case AppBlockInterface appBlock -> {
                        log.debug("Loading AppBlock plugin: '{}'", plugin.getClass());
                        appBlocks.add(appBlock.getClass());
                    }
                    case Chart<?> chart -> {
                        log.debug("Loading Chart plugin: '{}'", plugin.getClass());
                        //noinspection unchecked
                        charts.add((Class<? extends Chart<?>>) chart.getClass());
                    }
                    case DataFilter<?, ?> dataFilter -> {
                        log.debug("Loading DataFilter plugin: '{}'", plugin.getClass());
                        //noinspection unchecked
                        dataFilters.add((Class<? extends DataFilter<?, ?>>) dataFilter.getClass());
                    }
                    case DataFilterKPI<?, ?> dataFilterKPI -> {
                        log.debug("Loading DataFilterKPI plugin: '{}'", plugin.getClass());
                        //noinspection unchecked
                        dataFiltersKPI.add((Class<? extends DataFilterKPI<?, ?>>) dataFilterKPI.getClass());
                    }
                    case LogExporter<?> shipper -> {
                        log.debug("Loading LogExporter plugin: '{}'", plugin.getClass());
                        logExporter.add((Class<? extends LogExporter<?>>) shipper.getClass());
                    }
                    case Operation<?, ?> operation -> {
                        log.debug("Loading Operation plugin: '{}'", plugin.getClass());
                        operations.add((Class<? extends Operation<?, ?>>) operation.getClass());
                    }
                    case RulePluginInterface rule -> {
                        log.debug("Loading Rule plugin: '{}'", plugin.getClass());
                        rules.add(rule.getClass());
                    }
                    case AdditionalPlugin additionalPlugin -> {
                        log.debug("Loading additional plugin: '{}'", plugin.getClass());
                        additionalPlugins.add(additionalPlugin.getClass());
                    }
                    case FileRenderer fileRenderer -> {
                        log.debug("Loading fileRenderer plugin: '{}'", plugin.getClass());
                        fileRenderers.add(fileRenderer.getClass());
                    }
                    case PluginEndpoint endpoint -> {
                        log.debug("Loading PluginEndpoint plugin: '{}'", plugin.getClass());
                        if (endpointNames.add(endpoint.name())) {
                            endpoints.add(endpoint);
                        } else {
                            log.warn("Duplicate plugin endpoint name '{}' in '{}', keeping the first.",
                                endpoint.name(), plugin.getClass());
                        }
                    }
                    case QueueFactoryInterface queueFactory -> {
                        log.debug("Loading queueFactory plugin: '{}'", plugin.getClass());
                        queueFactories.add(queueFactory.getClass());
                    }
                    default -> {
                    }
                }

                Plugin.getAliases(plugin.getClass()).forEach(alias -> aliases.put(alias, plugin.getClass()));
            }
        } catch (ServiceConfigurationError | NoClassDefFoundError e) {
            Object location = getLocation(externalPlugin);
            log.error(
                "Unable to load all plugin classes from '{}'. Cause: [{}] {}",
                location,
                e.getClass().getSimpleName(),
                e.getMessage(),
                e
            );
        }

        var guidesDirectory = classLoader.getResource("doc/guides");
        if (guidesDirectory != null) {
            try {
                var root = Path.of(guidesDirectory.toURI());
                addGuides(root, guides);
            } catch (IOException | URISyntaxException e) {
                // silently fail
            } catch (FileSystemNotFoundException e) {
                addGuidesThroughNewFileSystem(guidesDirectory, guides);
            }
        }

        String pluginUiSourceHash = null;
        try (InputStream in = classLoader.getResourceAsStream(UI_MANIFEST_PATH)) {
            if (in != null) {
                var rawManifest = JacksonMapper.ofJson().readValue(in, new TypeReference<Map<String, Object>>() {
                });
                var mapper = JacksonMapper.ofJson();
                for (var entry : rawManifest.entrySet()) {
                    if (SOURCE_HASH_KEY.equals(entry.getKey())) {
                        pluginUiSourceHash = (String) entry.getValue();
                    } else {
                        pluginUiManifest.put(
                            entry.getKey(),
                            mapper.convertValue(entry.getValue(), new TypeReference<List<PluginUiModule>>() {
                            })
                        );
                    }
                }
            }
        } catch (IOException e) {
            log.error("Unable to read plugin ui manifest for plugin {}", getLocation(externalPlugin));
        }

        return RegisteredPlugin.builder()
            .externalPlugin(externalPlugin)
            .manifest(manifest)
            .classLoader(classLoader)
            .tasks(tasks)
            .triggers(triggers)
            .storages(storages)
            .secrets(secrets)
            .logDataStores(logDataStores)
            .assets(assets)
            .assetExporters(assetExporters)
            .apps(apps)
            .appBlocks(appBlocks)
            .taskRunners(taskRunners)
            .charts(charts)
            .dataFilters(dataFilters)
            .dataFiltersKPI(dataFiltersKPI)
            .guides(guides)
            .logExporters(logExporter)
            .operations(operations)
            .rules(rules)
            .additionalPlugins(additionalPlugins)
            .fileRenderers(fileRenderers)
            .endpoints(endpoints)
            .queueFactories(queueFactories)
            .aliases(
                aliases.entrySet().stream().collect(
                    Collectors.toMap(
                        e -> e.getKey().toLowerCase(),
                        Function.identity()
                    )
                )
            )
            .pluginUiManifest(pluginUiManifest)
            .pluginUiSourceHash(pluginUiSourceHash)
            .build();
    }

    private static Object getLocation(ExternalPlugin externalPlugin) {
        Object location = externalPlugin != null ? externalPlugin.getLocation() : "core";
        return location;
    }

    private static void addGuidesThroughNewFileSystem(URL guidesDirectory, List<String> guides) {
        try (var fileSystem = FileSystems.newFileSystem(guidesDirectory.toURI(), Collections.emptyMap())) {
            var root = fileSystem.getPath("doc/guides");
            addGuides(root, guides);
        } catch (IOException | URISyntaxException e) {
            // silently fail
        }
    }

    private static void addGuides(Path root, List<String> guides) throws IOException {
        try (var stream = Files.walk(root)) { // remove depth limit to walk recursively
            stream
                .filter(Files::isRegularFile)
                .sorted(Comparator.comparing(path -> path.getName(path.getParent().getNameCount()).toString()))
                .forEach(guide ->
                {
                    var guideName = guide.getName(guide.getParent().getNameCount()).toString();
                    guides.add(guideName.substring(0, guideName.lastIndexOf('.')));
                });
        }
    }

    public static Manifest getManifest(ClassLoader classLoader) {
        try {
            URL url = classLoader.getResource(JarFile.MANIFEST_NAME);
            if (url != null) {
                return new Manifest(url.openStream());
            }
        } catch (IOException ignored) {
        }

        return null;
    }
}
