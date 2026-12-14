package io.kestra.core.models.tasks.runners;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@KestraTest
class PluginUtilsServiceTest {
    @Inject
    private TestRunContextFactory runContextFactory;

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
}
