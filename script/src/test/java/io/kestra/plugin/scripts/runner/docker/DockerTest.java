package io.kestra.plugin.scripts.runner.docker;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.assertj.core.api.Assertions;
import org.hamcrest.MatcherAssert;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.Mockito;

import com.github.dockerjava.api.exception.BadRequestException;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.model.Container;

import io.kestra.core.models.executions.LogEntry;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.runners.AbstractTaskRunnerTest;
import io.kestra.core.models.tasks.runners.DefaultLogConsumer;
import io.kestra.core.models.tasks.runners.ScriptService;
import io.kestra.core.models.tasks.runners.TaskException;
import io.kestra.core.models.tasks.runners.TaskRunner;
import io.kestra.core.queues.DispatchQueueInterface;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.scripts.exec.scripts.runners.CommandsWrapper;

import jakarta.inject.Inject;

import static io.kestra.core.utils.Rethrow.throwRunnable;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;

class DockerTest extends AbstractTaskRunnerTest {
    @Inject
    DispatchQueueInterface<LogEntry> workerTaskLogQueue;

    @BeforeEach
    void assumeDockerAvailable() {
        String dockerHost = Optional.ofNullable(System.getenv("DOCKER_HOST"))
            .filter(host -> !host.isBlank())
            .orElse("unix:///var/run/docker.sock");

        boolean dockerAvailable = !dockerHost.startsWith("unix://") ||
            Files.exists(Path.of(dockerHost.substring("unix://".length())));

        Assumptions.assumeTrue(
            dockerAvailable,
            "Skipping Docker tests: Docker host not available: " + dockerHost
        );
    }

    @Override
    protected TaskRunner<?> taskRunner() {
        return Docker.builder().image("rockylinux:9.3-minimal").build();
    }

    @Test
    void shouldNotHaveTagInDockerPullButJustInWithTag() throws Exception {
        var runContext = runContext(this.runContextFactory);

        var docker = Docker.builder()
            .image("ghcr.io/kestra-io/kestrapy:latest")
            .pullPolicy(Property.ofValue(PullPolicy.ALWAYS))
            .build();

        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(
                List.of(
                    "/bin/sh", "-c",
                    "echo Hello World!"
                )
            )
        );
        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result).isNotNull();
        assertThat(result.getExitCode()).isZero();
        Assertions.assertThat(result.getLogConsumer().getStdOutCount()).isEqualTo(1);
    }

    @Test
    void shouldUseTheContainerImageAsReceived() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var docker = Docker.builder().build();
        var taskCommands = new CommandsWrapper(runContext)
            .withContainerImage("rockylinux:{{ '9.3-minimal' }}")
            .withCommands(Property.ofValue(List.of("/bin/sh", "-c", "echo Hello World!")));

        assertThatThrownBy(() -> docker.run(runContext, taskCommands, Collections.emptyList()))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("invalid reference format");
    }

    @Test
    void shouldRenderTheImageOfTheRunner() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var docker = Docker.builder().image("rockylinux:{{ '9.3-minimal' }}").build();
        var taskCommands = new CommandsWrapper(runContext)
            .withCommands(Property.ofValue(List.of("/bin/sh", "-c", "echo Hello World!")));

        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result.getExitCode()).isZero();
    }

    @Test
    void shouldSetCorrectCPULimitsInContainer() throws Exception {
        var runContext = runContext(this.runContextFactory);

        var cpuConfig = Cpu.builder()
            .cpus(Property.ofValue(1.5))
            .build();

        var docker = Docker.builder()
            .image("rockylinux:9.3-minimal")
            .cpu(cpuConfig)
            .build();

        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(
                List.of(
                    "/bin/sh", "-c",
                    "CPU_LIMIT=$(cat /sys/fs/cgroup/cpu.max || cat /sys/fs/cgroup/cpu/cpu.cfs_quota_us) && " +
                        "echo \"::{\\\"outputs\\\":{\\\"cpuLimit\\\":\\\"$CPU_LIMIT\\\"}}::\""
                )
            )
        );
        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result).isNotNull();
        assertThat(result.getExitCode()).isZero();
        MatcherAssert.assertThat((String) result.getLogConsumer().getOutputs().get("cpuLimit"), containsString("150000"));
        assertThat(result.getLogConsumer().getStdOutCount()).isEqualTo(1);
    }

    @Test
    void shouldMountTmpfsInContainerWhenConfigured() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var docker = Docker.builder()
            .image("rockylinux:9.3-minimal")
            .fileHandlingStrategy(Property.ofValue(Docker.FileHandlingStrategy.MOUNT))
            .tmpfs(Property.ofExpression("{\"{{ workingDir }}/scratch\": \"size=64m\"}"))
            .build();
        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(List.of("/bin/sh", "-c", "grep -qE ' /.+/scratch tmpfs .*size=65536k' /proc/mounts"))
        );

        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result.getExitCode()).isZero();
    }

    @Test
    void shouldReadWorkerFileFromWorkingDirectoryWhenMounted() throws Exception {
        var runContext = runContext(this.runContextFactory);
        runContext.workingDir().createFile("input.txt", "hello mount".getBytes());
        var docker = Docker.builder()
            .image("rockylinux:9.3-minimal")
            .fileHandlingStrategy(Property.ofValue(Docker.FileHandlingStrategy.MOUNT))
            .build();
        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(List.of("/bin/sh", "-c", "grep -qx 'hello mount' input.txt && echo 'written by container' > output.txt"))
        );

        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result.getExitCode()).isZero();
        Assertions.assertThat(Files.readString(runContext.workingDir().resolve(Path.of("output.txt")))).isEqualTo("written by container\n");
    }

    @Test
    void shouldFailBeforeStartingContainerWhenMountSourceIsMissingOnDaemonHost() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var unreachableWorkingDirectory = Files.createTempDirectory("kestra-mount-test").resolve("not-visible-to-docker-daemon");
        var docker = Docker.builder()
            .image("rockylinux:9.3-minimal")
            .fileHandlingStrategy(Property.ofValue(Docker.FileHandlingStrategy.MOUNT))
            .build();
        var taskCommands = Mockito.spy(
            new CommandsWrapper(runContext).withCommands(Property.ofValue(List.of("/bin/sh", "-c", "echo should-not-run")))
        );
        Mockito.doReturn(unreachableWorkingDirectory).when(taskCommands).getWorkingDirectory();
        Mockito.doReturn(List.of()).when(taskCommands).relativeWorkingDirectoryFilesPaths(true);

        assertThatThrownBy(() -> docker.run(runContext, taskCommands, Collections.emptyList()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MOUNT working directory '" + unreachableWorkingDirectory + "' does not exist on the Docker daemon host")
            .hasMessageContaining("VOLUME")
            .hasCauseInstanceOf(DockerException.class);

        Assertions.assertThat(unreachableWorkingDirectory).doesNotExist();
        try (var client = DockerService.client(runContext, null, null, null, "rockylinux:9.3-minimal")) {
            Map<String, String> labels = ScriptService.labels(runContext, "kestra.io/");
            Assertions.assertThat(client.listContainersCmd().withShowAll(true).withLabelFilter(labels).exec()).isEmpty();
        }
    }

    @Test
    void shouldNotReportOomForExitCode137WithoutDockerOomEvidence() {
        var runContext = runContext(this.runContextFactory);
        var docker = Docker.builder().image("rockylinux:9.3-minimal").build();
        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(
                List.of(
                    "/bin/sh", "-c",
                    "exit 137"
                )
            )
        );

        assertThatThrownBy(() -> docker.run(runContext, taskCommands, Collections.emptyList()))
            .isInstanceOf(TaskException.class)
            .hasMessage("Command failed with exit code 137");
    }

    @Test
    @Timeout(value = 2, unit = java.util.concurrent.TimeUnit.MINUTES)
    void shouldReportOomWhenDockerConfirmsOomKill() throws Exception {
        var runContext = runContext(this.runContextFactory);

        var taskCommands = new CommandsWrapper(runContext)
            .withCommands(
                Property.ofValue(
                    List.of(
                        "/bin/sh",
                        "-c",
                        "tail /dev/zero"
                    )
                )
            );

        TaskException oomException = null;
        for (int attempt = 0; attempt < 3 && oomException == null; attempt++) {
            // A runner is marked killed by its own cleanup, so each attempt needs a fresh one.
            var docker = Docker.builder()
                .image("rockylinux:9.3-minimal")
                .memory(
                    Memory.builder()
                        .memory(Property.ofValue("16MB"))
                        .memorySwap(Property.ofValue("16MB"))
                        .build()
                )
                .build();
            try {
                docker.run(
                    runContext,
                    taskCommands,
                    Collections.emptyList()
                );
            } catch (TaskException e) {
                if (e.getMessage() != null && e.getMessage().contains("out-of-memory")) {
                    oomException = e;
                }
            }
        }

        assertThat(oomException).isNotNull();
        assertThat(oomException.getExitCode()).isEqualTo(137);

        try (var client = DockerService.client(runContext, null, null, null, "rockylinux:9.3-minimal")) {
            Map<String, String> labels = ScriptService.labels(runContext, "kestra.io/");
            Assertions.assertThat(client.listContainersCmd().withShowAll(true).withLabelFilter(labels).exec()).isEmpty();
        }
    }

    @Test
    void shouldApplyRenderedDnsServersToContainer() throws Exception {
        var runContext = runContext(this.runContextFactory, Map.of("dnsServer", "192.0.2.53"));
        var docker = Docker.builder()
            .image("rockylinux:9.3-minimal")
            .networkMode("bridge")
            .dns(List.of(" {{ dnsServer }} ", "", " 198.51.100.53 "))
            .build();
        var taskCommands = new CommandsWrapper(runContext).withCommands(
            Property.ofValue(
                List.of(
                    "/bin/sh", "-c",
                    "grep -Fqx 'nameserver 192.0.2.53' /etc/resolv.conf && " +
                        "grep -Fqx 'nameserver 198.51.100.53' /etc/resolv.conf"
                )
            )
        );

        var result = docker.run(runContext, taskCommands, Collections.emptyList());

        assertThat(result).isNotNull();
        assertThat(result.getExitCode()).isZero();
    }

    @Test
    void shouldFailWhenTheLastLogLineWithoutNewlineCannotBeConsumed() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var commands = initScriptCommands(runContext);
        Mockito.when(commands.getLogConsumer()).thenReturn(new DefaultLogConsumer(runContext) {
            @Override
            public void accept(String line, Boolean isStdErr) {
                if ("last".equals(line)) {
                    throw new IllegalStateException("Cannot consume the last line.");
                }
                super.accept(line, isStdErr);
            }
        });
        Mockito.when(commands.getCommands()).thenReturn(Property.ofValue(
            ScriptService.scriptCommands(List.of("/bin/sh", "-c"), Collections.emptyList(), List.of("printf 'first\\nlast'"))
        ));

        assertThatThrownBy(() -> taskRunner().run(runContext, commands, Collections.emptyList()))
            .hasMessage("Cannot consume the last line.");
    }

    @Test
    void shouldFailWhenALogLineInTheMiddleOfTheStreamCannotBeConsumed() throws Exception {
        var runContext = runContext(this.runContextFactory);
        var commands = initScriptCommands(runContext);
        Mockito.when(commands.getLogConsumer()).thenReturn(new DefaultLogConsumer(runContext) {
            @Override
            public void accept(String line, Boolean isStdErr) {
                if ("middle".equals(line)) {
                    throw new IllegalStateException("Cannot consume the middle line.");
                }
                super.accept(line, isStdErr);
            }
        });
        Mockito.when(commands.getCommands()).thenReturn(Property.ofValue(
            ScriptService.scriptCommands(List.of("/bin/sh", "-c"), Collections.emptyList(), List.of("printf 'first\\nmiddle\\nlast\\n'"))
        ));

        assertThatThrownBy(() -> taskRunner().run(runContext, commands, Collections.emptyList()))
            .hasMessage("Cannot consume the middle line.");
    }

    public static void callOnKill(TaskRunner<?> taskRunner, Runnable runnable) throws Exception {
        Method method = TaskRunner.class.getDeclaredMethod("onKill", Runnable.class);
        method.setAccessible(true);
        method.invoke(taskRunner, runnable);
    }

    @Test
    void killAfterResume() throws Exception {
        var taskRunId = IdUtils.create();

        // Create a new RunContext with a specific taskRunId
        var runContext = runContext(this.runContextFactory, null, taskRunId);
        var commands = initScriptCommands(runContext);

        // Setup log queue consumer
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        workerTaskLogQueue.addListener(logs::add);

        var commandsList = ScriptService.scriptCommands(
            List.of("/bin/sh", "-c"), Collections.emptyList(),
            List.of("echo 'sleeping for 50 seconds' && sleep 50")
        );
        Mockito.when(commands.getCommands()).thenReturn(Property.ofValue(commandsList));

        var taskRunner = ((Docker) taskRunner())
            .toBuilder()
            .delete(Property.ofValue(false))
            .build();
        // Assert that the resume property is set to true by default
        Boolean resume = runContext.render(taskRunner.getResume()).as(Boolean.class).orElseThrow();
        assertThat(resume).isEqualTo(Boolean.TRUE);

        Thread initialContainerThread = new Thread(throwRunnable(() -> taskRunner.run(runContext, commands, Collections.emptyList())));
        initialContainerThread.start();

        try (var client = DockerService.client(runContext, null, null, null, "rockylinux:9.3-minimal")) {
            Map<String, String> labels = ScriptService.labels(runContext, "kestra.io/");

            var timeout = Duration.ofSeconds(30);
            // Wait for the container to be created
            Await.until(() ->
            {
                List<Container> existingContainers = client.listContainersCmd()
                    .withShowAll(true)
                    .withLabelFilter(labels)
                    .exec();
                return !existingContainers.isEmpty() && existingContainers.get(0).getState().equals("running");
            }, Duration.ofMillis(100), timeout); // Add timeout to avoid waiting forever for container to be created

            callOnKill(taskRunner, () ->
            {
                // override the kill method to not kill the container
            });
            initialContainerThread.interrupt();
            initialContainerThread.join();

            // The executor resubmits the task run of a dead worker with an extra RESUBMITTED attempt
            RunContext anotherRunContext = runContext(this.runContextFactory, null, taskRun(taskRunId).onRunningResend());

            var anotherTaskRunner = ((Docker) taskRunner())
                .toBuilder()
                .delete(Property.ofValue(true)) // Delete the container after the second run
                .build();

            // Start resume in a new thread
            var resumeCommands = initScriptCommands(anotherRunContext);

            Mockito.when(resumeCommands.getCommands()).thenReturn(Property.ofValue(commandsList));
            Thread resumeContainerThread = new Thread(throwRunnable(() -> anotherTaskRunner.run(anotherRunContext, resumeCommands, Collections.emptyList())));
            resumeContainerThread.start();

            // Wait for the log message indicating resume
            LogEntry awaitLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Resuming existing container:"));
            LogEntry createContainerLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Container created:"));
            LogEntry volumeLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Volume found with name"));
            assertThat(volumeLog).withFailMessage("the volume of the resumed container should be found").isNotNull();

            // Assert that the log messages are present
            assertThat(createContainerLog).withFailMessage("create container log should not be null").isNotNull();
            assertThat(createContainerLog.getMessage()).contains("Container created:");
            assertThat(awaitLog).withFailMessage("await log should not be null").isNotNull();
            assertThat(awaitLog.getMessage()).contains("Resuming existing container:");

            // Get container id from the logs using regex

            String createContainerId = null;
            String resumeContainerId = null;
            Matcher createContainerMatcher = Pattern.compile("Container created: ([\\w]+)").matcher(createContainerLog.getMessage());
            if (createContainerMatcher.find()) {
                createContainerId = createContainerMatcher.group(1);
            }

            assertThat(createContainerId)
                .withFailMessage("Could not extract container id from create container log: %s", createContainerLog.getMessage())
                .isNotNull();
            Matcher resumeContainerMatcher = Pattern.compile("Resuming existing container: ([\\w]+)").matcher(awaitLog.getMessage());
            if (resumeContainerMatcher.find()) {
                resumeContainerId = resumeContainerMatcher.group(1);
            }

            // Assert that the container id is the same
            assertThat(resumeContainerId).isEqualTo(createContainerId);

            anotherTaskRunner.kill();
            resumeContainerThread.join();

            List<Container> existingContainers = client.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(labels)
                .exec();
            MatcherAssert.assertThat(existingContainers.isEmpty(), is(true));
        }
    }

    @Test
    void interruptAfterResume() throws Exception {
        var taskRunId = IdUtils.create();

        // Create a new RunContext with a specific taskRunId
        var runContext = runContext(this.runContextFactory, null, taskRunId);
        var commands = initScriptCommands(runContext);

        // Setup log queue consumer
        List<LogEntry> logs = new CopyOnWriteArrayList<>();
        workerTaskLogQueue.addListener(logEntry -> logs.add(logEntry));

        var commandsList = ScriptService.scriptCommands(
            List.of("/bin/sh", "-c"), Collections.emptyList(),
            List.of("echo 'sleeping for 50 seconds' && sleep 50")
        );
        Mockito.when(commands.getCommands()).thenReturn(Property.ofValue(commandsList));

        var taskRunner = ((Docker) taskRunner())
            .toBuilder()
            .delete(Property.ofValue(false))
            .build();
        // Assert that the resume property is set to true by default
        Boolean resume = runContext.render(taskRunner.getResume()).as(Boolean.class).orElseThrow();
        assertThat(resume).isEqualTo(Boolean.TRUE);

        Thread initialContainerThread = new Thread(throwRunnable(() -> taskRunner.run(runContext, commands, Collections.emptyList())));
        initialContainerThread.start();

        try (var client = DockerService.client(runContext, null, null, null, "rockylinux:9.3-minimal")) {
            Map<String, String> labels = ScriptService.labels(runContext, "kestra.io/");

            var timeout = Duration.ofSeconds(30);
            // Wait for the container to be created
            Await.until(() ->
            {
                List<Container> existingContainers = client.listContainersCmd()
                    .withShowAll(true)
                    .withLabelFilter(labels)
                    .exec();
                return !existingContainers.isEmpty() && existingContainers.get(0).getState().equals("running");
            }, Duration.ofMillis(100), timeout); // Add timeout to avoid waiting forever for container to be created

            TestsUtils.awaitLog(
                logs,
                logEntry -> logEntry.getMessage().contains("Container created:")
            );

            callOnKill(taskRunner, () ->
            {
                // override the kill method to not kill the container
            });
            initialContainerThread.interrupt();
            initialContainerThread.join();

            // A second worker death resubmits the task run again, so it is two attempts ahead of its container
            RunContext anotherRunContext = runContext(this.runContextFactory, null, taskRun(taskRunId).onRunningResend().onRunningResend());

            var anotherTaskRunner = ((Docker) taskRunner())
                .toBuilder()
                .delete(Property.ofValue(true)) // Delete the container after the second run
                .build();

            // Start resume in a new thread
            var resumeCommands = initScriptCommands(anotherRunContext);

            Mockito.when(resumeCommands.getCommands()).thenReturn(Property.ofValue(commandsList));
            Thread resumeContainerThread = new Thread(throwRunnable(() -> anotherTaskRunner.run(anotherRunContext, resumeCommands, Collections.emptyList())));
            resumeContainerThread.start();

            // Wait for the log message indicating resume
            LogEntry createContainerLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Container created:"));
            LogEntry awaitLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Resuming existing container:"));
            LogEntry volumeLog = TestsUtils
                .awaitLog(logs, logEntry -> logEntry.getMessage().contains("Volume found with name"));
            assertThat(volumeLog).withFailMessage("the volume of the resumed container should be found").isNotNull();

            // Assert that the log messages are present
            assertThat(createContainerLog).withFailMessage("create container log should not be null").isNotNull();
            assertThat(createContainerLog.getMessage()).contains("Container created:");
            assertThat(awaitLog).withFailMessage("await log should not be null").isNotNull();
            assertThat(awaitLog.getMessage()).contains("Resuming existing container:");

            // Get container id from the logs using regex

            String createContainerId = null;
            String resumeContainerId = null;
            Matcher createContainerMatcher = Pattern.compile("Container created: ([\\w]+)").matcher(createContainerLog.getMessage());
            if (createContainerMatcher.find()) {
                createContainerId = createContainerMatcher.group(1);
            }

            assertThat(createContainerId)
                .withFailMessage("Could not extract container id from create container log: %s", createContainerLog.getMessage())
                .isNotNull();
            Matcher resumeContainerMatcher = Pattern.compile("Resuming existing container: ([\\w]+)").matcher(awaitLog.getMessage());
            if (resumeContainerMatcher.find()) {
                resumeContainerId = resumeContainerMatcher.group(1);
            }

            // Assert that the container id is the same
            assertThat(resumeContainerId).isEqualTo(createContainerId);

            resumeContainerThread.interrupt();
            resumeContainerThread.join();

            List<Container> existingContainers = client.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(labels)
                .exec();
            MatcherAssert.assertThat(existingContainers.isEmpty(), is(true));
        }
    }
}
