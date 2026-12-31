package io.kestra.core.runners.pebble.functions;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.runners.LocalPath;
import io.kestra.core.runners.VariableRenderer;
import io.kestra.core.storages.Namespace;
import io.kestra.core.storages.NamespaceFactory;
import io.kestra.core.storages.NamespaceFile;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.pebbletemplates.pebble.error.PebbleException;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

@Execution(ExecutionMode.SAME_THREAD)
@MicronautTest(rebuildContext = true)
class FileExistsFunctionTest {

    private static final String NAMESPACE = "my.namespace";
    private static final String FLOW = "flow";

    @Inject
    VariableRenderer variableRenderer;

    @Inject
    StorageInterface storageInterface;

    @Inject
    NamespaceFactory namespaceFactory;

    private URI getInternalStorageURI(String executionId) {
        return URI.create("/" + NAMESPACE.replace(".", "/") + "/" + FLOW + "/executions/" + executionId + "/tasks/task/" + IdUtils.create() + "/123456.ion");
    }

    private URI getInternalStorageFile(URI internalStorageURI, String text) throws IOException {
        return storageInterface.put(MAIN_TENANT, NAMESPACE, internalStorageURI, new ByteArrayInputStream(text.getBytes()));
    }

    @Test
    void shouldReturnTrueForExistingFile() throws IOException, IllegalVariableEvaluationException {
        String executionId = IdUtils.create();
        URI internalStorageURI = getInternalStorageURI(executionId);
        URI internalStorageFile = getInternalStorageFile(internalStorageURI, "EXISTING FILE");

        // test for an authorized execution
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", FLOW,
                "namespace", NAMESPACE,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", executionId)
        );
        boolean render = Boolean.parseBoolean(variableRenderer.render("{{ fileExists('" + internalStorageFile + "') }}", variables));
        assertTrue(render);
    }

    @Test
    void readNamespaceFileWithNamespace() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = "io.kestra.tests";
        String filePath = "file.txt";
        createNsFile(namespace, false, "NOT AN EMPTY FILE");

        boolean render = Boolean.parseBoolean(
            variableRenderer.render(
                "{{ fileExists('" + filePath + "', namespace='" + namespace + "') }}",
                Map.of("flow", Map.of("namespace", "flow.namespace", "tenantId", MAIN_TENANT))
            )
        );
        assertTrue(render);
    }

    @Test
    void shouldReturnFalseWhenNoLiveNamespaceFileHoldsTheObject() throws IOException, IllegalVariableEvaluationException {
        String namespace = TestsUtils.randomNamespace();
        URI untracked = NamespaceFile.of(namespace, Path.of("untracked.txt"), 1).uri();
        storageInterface.put(MAIN_TENANT, namespace, untracked, new ByteArrayInputStream("written to the storage directly".getBytes()));

        String render = variableRenderer.render("{{ fileExists('" + untracked + "') }}", FunctionTestUtils.getVariablesWithExecution(namespace));

        assertThat(render).isEqualTo("false");
    }

    @Test
    void shouldReturnFalseForNonExistentFile() throws IllegalVariableEvaluationException {
        String executionId = IdUtils.create();
        URI internalStorageURI = getInternalStorageURI(executionId);
        URI internalStorageFile = URI.create("kestra://" + internalStorageURI.getRawPath()); // Don't create file just pass the URI.

        // test for an authorized execution
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", FLOW,
                "namespace", NAMESPACE,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", executionId)
        );
        boolean render = Boolean.parseBoolean(variableRenderer.render("{{ fileExists('" + internalStorageFile + "') }}", variables));
        assertFalse(render);
    }

    @Test
    void shouldFailProcessingUnsupportedScheme() {
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "notme",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "notme")
        );

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ fileExists('unsupported://path-to/file.txt') }}", variables));
        assertThat(exception.getCause()).isInstanceOf(PebbleException.class);
        assertThat(exception.getCause().getMessage()).contains("Cannot process the URI unsupported://path-to/file.txt: scheme not supported.");
    }

    @Test
    void shouldFailProcessingNotAllowedPath() throws IOException {
        URI file = createFile();
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "notme",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "notme"),
            "file", file.toString()
        );

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ fileExists(file) }}", variables));
        assertThat(exception.getCause()).isInstanceOf(SecurityException.class);
    }

    @Test
    @Property(name = LocalPath.ALLOWED_PATHS_CONFIG, value = "/tmp")
    void shouldSucceedProcessingAllowedFile() throws IllegalVariableEvaluationException, IOException {
        URI file = createFile();
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "notme",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "notme"),
            "file", file.toString()
        );

        assertThat(variableRenderer.render("{{ fileExists(file) }}", variables)).isEqualTo("true");
    }

    @Test
    @Property(name = LocalPath.ALLOWED_PATHS_CONFIG, value = "/tmp")
    @Property(name = LocalPath.ENABLE_FILE_FUNCTIONS_CONFIG, value = "false")
    void shouldFailProcessingAllowedFileIfFileFunctionDisabled() throws IOException {
        URI file = createFile();
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "notme",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "notme"),
            "file", file.toString()
        );

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ fileExists(file) }}", variables));
        assertThat(exception.getCause()).isInstanceOf(SecurityException.class);
    }

    @Test
    void shouldProcessNamespaceFile() throws IOException, IllegalVariableEvaluationException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI file = createNsFile(namespace, false, "Hello World");
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "flow",
                "namespace", namespace,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "execution"),
            "nsfile", file.toString()
        );

        assertThat(variableRenderer.render("{{ fileExists(nsfile) }}", variables)).isEqualTo("true");
    }

    @Test
    void shouldProcessNamespaceFileFromAnotherNamespace() throws IOException, IllegalVariableEvaluationException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI file = createNsFile(namespace, true, "Hello World");
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "flow",
                "namespace", TestsUtils.randomNamespace(),
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "execution"),
            "nsfile", file.toString()
        );

        assertThat(variableRenderer.render("{{ fileExists(nsfile) }}", variables)).isEqualTo("true");
    }

    @Test
    void shouldCheckNamespaceFileWhenNameContainsUriCharacters() throws IOException, IllegalVariableEvaluationException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        createNsFile("Q4 report.sql", namespace, false, "content");
        createNsFile("a#b.txt", namespace, false, "content");

        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", FLOW,
                "namespace", namespace,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "execution")
        );

        assertThat(variableRenderer.render("{{ fileExists('Q4 report.sql') }}", variables)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ fileExists('a#b.txt') }}", variables)).isEqualTo("true");
        assertThat(variableRenderer.render("{{ fileExists('a') }}", variables)).isEqualTo("false");
    }

    private URI createNsFile(String namespace, boolean nsInAuthority, String value) throws IOException, URISyntaxException {
        return createNsFile("file.txt", namespace, nsInAuthority, value);
    }

    private URI createNsFile(String filePath, String namespace, boolean nsInAuthority, String value) throws IOException, URISyntaxException {
        Namespace namespaceStorage = namespaceFactory.of(MAIN_TENANT, namespace);
        namespaceStorage.putFile(Path.of("/" + filePath), new ByteArrayInputStream(value.getBytes()));
        return new URI("nsfile", nsInAuthority ? namespace : "", "/" + filePath, null);
    }

    private URI createFile() throws IOException {
        File tempFile = Files.createTempFile(Path.of("/tmp"), "%s-file".formatted(IdUtils.create()), ".txt").toFile();
        Files.write(tempFile.toPath(), "Hello World".getBytes());
        return tempFile.toPath().toUri();
    }
}
