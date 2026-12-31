package io.kestra.webserver.controllers.api;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.junit.annotations.LoadFlows;
import io.kestra.core.junit.assertions.Problems;
import io.kestra.core.repositories.FlowRepositoryInterface;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.storages.*;
import io.kestra.core.tenant.TenantService;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.reactor.http.client.ReactorHttpClient;
import jakarta.inject.Inject;
import lombok.AllArgsConstructor;
import lombok.Getter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
class NamespaceFileControllerTest {
    public static final String TENANT_ID = TenantService.MAIN_TENANT;

    @Inject
    @Client("/")
    ReactorHttpClient client;

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private FlowRepositoryInterface flowRepository;

    @Inject
    private NamespaceFactory namespaceFactory;

    @SuppressWarnings("unchecked")
    @Test
    void searchNamespaceFiles() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);

        namespaceStorage.putFile(Path.of("/file.txt"), new ByteArrayInputStream(new byte[0]));
        namespaceStorage.putFile(Path.of("/another_file.json"), new ByteArrayInputStream(new byte[0]));
        namespaceStorage.putFile(Path.of("/folder/file.txt"), new ByteArrayInputStream(new byte[0]));
        namespaceStorage.putFile(Path.of("/folder/some.yaml"), new ByteArrayInputStream(new byte[0]));
        namespaceStorage.putFile(Path.of("/folder/sub/script.py"), new ByteArrayInputStream(new byte[0]));

        String res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/search?q=file"));
        assertThat((Iterable<String>) JacksonMapper.toObject(res)).containsExactlyInAnyOrder("/file.txt", "/another_file.json", "/folder/file.txt");

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/search?q=file.txt"));
        assertThat((Iterable<String>) JacksonMapper.toObject(res)).containsExactlyInAnyOrder("/file.txt", "/folder/file.txt");

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/search?q=folder"));
        assertThat((Iterable<String>) JacksonMapper.toObject(res)).containsExactlyInAnyOrder("/folder/file.txt", "/folder/some.yaml", "/folder/sub/script.py");

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/search?q=.py"));
        assertThat((Iterable<String>) JacksonMapper.toObject(res)).containsExactlyInAnyOrder("/folder/sub/script.py");
    }

    @Test
    void getFileContent() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        String hw = "Hello World";
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream(hw.getBytes()));
        String res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt"));
        assertThat(res).isEqualTo(hw);
    }

    @Test
    void getFileContentWithRevision() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        String content1 = "Hello World";
        String content2 = "Hello World 2";
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream(content1.getBytes()));
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream(content2.getBytes()));

        String res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt&revision=1"));
        assertThat(res).isEqualTo(content1);

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt&revision=2"));
        assertThat(res).isEqualTo(content2);

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt"));
        assertThat(res).isEqualTo(content2);
    }

    @Test
    void shouldListOnlyTheRevisionsWrittenAfterADeletion() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World".getBytes()));
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World 2".getBytes()));

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt", null));
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World 3".getBytes()));

        // The listing must not advertise revisions the read endpoint refuses to serve
        List<NamespaceFileRevision> res = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/revisions?path=/test.txt"), Argument.of(List.class, NamespaceFileRevision.class));
        assertThat(res).containsExactly(new NamespaceFileRevision(3));
    }

    @Test
    void shouldNotReturnContentOfADeletedFileGivenARevision() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World".getBytes()));
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World 2".getBytes()));

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt", null));

        // Every revision the file ever held must read as gone, not just the one it was deleted at
        for (int revision : new int[] { 1, 2 }) {
            HttpClientResponseException e = assertThrows(
                HttpClientResponseException.class,
                () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt&revision=" + revision))
            );
            assertThat(e.getStatus().getCode()).as("revision %s", revision).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        }
    }

    @Test
    void getFileMetadatas() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        String hw = "Hello World";
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream(hw.getBytes()));
        FileAttributes res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/stats?path=/test.txt"), TestFileAttributes.class);
        assertThat(res.getFileName()).isEqualTo("test.txt");
        assertThat(res.getType()).isEqualTo(FileAttributes.FileType.File);
    }

    @Test
    void getRevisions() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World".getBytes()));

        List<NamespaceFileRevision> res = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/revisions?path=/test.txt"), Argument.of(List.class, NamespaceFileRevision.class));
        assertThat(res).containsExactlyInAnyOrder(new NamespaceFileRevision(1));

        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World 2".getBytes()));

        res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/revisions?path=/test.txt"), Argument.of(List.class, NamespaceFileRevision.class));
        assertThat(res).containsExactlyInAnyOrder(new NamespaceFileRevision(1), new NamespaceFileRevision(2));
    }

    @Test
    void getRevisionsWithoutLeadingSlash() throws IOException, URISyntaxException {
        // The UI's file explorer builds paths without a leading slash (e.g. "test.txt" for a root-level file),
        // while namespace file metadata is always stored with a normalized leading slash ("/test.txt").
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello World".getBytes()));

        List<NamespaceFileRevision> res = client.toBlocking()
            .retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/revisions?path=test.txt"), Argument.of(List.class, NamespaceFileRevision.class));
        assertThat(res).containsExactlyInAnyOrder(new NamespaceFileRevision(1));
    }

    @Test
    void namespaceRootGetFileMetadatasWithoutPreCreation() {
        String namespace = TestsUtils.randomNamespace();
        FileAttributes res = client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/stats"), TestFileAttributes.class);
        assertThat(res.getFileName()).isEqualTo("_files");
        assertThat(res.getType()).isEqualTo(FileAttributes.FileType.Directory);
    }

    @Test
    void listNamespaceDirectoryFiles() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        String hw = "Hello World";
        namespaceStorage.putFile(Path.of("/test/test.txt"), new ByteArrayInputStream(hw.getBytes()));
        namespaceStorage.putFile(Path.of("/test/test2.txt"), new ByteArrayInputStream(hw.getBytes()));

        List<FileAttributes> res = List.of(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory"), TestFileAttributes[].class));
        assertThat(res.stream().map(FileAttributes::getFileName).toList()).containsExactlyInAnyOrder("test");

        res = List.of(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/test"), TestFileAttributes[].class));
        assertThat(res.stream().map(FileAttributes::getFileName).toList()).containsExactlyInAnyOrder("test.txt", "test2.txt");
    }

    @Test
    void listNamespaceDirectoryFilesNotExisting() {
        String namespace = TestsUtils.randomNamespace();
        // Root directory will be automatically created
        assertThat(
            storageInterface.exists(
                TENANT_ID, namespace, toNamespacedStorageUri(namespace, null)
            )
        ).isFalse();
        List<FileAttributes> res = List.of(client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory"), TestFileAttributes[].class));
        assertThat(
            storageInterface.exists(
                TENANT_ID, namespace, toNamespacedStorageUri(namespace, null)
            )
        ).isTrue();
        assertThat(res.size()).isEqualTo(0);

        HttpClientResponseException notFoundException = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/not_existing_directory"), TestFileAttributes[].class)
        );
        assertThat(notFoundException.getMessage()).contains("Directory not found: /not_existing_directory");
    }

    @Test
    void createNamespaceDirectory() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/test", null));
        client.toBlocking().exchange(HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/_flows2", null));
        FileAttributes res = storageInterface.getAttributes(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/test")));
        assertThat(res.getFileName()).isEqualTo("test");
        assertThat(res.getType()).isEqualTo(FileAttributes.FileType.Directory);
        FileAttributes flows = storageInterface.getAttributes(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/_flows2")));
        assertThat(flows.getFileName()).isEqualTo("_flows2");
        assertThat(flows.getType()).isEqualTo(FileAttributes.FileType.Directory);
    }

    @Test
    void createNamespaceDirectoryException() {
        String namespace = TestsUtils.randomNamespace();
        assertThrows(
            HttpClientResponseException.class,
            () -> client
                .toBlocking()
                .exchange(
                    HttpRequest.POST(
                        "/api/v1/main/namespaces/" + namespace + "/files/directory?path=/_flows",
                        null
                    )
                )
        );
    }

    @Test
    void createNamespaceDirectoryWithOpaqueUriPathReturns422() {
        String namespace = TestsUtils.randomNamespace();
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client
                .toBlocking()
                .exchange(
                    HttpRequest.POST(
                        "/api/v1/main/namespaces/" + namespace + "/files/directory?path=a:b",
                        null
                    )
                )
        );

        assertThat(e.getStatus().getCode())
            .as("a non-hierarchical path is a validation error, not an unhandled 500")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void moveFileDirectoryWithOpaqueUriFromReturns422() {
        String namespace = TestsUtils.randomNamespace();
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client
                .toBlocking()
                .exchange(
                    HttpRequest.PUT(
                        "/api/v1/main/namespaces/" + namespace + "/files?from=a:b&to=/x.txt",
                        null
                    )
                )
        );

        assertThat(e.getStatus().getCode())
            .as("a non-hierarchical 'from' is a validation error, not an unhandled 500")
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void createGetFileContent() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "test.txt", "Hello".getBytes())
            .build();
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/test.txt", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        assertNamespaceGetFileContentContent(namespace, URI.create("/test.txt"), "Hello");
        MultipartBody flowBody = MultipartBody.builder()
            .addPart("fileContent", "_flowsFile", "Hello".getBytes())
            .build();
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/_flowsFile", flowBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        assertNamespaceGetFileContentContent(namespace, URI.create("/_flowsFile"), "Hello");
    }

    @Test
    void getFileContentOnDirectoryReturnsCleanNotFound() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/t.txt"), new ByteArrayInputStream("Hello".getBytes()));

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/"))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.NOT_FOUND.getCode());
        String responseBody = e.getResponse().getBody(String.class).orElse("");
        assertThat(responseBody).doesNotContain("_files");
        assertThat(responseBody).doesNotContain("Is a directory");
    }

    @Test
    void createFileUnderAnExistingFileReturnsCleanConflict() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/t.txt"), new ByteArrayInputStream("Hello".getBytes()));

        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "child.txt", "Hello".getBytes())
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/t.txt/child.txt", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        String responseBody = e.getResponse().getBody(String.class).orElse("");
        assertThat(responseBody).doesNotContain("_files");
        assertThat(responseBody).doesNotContain("Internal server error");
    }

    @Test
    void createFileWithTooLongNameReturnsCleanError() {
        String namespace = TestsUtils.randomNamespace();
        String longName = "x".repeat(300) + ".txt";
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "data", "Hello".getBytes())
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/" + longName, body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        // Clean 422 (not a 500), and the body must not leak the absolute internal-storage filesystem path
        // (previously the ENAMETOOLONG IOException surfaced the "..._files/..." absolute path in the body).
        assertThat(e.getStatus().getCode()).isEqualTo(422);
        String responseBody = e.getResponse().getBody(String.class).orElse("");
        assertThat(responseBody).contains("maximum length");
        assertThat(responseBody).doesNotContain("_files");
        assertThat(responseBody).doesNotContain("Internal server error");
    }

    @Test
    void createFileWithLongButValidComponentsSucceeds() throws IOException {
        // The limit is per path component: a multi-segment path whose total length exceeds 255 but whose
        // individual segments are each <= 255 must be accepted (it would succeed on the filesystem),
        // i.e. validation must not reject on the whole-path length.
        String namespace = TestsUtils.randomNamespace();
        String segment = "a".repeat(150);
        String path = "/" + segment + "/" + segment + ".txt";
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "data", "Hello".getBytes())
            .build();

        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=" + path, body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        assertNamespaceGetFileContentContent(namespace, URI.create(path), "Hello");
    }

    @Test
    void createGetFileContentFlowException() {
        String namespace = TestsUtils.randomNamespace();
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "_flows", "Hello".getBytes())
            .build();
        assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );
    }

    @Test
    @LoadFlows({ "flows/valids/task-flow.yaml" })
    void createGetFileContent_AddFlow() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        String flowSource = flowRepository.findByIdWithSource(TENANT_ID, "io.kestra.tests", "task-flow").get().getSource();
        File temp = File.createTempFile("task-flow", ".yml");
        Files.write(temp.toPath(), flowSource.getBytes());

        assertThat(flowRepository.findByIdWithSource(TENANT_ID, namespace, "task-flow").isEmpty()).isTrue();

        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "task-flow.yml", temp)
            .build();
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows/task-flow.yml", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        assertThat(flowRepository.findByIdWithSource(TENANT_ID, namespace, "task-flow").get().getSource()).isEqualTo(flowSource.replaceFirst("(?m)^namespace: .*$", "namespace: " + namespace));

        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/_flows/task-flow.yml")))).isFalse();
    }

    @Test
    void createGetFileContent_AddFlowWithNamespaceContainingReplacementCharacters() throws IOException {
        // Given
        String namespace = "io.kestra.$1";
        File temp = File.createTempFile("task-flow", ".yml");
        Files.writeString(temp.toPath(), "id: task-flow\nnamespace: io.kestra.tests\ntasks:\n  - id: hello\n    type: io.kestra.plugin.core.log.Log\n    message: hi\n");
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "task-flow.yml", temp)
            .build();

        // When
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows/task-flow.yml", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        // Then
        assertThat(flowRepository.findByIdWithSource(TENANT_ID, namespace, "task-flow").get().getSource()).contains("namespace: io.kestra.$1");
    }

    @Test
    void shouldRejectFlowUploadWhenParsedNamespaceDiffersFromTargetNamespace() throws IOException {
        // Given
        String namespace = TestsUtils.randomNamespace();
        String otherNamespace = TestsUtils.randomNamespace();
        File temp = File.createTempFile("task-flow", ".yml");
        Files.writeString(temp.toPath(), "id: task-flow\n\"namespace\": " + otherNamespace + "\ntasks:\n  - id: hello\n    type: io.kestra.plugin.core.log.Log\n    message: hi\n");
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "task-flow.yml", temp)
            .build();

        // When
        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows/task-flow.yml", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        // Then
        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(flowRepository.findByIdWithSource(TENANT_ID, otherNamespace, "task-flow")).isEmpty();
    }

    @Test
    @LoadFlows({ "flows/valids/task-flow.yaml" })
    void createGetFileContent_ExtractZip() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        String namespaceToExport = "io.kestra.tests";
        Namespace exportedStorage = namespaceFactory.of(TENANT_ID, namespaceToExport);

        exportedStorage.putFile(Path.of("/file.txt"), new ByteArrayInputStream("file".getBytes()));
        exportedStorage.putFile(Path.of("/another_file.txt"), new ByteArrayInputStream("another_file".getBytes()));
        exportedStorage.putFile(Path.of("/folder/file.txt"), new ByteArrayInputStream("folder_file".getBytes()));
        storageInterface.createDirectory(TENANT_ID, namespaceToExport, toNamespacedStorageUri(namespaceToExport, URI.create("/empty_folder")));

        byte[] zip = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/namespaces/" + namespaceToExport + "/files/export"),
            Argument.of(byte[].class)
        );

        try (ZipInputStream archive = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                assertThat(entry.getName()).doesNotStartWith("_flows/");
            }
        }

        File temp = File.createTempFile("files", ".zip");
        Files.write(temp.toPath(), zip);

        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "files.zip", temp)
            .build();
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        assertNamespaceGetFileContentContent(namespace, URI.create("/file.txt"), "file");
        assertNamespaceGetFileContentContent(namespace, URI.create("/another_file.txt"), "another_file");
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/folder")))).isTrue();
        assertNamespaceGetFileContentContent(namespace, URI.create("/folder/file.txt"), "folder_file");
        // Highlights the fact that we currently don't export / import empty folders (would require adding a method to storages to also retrieve folders)
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/empty_folder")))).isFalse();

        assertThat(flowRepository.findById(TENANT_ID, namespace, "task-flow").isEmpty()).isTrue();
    }

    @Test
    @LoadFlows({ "flows/valids/task-flow.yaml" })
    void shouldImportTheWholeArchiveWhenEveryEntryIsValid() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        String flowSource = flowRepository.findByIdWithSource(TENANT_ID, "io.kestra.tests", "task-flow").get().getSource();
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "files.zip", zip(List.of(Map.entry("a.txt", "A"), Map.entry("_flows/task-flow.yml", flowSource))))
            .build();

        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        assertNamespaceGetFileContentContent(namespace, URI.create("/a.txt"), "A");
        assertThat(flowRepository.findById(TENANT_ID, namespace, "task-flow")).isPresent();
    }

    @Test
    void shouldImportNothingFromTheArchiveWhenAnEntryIsInvalid() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        MultipartBody body = MultipartBody.builder()
            .addPart(
                "fileContent", "files.zip", zip(
                    List.of(
                        Map.entry("a.txt", "A"),
                        Map.entry("_flows/valid.yml", "id: valid\nnamespace: " + namespace + "\ntasks:\n  - id: t\n    type: io.kestra.plugin.core.log.Log\n    message: Hello\n"),
                        Map.entry("../escape.txt", "BAD"),
                        Map.entry("_flows/broken.yml", "id: [broken"),
                        Map.entry("_flows/unknown.yml", "id: unknown\nnamespace: " + namespace + "\ntasks:\n  - id: t\n    type: io.kestra.plugin.core.log.Nope\n"),
                        Map.entry("c.txt", "C")
                    )
                )
            )
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse(""))
            .contains("3 entries are invalid")
            .contains("'../escape.txt'")
            .contains("'_flows/broken.yml'")
            .contains("'_flows/unknown.yml' (")
            .contains("Invalid type: io.kestra.plugin.core.log.Nope")
            .doesNotContain("Exception")
            .doesNotContain("\\n");
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/a.txt")))).isFalse();
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/c.txt")))).isFalse();
        assertThat(flowRepository.findById(TENANT_ID, namespace, "valid")).isEmpty();
    }

    @Test
    void shouldImportNothingFromTheArchiveWhenAFlowUpdateIsInvalid() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        String flowSource = "id: updated\nnamespace: " + namespace + "\ntasks:\n  - id: t\n    type: io.kestra.plugin.core.log.Log\n";
        client.toBlocking().exchange(
            HttpRequest.POST(
                "/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", MultipartBody.builder()
                    .addPart("fileContent", "files.zip", zip(List.of(Map.entry("_flows/updated.yml", flowSource + "    message: Hello\n"))))
                    .build()
            ).contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "files.zip", zip(List.of(Map.entry("a.txt", "A"), Map.entry("_flows/updated.yml", flowSource))))
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse("")).contains("'_flows/updated.yml' (").contains("message: must not be null");
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/a.txt")))).isFalse();
        assertThat(flowRepository.findById(TENANT_ID, namespace, "updated").get().getRevision()).isEqualTo(1);
    }

    @Test
    void shouldImportNothingFromTheArchiveWhenAnEntryConflictsWithAnotherPath() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/data"), new ByteArrayInputStream("existing".getBytes()));
        namespaceStorage.createDirectory(Path.of("/folder"));
        MultipartBody body = MultipartBody.builder()
            .addPart(
                "fileContent", "files.zip", zip(
                    List.of(
                        Map.entry("a.txt", "A"),
                        Map.entry("data/x.txt", "X"),
                        Map.entry("folder", "F"),
                        Map.entry("b", "B"),
                        Map.entry("b/c.txt", "C"),
                        Map.entry("d/e.txt", "E"),
                        Map.entry("d", "D")
                    )
                )
            )
            .build();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/files.zip", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.CONFLICT.getCode());
        assertThat(e.getResponse().getBody(String.class).orElse(""))
            .contains("4 entries are invalid")
            .contains("'data/x.txt'")
            .contains("'folder'")
            .contains("'b/c.txt'")
            .contains("'d'");
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/a.txt")))).isFalse();
        assertThat(storageInterface.exists(TENANT_ID, namespace, toNamespacedStorageUri(namespace, URI.create("/b")))).isFalse();
    }

    private static byte[] zip(List<Map.Entry<String, String>> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream archive = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> entry : entries) {
                archive.putNextEntry(new ZipEntry(entry.getKey()));
                archive.write(entry.getValue().getBytes());
                archive.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private void assertNamespaceGetFileContentContent(String namespace, URI fileUri, String expectedContent) throws IOException {
        InputStream inputStream = storageInterface.get(TENANT_ID, namespace, toNamespacedStorageUri(namespace, fileUri));
        String content = new String(inputStream.readAllBytes());
        assertThat(content).isEqualTo(expectedContent);
    }

    @Test
    void shouldNotInjectContentDispositionParametersWhenNamespaceContainsAQuote() {
        HttpResponse<byte[]> response = client.toBlocking().exchange(
            HttpRequest.GET(URI.create("/api/v1/main/namespaces/foo%22bar/files/export")),
            byte[].class
        );

        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getHeaders().get("Content-Disposition"))
            .isEqualTo("attachment; filename=\"foobar_files.zip\"; filename*=utf-8''foo%22bar_files.zip");
        assertThat(response.getHeaders().get("Cache-Control")).isEqualTo("no-cache");
    }

    @Test
    void moveFileDirectory() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.createDirectory(Path.of("/test"));
        client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/test&to=/foo", null));
        FileAttributes res = namespaceStorage.getFileMetadata(Path.of("/foo"));
        assertThat(res.getFileName()).isEqualTo("foo");
        assertThat(res.getType()).isEqualTo(FileAttributes.FileType.Directory);
    }

    @Test
    void shouldMoveFileWhenRawPathContainsSpaces() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/Bart Pre-Approval/coc bongo.txt"), new ByteArrayInputStream("Hello".getBytes()));
        namespaceStorage.createDirectory(Path.of("/Permis"));

        client.toBlocking().exchange(
            HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=Bart+Pre-Approval%2Fcoc+bongo.txt&to=Permis%2Fcoc+bongo.txt", null)
        );

        assertThat(namespaceStorage.exists(Path.of("/Permis/coc bongo.txt"))).isTrue();
        assertThat(namespaceStorage.exists(Path.of("/Bart Pre-Approval/coc bongo.txt"))).isFalse();
    }

    @Test
    void shouldReturn400WhenMovePathIsEmpty() {
        String namespace = TestsUtils.randomNamespace();

        for (String query : List.of("from=&to=/x.txt", "from=/x.txt&to=")) {
            HttpClientResponseException e = assertThrows(
                HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?" + query, null))
            );

            assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        }
    }

    @Test
    void shouldReturn422WhenRawMovePathIsNotAValidPath() {
        String namespace = TestsUtils.randomNamespace();

        HttpClientResponseException e = assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=//a+b&to=/x.txt", null))
        );

        assertThat(e.getStatus().getCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode());
    }

    @Test
    void shouldMoveFileWhenUriEncodedPathContainsSpaces() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/Bart Pre-Approval/coc bongo.txt"), new ByteArrayInputStream("Hello".getBytes()));
        namespaceStorage.createDirectory(Path.of("/Permis"));

        client.toBlocking().exchange(
            HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=Bart%2520Pre-Approval%2Fcoc%2520bongo.txt&to=Permis%2Fcoc%2520bongo%2520v2.txt", null)
        );

        assertThat(namespaceStorage.exists(Path.of("/Permis/coc bongo v2.txt"))).isTrue();
        assertThat(namespaceStorage.exists(Path.of("/Bart Pre-Approval/coc bongo.txt"))).isFalse();
    }

    @Test
    void deleteFileDirectory() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/folder/file.txt"), new ByteArrayInputStream("Hello".getBytes()));
        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/folder/file.txt", null));
        assertThat(namespaceStorage.exists(Path.of("/folder/file.txt"))).isFalse();
        // Zombie folders are deleted, but not the root folder
        assertThat(namespaceStorage.exists(Path.of("/folder"))).isFalse();
        assertThat(namespaceStorage.exists(null)).isTrue();

        namespaceStorage.putFile(Path.of("/folderWithMultipleFiles/file1.txt"), new ByteArrayInputStream("Hello".getBytes()));
        namespaceStorage.putFile(Path.of("/folderWithMultipleFiles/file2.txt"), new ByteArrayInputStream("Hello".getBytes()));
        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/folderWithMultipleFiles/file1.txt", null));
        assertThat(namespaceStorage.exists(Path.of("/folderWithMultipleFiles/file1.txt"))).isFalse();
        assertThat(namespaceStorage.exists(Path.of("/folderWithMultipleFiles/file2.txt"))).isTrue();
        assertThat(namespaceStorage.exists(Path.of("/folderWithMultipleFiles"))).isTrue();
        assertThat(namespaceStorage.exists(Path.of("/"))).isTrue();

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/folderWithMultipleFiles", null));
        assertThat(namespaceStorage.exists(Path.of("/folderWithMultipleFiles/"))).isFalse();
        assertThat(namespaceStorage.exists(null)).isTrue();
    }

    @Test
    void shouldNotDeleteRemainingSiblingWhenDeleteIsRepeated() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/delete-retry-check/a.txt"), new ByteArrayInputStream("a".getBytes()));
        namespaceStorage.putFile(Path.of("/delete-retry-check/b.txt"), new ByteArrayInputStream("b".getBytes()));

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/delete-retry-check/a.txt", null));
        assertThat(namespaceStorage.exists(Path.of("/delete-retry-check/a.txt"))).isFalse();
        assertThat(namespaceStorage.exists(Path.of("/delete-retry-check/b.txt"))).isTrue();

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/delete-retry-check/a.txt", null));
        assertThat(namespaceStorage.exists(Path.of("/delete-retry-check/b.txt"))).isTrue();
        assertThat(namespaceStorage.exists(Path.of("/delete-retry-check"))).isTrue();
    }

    @Test
    void shouldDeleteEmptiedFolderWhenAnotherNamespaceHasAFolderWithTheSamePath() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        Namespace otherNamespaceStorage = namespaceFactory.of(TENANT_ID, TestsUtils.randomNamespace());
        namespaceStorage.putFile(Path.of("/shared-folder/a.txt"), new ByteArrayInputStream("a".getBytes()));
        otherNamespaceStorage.putFile(Path.of("/shared-folder/b.txt"), new ByteArrayInputStream("b".getBytes()));

        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/shared-folder/a.txt", null));

        assertThat(namespaceStorage.exists(Path.of("/shared-folder"))).isFalse();
        assertThat(otherNamespaceStorage.exists(Path.of("/shared-folder/b.txt"))).isTrue();
    }

    @Test
    void shouldDeleteFileWithoutDeletingNamespaceRootWhenPathContainsDotSegment() throws IOException, URISyntaxException {
        // Given: a file whose delete path contains a leading "." segment, as sent by the terraform provider (#13099)
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/folder/hello.sh"), new ByteArrayInputStream("echo hi".getBytes()));

        // When: deleting the file through the unnormalized path
        client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/./folder/hello.sh", null));

        // Then: the file and its emptied parent folder are gone, but the namespace root survives
        assertThat(namespaceStorage.exists(Path.of("/folder/hello.sh"))).isFalse();
        assertThat(namespaceStorage.exists(Path.of("/folder"))).isFalse();
        assertThat(namespaceStorage.exists(null)).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldNotCollideSpaceAndPlusInFileName() throws IOException {
        // Given: two distinct filenames — one with a space, one with a literal '+'
        String namespace = TestsUtils.randomNamespace();
        MultipartBody spaceBody = MultipartBody.builder()
            .addPart("fileContent", "a b.txt", "SPACE-version".getBytes())
            .build();
        MultipartBody plusBody = MultipartBody.builder()
            .addPart("fileContent", "a+b.txt", "PLUS-version".getBytes())
            .build();

        // When: upload both files (%20 = space, %2B = literal '+' in the query param)
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/c/a%20b.txt", spaceBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );
        client.toBlocking().exchange(
            HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/c/a%2Bb.txt", plusBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
        );

        // Then: reading back each file via the HTTP API returns its own distinct content
        String spaceContent = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/c/a%20b.txt")
        );
        assertThat(spaceContent)
            .as("file with space in name should return SPACE-version, not be silently overwritten by the '+' file")
            .isEqualTo("SPACE-version");

        String plusContent = client.toBlocking().retrieve(
            HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/c/a%2Bb.txt")
        );
        assertThat(plusContent)
            .as("file with literal '+' in name should return PLUS-version")
            .isEqualTo("PLUS-version");

        // And: the directory listing shows two distinct entries with the correct displayed names
        List<Map<String, Object>> listing = (List<Map<String, Object>>) JacksonMapper.toObject(
            client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/c"))
        );
        assertThat(listing).hasSize(2);
        assertThat(listing.stream().map(e -> (String) e.get("fileName")).toList())
            .containsExactlyInAnyOrder("a b.txt", "a+b.txt");
    }

    @Test
    void forbiddenPaths() {
        String namespace = TestsUtils.randomNamespace();
        assertForbiddenErrorThrown(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows/test.yml")));
        assertForbiddenErrorThrown(
            () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/stats?path=/_flows/test.yml"), TestFileAttributes.class)
        );
        assertForbiddenErrorThrown(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/_flows"), TestFileAttributes[].class));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/_flows/test&to=/foo", null)));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/foo&to=/_flows/test", null)));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/foo&to=_flows/test", null)));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/foo&to=/./_flows/test", null)));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/foo&to=_flows/a+b.txt", null)));
        assertForbiddenErrorThrown(() -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=_flows/test.yml")));
        assertForbiddenErrorThrown(() -> client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/_flows/test.txt", null)));
    }

    @Test
    void pathTraversalShouldBeRejected() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/test.txt"), new ByteArrayInputStream("Hello".getBytes()));

        // Path traversal via ".." should be rejected on all mutating / read endpoints
        Assertions
            .assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files?path=/foo/../../test.txt")));
        Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/stats?path=/foo/../../test.txt"), TestFileAttributes.class)
        );
        Assertions.assertThrows(
            HttpClientResponseException.class,
            () -> client.toBlocking().retrieve(HttpRequest.GET("/api/v1/main/namespaces/" + namespace + "/files/directory?path=/foo/../.."), TestFileAttributes[].class)
        );
        Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/foo/../../test.txt", null))
        );
        Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(HttpRequest.PUT("/api/v1/main/namespaces/" + namespace + "/files?from=/foo/../../test.txt&to=/bar", null))
        );
    }

    @Test
    void shouldRejectForwardSlashPathTraversalOnWriteAndDelete() throws IOException, URISyntaxException {
        // GHSA-h7c7-3mfc-m7pj: the old guard used File.separator ('\' on Windows) to build
        // its check strings, so forward-slash HTTP URI payloads like /x/../../../foo.txt were
        // never matched on a Windows JVM, allowing arbitrary file write and delete.
        // Verify that POST (write) and DELETE are both rejected with the fixed guard.
        String namespace = TestsUtils.randomNamespace();
        Namespace namespaceStorage = namespaceFactory.of(TENANT_ID, namespace);
        namespaceStorage.putFile(Path.of("/safe.txt"), new ByteArrayInputStream("safe".getBytes()));

        MultipartBody body = MultipartBody.builder()
            .addPart("fileContent", "x.txt", "OWNED via path traversal".getBytes())
            .build();

        // Write primitive: POST with a forward-slash traversal path must be rejected
        Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.POST("/api/v1/main/namespaces/" + namespace + "/files?path=/x/../../../escaped.txt", body)
                    .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            )
        );

        // Delete primitive: DELETE with a forward-slash traversal path must be rejected
        Assertions.assertThrows(
            HttpClientResponseException.class, () -> client.toBlocking().exchange(
                HttpRequest.DELETE("/api/v1/main/namespaces/" + namespace + "/files?path=/x/../../../safe.txt", null)
            )
        );

        // The legitimate file must be unaffected
        assertThat(namespaceStorage.exists(Path.of("/safe.txt"))).isTrue();
    }

    private void assertForbiddenErrorThrown(Executable executable) {
        HttpClientResponseException httpClientResponseException = Assertions.assertThrows(HttpClientResponseException.class, executable);
        assertThat(Problems.detail(httpClientResponseException)).startsWith("Forbidden path: ");
    }

    private URI toNamespacedStorageUri(String namespace, @Nullable URI relativePath) {
        return NamespaceFile.of(namespace, relativePath).storagePath().toUri();
    }

    @Getter
    @AllArgsConstructor
    public static class TestFileAttributes implements FileAttributes {
        String fileName;
        long lastModifiedTime;
        long creationTime;
        FileType type;
        long size;
        Map<String, String> metadata;
    }
}
