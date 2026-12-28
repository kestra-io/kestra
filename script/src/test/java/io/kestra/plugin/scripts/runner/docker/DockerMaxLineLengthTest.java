package io.kestra.plugin.scripts.runner.docker;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.runners.DefaultRunContext;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.scripts.exec.scripts.models.DockerOptions;
import io.kestra.plugin.scripts.exec.scripts.runners.CommandsWrapper;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

@KestraTest
class DockerMaxLineLengthTest {
    private static final Task TASK = new Task() {
        @Override
        public String getId() {
            return "id";
        }

        @Override
        public String getType() {
            return "type";
        }
    };

    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void shouldKeepTheLineThatFollowsAnOutputLineThatIsTooLong() throws Exception {
        // Given: output lines ending in the middle, at the start and at the end of the frames of 1024 bytes read from Docker
        // A limit lower than the minimum of the setting, to keep the lines within a few frames
        var runContext = spy((DefaultRunContext) TestsUtils.mockRunContext(runContextFactory, TASK, Map.of()));
        doReturn(1500).when(runContext).maxLogLineLength();
        var commands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(
                List.of("/bin/sh", "-c", "for size in 2000 3000 3071 3072; do echo \"::{$(head -c $((size - 3)) /dev/zero | tr '\\0' a)\"; echo next; done")
            )
        );

        // When
        var run = Docker.from(DockerOptions.builder().image("alpine").build()).run(runContext, commands, Collections.emptyList());

        // Then
        assertThat(run.getLogConsumer().getStdOutCount()).isEqualTo(4);
    }
}
