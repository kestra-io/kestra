package io.kestra.core.tasks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.tasks.runners.PluginUtilsService;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.IdUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

@MicronautTest
public class PluginUtilsServiceTest {
    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void outputFiles() throws IOException {
        Path tempDirectory = Files.createTempDirectory("plugin-utils");
        Map<String, String> outputFilesMap = PluginUtilsService.createOutputFiles(
            tempDirectory,
            List.of("out"),
            new HashMap<>(Map.of("workingDir", tempDirectory.toAbsolutePath().toString()))
        );

        assertThat(outputFilesMap.get("out")).startsWith(tempDirectory.resolve("out_").toString());
    }

    @Test
    void shouldNotRenderNamesAndContentsWhenCreatingRawInputFiles() throws Exception {
        RunContext runContext = runContextFactory.of(Map.of("marker", "rendered"));
        Path workingDirectory = runContext.workingDir().path(true);

        PluginUtilsService.createInputFilesRaw(runContext, workingDirectory, Map.of("{{ marker }}.txt", "{{ marker }}"));

        assertThat(workingDirectory.resolve("{{ marker }}.txt")).hasContent("{{ marker }}");
    }

    @Test
    void executionFromTaskParameters() throws IllegalVariableEvaluationException {
        Map<String, Object> variables = Map.of(
            "flow", Map.of(
                "namespace", "namespace",
                "id", "flow",
                "revision", 1
            ),
            "execution", Map.of(
                "id", "execution"
            )
        );
        var runContext = runContextFactory.of(variables);

        var executionInfo = PluginUtilsService.executionFromTaskParameters(runContext, null, null, null);
        assertThat(executionInfo.namespace()).isEqualTo("namespace");
        assertThat(executionInfo.flowId()).isEqualTo("flow");
        assertThat(executionInfo.id()).isEqualTo("execution");

        executionInfo = PluginUtilsService.executionFromTaskParameters(runContext, null, null, "exec2");
        assertThat(executionInfo.namespace()).isEqualTo("namespace");
        assertThat(executionInfo.flowId()).isEqualTo("flow");
        assertThat(executionInfo.id()).isEqualTo("exec2");

        executionInfo = PluginUtilsService.executionFromTaskParameters(runContext, "ns2", "flow2", "exec2");
        assertThat(executionInfo.namespace()).isEqualTo("ns2");
        assertThat(executionInfo.flowId()).isEqualTo("flow2");
        assertThat(executionInfo.id()).isEqualTo("exec2");

        assertThrows(IllegalArgumentException.class, () ->
        {
            PluginUtilsService.executionFromTaskParameters(runContext, "ns2", "flow2", null);
        });

        assertThrows(IllegalArgumentException.class, () ->
        {
            PluginUtilsService.executionFromTaskParameters(runContext, "ns2", null, "exec2");
        });
    }

    @Test
    void shouldCreateInputFileInSubFolder() throws Exception {
        RunContext runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        Path workingDirectory = runContext.workingDir().path(true);

        PluginUtilsService.createInputFiles(runContext, workingDirectory, Map.of("sub/folder/file.txt", "content"), Map.of());

        assertThat(workingDirectory.resolve("sub/folder/file.txt")).hasContent("content");
    }

    @Test
    void shouldRejectInputFileOutsideWorkingDirectoryWhenNameHasParentSegments() throws Exception {
        RunContext runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        Path workingDirectory = runContext.workingDir().path(true);
        String fileName = IdUtils.create() + ".txt";

        assertThatThrownBy(() -> PluginUtilsService.createInputFiles(runContext, workingDirectory, Map.of("sub/../../" + fileName, "content"), Map.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.exists(workingDirectory.getParent().resolve(fileName))).isFalse();
    }

    @Test
    void shouldRejectInputFileWhenSymbolicLinkLeadsOutsideWorkingDirectory(@TempDir Path tempDir) throws Exception {
        RunContext runContext = runContextFactory.of("id", "namespace", IdUtils.create());
        Path workingDirectory = Files.createDirectories(tempDir.resolve("working-dir"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.createSymbolicLink(workingDirectory.resolve("link"), outside);

        assertThatThrownBy(() -> PluginUtilsService.createInputFiles(runContext, workingDirectory, Map.of("link/file.txt", "content"), Map.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(outside.resolve("file.txt")).doesNotExist();
    }
}
