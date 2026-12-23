package io.kestra.core.storages;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.kv.KVBackend;
import io.kestra.core.utils.FileUtils;
import io.kestra.core.utils.Slugify;
import io.kestra.core.utils.WindowsUtils;

import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.storages.NamespaceFile.toLogicalPath;

/**
 * The default {@link Storage} implementation acting as a facade to the {@link StorageInterface}.
 */
@Slf4j
public class InternalStorage implements Storage {

    private static final String PATH_SEPARATOR = "/";
    // {cache-id}/cache/..., relative to the flow storage folder
    private static final Pattern OWN_FLOW_CACHE = Pattern.compile("[^/]+/" + StorageContext.CACHE_DIR_NAME + "/.*");

    private final Logger logger;
    private final StorageContext context;
    private final StorageInterface storage;
    private final NamespaceFactory namespaceFactory;
    private final NamespaceService namespaceService;
    @Nullable
    private final String triggeringExecutionPrefix;
    @Nullable
    private final KVBackend kvBackend;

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
        this(logger, context, storage, namespaceService, namespaceFactory, triggeringExecutionPrefix, null);
    }

    /**
     * Creates a new {@link InternalStorage} instance.
     *
     * @param kvBackend The K/V store values are read through, so that a deleted, expired or replaced value is not
     *                  served; without it, no value of a K/V store can be read.
     */
    public InternalStorage(Logger logger, StorageContext context, StorageInterface storage, NamespaceService namespaceService, NamespaceFactory namespaceFactory,
        @Nullable String triggeringExecutionPrefix, @Nullable KVBackend kvBackend) {
        this.triggeringExecutionPrefix = triggeringExecutionPrefix;
        this.kvBackend = kvBackend;
        this.logger = logger;
        this.context = context;
        this.storage = storage;
        this.namespaceService = Objects.requireNonNull(namespaceService);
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
        if (isExternalNamespace) {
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

        Optional<MetadataEntry> entry = metadataEntry(uri);
        if (entry.isPresent()) {
            try {
                requireLive(entry.get(), uri);
            } catch (FileNotFoundException e) {
                return false;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        return exists(uri);
    }

    private boolean exists(URI uri) {
        return this.storage.exists(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public InputStream getFile(final URI uri) throws IOException {
        checkAccess(uri);

        Optional<MetadataEntry> entry = metadataEntry(uri);
        if (entry.isPresent()) {
            return switch (entry.get().kind()) {
                case NAMESPACE_FILE -> namespace(entry.get()).getFileContentFromStorageUri(uri);
                case KV_STORE_VALUE -> kvBackend(uri).getRawValueFromStorageUri(context.getTenantId(), entry.get().namespace(), uri);
            };
        }

        return this.storage.get(context.getTenantId(), context.getNamespace(), uri);
    }

    // a K/V store value is a direct child of its folder, so it is matched before a namespace file of a parent namespace
    private Optional<MetadataEntry> metadataEntry(URI uri) {
        return owner(uri, StorageContext::isInKvStore).map(namespace -> new MetadataEntry(MetadataEntryKind.KV_STORE_VALUE, namespace))
            .or(() -> owner(uri, StorageContext::isInNamespaceFiles).map(namespace -> new MetadataEntry(MetadataEntryKind.NAMESPACE_FILE, namespace)));
    }

    private boolean isMetadataFolder(URI folder) {
        URI child = toUri(StorageContext.canonicalPath(folder.getPath()) + PATH_SEPARATOR + "child");
        return metadataEntry(folder).isPresent() || metadataEntry(child).isPresent();
    }

    private void requireLive(MetadataEntry entry, URI uri) throws IOException {
        switch (entry.kind()) {
            case NAMESPACE_FILE -> namespace(entry).getFileFromStorageUri(uri);
            case KV_STORE_VALUE -> kvBackend(uri).getKeyFromStorageUri(context.getTenantId(), entry.namespace(), uri);
        }
    }

    private Namespace namespace(MetadataEntry entry) {
        return namespaceFactory.of(logger, context.getTenantId(), entry.namespace());
    }

    private KVBackend kvBackend(URI uri) throws FileNotFoundException {
        if (kvBackend == null) {
            throw new FileNotFoundException("The K/V store value '%s' cannot be read from this context.".formatted(uri));
        }
        return kvBackend;
    }

    // a namespace segment may be named _files or _kv, so the own flow and triggering execution storage are never taken for them
    private Optional<String> owner(URI uri, BiPredicate<String, URI> isUnderNamespacePrefix) {
        String canonicalPath = StorageContext.canonicalPath(uri.getPath());
        String directoryPath = canonicalPath + PATH_SEPARATOR;
        if (isInOwnFlowStorage(directoryPath) || (triggeringExecutionPrefix != null && directoryPath.startsWith(triggeringExecutionPrefix))) {
            return Optional.empty();
        }

        return StorageContext.candidateNamespaces(canonicalPath).stream()
            .filter(namespace -> isUnderNamespacePrefix.test(namespace, uri))
            .findFirst();
    }

    @Override
    public FileAttributes getAttributes(URI uri) throws IOException {
        checkAccess(uri);

        Optional<MetadataEntry> entry = metadataEntry(uri);
        if (entry.isPresent()) {
            requireLive(entry.get(), uri);
        }

        return this.storage.getAttributes(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean deleteFile(final URI uri) throws IOException {
        checkFolderAccess(uri);

        return this.storage.delete(context.getTenantId(), context.getNamespace(), withoutQueryAndFragment(uri));
    }

    // some storages delete a folder by appending '/' to the URI, which would end up in the fragment and match its siblings too
    private static URI withoutQueryAndFragment(URI uri) {
        if (uri.getRawQuery() == null && uri.getRawFragment() == null) {
            return uri;
        }
        return URI.create(StorageContext.KESTRA_PROTOCOL + uri.getRawPath());
    }

    /**
     * Rejects a URI that points outside what the current flow may reach: its own flow and namespace storage, the
     * execution that triggered it, or a namespace allowed by the {@link NamespaceService}.
     */
    private void checkAccess(URI uri) {
        if (uri == null) {
            throw new IllegalArgumentException("The internal storage URI must not be null.");
        }
        if (uri.getScheme() != null && !StorageContext.KESTRA_SCHEME.equals(uri.getScheme())) {
            throw new IllegalArgumentException("The internal storage URI '%s' must use the '%s' scheme.".formatted(uri, StorageContext.KESTRA_SCHEME));
        }
        String path = uri.getPath();
        if (path == null || FileUtils.isParentTraversal(uri)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must have a path without parent directory traversal.".formatted(uri));
        }

        String canonicalPath = StorageContext.canonicalPath(path);
        if (PATH_SEPARATOR.equals(canonicalPath)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must not be the root of the storage.".formatted(uri));
        }
        URI canonicalUri = toUri(canonicalPath);
        String directoryPath = canonicalPath.endsWith(PATH_SEPARATOR) ? canonicalPath : canonicalPath + PATH_SEPARATOR;
        if (isInOwnNamespaceFiles(directoryPath) || (triggeringExecutionPrefix != null && directoryPath.startsWith(triggeringExecutionPrefix))) {
            return;
        }

        // the own flow storage /company/team/... may also hold the storage of a child namespace such as company.team
        boolean inOwnFlowStorage = isInOwnFlowStorage(directoryPath);
        // a parent namespace can own storage directly, so it is only exempt for URIs under the caller's own namespace
        boolean inOwnNamespace = context.getNamespace() != null
            && directoryPath.startsWith(ownNamespacePath());

        List<String> candidates = StorageContext.candidateNamespaces(canonicalUri);
        // a child namespace that lost its flows keeps their storage, so the namespaces above it are checked too
        List<String> childHolders = inOwnFlowStorage
            ? candidates.stream().filter(namespace -> isChildNamespace(namespace) && mayHoldChildNamespaceStorage(namespace, directoryPath)).toList()
            : List.of();

        // a candidate that is not a real namespace has no restriction of its own but would inherit its parents' ones
        candidates.stream()
            .filter(namespace -> inOwnFlowStorage && isChildNamespace(namespace)
                ? childHolders.stream().anyMatch(holder -> holder.equals(namespace) || holder.startsWith(namespace + "."))
                : !(inOwnNamespace && isExemptOwnNamespacePath(namespace, directoryPath)))
            .filter(namespace -> !namespaceService.isAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace()))
            .filter(namespace -> namespaceService.isNamespaceExists(context.getTenantId(), namespace))
            .forEach(namespace -> namespaceService.checkAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace()));
    }

    /**
     * Same as {@link #checkAccess(URI)} for an operation on everything a folder holds, such as a recursive delete: the
     * folder of a namespace also holds the ones of its child namespaces.
     */
    private void checkFolderAccess(URI uri) {
        checkAccess(uri);

        String namespace = StorageContext.canonicalPath(uri.getPath()).substring(1).replace(PATH_SEPARATOR, ".");
        // the path of an execution is almost never a namespace id, which spares a lookup
        if (StorageContext.NAMESPACE_ID.matcher(namespace).matches()
            && namespaceService.hasDeniedChildNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace())) {
            throw new ResourceAccessDeniedException("The internal storage folder '%s' holds a namespace that is not allowed.".formatted(uri));
        }
    }

    private static URI toUri(String path) {
        try {
            return new URI(null, null, path, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("The internal storage path '%s' is not a valid URI path.".formatted(path), e);
        }
    }

    private boolean isExemptOwnNamespacePath(String namespace, String directoryPath) {
        String own = ownNamespace();
        if (own.equals(namespace)) {
            return true;
        }
        return own.startsWith(namespace + ".") && !mayHoldFlowStorage(namespace, directoryPath);
    }

    /**
     * Whether the directory is, or contains, the storage of a flow of the given namespace: {@code /company/team/...}
     * is both under namespace {@code company.team} and under flow {@code team} of namespace {@code company}.
     */
    private static boolean mayHoldFlowStorage(String namespace, String directoryPath) {
        String namespacePath = PATH_SEPARATOR + StorageContext.namespaceAsPath(namespace) + PATH_SEPARATOR;
        String[] segments = directoryPath.substring(namespacePath.length()).split(PATH_SEPARATOR);
        if (segments.length < 3) {
            return true;
        }
        return StorageContext.EXECUTIONS_DIR_NAME.equals(segments[1])
            || StorageContext.STATES_DIR_NAME.equals(segments[1])
            || StorageContext.CACHE_DIR_NAME.equals(segments[2]);
    }

    private boolean isChildNamespace(String namespace) {
        return namespace.startsWith(ownNamespace() + ".");
    }

    // mixed-case execution ids almost never form a namespace id, which spares a lookup per segment of an execution path
    private static boolean mayHoldChildNamespaceStorage(String namespace, String directoryPath) {
        return StorageContext.NAMESPACE_ID.matcher(namespace).matches()
            && (mayHoldFlowStorage(namespace, directoryPath)
                || directoryPath.startsWith(PATH_SEPARATOR + StorageContext.namespaceAsPath(namespace) + PATH_SEPARATOR + StorageContext.STATES_DIR_NAME + PATH_SEPARATOR));
    }

    private boolean isInOwnFlowStorage(String directoryPath) {
        if (context.getNamespace() == null || context.getFlowId() == null) {
            return false;
        }

        String flowPath = ownNamespacePath() + Slugify.of(context.getFlowId()) + PATH_SEPARATOR;
        return directoryPath.startsWith(flowPath + StorageContext.EXECUTIONS_DIR_NAME + PATH_SEPARATOR)
            || directoryPath.startsWith(flowPath + StorageContext.STATES_DIR_NAME + PATH_SEPARATOR)
            || (directoryPath.startsWith(flowPath) && OWN_FLOW_CACHE.matcher(directoryPath.substring(flowPath.length())).matches());
    }

    private boolean isInOwnNamespaceFiles(String directoryPath) {
        return context.getNamespace() != null && context.getFlowId() != null && directoryPath.startsWith(ownNamespacePath() + "_files" + PATH_SEPARATOR);
    }

    // a legacy namespace such as 'team.' shares the storage folder of 'team', and the canonical path only shows the latter
    private String ownNamespace() {
        return StorageContext.canonicalPath(context.getNamespaceAsPath()).substring(1).replace(PATH_SEPARATOR, ".");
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

        return put(inputStream, uri);
    }

    private URI put(InputStream inputStream, URI uri) throws IOException {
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
            return put(is, resolved);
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
                    deleteCacheFile(cacheId, objectId);
                    return Optional.empty();
                }
            }
        }
        URI uri = context.getCacheURI(cacheId, objectId);
        return exists(uri) ? Optional.of(storage.get(context.getTenantId(), context.getNamespace(), uri)) : Optional.empty();
    }

    private Optional<Long> getCacheFileLastModifiedTime(String cacheId, @Nullable String objectId) throws IOException {
        URI uri = context.getCacheURI(cacheId, objectId);
        return exists(uri) ? Optional.of(this.storage.getAttributes(context.getTenantId(), context.getNamespace(), uri).getLastModifiedTime()) : Optional.empty();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public URI putCacheFile(File file, String cacheId, @Nullable String objectId) throws IOException {
        URI uri = context.getCacheURI(cacheId, objectId);
        return this.putFileAndDelete(file, uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public Optional<Boolean> deleteCacheFile(String cacheId, @Nullable String objectId) throws IOException {
        URI uri = context.getCacheURI(cacheId, objectId);
        return exists(uri) ? Optional.of(this.storage.delete(context.getTenantId(), context.getNamespace(), uri)) : Optional.empty();
    }

    private URI putFileAndDelete(File file, URI uri) throws IOException {
        try (InputStream is = new FileInputStream(file)) {
            return this.put(is, uri);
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
        // the storage strips colons and turns backslashes into separators, so '..:' reaches it as '..'
        if (FileUtils.isParentTraversal(WindowsUtils.windowsToUnixPath(rawName))) {
            throw new IllegalArgumentException("The file name '%s' must not contain parent directory traversal.".formatted(rawName));
        }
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
        checkFolderAccess(uri);
        if (isMetadataFolder(uri)) {
            throw new IllegalArgumentException(
                "The internal storage folder '%s' cannot be listed: namespace files and K/V store values must be listed through their namespace.".formatted(uri)
            );
        }

        return this.storage.list(context.getTenantId(), context.getNamespace(), uri);
    }

    private enum MetadataEntryKind {
        NAMESPACE_FILE,
        KV_STORE_VALUE
    }

    private record MetadataEntry(MetadataEntryKind kind, String namespace) {
    }
}
