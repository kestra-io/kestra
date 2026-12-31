package io.kestra.plugin.core.runner;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.SystemUtils;
import org.slf4j.Logger;

import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.tasks.runners.*;
import io.kestra.core.runners.RunContext;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

@SuperBuilder
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Run tasks as local subprocesses on the worker.",
    description = """
        Executes task commands using the host OS process APIs. The working directory is exposed as the `{{workingDir}}` template variable and the `WORKING_DIR` environment variable; input files and namespace files are materialized there before execution, and `outputFiles` must be written there to be captured.

        When a task enables output directory support, the `{{outputDir}}` template variable and `OUTPUT_DIR` environment variable are also available as a dedicated location for output files — this is a separate mechanism from `outputFiles`.

        Platform-agnostic (Linux/macOS/Windows). If the worker is interrupted, the process and all its descendants are killed. Kestra will re-queue the task execution when the worker restarts."""
)
@Plugin(
    examples = {
        @Example(
            title = "Execute a Shell command.",
            code = """
                id: new_shell
                namespace: company.team

                tasks:
                  - id: shell
                    type: io.kestra.plugin.scripts.shell.Commands
                    taskRunner:
                      type: io.kestra.plugin.core.runner.Process
                    commands:
                      - echo "Hello World\"""",
            full = true
        ),
        @Example(
            title = "Install custom Python packages before executing a Python script. Note how we use the `--break-system-packages` flag to avoid conflicts with the system packages. Make sure to use this flag if you see errors similar to `error: externally-managed-environment`.",
            code = """
                id: before_commands_example
                namespace: company.team

                inputs:
                  - id: url
                    type: URI
                    defaults: https://jsonplaceholder.typicode.com/todos/1

                tasks:
                  - id: transform
                    type: io.kestra.plugin.scripts.python.Script
                    taskRunner:
                      type: io.kestra.plugin.core.runner.Process
                    beforeCommands:
                      - pip install kestra requests --break-system-packages
                    script: |
                      import requests
                      from kestra import Kestra

                      url = "{{ inputs.url }}"

                      response = requests.get(url)
                      print('Status Code:', response.status_code)
                      Kestra.outputs(response.json())
                """,
            full = true
        ),
        @Example(
            title = "Pass input files to the task, execute a Shell command, then retrieve output files.",
            code = """
                id: new_shell_with_file
                namespace: company.team

                inputs:
                  - id: file
                    type: FILE

                tasks:
                  - id: shell
                    type: io.kestra.plugin.scripts.shell.Commands
                    inputFiles:
                      data.txt: "{{inputs.file}}"
                    outputFiles:
                      - out.txt
                    taskRunner:
                      type: io.kestra.plugin.core.runner.Process
                    commands:
                      - cp {{workingDir}}/data.txt {{workingDir}}/out.txt""",
            full = true
        )
    }
)
public class Process extends TaskRunner<TaskRunnerDetailResult> {

    /**
     * Convenient default instance to be used as task default value for a 'taskRunner' property.
     **/
    public static Process instance() {
        return Process.builder().type(Process.class.getName()).build();
    }

    @Override
    public TaskRunnerResult<TaskRunnerDetailResult> run(RunContext runContext, TaskCommands taskCommands, List<String> filesToDownload) throws Exception {
        Logger logger = runContext.logger();
        AbstractLogConsumer defaultLogConsumer = taskCommands.getLogConsumer();

        java.lang.ProcessBuilder processBuilder = new java.lang.ProcessBuilder();

        Map<String, String> environment = processBuilder.environment();
        environment.putAll(this.env(runContext, taskCommands));

        processBuilder.directory(taskCommands.getWorkingDirectory().toFile());

        List<String> renderedCommands = runContext.render(taskCommands.getCommands()).asList(String.class);

        Path cmdScript = null;
        List<String> commandsToRun = renderedCommands;
        if (SystemUtils.IS_OS_WINDOWS) {
            Optional<Path> script = writeWindowsCmdScript(renderedCommands, taskCommands.getWorkingDirectory());
            if (script.isPresent()) {
                cmdScript = script.get();
                commandsToRun = new ArrayList<>(renderedCommands);
                commandsToRun.set(commandsToRun.size() - 1, "call \"%s\"".formatted(cmdScript));
            }
        }

        processBuilder.command(commandsToRun);

        java.lang.Process process = processBuilder.start();
        long pid = process.pid();
        if (logger.isDebugEnabled()) {
            logger.debug("Starting command with pid {} [{}]", pid, TaskLogLineMatcher.redactEncryptedOutputs(String.join(" ", renderedCommands)));
        }

        int maxLineLength = AbstractLogConsumer.maxLineLength(runContext);
        LogRunnable stdOutRunnable = new LogRunnable(process.getInputStream(), defaultLogConsumer, false, maxLineLength);
        LogRunnable stdErrRunnable = new LogRunnable(process.getErrorStream(), defaultLogConsumer, true, maxLineLength);
        Thread stdOut = Thread.ofPlatform().daemon().name("process-log-out-%d".formatted(pid)).start(stdOutRunnable);
        Thread stdErr = Thread.ofPlatform().daemon().name("process-log-err-%d".formatted(pid)).start(stdErrRunnable);

        try {
            int exitCode = process.waitFor();

            stdOut.join();
            stdErr.join();

            if (exitCode != 0) {
                throw new TaskException(exitCode, defaultLogConsumer);
            } else {
                logger.debug("Command succeed with exit code {}", exitCode);
            }

            return new TaskRunnerResult<>(exitCode, defaultLogConsumer);
        } catch (InterruptedException e) {
            logger.warn("Killing process {} for InterruptedException", pid);
            killDescendantsOf(process.toHandle(), logger);
            process.destroy();
            throw e;
        } finally {
            stdOut.join();
            stdErr.join();
            deleteQuietly(cmdScript, logger);
        }
    }

    /**
     * Writes a multi-line script to a temporary batch file when cmd.exe is the interpreter, as
     * cmd.exe does not execute a multi-line string passed as a {@code /c} argument
     * (see <a href="https://github.com/kestra-io/kestra/issues/12989">issue #12989</a>).
     * Command echoing is disabled so rendered commands, which may contain secrets, are not logged.
     */
    static Optional<Path> writeWindowsCmdScript(List<String> commands, Path workingDirectory) throws IOException {
        if (commands.size() < 2 || !isCmdExe(commands.getFirst()) || !containsLineSeparator(commands.getLast())) {
            return Optional.empty();
        }

        String script = "@echo off\r\n" + commands.getLast().replace("\r\n", "\n").replace("\n", "\r\n");
        Path scriptPath = Files.createTempFile(workingDirectory, "kestra-", ".bat");
        Files.writeString(scriptPath, script);
        return Optional.of(scriptPath);
    }

    private static boolean isCmdExe(String interpreter) {
        String name = StringUtils.strip(interpreter, "\"");
        int lastSeparator = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (lastSeparator >= 0) {
            name = name.substring(lastSeparator + 1);
        }
        return "cmd".equalsIgnoreCase(name) || "cmd.exe".equalsIgnoreCase(name);
    }

    private static boolean containsLineSeparator(String command) {
        return command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0;
    }

    private static void deleteQuietly(Path path, Logger logger) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            logger.debug("Unable to delete the temporary Windows command script", e);
        }
    }

    @Override
    protected Map<String, Object> runnerAdditionalVars(RunContext runContext, TaskCommands taskCommands) {
        Map<String, Object> vars = new HashMap<>();
        vars.put(ScriptService.VAR_WORKING_DIR, taskCommands.getWorkingDirectory());

        if (taskCommands.outputDirectoryEnabled()) {
            vars.put(ScriptService.VAR_OUTPUT_DIR, taskCommands.getOutputDirectory());
        }

        return vars;
    }

    private void killDescendantsOf(ProcessHandle process, Logger logger) {
        process.descendants().forEach(processHandle ->
        {
            if (!processHandle.destroy()) {
                logger.warn("Descendant process {} of {} couldn't be killed", processHandle.pid(), process.pid());
            }
        });
    }

    public static class LogRunnable implements Runnable {
        private final InputStream inputStream;

        private final AbstractLogConsumer logConsumerInterface;

        private final boolean isStdErr;

        private final int maxLineLength;

        protected LogRunnable(InputStream inputStream, AbstractLogConsumer logConsumerInterface, boolean isStdErr) {
            this(inputStream, logConsumerInterface, isStdErr, AbstractLogConsumer.DEFAULT_MAX_LINE_LENGTH);
        }

        LogRunnable(InputStream inputStream, AbstractLogConsumer logConsumerInterface, boolean isStdErr, int maxLineLength) {
            this.inputStream = inputStream;
            this.logConsumerInterface = logConsumerInterface;
            this.isStdErr = isStdErr;
            this.maxLineLength = maxLineLength;
        }

        @Override
        public void run() {
            try {
                try (InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8)) {
                    readLines(reader);
                }
            } catch (Exception e) {
                try {
                    this.logConsumerInterface.accept(e.getMessage(), true);
                } catch (Exception ex) {
                    // do nothing if we cannot send the error message to the log consumer
                }
            }
        }

        // Not BufferedReader.readLine(), which keeps a line that never ends in memory: a longer line is split, so nothing is lost.
        private void readLines(Reader reader) throws IOException {
            StringBuilder line = new StringBuilder();
            char[] buffer = new char[32 * 1024];
            boolean afterCarriageReturn = false;
            boolean wasSplit = false;
            int read;
            while ((read = reader.read(buffer)) != -1) {
                for (int i = 0; i < read; i++) {
                    char c = buffer[i];
                    boolean endsCrLf = afterCarriageReturn && c == '\n';
                    afterCarriageReturn = c == '\r';
                    if (endsCrLf) {
                        continue;
                    }
                    boolean endOfLine = c == '\n' || c == '\r';
                    if (!endOfLine) {
                        line.append(c);
                    }
                    // Never between the two chars of a surrogate pair.
                    boolean isFull = line.length() >= maxLineLength && !Character.isHighSurrogate(c);
                    // The end of a line which was just split would otherwise be passed on as an empty one.
                    if (isFull || (endOfLine && !wasSplit)) {
                        this.logConsumerInterface.accept(line.toString(), this.isStdErr);
                        line.setLength(0);
                    } else if (endOfLine) {
                        this.logConsumerInterface.endOfSplitLine(this.isStdErr);
                    }
                    wasSplit = isFull;
                }
            }
            if (!line.isEmpty()) {
                this.logConsumerInterface.accept(line.toString(), this.isStdErr);
            }
        }
    }
}
