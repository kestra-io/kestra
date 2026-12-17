package io.kestra.core.storages;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import io.kestra.core.services.NamespaceService;
import io.kestra.core.utils.FileUtils;
import io.kestra.core.utils.Slugify;

import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.storages.NamespaceFile.toLogicalPath;

/**
 * The default {@link Storage} implementation acting as a facade to the {@link StorageInterface}.
 */
@Slf4j
public class InternalStorage implements Storage {

    private static final String PATH_SEPARATOR = "/";
    // relative to the flow storage folder, where a child namespace named like the flow stores its own files too
    private static final Pattern OWN_FLOW_STORAGE = Pattern.compile("(executions|states|[^/]+/cache)/.*", Pattern.DOTALL);

    private final Logger logger;
    private final StorageContext context;
    private final StorageInterface storage;
    private final NamespaceFactory namespaceFactory;
    private final NamespaceService namespaceService;
    @Nullable
    private final String triggeringExecutionPrefix;

    /**
     * Creates a new {@link InternalStorage} instance.
     *
     * @param context The storage context.
     * @param storage The storage to delegate operations.
     */
    public InternalStorage(StorageContext context, StorageInterface storage, NamespaceFactory namespaceFactory) {
        this(log, context, storage, null, namespaceFactory);
    }

    /**
     * Creates a new {@link InternalStorage} instance.
     *
     * @param logger The logger to be used by this class.
     * @param context The storage context.
     * @param storage The storage to delegate operations.
     */
    public InternalStorage(Logger logger, StorageContext context, StorageInterface storage, NamespaceService namespaceService, NamespaceFactory namespaceFactory) {
        this(logger, context, storage, namespaceService, namespaceFactory, null);
    }

    /**
     * Creates a new {@link InternalStorage} instance.
     *
     * @param triggeringExecutionPrefix The storage path prefix of the execution that triggered the current one, see
     *                                  {@link StorageContext#triggeringExecutionPrefix(java.util.Map)}.
     */
    public InternalStorage(Logger logger, StorageContext context, StorageInterface storage, NamespaceService namespaceService, NamespaceFactory namespaceFactory, @Nullable String triggeringExecutionPrefix) {
        this.triggeringExecutionPrefix = triggeringExecutionPrefix;
        this.logger = logger;
        this.context = context;
        this.storage = storage;
        this.namespaceService = namespaceService;
        this.namespaceFactory = namespaceFactory;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public Namespace namespace() {
        return namespaceFactory.of(logger, context.getTenantId(), context.getNamespace());
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public Namespace namespace(String namespace) {
        boolean isExternalNamespace = !namespace.equals(context.getNamespace());
        // Checks whether the contextual namespace is allowed to access the passed namespace.
        if (isExternalNamespace && namespaceService != null) {
            namespaceService.checkAllowedNamespace(
                context.getTenantId(), namespace, // requested Tenant/Namespace
                context.getTenantId(), context.getNamespace() // from Tenant/Namespace
            );
        }
        return namespaceFactory.of(logger, context.getTenantId(), namespace);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean isFileExist(URI uri) {
        checkAccess(uri);

        return this.storage.exists(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public InputStream getFile(final URI uri) throws IOException {
        uriGuard(uri);
        checkAccess(uri);

        return this.storage.get(context.getTenantId(), context.getNamespace(), uri);

    }

    @Override
    public FileAttributes getAttributes(URI uri) throws IOException {
        uriGuard(uri);
        checkAccess(uri);

        return this.storage.getAttributes(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean deleteFile(final URI uri) throws IOException {
        uriGuard(uri);
        checkAccess(uri);

        return this.storage.delete(context.getTenantId(), context.getNamespace(), uri);

    }

    private static void uriGuard(URI uri) {
        if (uri == null) {
            throw new IllegalArgumentException("Invalid internal storage uri, got null");
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new IllegalArgumentException("Invalid internal storage uri, got uri '" + uri + "'");
        }

        if (!scheme.equals("kestra")) {
            throw new IllegalArgumentException("Invalid internal storage scheme, got uri '" + uri + "'");
        }
    }

    /**
     * Rejects a URI that points outside what the current flow may reach: its own storage, the execution that
     * triggered it, or a namespace allowed by the {@link NamespaceService}.
     */
    private void checkAccess(URI uri) {
        if (uri == null || uri.getPath() == null) {
            throw new IllegalArgumentException("The internal storage URI '%s' must have a path.".formatted(uri));
        }
        String path = StorageContext.canonicalPath(uri.getPath());
        if (FileUtils.isParentTraversal(path)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must not contain parent directory traversal.".formatted(uri));
        }

        String directoryPath = path + PATH_SEPARATOR;
        if (namespaceService == null || isInOwnStorage(directoryPath) || (triggeringExecutionPrefix != null && directoryPath.startsWith(triggeringExecutionPrefix))) {
            return;
        }

        // the full path inherits the restrictions of every namespace above it, so one lookup is enough when it is allowed
        List<String> candidates = StorageContext.candidateNamespaces(path);
        if (isAllowedNamespace(candidates.getLast())) {
            return;
        }

        // under the caller's own namespace, its parent namespaces are only a part of the path and do not own the file
        String ownNamespace = context.getNamespace();
        boolean inOwnNamespace = ownNamespace != null && directoryPath.startsWith(ownNamespacePath());

        // a candidate that is not a real namespace has no restriction of its own but would inherit its parents' ones
        candidates.stream()
            .filter(namespace -> !(inOwnNamespace && (ownNamespace + ".").startsWith(namespace + ".")))
            .filter(namespace -> !isAllowedNamespace(namespace))
            .filter(namespace -> namespaceService.isNamespaceExists(context.getTenantId(), namespace))
            .forEach(namespace -> namespaceService.checkAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), ownNamespace));
    }

    private boolean isAllowedNamespace(String namespace) {
        return namespaceService.isAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace());
    }

    private boolean isInOwnStorage(String directoryPath) {
        if (context.getNamespace() == null || context.getFlowId() == null) {
            return false;
        }

        String namespacePath = ownNamespacePath();
        String flowPath = namespacePath + Slugify.of(context.getFlowId()) + PATH_SEPARATOR;
        return directoryPath.startsWith(namespacePath + "_files" + PATH_SEPARATOR)
            || directoryPath.startsWith(namespacePath + "states" + PATH_SEPARATOR)
            || (directoryPath.startsWith(flowPath) && OWN_FLOW_STORAGE.matcher(directoryPath.substring(flowPath.length())).matches());
    }

    private String ownNamespacePath() {
        return StorageContext.canonicalPath(context.getNamespaceAsPath()) + PATH_SEPARATOR;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<URI> deleteExecutionFiles() throws IOException {
        return this.storage.deleteByPrefix(context.getTenantId(), context.getNamespace(), context.getExecutionStorageURI());
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI getContextBaseURI() {
        return this.context.getContextStorageURI();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putFile(InputStream inputStream, String name) throws IOException {
        URI uri = context.getContextStorageURI();
        URI resolved = buildStorageUri(uri, toLogicalPath(name));
        return this.storage.put(context.getTenantId(), context.getNamespace(), resolved, new BufferedInputStream(inputStream));
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putFile(InputStream inputStream, URI uri) throws IOException {
        checkAccess(uri);

        return this.storage.put(context.getTenantId(), context.getNamespace(), uri, new BufferedInputStream(inputStream));
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putFile(File file) throws IOException {
        return putFile(file, null);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putFile(File file, String name) throws IOException {
        URI uri = context.getContextStorageURI();
        URI resolved = buildStorageUri(uri, name != null ? name : file.getName());
        try (InputStream is = new FileInputStream(file)) {
            return this.storage.put(context.getTenantId(), context.getNamespace(), resolved, new BufferedInputStream(is));
        } finally {
            FileUtils.deleteWithRetry(file.toPath())
                .ifPresent(e -> logger.warn("Failed to delete temporary file '{}'", file.toPath(), e));
        }
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public Optional<InputStream> getCacheFile(final String cacheId,
        final @Nullable String objectId,
        final @Nullable Duration ttl) throws IOException {
        if (ttl != null) {
            var maybeLastModifiedTime = getCacheFileLastModifiedTime(cacheId, objectId);
            if (maybeLastModifiedTime.isPresent()) {
                if (Instant.now().isAfter(Instant.ofEpochMilli(maybeLastModifiedTime.get()).plus(ttl))) {
                    logger.debug(
                        "Cache is expired for cache-id={}, object-id={}, and ttl={}, deleting it",
                        cacheId,
                        objectId,
                        ttl.toMillis()
                    );
                    if (!StorageContext.hasEmptySegment(context.getNamespace())) {
                        deleteCacheFile(cacheId, objectId);
                    }
                    return Optional.empty();
                }
            }
        }
        URI uri = context.getCacheURI(cacheId, objectId);
        return isFileExist(uri) ? Optional.of(storage.get(context.getTenantId(), context.getNamespace(), uri)) : Optional.empty();
    }

    private Optional<Long> getCacheFileLastModifiedTime(String cacheId, @Nullable String objectId) throws IOException {
        URI uri = context.getCacheURI(cacheId, objectId);
        return isFileExist(uri) ? Optional.of(this.storage.getAttributes(context.getTenantId(), context.getNamespace(), uri).getLastModifiedTime()) : Optional.empty();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putCacheFile(File file, String cacheId, @Nullable String objectId) throws IOException {
        StorageContext.requireNoEmptySegment(context.getNamespace());
        URI uri = context.getCacheURI(cacheId, objectId);
        return this.putFileAndDelete(file, uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public Optional<Boolean> deleteCacheFile(String cacheId, @Nullable String objectId) throws IOException {
        StorageContext.requireNoEmptySegment(context.getNamespace());
        URI uri = context.getCacheURI(cacheId, objectId);
        return isFileExist(uri) ? Optional.of(this.storage.delete(context.getTenantId(), context.getNamespace(), uri)) : Optional.empty();
    }

    private URI putFileAndDelete(File file, URI uri) throws IOException {
        try (InputStream is = new FileInputStream(file)) {
            return this.putFile(is, uri);
        } finally {
            FileUtils.deleteWithRetry(file.toPath())
                .ifPresent(e -> logger.warn("Failed to delete temporary file '{}'", file.toPath(), e));
        }
    }

    private URI putFileAndDelete(File file, String prefix, String name) throws IOException {
        URI uri = URI.create(prefix);
        URI resolve = buildStorageUri(uri, name != null ? name : file.getName());
        return putFileAndDelete(file, resolve);
    }

    private URI putFile(InputStream inputStream, String prefix, String name) throws IOException {
        URI uri = URI.create(prefix);
        URI resolve = buildStorageUri(uri, name);
        return this.storage.put(context.getTenantId(), context.getNamespace(), resolve, new BufferedInputStream(inputStream));
    }

    /**
     * Builds a storage URI by appending a raw filename to the base URI path using the quoting
     * {@link URI#URI(String, String, String, String)} constructor, so that URI-special characters
     * (e.g. {@code #}, {@code %}, space) in the filename are percent-encoded rather than parsed
     * as URI syntax. This prevents fragment truncation and escape mis-decoding.
     */
    private static URI buildStorageUri(URI base, String rawName) throws IOException {
        try {
            return new URI(base.getScheme(), base.getHost(), base.getPath() + PATH_SEPARATOR + rawName, null);
        } catch (URISyntaxException e) {
            throw new IOException("Cannot build storage URI for file name '%s'.".formatted(rawName), e);
        }
    }

    @Override
    public Optional<StorageContext.Task> getTaskStorageContext() {
        return Optional.ofNullable((context instanceof StorageContext.Task task) ? task : null);
    }

    @Override
    public List<FileAttributes> list(URI uri) throws IOException {
        checkAccess(uri);

        return this.storage.list(context.getTenantId(), context.getNamespace(), uri);
    }
}
