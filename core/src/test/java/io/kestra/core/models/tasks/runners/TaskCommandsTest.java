package io.kestra.core.models.tasks.runners;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class TaskCommandsTest {
    @Test
    void shouldSkipSymbolicLinkLeadingOutsideWorkingDirectoryWhenListingFiles(@TempDir Path tempDir) throws IOException {
        Path workingDirectory = Files.createDirectories(tempDir.resolve("working-dir"));
        Path outside = Files.writeString(tempDir.resolve("python3"), "binary");
        Files.createDirectories(workingDirectory.resolve("venv/bin"));
        Files.createSymbolicLink(workingDirectory.resolve("venv/bin/python"), outside);
        Files.createSymbolicLink(workingDirectory.resolve("venv/bin/python3"), workingDirectory.resolve("venv/bin/script.py"));
        Files.writeString(workingDirectory.resolve("venv/bin/script.py"), "print()");
        TaskCommands taskCommands = mock(TaskCommands.class, CALLS_REAL_METHODS);
        doReturn(workingDirectory).when(taskCommands).getWorkingDirectory();
        doReturn(null).when(taskCommands).getOutputDirectory();

        assertThat(taskCommands.relativeWorkingDirectoryFilesPaths())
            .containsExactlyInAnyOrder(Path.of("venv/bin/script.py"), Path.of("venv/bin/python3"));
    }
}
