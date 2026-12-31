package io.kestra.plugin.scripts.exec.scripts.runners;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableMap;

import io.kestra.core.context.TestRunContextFactory;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.RunnableTaskException;
import io.kestra.core.models.tasks.Task;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.core.runner.Process;
import io.kestra.plugin.scripts.exec.scripts.models.ScriptOutput;

import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@KestraTest
class CommandsWrapperLogTailTest {

    private static final Task TASK = new Task() {
        @Override
        public String getId() {
            return "test";
        }

        @Override
        public String getType() {
            return "test";
        }
    };

    @Inject
    private TestRunContextFactory runContextFactory;

    @Test
    void shouldReturnTheLogTailWithoutStoringItInTheExecution() throws Exception {
        var output = wrapper("echo hello").run();

        assertThat(output.getLogTail()).isEqualTo("hello");
        assertThat(output.toMap()).doesNotContainKey("logTail");
    }

    @Test
    void shouldReturnTheLogTailWhenTheCommandFails() {
        var exception = catchThrowableOfType(RunnableTaskException.class, () -> wrapper("echo 'no such table' >&2; exit 3").run());

        var output = (ScriptOutput) exception.getOutput();
        assertThat(output.getExitCode()).isEqualTo(3);
        assertThat(output.getLogTail()).isEqualTo("no such table");
    }

    private CommandsWrapper wrapper(String command) {
        return new CommandsWrapper(TestsUtils.mockRunContext(runContextFactory, TASK, ImmutableMap.of()))
            .withTaskRunner(Process.instance())
            .withInterpreter(Property.ofValue(List.of("/bin/sh", "-c")))
            .withCommands(Property.ofValue(List.of(command)));
    }
}
