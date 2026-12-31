package io.kestra.webserver.controllers.api;

import java.io.*;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.apache.commons.lang3.tuple.Pair;

import io.kestra.core.exceptions.ConflictException;
import io.kestra.core.exceptions.FlowProcessingException;
import io.kestra.core.models.flows.GenericFlow;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.namespace.NamespaceFileService;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.security.ProtectedZipInputStream;
import io.kestra.core.security.SecurityConfiguration;
import io.kestra.core.services.FlowService;
import io.kestra.core.storages.*;
import io.kestra.core.tenant.TenantService;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.*;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.server.types.files.StreamedFile;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

import static io.kestra.core.utils.Rethrow.throwConsumer;

@Slf4j
@Controller("/api/v1/{tenant}/namespaces")
public class NamespaceFileController {
    public static final String FLOWS_FOLDER = "_flows";

    // Maximum length of a single file-name component on common filesystems (e.g. 255 bytes on ext4).
    private static final int MAX_FILE_NAME_LENGTH = 255;
    private static final int MAX_REPORTED_INVALID_ENTRIES = 10;

    @Inject
    private TenantService tenantService;
    @Inject
    private FlowService flowService;
    @Inject
    private NamespaceFactory namespaceFactory;
    @Inject
    private NamespaceFileService namespaceFileService;
    @Inject
    private SecurityConfiguration securityConfiguration;

    private final List<Pattern> forbiddenPathPatterns = List.of(
        Pattern.compile("/" + FLOWS_FOLDER + "(/.*)?$")
    );

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files/search")
    @Operation(tags = { "Files" }, summary = "Find files which path contain the given string in their URI")
    public List<String> searchNamespaceFiles(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The string the file path should contain") @QueryValue String q) throws IOException {
        return namespaceFactory.of(tenantService.resolveTenant(), namespace).all(q).stream().map(namespaceFile -> namespaceFile.filePath().toString()).toList();
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files", produces = MediaType.APPLICATION_OCTET_STREAM)
    @Operation(tags = { "Files" }, summary = "Get namespace file content")
    public HttpResponse<StreamedFile> getFileContent(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @QueryValue String path,
        @Nullable @Parameter(description = "The revision, if not provided, the latest revision will be returned") @QueryValue Integer revision) throws IOException, URISyntaxException {
        URI encodedPath = null;
        if (path != null) {
            encodedPath = toFileUri(path);
        }
        forbiddenPathsGuard(encodedPath);

        Path filePath = Optional.ofNullable(encodedPath).map(URI::getPath).map(Path::of).orElseThrow();
        InputStream fileContent = namespaceFactory.of(tenantService.resolveTenant(), namespace)
            .getFileContent(filePath, revision);
        return HttpResponse.ok(new StreamedFile(fileContent, MediaType.APPLICATION_OCTET_STREAM_TYPE)).header(HttpHeaders.CACHE_CONTROL, "no-cache");
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files/stats")
    @Operation(tags = { "Files" }, summary = "Get namespace file stats such as size, creation & modification dates and type")
    public FileAttributes getFileMetadatas(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @Nullable @QueryValue String path) throws IOException, URISyntaxException {
        URI encodedPath = null;
        if (path != null) {
            encodedPath = toFileUri(path);
        }
        forbiddenPathsGuard(encodedPath);

        // if stats is performed upon namespace root, and it doesn't exist yet, we create it
        Namespace namespaceStorage = namespaceFactory.of(tenantService.resolveTenant(), namespace);
        Path rootPath = Path.of("/");
        if (path == null || path.isEmpty()) {
            if (!namespaceStorage.exists(rootPath)) {
                namespaceStorage.createDirectory(rootPath);
            }
            return namespaceStorage.getFileMetadata(rootPath);
        }

        return namespaceStorage.getFileMetadata(Path.of(encodedPath.getPath()));
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files/revisions")
    @Operation(tags = { "Files" }, summary = "Get namespace file revisions")
    public List<NamespaceFileRevision> getFileRevisions(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @Nullable @QueryValue String path) throws IOException, URISyntaxException {
        URI encodedPath = null;
        if (path != null) {
            encodedPath = toFileUri(path);
        }
        forbiddenPathsGuard(encodedPath);

        encodedPath = Optional.ofNullable(encodedPath).orElse(URI.create("/"));

        ArrayListTotal<NamespaceFileMetadata> namespaceFileMetadata = namespaceFileService.findRevisions(tenantService.resolveTenant(), namespace, encodedPath.getPath());

        if (
            namespaceFileMetadata.stream()
                .filter(NamespaceFileMetadata::isLast)
                .map(NamespaceFileMetadata::isDeleted).findFirst()
                .orElse(true)
        ) {
            throw new FileNotFoundException("File not found: " + encodedPath.getPath());
        }

        int deletedFloor = NamespaceFileMetadata.deletedFloor(namespaceFileMetadata);

        return namespaceFileMetadata.stream()
            .filter(metadata -> metadata.getRevision() > deletedFloor)
            .map(metadata -> new NamespaceFileRevision(metadata.getRevision()))
            .toList();
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files/directory")
    @Operation(tags = { "Files" }, summary = "List directory content")
    public List<FileAttributes> listNamespaceDirectoryFiles(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @Nullable @QueryValue String path) throws IOException, URISyntaxException {
        URI encodedPath = null;
        if (path != null) {
            encodedPath = toFileUri(path);
        }
        forbiddenPathsGuard(encodedPath);

        Namespace namespaceStorage = namespaceFactory.of(tenantService.resolveTenant(), namespace);
        Path dirPath = Path.of(Optional.ofNullable(encodedPath).map(URI::getPath).orElse("/"));

        if (dirPath.toString().equals("/") && !namespaceStorage.exists(dirPath)) {
            namespaceStorage.createDirectory(dirPath);
        } else if (!namespaceStorage.exists(dirPath)) {
            throw new FileNotFoundException("Directory not found: " + dirPath);
        }

        return namespaceStorage.children(dirPath.toString(), false).stream()
            .map(namespaceFileMetadata -> (FileAttributes) new NamespaceFileAttributes(namespaceFileMetadata))
            .toList();
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "{namespace}/files/directory")
    @Operation(tags = { "Files" }, summary = "Create a directory")
    public void createNamespaceDirectory(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @Nullable @QueryValue String path) throws IOException, URISyntaxException {
        URI encodedPath = null;
        if (path != null) {
            encodedPath = toFileUri(path);
        }
        forbiddenPathsGuard(encodedPath);

        Namespace namespaceStorage = namespaceFactory.of(tenantService.resolveTenant(), namespace);
        namespaceStorage.createDirectory(Optional.ofNullable(encodedPath).map(URI::getPath).map(Path::of).orElse(Path.of("/")));
    }

    @ExecuteOn(TaskExecutors.IO)
    @Post(uri = "{namespace}/files", consumes = MediaType.MULTIPART_FORM_DATA)
    @Operation(tags = { "Files" }, summary = "Create a file")
    public void createNamespaceFile(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri") @QueryValue String path,
        @Parameter(description = "The file to upload") @Part CompletedFileUpload fileContent) throws Exception {
        innerCreateNamespaceFile(namespace, path, fileContent);
    }

    protected List<NamespaceFile> innerCreateNamespaceFile(String namespace, String path, CompletedFileUpload fileContent) throws Exception {
        String tenantId = tenantService.resolveTenant();
        if (fileContent.getFilename().toLowerCase().endsWith(".zip")) {
            // The upload can only be read once, so it is spooled to disk: the dry run rejects the whole
            // archive when any entry is invalid, and only then is it read again and written.
            Path archive = Files.createTempFile("namespace-files-", ".zip");
            try (InputStream upload = fileContent.getInputStream()) {
                Files.copy(upload, archive, StandardCopyOption.REPLACE_EXISTING);
                importArchive(tenantId, namespace, archive, true);
                return importArchive(tenantId, namespace, archive, false);
            } finally {
                Files.deleteIfExists(archive);
            }
        }

        try (BufferedInputStream inputStream = new BufferedInputStream(fileContent.getInputStream()) {
            // Done to bypass the wrong available() output of the CompletedFileUpload InputStream
            @Override
            public synchronized int available() {
                return (int) fileContent.getSize();
            }
        }) {
            return putNamespaceFile(tenantId, namespace, toFileUri(path), inputStream, false);
        }
    }

    private List<NamespaceFile> importArchive(String tenantId, String namespace, Path archive, boolean dryRun) throws Exception {
        List<NamespaceFile> createdFiles = new ArrayList<>();
        List<String> invalidEntries = new ArrayList<>();
        boolean onlyConflicts = true;
        Set<Path> archivedFiles = new HashSet<>();
        Set<Path> archivedDirectories = new HashSet<>();
        try (ZipInputStream zip = ProtectedZipInputStream.of(new BufferedInputStream(Files.newInputStream(archive)), securityConfiguration.zipBombProtection())) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }

                try (BufferedInputStream inputStream = new BufferedInputStream(new ByteArrayInputStream(zip.readAllBytes()))) {
                    if (dryRun) {
                        Path entryPath = NamespaceFile.normalize(Path.of("/" + entry.getName()));
                        if (archivedDirectories.contains(entryPath)) {
                            throw new ConflictException("Another entry of the archive puts a directory at '%s'.".formatted(entryPath));
                        }
                        for (Path parent = entryPath.getParent(); parent != null; parent = parent.getParent()) {
                            if (archivedFiles.contains(parent)) {
                                throw new ConflictException("Another entry of the archive puts a file at '%s', not a directory.".formatted(parent));
                            }
                            archivedDirectories.add(parent);
                        }
                        archivedFiles.add(entryPath);
                    }
                    createdFiles.addAll(putNamespaceFile(tenantId, namespace, toFileUri("/" + entry.getName()), inputStream, dryRun));
                } catch (IllegalArgumentException | ConstraintViolationException | ConflictException | FlowProcessingException e) {
                    if (!dryRun || e instanceof ProtectedZipInputStream.ZipBombDetectedException) {
                        throw e;
                    }
                    onlyConflicts &= e instanceof ConflictException;
                    Throwable reason = e instanceof FlowProcessingException && e.getCause() != null ? e.getCause() : e;
                    invalidEntries.add("'%s' (%s)".formatted(entry.getName(), reason.getMessage().strip().replaceAll("\\s*\\R\\s*", "; ")));
                }
            }
        }

        if (!invalidEntries.isEmpty()) {
            String message = "The archive was not imported because %s invalid: %s%s.".formatted(
                invalidEntries.size() == 1 ? "1 entry is" : "%d entries are".formatted(invalidEntries.size()),
                invalidEntries.stream().limit(MAX_REPORTED_INVALID_ENTRIES).collect(Collectors.joining("; ")),
                invalidEntries.size() > MAX_REPORTED_INVALID_ENTRIES ? "; and %d more".formatted(invalidEntries.size() - MAX_REPORTED_INVALID_ENTRIES) : ""
            );
            throw onlyConflicts ? new ConflictException(message) : new IllegalArgumentException(message);
        }
        return createdFiles;
    }

    private List<NamespaceFile> putNamespaceFile(String tenantId, String namespace, URI path, BufferedInputStream inputStream, boolean dryRun) throws Exception {
        String filePath = path.getPath();
        if (filePath.matches("/" + FLOWS_FOLDER + "/.*")) {
            if (filePath.split("/").length != 3) {
                throw new IllegalArgumentException("Invalid flow file path: " + filePath);
            }

            String flowSource = new String(inputStream.readAllBytes());
            flowSource = flowSource.replaceFirst("(?m)^namespace: .*$", "namespace: " + Matcher.quoteReplacement(namespace));
            String flowNamespace = GenericFlow.fromYaml(tenantId, flowSource).getNamespace();
            if (!namespace.equals(flowNamespace)) {
                throw new IllegalArgumentException(
                    "The flow namespace '%s' does not match the namespace '%s' it is uploaded to.".formatted(flowNamespace, namespace)
                );
            }
            this.importFlow(tenantId, flowSource, dryRun);
            return Collections.emptyList();
        }
        forbiddenPathsGuard(path);
        Path normalizedPath = NamespaceFile.normalize(Path.of(filePath));

        // Reject over-long names before writing: otherwise the filesystem raises ENAMETOOLONG, which
        // surfaces as a 500 leaking the absolute internal-storage path. The limit is per path component
        // (255 bytes on common filesystems), so we check each segment rather than the whole path — a
        // valid multi-component path must not be rejected. Return a clean 4xx instead.
        for (Path component : normalizedPath) {
            if (component.toString().length() > MAX_FILE_NAME_LENGTH) {
                throw new IllegalArgumentException("A file or folder name exceeds the maximum length of " + MAX_FILE_NAME_LENGTH + " characters.");
            }
        }

        Namespace namespaceStorage = namespaceFactory.of(tenantId, namespace);
        if (dryRun) {
            namespaceStorage.ensureCanPutFile(normalizedPath);
            return Collections.emptyList();
        }
        return namespaceStorage.putFile(normalizedPath, inputStream);
    }

    protected void importFlow(String tenantId, String source, boolean dryRun) throws FlowProcessingException {
        flowService.importFlow(tenantId, source, dryRun);
    }

    @ExecuteOn(TaskExecutors.IO)
    @Get(uri = "{namespace}/files/export", produces = MediaType.APPLICATION_OCTET_STREAM)
    @Operation(tags = { "Files" }, summary = "Export namespace files as a ZIP")
    public HttpResponse<StreamedFile> exportNamespaceFiles(
        @Parameter(description = "The namespace id") @PathVariable String namespace) throws IOException {
        try (
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream archive = new ZipOutputStream(bos)
        ) {

            String tenantId = tenantService.resolveTenant();

            Namespace namespaceStorage = namespaceFactory.of(tenantId, namespace);
            List<NamespaceFileMetadata> allNsFiles = namespaceStorage.children("/", true);
            allNsFiles.stream()
                .filter(Predicate.not(NamespaceFileMetadata::isDirectory))
                .map(NamespaceFileMetadata::getPath)
                .forEach(throwConsumer(path ->
                {
                    try (InputStream inputStream = namespaceStorage.getFileContent(Path.of(path))) {
                        archive.putNextEntry(new ZipEntry(path.substring(1))); // remove leading slash
                        archive.write(inputStream.readAllBytes());
                        archive.closeEntry();
                    }
                }));

            archive.finish();

            byte[] zip = bos.toByteArray();
            StreamedFile streamedFile = new StreamedFile(new ByteArrayInputStream(zip), MediaType.APPLICATION_OCTET_STREAM_TYPE, System.currentTimeMillis(), zip.length)
                .attach(namespace + "_files.zip");
            return HttpResponse.ok(streamedFile).header(HttpHeaders.CACHE_CONTROL, "no-cache");
        }
    }

    @ExecuteOn(TaskExecutors.IO)
    @Put(uri = "{namespace}/files")
    @Operation(tags = { "Files" }, summary = "Move a file or directory")
    public void moveFileDirectory(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri to move from", schema = @Schema(type = "string", format = "uri")) @QueryValue String from,
        @Parameter(description = "The internal storage uri to move to", schema = @Schema(type = "string", format = "uri")) @QueryValue String to) throws Exception {
        innerMoveFileDirectory(namespace, from, to);
    }

    protected List<Pair<NamespaceFile, NamespaceFile>> innerMoveFileDirectory(String namespace, String from, String to) throws Exception {
        if (from.isBlank() || to.isBlank()) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "The 'from' and 'to' paths are both required.");
        }

        URI fromUri = toMoveUri(from);
        URI toUri = toMoveUri(to);
        ensureWritableNamespaceFile(fromUri);
        ensureWritableNamespaceFile(toUri);

        String tenantId = tenantService.resolveTenant();

        Namespace namespaceStorage = namespaceFactory.of(tenantId, namespace);
        return namespaceStorage.move(Path.of(fromUri.getPath()), Path.of(toUri.getPath()));
    }

    @ExecuteOn(TaskExecutors.IO)
    @Delete(uri = "{namespace}/files")
    @Operation(tags = { "Files" }, summary = "Delete a file or directory")
    public void deleteFileDirectory(
        @Parameter(description = "The namespace id") @PathVariable String namespace,
        @Parameter(description = "The internal storage uri of the file / directory to delete") @QueryValue String path) throws IOException, URISyntaxException {
        innerDeleteFileDirectory(namespace, path);
    }

    protected List<NamespaceFile> innerDeleteFileDirectory(String namespace, String path) throws URISyntaxException, IOException {
        URI encodedPath;
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        encodedPath = toFileUri(path);
        ensureWritableNamespaceFile(encodedPath);

        // Normalize so dot segments (e.g. "/./folder/file" from the terraform provider) resolve before the
        // zombie-parent walk below; otherwise the walk compares unnormalized parents and can climb to the root.
        String pathWithoutScheme = encodedPath.normalize().getPath();

        String tenantId = tenantService.resolveTenant();
        Namespace namespaceStorage = namespaceFactory.of(tenantId, namespace);

        // Without this, a retried delete would see the remaining sibling as the parent's only child and delete the parent.
        if (!namespaceStorage.exists(Path.of(pathWithoutScheme))) {
            return List.of();
        }

        String zombieAwarePathToDelete = pathWithoutScheme;
        String parentPathToCheck = NamespaceFileMetadata.parentPath(zombieAwarePathToDelete);
        while (
            parentPathToCheck != null && !parentPathToCheck.equals("/") && namespaceStorage.children(parentPathToCheck, false).size() == 1
        ) {
            zombieAwarePathToDelete = parentPathToCheck;
            parentPathToCheck = NamespaceFileMetadata.parentPath(parentPathToCheck);
        }

        return namespaceStorage.delete(Path.of(zombieAwarePathToDelete));
    }

    /**
     * Builds a URI from an already-decoded namespace file path.
     * Uses the multi-argument URI constructor so that only URI-illegal characters are percent-encoded
     * (e.g. space → %20) while legal characters such as '+' are preserved,
     * keeping "a b.txt" and "a+b.txt" as two distinct paths.
     */
    private static URI toFileUri(String path) throws URISyntaxException {
        return new URI(null, null, path, null);
    }

    /** Reads a move parameter as a URI and falls back to a raw path when it holds characters a URI cannot, such as a space. */
    private static URI toMoveUri(String value) {
        try {
            return new URI(value);
        } catch (URISyntaxException notAUri) {
            try {
                return toFileUri(value.startsWith("/") ? value : "/" + value);
            } catch (URISyntaxException e) {
                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The path '%s' is not a valid path.".formatted(value));
            }
        }
    }

    private void forbiddenPathsGuard(URI path) {
        if (path == null) {
            return;
        }

        if (path.getPath() == null) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The path '%s' is not a valid hierarchical path.".formatted(path));
        }

        String normalizedPath = NamespaceFile.normalize(Path.of(path.getPath())).toString();
        if (forbiddenPathPatterns.stream().anyMatch(pattern -> pattern.matcher(normalizedPath).matches())) {
            throw new IllegalArgumentException("Forbidden path: " + normalizedPath);
        }
    }

    private void ensureWritableNamespaceFile(URI path) {
        forbiddenPathsGuard(path);
    }
}
