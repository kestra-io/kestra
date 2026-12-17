package io.kestra.cli.commands.plugins;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.kestra.cli.AbstractCommand;
import io.kestra.core.contexts.KestraContext;
import io.kestra.core.contexts.MavenPluginRepositoryConfig;
import io.kestra.core.exceptions.KestraRuntimeException;
import io.kestra.core.plugins.LocalPluginManager;
import io.kestra.core.plugins.MavenPluginDownloader;
import io.kestra.core.plugins.PluginArtifact;
import io.kestra.core.plugins.PluginCatalogService;
import io.kestra.core.plugins.PluginManager;
import io.kestra.core.plugins.PluginResolutionResult;
import io.kestra.core.utils.IdUtils;

import io.micronaut.http.uri.UriBuilder;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(
    name = "install",
    description = "Install plugins"
)
public class PluginInstallCommand extends AbstractCommand {

    @Option(names = { "--locally" }, description = "Specifies if plugins must be installed locally. If set to false the installation depends on your Kestra configuration.")
    boolean locally = true;

    @Option(names = { "--all" }, description = "Install all available plugins")
    boolean all = false;

    @Option(names = { "--concurrency" }, description = "Number of plugins installed in parallel with --all")
    int concurrency = 4;

    @Parameters(index = "0..*", description = "Plugins to install. Represented as Maven artifact coordinates (i.e., <groupId>:<artifactId>:(<version>|LATEST)")
    List<String> dependencies = new ArrayList<>();

    @Option(names = { "--repositories" }, description = "URL to additional Maven repositories")
    private URI[] repositories;

    @Spec
    CommandLine.Model.CommandSpec spec;

    @Inject
    Provider<MavenPluginDownloader> mavenPluginRepositoryProvider;

    @Inject
    Provider<PluginCatalogService> pluginCatalogService;

    @Override
    public Integer call() throws Exception {
        super.call();

        if (this.locally && this.pluginsPath == null) {
            throw new CommandLine.ParameterException(
                this.spec.commandLine(), "Missing required options '--plugins' " +
                    "or environment variable 'KESTRA_PLUGINS_PATH"
            );
        }

        List<MavenPluginRepositoryConfig> repositoryConfigs = List.of();
        if (repositories != null) {
            repositoryConfigs = Arrays.stream(repositories)
                .map(uri ->
                {
                    MavenPluginRepositoryConfig.MavenPluginRepositoryConfigBuilder builder = MavenPluginRepositoryConfig
                        .builder()
                        .id(IdUtils.create());

                    String userInfo = uri.getUserInfo();
                    if (userInfo != null) {
                        String[] userInfoParts = userInfo.split(":");
                        builder = builder.basicAuth(
                            new MavenPluginRepositoryConfig.BasicAuth(
                                userInfoParts[0],
                                userInfoParts[1]
                            )
                        );
                    }
                    builder.url(UriBuilder.of(uri).userInfo(null).build().toString());
                    return builder.build();
                }).toList();
        }

        if (all) {
            PluginCatalogService service = pluginCatalogService.get();
            dependencies = service.get().stream().map(Objects::toString).toList();
        }

        if (dependencies.isEmpty()) {
            stdErr("Error: No plugin to install.");
            return CommandLine.ExitCode.OK;
        }

        final List<PluginArtifact> requestedArtifacts;
        try {
            requestedArtifacts = dependencies.stream().map(PluginArtifact::fromCoordinates).toList();
        } catch (IllegalArgumentException e) {
            stdErr(e.getMessage());
            return CommandLine.ExitCode.USAGE;
        }

        final List<PluginArtifact> pluginArtifacts;
        try {
            pluginArtifacts = resolveCompatibleVersions(requestedArtifacts);
        } catch (KestraRuntimeException e) {
            stdErr(e.getMessage());
            return CommandLine.ExitCode.SOFTWARE;
        }

        if (pluginArtifacts.isEmpty()) {
            stdErr("Error: No plugin to install.");
            return CommandLine.ExitCode.OK;
        }

        try (final PluginManager pluginManager = getPluginManager()) {

            List<PluginArtifact> installed;
            if (all) {
                installed = installAll(pluginManager, pluginArtifacts, repositoryConfigs);
            } else {
                installed = pluginManager.install(pluginArtifacts, repositoryConfigs, false, pluginsPath);
            }

            List<URI> uris = installed.stream().map(PluginArtifact::uri).toList();
            stdOut("Successfully installed plugins {0} into {1}", pluginArtifacts, uris);
            return CommandLine.ExitCode.OK;
        }
    }

    private List<PluginArtifact> installAll(
        final PluginManager pluginManager,
        final List<PluginArtifact> artifacts,
        final List<MavenPluginRepositoryConfig> repositoryConfigs) throws InterruptedException {
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, concurrency))) {
            List<Future<PluginArtifact>> futures = artifacts.stream()
                .map(artifact -> executor.submit(() -> installOne(pluginManager, artifact, repositoryConfigs)))
                .toList();

            List<PluginArtifact> installed = new ArrayList<>(artifacts.size());
            for (Future<PluginArtifact> future : futures) {
                try {
                    PluginArtifact artifact = future.get();
                    if (artifact != null) {
                        installed.add(artifact);
                    }
                } catch (ExecutionException e) {
                    executor.shutdownNow();
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException runtimeException) {
                        throw runtimeException;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new KestraRuntimeException(cause);
                } catch (InterruptedException e) {
                    executor.shutdownNow();
                    throw e;
                }
            }
            return installed;
        }
    }

    private PluginArtifact installOne(
        final PluginManager pluginManager,
        final PluginArtifact artifact,
        final List<MavenPluginRepositoryConfig> repositoryConfigs) {
        try {
            return pluginManager.install(artifact, repositoryConfigs, false, pluginsPath);
        } catch (KestraRuntimeException e) {
            String cause = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            stdErr("Failed to install plugin {0}. Cause: {1}", artifact, cause);
            return null;
        }
    }

    private List<PluginArtifact> resolveCompatibleVersions(final List<PluginArtifact> artifacts) {
        List<PluginArtifact> latestOfficial = artifacts.stream()
            .filter(PluginArtifact::isOfficial)
            .filter(it -> "LATEST".equals(it.version()))
            .distinct()
            .toList();
        if (latestOfficial.isEmpty()) {
            return artifacts;
        }

        Map<PluginArtifact, PluginResolutionResult> resolutions = pluginCatalogService.get()
            .resolveVersions(latestOfficial)
            .stream()
            .collect(Collectors.toMap(PluginResolutionResult::artifact, Function.identity()));

        List<PluginArtifact> resolved = new ArrayList<>(artifacts.size());
        for (PluginArtifact artifact : artifacts) {
            PluginResolutionResult resolution = resolutions.get(artifact);
            if (resolution == null) {
                resolved.add(artifact);
            } else if (resolution.resolved()) {
                resolved.add(artifact.toBuilder().version(resolution.version()).build());
            } else {
                stdErr("Skipping plugin {0}: no version is compatible with Kestra {1}.", artifact, KestraContext.getContext().getVersion());
            }
        }
        return resolved;
    }

    private PluginManager getPluginManager() {
        return locally ? new LocalPluginManager(mavenPluginRepositoryProvider.get()) : this.pluginManagerProvider.get();
    }

    @Override
    protected boolean loadExternalPlugins() {
        return false;
    }
}
