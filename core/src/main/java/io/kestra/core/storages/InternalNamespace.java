package io.kestra.core.storages;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;

import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.namespace.NamespaceFileMetadataStateStore;

import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.utils.Rethrow.throwConsumer;

/**
 * The default {@link Namespace} implementation.
 * This class keeps the metadata of the namespace files, held by the {@link NamespaceFileMetadataStateStore}, in step
 * with their content, held by a {@link NamespaceFileBackend}.
 * <p>
 * This implementation is safe to call from workers.
 *
 * @see Storage#namespace()
 * @see Storage#namespace(String)
 */
@Slf4j
public class InternalNamespace implements Namespace {

    // Case-insensitive because files have always been writable to mixed-case namespaces that no flow can belong to.
    private static final Pattern VALID_NAMESPACE = Pattern.compile(NamespaceInterface.ID_PATTERN, Pattern.CASE_INSENSITIVE);
    private static final Pattern STORAGE_REVISION_SUFFIX = Pattern.compile("(.+)\\.v([1-9]\\d{0,8})");

    private final String namespace;
    private final String tenant;
    private final NamespaceFileBackend backend;
    private final NamespaceFileMetadataStateStore stateStore;
    private final Logger logger;

    /**
     * Creates a new {@link InternalNamespace} instance.
     *
     * @param tenant The tenant.
     * @param namespace The namespace.
     * @param storage The storage.
     * @param stateStore The namespace file metadata state store (used for worker-safe operations).
     */
    public InternalNamespace(final String tenant,
        final String namespace,
        final StorageInterface storage,
        final NamespaceFileMetadataStateStore stateStore) {
        this(log, tenant, namespace, storage, stateStore);
    }

    /**
     * Creates a new {@link InternalNamespace} instance.
     *
     * @param logger The logger to be used by this class.
     * @param tenant The tenant.
     * @param namespace The namespace.
     * @param storage The storage.
     * @param stateStore The namespace file metadata state store (used for worker-safe operations).
     */
    public InternalNamespace(final Logger logger,
        final String tenant,
        final String namespace,
        final StorageInterface storage,
        final NamespaceFileMetadataStateStore stateStore) {
        this(logger, tenant, namespace, new StorageNamespaceFileBackend(Objects.requireNonNull(storage, "storage cannot be null")), stateStore);
    }

    public InternalNamespace(final String tenant,
        final String namespace,
        final NamespaceFileBackend backend,
        final NamespaceFileMetadataStateStore stateStore) {
        this(log, tenant, namespace, backend, stateStore);
    }

    public InternalNamespace(final Logger logger,
        final String tenant,
        final String namespace,
        final NamespaceFileBackend backend,
        final NamespaceFileMetadataStateStore stateStore) {
        this.logger = Objects.requireNonNull(logger, "logger cannot be null");
        this.namespace = Objects.requireNonNull(namespace, "namespace cannot be null");
        this.backend = Objects.requireNonNull(backend, "backend cannot be null");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore cannot be null");
        this.tenant = tenant;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public String namespace() {
        return namespace;
    }

    @Override
    public String tenantId() {
        return tenant;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFile> all() throws IOException {
        return all(null);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFile> all(final String containing, boolean includeDirectories) throws IOException {
        List<NamespaceFileMetadata> namespaceFilesMetadata = stateStore.findAll(tenant, namespace, containing);

        if (!includeDirectories) {
            namespaceFilesMetadata = namespaceFilesMetadata.stream().filter(nsFileMetadata -> !nsFileMetadata.isDirectory()).toList();
        }

        return namespaceFilesMetadata.stream()
            .filter(nsFileMetadata -> !nsFileMetadata.getPath().equals("/"))
            .map(nsFileMetadata -> NamespaceFile.of(namespace, Path.of(nsFileMetadata.getPath()), nsFileMetadata.getRevision()))
            .toList();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFileMetadata> children(String parentPath, boolean recursive) throws IOException {
        final String normalizedParentPath = NamespaceFile.normalize(Path.of(parentPath)).toString();

        return stateStore.findChildren(tenant, namespace, normalizedParentPath, recursive);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<Pair<NamespaceFile, NamespaceFile>> move(Path source, Path target) throws Exception {
        final Path normalizedSource = NamespaceFile.normalize(source);
        final Path normalizedTarget = normalizeNewPath(target);

        if (!normalizedTarget.equals(normalizedSource) && normalizedTarget.startsWith(normalizedSource)) {
            throw new ConflictException(
                "Cannot move '%s' to '%s' in namespace '%s': choose a destination outside the source directory."
                    .formatted(normalizedSource, normalizedTarget, namespace)
            );
        }

        if (exists(normalizedTarget)) {
            throw new IOException(
                String.format(
                    "File '%s' already exists in namespace '%s'.",
                    normalizedTarget,
                    namespace
                )
            );
        }

        // Get all metadata for source and its descendants, all versions
        List<NamespaceFileMetadata> sourceMetas = withoutRevisionsUpToDeletion(
            stateStore.findAllVersionsByPaths(tenant, namespace, List.of(normalizedSource.toString(), normalizedSource + "/"))
        );

        List<NamespaceFileMetadata> allMetas = new ArrayList<>(sourceMetas);
        boolean isDirectory = sourceMetas.stream().anyMatch(NamespaceFileMetadata::isDirectory);
        if (isDirectory) {
            String parentPathPrefix = normalizedSource.toString().endsWith("/") ? normalizedSource.toString() : normalizedSource + "/";
            List<NamespaceFileMetadata> descendants = stateStore.findChildren(tenant, namespace, parentPathPrefix, true);
            Optional<String> colonPath = descendants.stream().map(NamespaceFileMetadata::getPath).filter(path -> path.contains(":")).findFirst();
            if (colonPath.isPresent()) {
                throw new IllegalArgumentException(
                    "Cannot move '%s' in namespace '%s': '%s' contains ':', move it to a path without one first.".formatted(normalizedSource, namespace, colonPath.get())
                );
            }
            allMetas.addAll(descendants);
        }

        allMetas.sort(Comparator.comparing(NamespaceFileMetadata::getRevision));

        // Phase 1: Copy all entries to their new locations, tracking what was created for rollback
        List<Pair<NamespaceFile, NamespaceFile>> results = new ArrayList<>();
        try {
            for (NamespaceFileMetadata nsFileMetadata : allMetas) {
                String oldPath = nsFileMetadata.getPath();
                String relativePart = "";
                if (oldPath.startsWith(normalizedSource.toString())) {
                    relativePart = oldPath.substring(normalizedSource.toString().length());
                }
                String intermediateNewPath = normalizedTarget.toString() + relativePart;
                if (nsFileMetadata.isDirectory() && !intermediateNewPath.endsWith("/")) {
                    intermediateNewPath += "/";
                }
                final String finalNewPath = intermediateNewPath;

                NamespaceFile beforeNamespaceFile = NamespaceFile.of(namespace, Path.of(oldPath), nsFileMetadata.getRevision());
                NamespaceFile afterNamespaceFile;

                if (nsFileMetadata.isDirectory()) {
                    afterNamespaceFile = this.createDirectory(Path.of(finalNewPath));
                } else {
                    try (InputStream oldContent = backend.get(tenant, beforeNamespaceFile)) {
                        List<NamespaceFile> putResult = this.putFile(Path.of(finalNewPath), oldContent, Conflicts.OVERWRITE);
                        afterNamespaceFile = putResult.stream().filter(f -> f.path().equals(finalNewPath)).findFirst().orElse(putResult.get(putResult.size() - 1));
                    }
                }

                results.add(Pair.of(beforeNamespaceFile, afterNamespaceFile));
            }
        } catch (Exception e) {
            // Rollback: purge all already-created target entries (longest paths first to handle children before parents)
            logger.warn(
                "Move from '{}' to '{}' failed after creating {} of {} entries, rolling back.",
                normalizedSource, normalizedTarget, results.size(), allMetas.size(), e
            );
            results.stream()
                .sorted(Comparator.comparing((Pair<NamespaceFile, NamespaceFile> p) -> p.getRight().path().length()).reversed())
                .forEach(pair ->
                {
                    try {
                        this.purge(pair.getRight());
                    } catch (IOException rollbackEx) {
                        logger.error("Failed to rollback created file '{}' during move rollback.", pair.getRight().path(), rollbackEx);
                    }
                });
            throw new IOException(
                String.format(
                    "Failed to move '%s' to '%s' in namespace '%s'. All changes have been rolled back.",
                    normalizedSource, normalizedTarget, namespace
                ), e
            );
        }

        // Phase 2: All copies succeeded — now purge the source entries
        results.stream()
            .sorted(Comparator.comparing((Pair<NamespaceFile, NamespaceFile> p) -> p.getLeft().path().length()).reversed())
            .forEach(throwConsumer(pair -> this.purge(pair.getLeft())));

        return results;
    }

    /**
     * Drops the entries whose revision is at or below the most recent deletion of their own path.
     * <p>
     * Copying an entry to another path makes it live again there, under a destination that carries no
     * deletion of its own. The revisions a deletion covers must therefore not travel with a move, or
     * renaming a path would serve and list content that was deleted at it.
     *
     * @param entries Entries of one or more paths, in any order.
     * @return Those entries that postdate the most recent deletion of their path.
     * @see NamespaceFileMetadata#deletedFloor(Collection)
     */
    private static List<NamespaceFileMetadata> withoutRevisionsUpToDeletion(List<NamespaceFileMetadata> entries) {
        Map<String, Integer> deletedFloors = entries.stream()
            .collect(
                Collectors.groupingBy(
                    NamespaceFileMetadata::getPath,
                    Collectors.collectingAndThen(Collectors.toList(), NamespaceFileMetadata::deletedFloor)
                )
            );

        return entries.stream()
            .filter(entry -> entry.getRevision() > deletedFloors.get(entry.getPath()))
            .toList();
    }

    private void purge(NamespaceFile nsFile) throws IOException {
        // Mark the metadata entry deleted before removing the object, so an interrupted purge can never
        // leave a live index entry pointing at a missing object (which would surface as a 404 on read).
        // The two stores cannot be updated atomically, so we order them to fail safe: a crash in between
        // leaves an orphan object (harmless, reclaimable) rather than a dangling index entry.
        stateStore.save(NamespaceFileMetadata.of(tenant, nsFile).toBuilder().deleted(true).build());
        backend.delete(tenant, nsFile);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public NamespaceFile get(Path path) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);
        Optional<NamespaceFileMetadata> metadata = findByPath(normalizedPath, true);

        if (metadata.map(NamespaceFileMetadata::isDeleted).orElse(false)) {
            // A path that has never held a file still resolves, which is what callers building the URI of a
            // file still to be written rely on. A deleted one must not: its revisions are backed by objects
            // that are still in storage, so resolving to one hands back content the file no longer has.
            throw fileNotFound(normalizedPath, null);
        }

        int revision = metadata.map(NamespaceFileMetadata::getRevision).orElse(1);

        return NamespaceFile.of(namespace, normalizedPath, revision);
    }

    public Path relativize(final URI uri) {
        return NamespaceFile.of(namespace)
            .storagePath()
            .relativize(Path.of(uri.getPath()));
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFile> findAllFilesMatching(final Predicate<Path> predicate) throws IOException {
        return all().stream().filter(it -> predicate.test(it.filePath())).toList();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public InputStream getFileContent(Path path, @Nullable Integer revision) throws IOException {
        NamespaceFileMetadata metadata = liveFileMetadata(path, revision);
        return backend.get(tenant, resolveExistingRevision(NamespaceFile.normalize(path), metadata.getRevision()));
    }

    private NamespaceFileMetadata liveFileMetadata(Path path, @Nullable Integer revision) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);

        if (revision != null && revision <= deletedFloor(normalizedPath)) {
            throw fileNotFound(normalizedPath, revision);
        }

        // Throw if file not found OR if it's deleted
        NamespaceFileMetadata namespaceFileMetadata = findByPath(normalizedPath, revision).orElseThrow(() -> fileNotFound(normalizedPath, revision));

        if (namespaceFileMetadata.isDirectory()) {
            throw new FileNotFoundException(
                "'%s' is a directory in namespace '%s', it has no content to read.".formatted(normalizedPath, namespace)
            );
        }

        return namespaceFileMetadata;
    }

    @Override
    public InputStream getFileContent(NamespaceFile file) throws IOException {
        if (!namespace.equals(file.namespace())) {
            throw new IllegalArgumentException(
                "Cannot read '%s' of namespace '%s' through namespace '%s'.".formatted(file.path(), file.namespace(), namespace)
            );
        }
        return backend.get(tenant, file);
    }

    @Override
    public NamespaceFile getFileFromStorageUri(URI storageUri) throws IOException {
        if (!StorageContext.isInNamespaceFiles(namespace, storageUri)) {
            throw new IllegalArgumentException(
                "Cannot read '%s' through namespace '%s': it is not one of its namespace files.".formatted(storageUri, namespace)
            );
        }
        String prefix = StorageContext.canonicalPath(StorageContext.namespaceFilePrefix(namespace));
        Path file = Path.of(StorageContext.canonicalPath(storageUri.getPath()).substring(prefix.length() + 1));

        Matcher suffix = STORAGE_REVISION_SUFFIX.matcher(file.toString());
        if (suffix.matches() && Integer.parseInt(suffix.group(2)) > 1) {
            try {
                return liveFile(Path.of(suffix.group(1)), Integer.parseInt(suffix.group(2)));
            } catch (FileNotFoundException revisionNotFound) {
                // the name of a file can itself end like a revision, its first revision is then stored without any suffix
                try {
                    return liveFile(file, 1);
                } catch (FileNotFoundException e) {
                    throw revisionNotFound;
                }
            }
        }
        return liveFile(file, 1);
    }

    private NamespaceFile liveFile(Path path, int revision) throws IOException {
        liveFileMetadata(path, revision);
        return NamespaceFile.of(namespace, NamespaceFile.normalize(path), revision);
    }

    /**
     * Returns the highest revision of the given path that has been deleted, or {@code 0} when none has.
     *
     * @see NamespaceFileMetadata#deletedFloor(Collection)
     */
    private int deletedFloor(Path normalizedPath) {
        return NamespaceFileMetadata.deletedFloor(
            stateStore.findAllVersionsByPaths(tenant, namespace, List.of(normalizedPath.toString()))
        );
    }

    /**
     * Resolves the given revision of a namespace file to one with content, falling back to the most
     * recent lower revision whose object still exists when the metadata index and the storage have
     * drifted. This keeps reads resilient to an index entry pointing at a revision whose object was
     * removed out-of-band (e.g. an object deleted/replaced directly, or a migration that left the
     * index ahead of storage), serving the latest available revision instead of failing with a 404.
     * The fallback never goes down to a revision held before the most recent deletion of the file.
     *
     * @throws FileNotFoundException if no revision above the most recent deletion has a backing object in storage.
     */
    private NamespaceFile resolveExistingRevision(Path normalizedPath, int revision) throws IOException {
        NamespaceFile requested = NamespaceFile.of(namespace, normalizedPath, revision);
        if (backend.exists(tenant, requested)) {
            return requested;
        }

        int deletedFloor = deletedFloor(normalizedPath);
        for (int candidate = revision - 1; candidate > deletedFloor; candidate--) {
            NamespaceFile file = NamespaceFile.of(namespace, normalizedPath, candidate);
            if (backend.exists(tenant, file)) {
                logger.warn(
                    "Namespace file '{}' revision {} is missing from storage in namespace '{}' (metadata/storage drift); serving the latest available revision {} instead.",
                    normalizedPath, revision, namespace, candidate
                );
                return file;
            }
        }
        throw fileNotFound(normalizedPath, revision);
    }

    /**
     * Normalizes the path of a file or directory about to be created.
     *
     * @throws IllegalArgumentException if the path contains a colon, which {@code LocalStorage} strips, so the object written would be another file's.
     */
    private Path normalizeNewPath(Path path) {
        Path normalizedPath = NamespaceFile.normalize(path);
        if (normalizedPath.toString().contains(":")) {
            throw new IllegalArgumentException(
                "Cannot create '%s' in namespace '%s': a namespace file path must not contain ':'.".formatted(normalizedPath, namespace)
            );
        }
        return normalizedPath;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public FileAttributes getFileMetadata(Path path) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);

        return findByPath(normalizedPath).map(NamespaceFileAttributes::new).orElseThrow(() -> fileNotFound(normalizedPath, null));
    }

    private FileNotFoundException fileNotFound(Path path, @Nullable Integer revision) {
        return new FileNotFoundException(
            Optional.ofNullable(revision).map(v -> "Revision " + v + " of file").orElse("File") + " '" + path + "' was not found in namespace '" + namespace + "'."
        );
    }

    private Optional<NamespaceFileMetadata> findByPath(Path path, boolean allowDeleted, @Nullable Integer revision) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);

        return stateStore.findByPath(tenant, namespace, normalizedPath.toString(), revision, allowDeleted);
    }

    private Optional<NamespaceFileMetadata> findByPath(Path path, boolean allowDeleted) throws IOException {
        return findByPath(path, allowDeleted, null);
    }

    private Optional<NamespaceFileMetadata> findByPath(Path path, @Nullable Integer revision) throws IOException {
        return findByPath(path, false, revision);
    }

    private Optional<NamespaceFileMetadata> findByPath(Path path) throws IOException {
        return findByPath(path, null);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public boolean exists(Path path) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);
        return findByPath(normalizedPath).isPresent();
    }

    @Override
    public void ensureCanPutFile(Path path) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);

        ensureNoFileInHierarchy(normalizedPath);
        // Deleted entries are left out of the lookup, so nothing gets purged here.
        discardConflictingEntry(findByPath(normalizedPath), false, normalizedPath);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFile> putFile(final Path path, final InputStream content, final Conflicts onAlreadyExist) throws IOException, URISyntaxException {
        ensureValidNamespace();
        final Path normalizedPath = normalizeNewPath(path);

        ensureNoFileInHierarchy(normalizedPath);

        Optional<NamespaceFileMetadata> inRepository = discardConflictingEntry(findByPath(normalizedPath, true), false, normalizedPath);
        int currentRevision = inRepository.map(NamespaceFileMetadata::getRevision).orElse(0);
        NamespaceFile namespaceFile = NamespaceFile.of(namespace, normalizedPath, currentRevision + 1);

        List<NamespaceFile> createdFiles = new ArrayList<>();
        if (inRepository.isEmpty()) {
            long size = backend.put(tenant, namespaceFile, content);

            createdFiles.addAll(mkDirs(normalizedPath.toString()));

            stateStore.save(
                NamespaceFileMetadata.builder()
                    .tenantId(tenant)
                    .namespace(namespace)
                    .path(normalizedPath.toString())
                    .size(size)
                    .build()
            );

            logger.debug(
                String.format(
                    "File '%s' added to namespace '%s'.",
                    normalizedPath,
                    namespace
                )
            );

            createdFiles.add(namespaceFile);
        } else if (onAlreadyExist == Conflicts.OVERWRITE || inRepository.get().isDeleted()) {
            long size = backend.put(tenant, namespaceFile, content);

            createdFiles.addAll(mkDirs(normalizedPath.toString()));

            stateStore.save(
                inRepository.get().toBuilder().size(size).deleted(false).build()
            );

            if (inRepository.get().isDeleted()) {
                logger.debug("File '{}' added to namespace '{}'.", normalizedPath, namespace);
            } else {
                logger.debug("File '{}' overwritten into namespace '{}'.", normalizedPath, namespace);
            }

            createdFiles.add(namespaceFile);
        } else {
            // At this point, the file exists and we have to decide what to do based on the conflict strategy
            switch (onAlreadyExist) {
                case ERROR -> throw new IOException(
                    String.format(
                        "File '%s' already exists in namespace '%s' and conflict is set to %s",
                        normalizedPath,
                        namespace,
                        Conflicts.ERROR
                    )
                );
                case SKIP -> logger.debug("File '{}' already exists in namespace '{}' and conflict is set to {}. Skipping.", normalizedPath, namespace, Conflicts.SKIP);
            }
        }

        return createdFiles;
    }

    /**
     * Discards an entry returned by a path lookup when it is not of the expected kind.
     * <p>
     * A path is either a file or a directory, never both, but path lookups match {@code <path>} and
     * {@code <path>/} alike, so a directory entry can be returned while writing a file and the other
     * way around. Taking it at face value corrupts the path: writing a file over a directory entry
     * derives the new revision from that entry and then stores it as a directory pinned to revision 1,
     * so the content lands one revision ahead of the indexed one and can never be read back.
     * <p>
     * A live entry of the other kind is a genuine conflict and is rejected. A deleted one no longer
     * owns the path, so it is purged and the write starts from a clean slate.
     *
     * @return the entry when it is of the expected kind, otherwise {@link Optional#empty()}.
     * @throws ConflictException if a live entry of the other kind holds the path.
     */
    private Optional<NamespaceFileMetadata> discardConflictingEntry(Optional<NamespaceFileMetadata> found, boolean expectDirectory, Path path) throws IOException {
        Optional<NamespaceFileMetadata> conflicting = found.filter(metadata -> metadata.isDirectory() != expectDirectory);
        if (conflicting.isEmpty()) {
            return found;
        }

        NamespaceFileMetadata metadata = conflicting.get();
        if (!metadata.isDeleted()) {
            throw new ConflictException(
                String.format(
                    "Cannot create %s '%s' in namespace '%s': a %s already exists at this path.",
                    expectDirectory ? "directory" : "file",
                    path,
                    namespace,
                    metadata.isDirectory() ? "directory" : "file"
                )
            );
        }

        logger.debug(
            "Purging deleted {} '{}' of namespace '{}', its path is being reused by a {}.",
            metadata.isDirectory() ? "directory" : "file",
            metadata.getPath(),
            namespace,
            expectDirectory ? "directory" : "file"
        );
        this.purge(NamespaceFile.fromMetadata(metadata));

        return Optional.empty();
    }

    /**
     * Rejects a write whose path runs through an existing file.
     * <p>
     * A file can never hold children, and the ancestor directories are created implicitly by the write, so
     * such a path is only caught by the storage layer, which fails with a raw filesystem error surfacing as
     * a 500 that exposes the absolute storage path.
     *
     * @throws ConflictException if any ancestor of the given path is an existing file.
     */
    /**
     * Only writes are checked, so that the files already stored under an invalid namespace stay readable.
     */
    private void ensureValidNamespace() {
        if (!VALID_NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException(
                "Cannot write namespace files to '%s': it is not a valid namespace id. If it comes from an expression, check that the expression is fully rendered.".formatted(namespace)
            );
        }
    }

    private void ensureNoFileInHierarchy(Path path) throws IOException {
        List<String> ancestors = new ArrayList<>();
        String parentPath = NamespaceFileMetadata.parentPath(path.toString());
        while (parentPath != null && !parentPath.equals("/")) {
            // Directories are stored with a trailing slash, so looking the ancestors up without one only
            // matches files.
            ancestors.add(NamespaceFileMetadata.path(parentPath, false));
            parentPath = NamespaceFileMetadata.parentPath(parentPath);
        }

        if (ancestors.isEmpty()) {
            return;
        }

        stateStore.findByPaths(tenant, namespace, ancestors, false).stream()
            .filter(Predicate.not(NamespaceFileMetadata::isDirectory))
            .findFirst()
            .ifPresent(file ->
            {
                throw new ConflictException(
                    "Cannot create '%s' in namespace '%s': '%s' is a file, not a directory.".formatted(path, namespace, file.getPath())
                );
            });
    }

    /**
     * Make all parent directories for a given path.
     */
    private List<NamespaceFile> mkDirs(String path) throws IOException {
        List<NamespaceFile> createdDirs = new ArrayList<>();
        Optional<Path> maybeParentPath = Optional.empty();
        while (
            (maybeParentPath = Optional.ofNullable(NamespaceFileMetadata.parentPath(maybeParentPath.map(Path::toString).orElse(path))).map(Path::of)).isPresent()
                && !this.exists(maybeParentPath.get())
        ) {
            this.createSingleDirectory(maybeParentPath.get());
            createdDirs.add(NamespaceFile.of(namespace, maybeParentPath.get().toString().endsWith("/") ? maybeParentPath.get().toString() : maybeParentPath.get() + "/", 1));
        }

        return createdDirs;
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public NamespaceFile createDirectory(Path path) throws IOException {
        ensureValidNamespace();
        final Path normalizedPath = normalizeNewPath(path);

        ensureNoFileInHierarchy(normalizedPath);
        mkDirs(normalizedPath.toString());

        return createSingleDirectory(normalizedPath);
    }

    private NamespaceFile createSingleDirectory(Path normalizedPath) throws IOException {
        discardConflictingEntry(findByPath(normalizedPath, true), true, normalizedPath);

        NamespaceFileMetadata nsFileMetadata = stateStore.save(
            NamespaceFileMetadata.builder()
                .tenantId(tenant)
                .namespace(namespace)
                .path(normalizedPath.toString().endsWith("/") ? normalizedPath.toString() : normalizedPath + "/")
                .size(0L)
                .build()
        );
        backend.createDirectory(tenant, NamespaceFile.of(namespace, normalizedPath, 1));

        return NamespaceFile.fromMetadata(nsFileMetadata);
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public List<NamespaceFile> delete(Path path) throws IOException {
        final Path normalizedPath = NamespaceFile.normalize(path);

        List<NamespaceFileMetadata> matchingFiles = stateStore.findByPaths(
            tenant, namespace,
            List.of(normalizedPath.toString(), normalizedPath + "/"),
            false
        );
        Optional<NamespaceFileMetadata> maybeNamespaceFileMetadata = matchingFiles.stream().findFirst();

        List<NamespaceFileMetadata> toDelete = new ArrayList<>();
        toDelete.addAll(this.children(normalizedPath.toString(), true).stream().map(NamespaceFileMetadata::toDeleted).toList());
        maybeNamespaceFileMetadata.map(NamespaceFileMetadata::toDeleted).ifPresent(toDelete::add);

        toDelete.forEach(stateStore::save);

        return toDelete.stream().map(NamespaceFile::fromMetadata).toList();
    }
}
