package io.kestra.core.runners.pebble.functions;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Disabled;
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

import static io.kestra.core.runners.pebble.functions.FunctionTestUtils.getVariables;
import static io.kestra.core.runners.pebble.functions.FunctionTestUtils.getVariablesWithExecution;
import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@MicronautTest(rebuildContext = true)
@Property(name = "kestra.server-type", value = "STANDALONE")
@Execution(ExecutionMode.SAME_THREAD)
class ReadFileFunctionTest {
    @Inject
    VariableRenderer variableRenderer;

    @Inject
    StorageInterface storageInterface;

    @Inject
    NamespaceFactory namespaceFactory;

    @Test
    void readNamespaceFile() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI nsFile = upsertNsFile(false, namespace, "Hello from {{ flow.namespace }}");
        String render = variableRenderer.render("{{ render(read('" + nsFile.getPath() + "')) }}", getVariables(namespace));
        assertThat(render).isEqualTo("Hello from " + namespace);
    }

    @Test
    void readNamespaceFileSpecificVersion() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI nsFile = upsertNsFile(false, namespace, "Hello from version 1");
        upsertNsFile(nsFile.getPath(), false, namespace, "Hello from version 2");

        // Deleting the file takes every revision it holds at this point with it
        Namespace namespaceStorage = namespaceFactory.of(MAIN_TENANT, namespace);
        namespaceStorage.delete(Path.of(nsFile.getPath()));

        // Upsert will remove the `deleted` flag and create a new version with the new content
        upsertNsFile(nsFile.getPath(), false, namespace, "Hello from version 3");

        String render = variableRenderer.render("{{ render(read('" + nsFile.getPath() + "')) }}", getVariables(namespace));
        assertThat(render).isEqualTo("Hello from version 3");

        IllegalVariableEvaluationException illegalVariableEvaluationException = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ render(read('" + nsFile.getPath() + "', revision=2)) }}", getVariables(namespace))
        );
        assertThat(illegalVariableEvaluationException.getCause().getCause()).isInstanceOf(FileNotFoundException.class);

        // Revision 1 predates the deletion, so it goes with it: deleting the file deletes every revision it
        // held at that point, and re-creating the path does not bring them back.
        illegalVariableEvaluationException = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ render(read('" + nsFile.getPath() + "', revision=1)) }}", getVariables(namespace))
        );
        assertThat(illegalVariableEvaluationException.getCause().getCause()).isInstanceOf(FileNotFoundException.class);

        // The revision written after the deletion is readable
        render = variableRenderer.render("{{ render(read('" + nsFile.getPath() + "', revision=3)) }}", getVariables(namespace));
        assertThat(render).isEqualTo("Hello from version 3");
    }

    @Test
    void readNamespaceFileRejectsRemovedVersionArg() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI nsFile = upsertNsFile(false, namespace, "Hello from version 1");

        // The legacy 'version' argument was renamed to 'revision' in 2.0 - it must no longer be accepted
        IllegalVariableEvaluationException exception = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ render(read('" + nsFile.getPath() + "', version=1)) }}", getVariables(namespace))
        );
        assertThat(exception.getCause()).isInstanceOf(PebbleException.class);
        assertThat(exception.getCause().getMessage()).contains("The following named argument does not exist: version");
    }

    @Test
    void readNamespaceFileRejectsNonIntegerRevision() throws IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI nsFile = upsertNsFile(false, namespace, "Hello from version 1");

        IllegalVariableEvaluationException exception = assertThrows(
            IllegalVariableEvaluationException.class,
            () -> variableRenderer.render("{{ read('" + nsFile.getPath() + "', revision='not-a-number') }}", getVariables(namespace))
        );
        assertThat(exception.getCause().getCause()).isInstanceOf(IllegalArgumentException.class);
        assertThat(exception.getCause().getCause().getMessage()).isEqualTo("The 'read' function expects the 'revision' argument to be a valid integer.");
    }

    @Test
    void shouldReadNamespaceFileWhenNameContainsUriCharacters() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        Map<String, String> files = Map.of(
            "Q4 report.sql", "select 42 as total;",
            "a#b.txt", "content of a#b.txt",
            "a", "content of a",
            "pct%25.txt", "content of pct%25.txt",
            "pct%.txt", "content of pct%.txt",
            "nsfile report.sql", "content of nsfile report.sql"
        );
        for (Map.Entry<String, String> file : files.entrySet()) {
            upsertNsFile(file.getKey(), false, namespace, file.getValue());
        }

        for (Map.Entry<String, String> file : files.entrySet()) {
            String render = variableRenderer.render("{{ read('" + file.getKey() + "') }}", getVariables(namespace));
            assertThat(render).isEqualTo(file.getValue());
        }
    }

    @Test
    void readNamespaceFileFromURI() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        String filePath = "file.txt";
        upsertNsFile(filePath, false, namespace, "Hello from {{ flow.namespace }}");

        Map<String, Object> variables = getVariablesWithExecution(namespace);

        String render = variableRenderer.render("{{ render(read(fileURI('" + filePath + "'))) }}", variables);
        assertThat(render).isEqualTo("Hello from " + namespace);
    }

    @Test
    void readNamespaceFileWithNamespace() throws IllegalVariableEvaluationException, IOException, URISyntaxException {
        String namespace = TestsUtils.randomNamespace();
        URI nsFile = upsertNsFile(false, namespace, "Hello but not from flow.namespace");
        String render = variableRenderer.render("{{ read('" + nsFile.getPath() + "', namespace='" + namespace + "') }}", getVariables(TestsUtils.randomNamespace()));
        assertThat(render).isEqualTo("Hello but not from flow.namespace");
    }

    @Test
    void readUnknownNamespaceFile() {
        IllegalVariableEvaluationException illegalVariableEvaluationException = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read('unknown.txt') }}", getVariables(TestsUtils.randomNamespace()))
        );
        assertThat(illegalVariableEvaluationException.getCause().getCause().getClass()).isEqualTo(FileNotFoundException.class);
    }

    @Test
    void shouldNotReadNamespaceFileObjectWhenNoLiveMetadataHoldsIt() throws IOException {
        String namespace = TestsUtils.randomNamespace();
        URI untracked = NamespaceFile.of(namespace, Path.of("untracked.txt"), 1).uri();
        storageInterface.put(MAIN_TENANT, namespace, untracked, new ByteArrayInputStream("written to the storage directly".getBytes()));

        IllegalVariableEvaluationException exception = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read('" + untracked + "') }}", getVariablesWithExecution(namespace))
        );
        assertThat(exception).rootCause().isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void shouldNotReadANamespaceFileOfAnotherNamespaceWhenItTakesTheShapeOfAnExecutionFile() throws IOException {
        String otherNamespace = TestsUtils.randomNamespace();
        URI untracked = NamespaceFile.of(otherNamespace, Path.of("flow/executions/exec/tasks/task/run/out.txt"), 1).uri();
        storageInterface.put(MAIN_TENANT, otherNamespace, untracked, new ByteArrayInputStream("written to the storage directly".getBytes()));

        IllegalVariableEvaluationException exception = assertThrows(
            IllegalVariableEvaluationException.class,
            () -> variableRenderer.render("{{ read('" + untracked + "') }}", getVariablesWithExecution(TestsUtils.randomNamespace()))
        );
        assertThat(exception).rootCause().isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void readInternalStorageFile() throws IOException, IllegalVariableEvaluationException {
        // task output URI format: 'kestra:///$namespace/$flowId/executions/$executionId/tasks/$taskName/$taskRunId/$random.ion'
        String namespace = "my.namespace";
        String flowId = "flow";
        String executionId = IdUtils.create();
        URI internalStorageURI = URI.create("/" + namespace.replace(".", "/") + "/" + flowId + "/executions/" + executionId + "/tasks/task/" + IdUtils.create() + "/123456.ion");
        URI internalStorageFile = storageInterface.put(MAIN_TENANT, namespace, internalStorageURI, new ByteArrayInputStream("Hello from a task output".getBytes()));

        // test for an authorized execution
        Map<String, Object> variables = getVariablesWithExecution(namespace, executionId);

        String render = variableRenderer.render("{{ read('" + internalStorageFile + "') }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");

        // test for an authorized parent execution (execution trigger)
        variables = Map.of(
            "flow", Map.of(
                "id", "subflow",
                "namespace", namespace,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", IdUtils.create()),
            "trigger", Map.of(
                "flowId", flowId,
                "namespace", namespace,
                "executionId", executionId,
                "tenantId", MAIN_TENANT
            )
        );

        render = variableRenderer.render("{{ read('" + internalStorageFile + "') }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");
    }

    @Test
    void readInternalStorageURI() throws IOException, IllegalVariableEvaluationException {
        // task output URI format: 'kestra:///$namespace/$flowId/executions/$executionId/tasks/$taskName/$taskRunId/$random.ion'
        String namespace = "my.namespace";
        String flowId = "flow";
        String executionId = IdUtils.create();
        URI internalStorageURI = URI.create("/" + namespace.replace(".", "/") + "/" + flowId + "/executions/" + executionId + "/tasks/task/" + IdUtils.create() + "/123456.ion");
        URI internalStorageFile = storageInterface.put(MAIN_TENANT, namespace, internalStorageURI, new ByteArrayInputStream("Hello from a task output".getBytes()));

        // test for an authorized execution
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", flowId,
                "namespace", namespace,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", executionId),
            "file", internalStorageFile
        );

        String render = variableRenderer.render("{{ read(file) }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");

        // test for an authorized parent execution (execution trigger)
        variables = Map.of(
            "flow", Map.of(
                "id", "subflow",
                "namespace", namespace,
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", IdUtils.create()),
            "trigger", Map.of(
                "flowId", flowId,
                "namespace", namespace,
                "executionId", executionId,
                "tenantId", MAIN_TENANT
            )
        );

        render = variableRenderer.render("{{ read('" + internalStorageFile + "') }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");
    }

    @Test
    void readInternalStorageFileFromAnotherExecution() throws IOException, IllegalVariableEvaluationException {
        String namespace = "my.namespace";
        String flowId = "flow";
        String executionId = IdUtils.create();
        URI internalStorageURI = URI.create("/" + namespace.replace(".", "/") + "/" + flowId + "/executions/" + executionId + "/tasks/task/" + IdUtils.create() + "/123456.ion");
        URI internalStorageFile = storageInterface.put(MAIN_TENANT, namespace, internalStorageURI, new ByteArrayInputStream("Hello from a task output".getBytes()));

        Map<String, Object> variables = getVariablesWithExecution("notme", "notme");

        String render = variableRenderer.render("{{ read('" + internalStorageFile + "') }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");
    }

    @Test
    @Property(name = "kestra.server-type", value = "EXECUTOR")
    @Disabled("Moved on the next release")
    void readFailOnNonWorkerNodes() {
        IllegalVariableEvaluationException exception = assertThrows(
            IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read('unknown.txt') }}", Map.of("flow", Map.of("namespace", "io.kestra.tests")))
        );
        assertThat(exception.getMessage()).contains("The 'read' function can only be used in the Worker as it access the internal storage.");
    }

    @Test
    void shouldFailProcessingUnsupportedScheme() {
        Map<String, Object> variables = getVariablesWithExecution("notme", "notme");

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read('unsupported://path-to/file.txt') }}", variables));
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

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read(file) }}", variables));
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

        assertThat(variableRenderer.render("{{ read(file) }}", variables)).isEqualTo("Hello World");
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

        var exception = assertThrows(IllegalVariableEvaluationException.class, () -> variableRenderer.render("{{ read(file) }}", variables));
        assertThat(exception.getCause()).isInstanceOf(SecurityException.class);
    }

    @Test
    void shouldProcessNamespaceFile() throws IOException, IllegalVariableEvaluationException, URISyntaxException {
        URI file = upsertNsFile(false, "io.kestra.tests", "Hello World");
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "flow",
                "namespace", "io.kestra.tests",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "execution"),
            "nsfile", file.toString()
        );

        assertThat(variableRenderer.render("{{ read(nsfile) }}", variables)).isEqualTo("Hello World");
    }

    @Test
    void shouldProcessNamespaceFileFromAnotherNamespace() throws IOException, IllegalVariableEvaluationException, URISyntaxException {
        URI file = upsertNsFile(true, "io.kestra.tests", "Hello World");
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "flow",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "execution"),
            "nsfile", file.toString()
        );

        assertThat(variableRenderer.render("{{ read(nsfile) }}", variables)).isEqualTo("Hello World");
    }

    @Test
    void shouldReadChildFileEvenIfTrigger() throws IOException, IllegalVariableEvaluationException {
        String namespace = "my.namespace";
        String flowId = "flow";
        String executionId = IdUtils.create();
        URI internalStorageURI = URI.create("/" + namespace.replace(".", "/") + "/" + flowId + "/executions/" + executionId + "/tasks/task/" + IdUtils.create() + "/123456.ion");
        URI internalStorageFile = storageInterface.put(MAIN_TENANT, namespace, internalStorageURI, new ByteArrayInputStream("Hello from a task output".getBytes()));

        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "id", "flow",
                "namespace", "notme",
                "tenantId", MAIN_TENANT
            ),
            "execution", Map.of("id", "notme"),
            "trigger", Map.of("namespace", "notme", "flowId", "parent", "executionId", "parent")
        );

        String render = variableRenderer.render("{{ read('" + internalStorageFile + "') }}", variables);
        assertThat(render).isEqualTo("Hello from a task output");
    }

    private URI createFile() throws IOException {
        File tempFile = Files.createTempFile(Path.of("/tmp"), "file", ".txt").toFile();
        Files.write(tempFile.toPath(), "Hello World".getBytes());
        return tempFile.toPath().toUri();
    }

    private URI upsertNsFile(boolean nsInAuthority, String namespace, String value) throws IOException, URISyntaxException {
        return upsertNsFile(IdUtils.create() + "file.txt", nsInAuthority, namespace, value);
    }

    private URI upsertNsFile(String filePath, boolean nsInAuthority, String namespace, String value) throws IOException, URISyntaxException {
        Namespace namespaceStorage = namespaceFactory.of(MAIN_TENANT, namespace);
        namespaceStorage.putFile(Path.of("/" + filePath), new ByteArrayInputStream(value.getBytes()));
        return new URI("nsfile", nsInAuthority ? namespace : "", "/" + filePath, null);
    }
}
