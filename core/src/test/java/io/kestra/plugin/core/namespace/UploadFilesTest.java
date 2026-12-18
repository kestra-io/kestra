package io.kestra.plugin.core.namespace;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.PatternSyntaxException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.storages.Namespace;
import io.kestra.core.storages.NamespaceFile;
import io.kestra.core.storages.Storage;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import io.micrometer.core.instrument.util.IOUtils;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

@KestraTest
public class UploadFilesTest {
    @Inject
    StorageInterface storageInterface;

    @Inject
    RunContextFactory runContextFactory;

    @ParameterizedTest
    @CsvSource(
        {
            "/reports, report.txt, reports/report.txt",
            "/reports/, report.txt, reports/report.txt",
            "/reports, /report.txt, reports/report.txt",
            "/reports/, /report.txt, reports/report.txt",
            "/reports, nested/report.txt, reports/nested/report.txt",
            "/reports/, nested/report.txt, reports/nested/report.txt",
            "/, report.txt, report.txt",
            ", report.txt, report.txt"
        }
    )
    void shouldUploadFilesMapToDestinationGivenFilename(String destination, String filename, String expectedPath) throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        URI fileStorage = addToStorage("application-test.yml");
        var builder = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of(filename, fileStorage.toString()))
            .namespace(Property.ofValue(namespace));
        if (destination != null) {
            builder.destination(Property.ofValue(destination));
        }
        UploadFiles uploadFile = builder.build();
        RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of());

        uploadFile.run(runContext);

        Namespace namespaceStorage = runContext.storage().namespace(namespace);
        assertThat(namespaceStorage.all()).extracting(NamespaceFile::path).containsExactly(expectedPath);
        try (
            var source = storageInterface.get(MAIN_TENANT, null, fileStorage);
            var uploaded = namespaceStorage.getFileContent(Path.of(expectedPath))
        ) {
            assertThat(uploaded).hasSameContentAs(source);
        }
    }

    @Test
    void shouldNotRenderFilesMapExpressionTwice() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        URI fileStorage = addToStorage("application-test.yml");
        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap("{\"{{ inputs.data }}\": \"{{ inputs.file }}\"}")
            .namespace(Property.ofValue(namespace))
            .build();
        RunContext runContext = TestsUtils.mockRunContext(
            this.runContextFactory, uploadFile, ImmutableMap.of("marker", "rendered", "data", "{{ inputs.marker }}", "file", fileStorage.toString())
        );

        uploadFile.run(runContext);

        assertThat(runContext.storage().namespace(namespace).all()).extracting(NamespaceFile::path).containsExactly("{{ inputs.marker }}");
    }

    @Test
    void shouldRenderFilesMapEntriesOnce() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        URI fileStorage = addToStorage("application-test.yml");
        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of("{{ inputs.name }}", "{{ inputs.file }}"))
            .namespace(Property.ofValue(namespace))
            .build();
        RunContext runContext = TestsUtils.mockRunContext(
            this.runContextFactory, uploadFile, ImmutableMap.of("name", "report.txt", "file", fileStorage.toString())
        );

        uploadFile.run(runContext);

        assertThat(runContext.storage().namespace(namespace).all()).extracting(NamespaceFile::path).containsExactly("report.txt");
    }

    @Test
    void shouldNotRenderFilesTwice() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .files(Property.ofExpression("[\"{{ inputs.data }}\"]"))
            .namespace(Property.ofValue(namespace))
            .build();
        RunContext runContext = TestsUtils.mockRunContext(
            this.runContextFactory, uploadFile, ImmutableMap.of("marker", "report.txt", "data", "glob:**{{ inputs.marker }}")
        );
        runContext.workingDir().createFile("report.txt");

        // The expression is kept as is, and nested braces are not a valid glob.
        assertThatThrownBy(() -> uploadFile.run(runContext)).isInstanceOf(PatternSyntaxException.class);
    }

    @Test
    void shouldThrowExceptionWhenSourceFileIsMissing() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();

        URI validFile = addToStorage("application-test.yml");
        URI missingFile = addToStorage("logback.xml");

        assertThat(
            storageInterface.delete(
                MAIN_TENANT, null, missingFile
            )
        ).isTrue();

        Map<String, Object> filesMap = new LinkedHashMap<>();
        filesMap.put("valid.txt", validFile.toString());
        filesMap.put("missing.txt", missingFile.toString());

        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(filesMap)
            .namespace(Property.ofValue(namespace))
            .destination(Property.ofValue("/reports"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(
            this.runContextFactory, uploadFile, ImmutableMap.of()
        );

        var exception = assertThrows(
            FileNotFoundException.class,
            () -> uploadFile.run(runContext)
        );

        assertThat(exception).hasMessageContaining(missingFile.toString());
    }

    @Test
    void shouldThrowExceptionWhenSourceFilenameIsMissing() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        String missingFile = IdUtils.create() + ".txt";

        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of("missing.txt", missingFile))
            .namespace(Property.ofValue(namespace))
            .destination(Property.ofValue("/reports"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(
            this.runContextFactory, uploadFile, ImmutableMap.of()
        );

        var exception = assertThrows(
            FileNotFoundException.class,
            () -> uploadFile.run(runContext)
        );

        assertThat(exception).hasMessageContaining(missingFile);
    }

    @Test
    void shouldThrowExceptionGivenAlreadyExistingFileWhenConflictError() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        File file = new File(Objects.requireNonNull(UploadFilesTest.class.getClassLoader().getResource("application-test.yml")).toURI());

        URI fileStorage = storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/" + IdUtils.create()),
            new FileInputStream(file)
        );
        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of("/path/file.txt", fileStorage.toString()))
            .namespace(Property.ofValue(namespace))
            .conflict(Property.ofValue(Namespace.Conflicts.ERROR))
            .destination(Property.ofValue("/folder"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of());
        uploadFile.run(runContext);

        assertThat(runContext.storage().namespace(namespace).all().size()).isEqualTo(1);
        assertThrows(IOException.class, () -> uploadFile.run(runContext));
    }

    @Test
    void shouldPutFileGivenAlreadyExistingFileWhenConflictOverwrite() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();

        URI fileStorage = addToStorage("application-test.yml");

        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of("/path/file.txt", fileStorage.toString()))
            .namespace(Property.ofExpression("{{ inputs.namespace }}"))
            .destination(Property.ofValue("/folder"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of("namespace", namespace));
        uploadFile.run(runContext);

        Namespace namespaceStorage = runContext.storage().namespace(namespace);
        List<NamespaceFile> namespaceFiles = namespaceStorage.all();
        assertThat(namespaceFiles.size()).isEqualTo(1);

        String previousFile = IOUtils.toString(namespaceStorage.getFileContent(Path.of(namespaceFiles.getFirst().path())), StandardCharsets.UTF_8);

        fileStorage = addToStorage("logback.xml");
        uploadFile = uploadFile.toBuilder()
            .filesMap(Map.of("/path/file.txt", fileStorage.toString()))
            .build();

        uploadFile.run(runContext);

        namespaceFiles = namespaceStorage.all();
        assertThat(namespaceFiles.size()).isEqualTo(1);

        String newFile = IOUtils.toString(namespaceStorage.getFileContent(Path.of(namespaceFiles.getFirst().path())), StandardCharsets.UTF_8);

        assertThat(previousFile.equals(newFile)).isFalse();
    }

    @Test
    void shouldPutFileGivenAlreadyExistingFileWhenConflictSkip() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();

        URI fileStorage = addToStorage("application-test.yml");

        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .filesMap(Map.of("/path/file.txt", fileStorage.toString()))
            .namespace(Property.ofValue(namespace))
            .conflict(Property.ofValue(Namespace.Conflicts.SKIP))
            .destination(Property.ofValue("/folder"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of());
        uploadFile.run(runContext);

        Namespace namespaceStorage = runContext.storage().namespace(namespace);
        List<NamespaceFile> namespaceFiles = namespaceStorage.all();
        assertThat(namespaceFiles.size()).isEqualTo(1);

        String previousFile = IOUtils.toString(namespaceStorage.getFileContent(Path.of(namespaceFiles.getFirst().path())), StandardCharsets.UTF_8);

        fileStorage = addToStorage("logback.xml");
        uploadFile = uploadFile.toBuilder()
            .filesMap(Map.of("/path/file.txt", fileStorage.toString()))
            .build();

        uploadFile.run(runContext);

        namespaceFiles = namespaceStorage.all();
        assertThat(namespaceFiles.size()).isEqualTo(1);

        String newFile = IOUtils.toString(namespaceStorage.getFileContent(Path.of(namespaceFiles.getFirst().path())), StandardCharsets.UTF_8);

        assertThat(previousFile.equals(newFile)).isTrue();
    }

    @Test
    void shouldPutFileFromRegex() throws Exception {
        String namespace = "io.kestra." + IdUtils.create();

        UploadFiles uploadFile = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .files(Property.ofValue(List.of("glob:**application**")))
            .namespace(Property.ofValue(namespace))
            .conflict(Property.ofValue(Namespace.Conflicts.SKIP))
            .destination(Property.ofValue("/folder/"))
            .build();

        RunContext runContext = TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of());
        runContext.workingDir().createFile("application-test.yml");
        uploadFile.run(runContext);

        Namespace namespaceStorage = runContext.storage().namespace(namespace);
        List<NamespaceFile> namespaceFiles = namespaceStorage.all();
        assertThat(namespaceFiles.size()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"SKIP, false", "ERROR, false", "SKIP, true", "ERROR, true"})
    void shouldCloseSourceStreamWhenFileAlreadyExists(Namespace.Conflicts conflict, boolean fromFilesMap) throws Exception {
        String namespace = "io.kestra." + IdUtils.create();
        UploadFiles.UploadFilesBuilder<?, ?> builder = UploadFiles.builder()
            .id(UploadFiles.class.getSimpleName())
            .type(UploadFiles.class.getName())
            .namespace(Property.ofValue(namespace))
            .conflict(Property.ofValue(conflict))
            .destination(Property.ofValue("/folder"));
        UploadFiles uploadFile = fromFilesMap
            ? builder.filesMap(Map.of("/upload.txt", addToStorage("application-test.yml").toString())).build()
            : builder.files(Property.ofValue(List.of("glob:**upload.txt"))).build();

        RunContext runContext = spy(TestsUtils.mockRunContext(this.runContextFactory, uploadFile, ImmutableMap.of()));
        runContext.workingDir().createFile("upload.txt");
        uploadFile.run(runContext);

        Storage storage = spy(runContext.storage());
        Namespace namespaceStorage = spy(storage.namespace(namespace));
        doReturn(storage).when(runContext).storage();
        doReturn(namespaceStorage).when(storage).namespace(namespace);
        List<InputStream> uploaded = new ArrayList<>();
        doAnswer(invocation -> {
            uploaded.add(invocation.getArgument(1));
            return invocation.callRealMethod();
        }).when(namespaceStorage).putFile(any(Path.class), any(InputStream.class), any(Namespace.Conflicts.class));

        catchThrowable(() -> uploadFile.run(runContext));

        assertThat(uploaded).hasSize(1);
        assertThatThrownBy(() -> uploaded.getFirst().read()).isInstanceOf(IOException.class);
    }

    private URI addToStorage(String fileToLoad) throws IOException, URISyntaxException {
        File file = new File(Objects.requireNonNull(UploadFilesTest.class.getClassLoader().getResource(fileToLoad)).toURI());

        return storageInterface.put(
            MAIN_TENANT,
            null,
            new URI("/" + IdUtils.create()),
            new FileInputStream(file)
        );
    }
}
