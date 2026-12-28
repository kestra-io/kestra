package io.kestra.core.runners;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import io.kestra.core.runners.configuration.LocalFilesConfiguration;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public class LocalPathFactory {
    private final List<Path> globalAllowedPaths;

    @Inject
    public LocalPathFactory(LocalFilesConfiguration localFilesConfiguration) {
        this.globalAllowedPaths = localFilesConfiguration.allowedPaths() != null
            ? localFilesConfiguration.allowedPaths().stream().map(LocalPathFactory::resolveAllowedPath).toList()
            : Collections.emptyList();
    }

    // Resolve symlinks so that configured paths like /tmp match their real location (e.g. /private/tmp on macOS).
    // Falls back to normalized absolute path if the directory does not yet exist.
    private static Path resolveAllowedPath(String p) {
        try {
            return Path.of(p).toRealPath();
        } catch (IOException e) {
            return Path.of(p).toAbsolutePath().normalize();
        }
    }

    /**
     * Create a LocalPath based on a RunContext, this is the preferred way as it would be allowed to check
     * working directory and plugin configuration.
     * If no RunContext is available {@link #createLocalPath()} can be used instead but this LocalPath would only be able to check
     * paths globally allowed inside the Kestra configuration.
     */
    public LocalPath createLocalPath(RunContext runContext) {
        return new RunContextLocalPath(globalAllowedPaths, runContext);
    }

    /**
     * Create a LocalPath.
     * If a RunContext is available, this is preferable to use {@link #createLocalPath(RunContext)} as it would be possible to
     * check for paths inside the working directory or allowed inside the plugin configuration.
     */
    public LocalPath createLocalPath() {
        return new DefaultLocalPath(globalAllowedPaths);
    }

    abstract static class AbstractLocalPath implements LocalPath {
        @Override
        public InputStream get(URI uri) throws IOException {
            if (!LocalPath.FILE_SCHEME.equals(uri.getScheme())) {
                throw new IllegalArgumentException("The uri '" + uri + "' is not a valid file URI.");
            }

            Path path = checkPath(uri);
            return new FileInputStream(path.toFile());
        }

        @Override
        public boolean exists(URI uri) throws IOException {
            if (!LocalPath.FILE_SCHEME.equals(uri.getScheme())) {
                throw new IllegalArgumentException("The uri '" + uri + "' is not a valid file URI.");
            }

            Path path = checkPath(uri);
            return Files.exists(path);
        }

        @Override
        public BasicFileAttributes getAttributes(URI uri) throws IOException {
            if (!LocalPath.FILE_SCHEME.equals(uri.getScheme())) {
                throw new IllegalArgumentException("The uri '" + uri + "' is not a valid file URI.");
            }

            Path path = checkPath(uri);
            return Files.readAttributes(path, BasicFileAttributes.class);
        }

        /**
         * Check the URI then return it as a Path.
         * Based on the available context, implementers should:
         * - check if the file is inside the working directory
         * - check globally allowed paths
         * - check if plugin allowed paths
         */
        protected abstract Path checkPath(URI uri) throws IOException;

        /**
         * Resolves the path and makes sure it is allowed.
         * A path that is not allowed is rejected the same way whether it exists or not, and without what it resolves to,
         * so the error tells nothing about the host to a caller that may not read it.
         *
         * @param allowed whether a resolved path may be read
         * @param hint how a path gets allowed, appended to the error
         */
        protected static Path authorize(URI uri, Predicate<Path> allowed, String hint) throws IOException {
            Path requested = Path.of(uri);
            Path path;
            try {
                path = requested.toRealPath(); // toRealPath() will protect about path traversal issues
            } catch (IOException e) {
                if (!allowed.test(resolveMissing(requested))) {
                    throw unauthorized(requested, hint);
                }
                throw e;
            }

            if (!allowed.test(path)) {
                throw unauthorized(requested, hint);
            }

            return path;
        }

        // Resolves the symlinks of the closest existing parent, so a missing file under an allowed path is still seen as allowed.
        private static Path resolveMissing(Path requested) {
            Path normalized = requested.toAbsolutePath().normalize();
            for (Path parent = normalized.getParent(); parent != null; parent = parent.getParent()) {
                try {
                    return parent.toRealPath().resolve(parent.relativize(normalized));
                } catch (IOException ignored) {
                    // this parent is missing too, try the one above
                }
            }
            return normalized;
        }

        private static SecurityException unauthorized(Path requested, String hint) {
            return new SecurityException("The path %s is not authorized. %s".formatted(requested, hint));
        }
    }

    static class RunContextLocalPath extends AbstractLocalPath {
        private final List<Path> globalAllowedPaths;
        private final RunContext runContext;

        RunContextLocalPath(List<Path> globalAllowedPaths, RunContext runContext) {
            this.globalAllowedPaths = globalAllowedPaths;
            this.runContext = runContext;
        }

        @Override
        protected Path checkPath(URI uri) throws IOException {
            Path workingDirectory = runContext.workingDir().path(true);
            // We allow working directory or globally allowed path, and if not, the paths allowed for this specific plugin
            return authorize(
                uri,
                path -> path.startsWith(workingDirectory)
                    || globalAllowedPaths.stream().anyMatch(path::startsWith)
                    || pluginAllowedPaths().stream().anyMatch(path::startsWith),
                "Only files inside the working directory are allowed by default, other path must be allowed either globally inside the Kestra configuration using the `"
                    + LocalPath.ALLOWED_PATHS_CONFIG + "` property, " +
                    "or by plugin using the `allowed-paths` plugin configuration."
            );
        }

        @SuppressWarnings("unchecked")
        private List<Path> pluginAllowedPaths() {
            List<String> pluginAllowedPaths = (List<String>) runContext.pluginConfiguration("allowed-paths").orElse(Collections.emptyList());
            return pluginAllowedPaths.stream().map(LocalPathFactory::resolveAllowedPath).toList();
        }
    }

    static class DefaultLocalPath extends AbstractLocalPath {
        private final List<Path> globalAllowedPaths;

        DefaultLocalPath(List<Path> globalAllowedPaths) {
            this.globalAllowedPaths = globalAllowedPaths;
        }

        @Override
        protected Path checkPath(URI uri) throws IOException {
            // we only allow globally allowed as we don't have a run context to get the working directory nor the plugin configuration
            return authorize(
                uri,
                path -> globalAllowedPaths.stream().anyMatch(path::startsWith),
                "Path must be allowed either globally inside the Kestra configuration using the `" + LocalPath.ALLOWED_PATHS_CONFIG + "` property."
            );
        }
    }
}
