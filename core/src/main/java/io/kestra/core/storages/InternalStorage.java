package io.kestra.core.storages;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

import org.slf4j.Logger;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.services.KVStoreService;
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
    private static final Pattern NAMESPACE_ID = Pattern.compile(NamespaceInterface.ID_PATTERN);
    // relative to the flow storage folder, where a child namespace named like the flow stores its own files too
    private static final Pattern OWN_FLOW_STORAGE = Pattern.compile(
        "(%s|%s|[^/]+/%s)/.*".formatted(StorageContext.EXECUTIONS_DIR_NAME, StorageContext.STATES_DIR_NAME, StorageContext.CACHE_DIR_NAME), Pattern.DOTALL
    );

    private final Logger logger;
    private final StorageContext context;
    private final StorageInterface storage;
    private final NamespaceFactory namespaceFactory;
    private final NamespaceService namespaceService;
    @Nullable
    private final String triggeringExecutionPrefix;
    @Nullable
    private final KVStoreService kvStoreService;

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
     *        {@link StorageContext#triggeringExecutionPrefix(java.util.Map)}.
     */
    public InternalStorage(Logger logger, StorageContext context, StorageInterface storage, NamespaceService namespaceService, NamespaceFactory namespaceFactory,
        @Nullable String triggeringExecutionPrefix) {
        this(logger, context, storage, namespaceService, namespaceFactory, triggeringExecutionPrefix, null);
    }

    /**
     * Creates a new {@link InternalStorage} instance.
     *
     * @param kvStoreService Gives the K/V stores whose metadata is checked before a value is read, so that a deleted,
     *        expired or replaced value is not served; without it, no value of a K/V store can be read.
     */
    public InternalStorage(Logger logger, StorageContext context, StorageInterface storage, NamespaceService namespaceService, NamespaceFactory namespaceFactory,
        @Nullable String triggeringExecutionPrefix, @Nullable KVStoreService kvStoreService) {
        this.triggeringExecutionPrefix = triggeringExecutionPrefix;
        this.kvStoreService = kvStoreService;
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
        return namespaceFactory.of(logger, context.getTenantId(), context.getNamespace(), storage);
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
        return namespaceFactory.of(logger, context.getTenantId(), namespace, storage);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean isFileExist(URI uri) {
        checkAccess(uri);

        try {
            requireLive(uri);
        } catch (FileNotFoundException e) {
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        return exists(uri);
    }

    // only for the URIs built by the engine, which the storage of a flow of a parent or child namespace can overlap
    boolean exists(URI uri) {
        canonicalPathWithoutTraversal(uri); // a state name is part of the URI

        return this.storage.exists(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public InputStream getFile(final URI uri) throws IOException {
        uriGuard(uri);
        checkAccess(uri);

        Optional<MetadataEntry> entry = metadataEntry(uri);
        if (entry.isPresent() && MetadataEntryKind.NAMESPACE_FILE == entry.get().kind()) {
            Namespace namespace = namespaceFactory.of(logger, context.getTenantId(), entry.get().namespace(), storage);
            return namespace.getFileContent(namespace.getFileFromStorageUri(uri));
        }
        requireLive(uri);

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

    /**
     * Fails when the URI is one of a namespace file or a K/V store value that its metadata does not hold as live.
     */
    private void requireLive(URI uri) throws IOException {
        Optional<MetadataEntry> maybeEntry = metadataEntry(uri);
        if (maybeEntry.isEmpty()) {
            return;
        }
        String namespace = maybeEntry.get().namespace();
        switch (maybeEntry.get().kind()) {
            case NAMESPACE_FILE -> namespaceFactory.of(logger, context.getTenantId(), namespace, storage).getFileFromStorageUri(uri);
            case KV_STORE_VALUE -> {
                if (kvStoreService == null) {
                    throw new FileNotFoundException("The K/V store value '%s' cannot be read from this context.".formatted(uri));
                }
                // the access to the namespace is already checked, so the store is asked for from its own namespace
                kvStoreService.get(context.getTenantId(), namespace, namespace).getKeyFromStorageUri(uri);
            }
        }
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
        uriGuard(uri);
        checkAccess(uri);
        requireLive(uri);

        return this.storage.getAttributes(context.getTenantId(), context.getNamespace(), uri);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean deleteFile(final URI uri) throws IOException {
        uriGuard(uri);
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
        String path = canonicalPathWithoutTraversal(uri);
        if (PATH_SEPARATOR.equals(path)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must not be the root of the storage.".formatted(uri));
        }
        String directoryPath = path + PATH_SEPARATOR;
        if (namespaceService == null || isInOwnNamespaceFiles(directoryPath) || (triggeringExecutionPrefix != null && directoryPath.startsWith(triggeringExecutionPrefix))) {
            return;
        }

        // the own flow storage /company/team/... may also hold the storage of a child namespace such as company.team
        boolean inOwnFlowStorage = isInOwnFlowStorage(directoryPath);
        // a parent namespace can own storage directly, so it is only exempt for URIs under the caller's own namespace
        boolean inOwnNamespace = context.getNamespace() != null && directoryPath.startsWith(ownNamespacePath());

        List<String> candidates = StorageContext.candidateNamespaces(path);
        // a child namespace that lost its flows keeps their storage, so the namespaces above it are checked too
        List<String> childHolders = inOwnFlowStorage
            ? candidates.stream().filter(namespace -> isChildNamespace(namespace) && mayHoldChildNamespaceStorage(namespace, directoryPath)).toList()
            : List.of();

        // a candidate that is not a real namespace has no restriction of its own but would inherit its parents' ones
        List<String> namespacesToCheck = candidates.stream()
            .filter(
                namespace -> inOwnFlowStorage && isChildNamespace(namespace)
                    ? childHolders.stream().anyMatch(holder -> holder.equals(namespace) || holder.startsWith(namespace + "."))
                    : !(inOwnNamespace && isExemptOwnNamespacePath(namespace, directoryPath))
            )
            .toList();

        // the full path inherits the restrictions of every namespace above it, so one lookup is enough when it is allowed,
        // except for the caller's own namespace, which always allows itself whatever its parents say
        String fullPathNamespace = candidates.getLast();
        if (namespacesToCheck.isEmpty() || (!fullPathNamespace.equals(context.getNamespace()) && isAllowedNamespace(fullPathNamespace))) {
            return;
        }

        namespacesToCheck.stream()
            .filter(namespace -> !isAllowedNamespace(namespace))
            .filter(namespace -> namespaceService.isNamespaceExists(context.getTenantId(), namespace))
            .forEach(namespace -> namespaceService.checkAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace()));
    }

    private static String canonicalPathWithoutTraversal(URI uri) {
        if (uri == null || uri.getPath() == null) {
            throw new IllegalArgumentException("The internal storage URI '%s' must have a path.".formatted(uri));
        }
        String path = StorageContext.canonicalPath(uri.getPath());
        if (FileUtils.isParentTraversal(path)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must not contain parent directory traversal.".formatted(uri));
        }
        return path;
    }

    /**
     * Same as {@link #checkAccess(URI)} for an operation on everything a folder holds, such as a recursive delete: the
     * folder of a namespace also holds the ones of its child namespaces.
     */
    private void checkFolderAccess(URI uri) {
        checkAccess(uri);

        String namespace = StorageContext.canonicalPath(uri.getPath()).substring(1).replace(PATH_SEPARATOR, ".");
        // the path of an execution is almost never a namespace id, which spares a lookup
        if (namespaceService != null && NAMESPACE_ID.matcher(namespace).matches()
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

    private boolean isAllowedNamespace(String namespace) {
        return namespaceService.isAllowedNamespace(context.getTenantId(), namespace, context.getTenantId(), context.getNamespace());
    }

    private boolean isExemptOwnNamespacePath(String namespace, String directoryPath) {
        String own = ownNamespace();
        return own.equals(namespace) || (own.startsWith(namespace + ".") && !mayHoldFlowStorage(namespace, directoryPath));
    }

    /**
     * Whether the directory is, or contains, the storage of a flow of the given namespace: {@code /company/team/...}
     * is both under namespace {@code company.team} and under flow {@code team} of namespace {@code company}.
     */
    private static boolean mayHoldFlowStorage(String namespace, String directoryPath) {
        String namespacePath = PATH_SEPARATOR + StorageContext.namespaceAsPath(namespace) + PATH_SEPARATOR;
        String[] segments = directoryPath.substring(namespacePath.length()).split(PATH_SEPARATOR);
        return segments.length < 3
            || StorageContext.EXECUTIONS_DIR_NAME.equals(segments[1])
            || StorageContext.STATES_DIR_NAME.equals(segments[1])
            || StorageContext.CACHE_DIR_NAME.equals(segments[2]);
    }

    private boolean isChildNamespace(String namespace) {
        return namespace.startsWith(ownNamespace() + ".");
    }

    // mixed-case execution ids almost never form a namespace id, which spares a lookup per segment of an execution path
    private static boolean mayHoldChildNamespaceStorage(String namespace, String directoryPath) {
        return NAMESPACE_ID.matcher(namespace).matches()
            && (mayHoldFlowStorage(namespace, directoryPath)
                || directoryPath.startsWith(PATH_SEPARATOR + StorageContext.namespaceAsPath(namespace) + PATH_SEPARATOR + StorageContext.STATES_DIR_NAME + PATH_SEPARATOR));
    }

    private boolean isInOwnFlowStorage(String directoryPath) {
        if (context.getNamespace() == null || context.getFlowId() == null) {
            return false;
        }

        String flowPath = ownNamespacePath() + Slugify.of(context.getFlowId()) + PATH_SEPARATOR;
        return directoryPath.startsWith(flowPath) && OWN_FLOW_STORAGE.matcher(directoryPath.substring(flowPath.length())).matches();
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
        URI resolved = uri.resolve(uri.getPath() + PATH_SEPARATOR + toLogicalPath(name));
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
        URI resolved = uri.resolve(uri.getPath() + PATH_SEPARATOR + (name != null ? name : file.getName()));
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
        return exists(uri) ? Optional.of(this.storage.delete(context.getTenantId(), context.getNamespace(), uri)) : Optional.empty();
    }

    private URI putFileAndDelete(File file, URI uri) throws IOException {
        try (InputStream is = new FileInputStream(file)) {
            return this.storage.put(context.getTenantId(), context.getNamespace(), uri, new BufferedInputStream(is));
        } finally {
            FileUtils.deleteWithRetry(file.toPath())
                .ifPresent(e -> logger.warn("Failed to delete temporary file '{}'", file.toPath(), e));
        }
    }

    private URI putFileAndDelete(File file, String prefix, String name) throws IOException {
        URI uri = URI.create(prefix);
        URI resolve = uri.resolve(uri.getPath() + PATH_SEPARATOR + (name != null ? name : file.getName()));
        return putFileAndDelete(file, resolve);
    }

    private URI putFile(InputStream inputStream, String prefix, String name) throws IOException {
        URI uri = URI.create(prefix);
        URI resolve = uri.resolve(uri.getPath() + PATH_SEPARATOR + name);
        return this.storage.put(context.getTenantId(), context.getNamespace(), resolve, new BufferedInputStream(inputStream));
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
