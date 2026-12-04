package io.kestra.plugin.scripts.runner.docker;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.io.IOUtils;
import org.apache.hc.core5.http.ConnectionClosedException;
import org.slf4j.Logger;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.*;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.*;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;

import io.kestra.core.exceptions.IllegalVariableEvaluationException;
import io.kestra.core.models.annotations.Example;
import io.kestra.core.models.annotations.Plugin;
import io.kestra.core.models.annotations.PluginProperty;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.retrys.Exponential;
import io.kestra.core.models.tasks.runners.*;
import io.kestra.core.runners.FilesService;
import io.kestra.core.runners.RunContext;
import io.kestra.core.utils.Await;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.ListUtils;
import io.kestra.core.utils.RetryUtils;
import io.kestra.core.utils.UnixModeToPosixFilePermissions;
import io.kestra.plugin.scripts.exec.scripts.models.DockerOptions;

import io.micronaut.core.convert.format.ReadableBytesTypeConverter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import lombok.experimental.SuperBuilder;

import static io.kestra.core.utils.Rethrow.throwConsumer;
import static io.kestra.core.utils.Rethrow.throwFunction;
import static io.kestra.core.utils.WindowsUtils.windowsToUnixPath;

@SuperBuilder(toBuilder = true)
@ToString
@EqualsAndHashCode
@Getter
@NoArgsConstructor
@Schema(
    title = "Run a task in a Docker container.",
    description = """
        This task runner executes tasks in a container-based Docker-compatible engine.
        Use the `containerImage` property to configure the image for the task.

        To access the task's working directory, use the `{{workingDir}}` Pebble expression
        or the `WORKING_DIR` environment variable.
        Input files and namespace files added to the task will be accessible from that directory.

        To generate output files, we recommend using the `outputFiles` task's property.
        This allows you to explicitly define which files from the task's working directory
        should be saved as output files.

        Alternatively, when writing files in your task, you can leverage
        the `{{outputDir}}` Pebble expression or the `OUTPUT_DIR` environment variable.
        All files written to that directory will be saved as output files automatically."""
)
@Plugin(
    examples = {
        @Example(
            title = "Execute a Shell command.",
            code = """
                id: simple_shell_example
                namespace: company.team

                tasks:
                  - id: shell
                    type: io.kestra.plugin.scripts.shell.Commands
                    taskRunner:
                      type: io.kestra.plugin.scripts.runner.docker.Docker
                    commands:
                    - echo "Hello World\"""",
            full = true
        ),
        @Example(
            title = "Pass input files to the task, execute a Shell command, then retrieve output files.",
            code = """
                id: shell_example_with_files
                namespace: company.team

                inputs:
                  - id: file
                    type: FILE

                tasks:
                  - id: shell
                    type: io.kestra.plugin.scripts.shell.Commands
                    inputFiles:
                      data.txt: "{{ inputs.file }}"
                    outputFiles:
                      - "*.txt"
                    containerImage: centos
                    taskRunner:
                      type: io.kestra.plugin.scripts.runner.docker.Docker
                    commands:
                    - cp {{ workingDir }}/data.txt {{ workingDir }}/out.txt""",
            full = true
        ),
        @Example(
            title = "Run a Python script in Docker and allocate a specific amount of memory.",
            code = """
                id: allocate_memory_to_python_script
                namespace: company.team

                tasks:
                  - id: script
                    type: io.kestra.plugin.scripts.python.Script
                    taskRunner:
                      type: io.kestra.plugin.scripts.runner.docker.Docker
                      pullPolicy: IF_NOT_PRESENT
                      cpu:
                        cpus: 1
                      memory:\s
                        memory: "512Mb"
                    containerImage: ghcr.io/kestra-io/kestrapy:latest
                    script: |
                      from kestra import Kestra
                     \s
                      data = dict(message="Hello from Kestra!")
                      Kestra.outputs(data)""",
            full = true
        ),
        @Example(
            title = "Give a Shell command an in-memory scratch directory limited to 512 MB.",
            code = """
                id: tmpfs_scratch_directory
                namespace: company.team

                tasks:
                  - id: shell
                    type: io.kestra.plugin.scripts.shell.Commands
                    containerImage: ubuntu
                    taskRunner:
                      type: io.kestra.plugin.scripts.runner.docker.Docker
                      memory:
                        memory: "1GB"
                      tmpfs:
                        /scratch: "rw,size=512m"
                    commands:
                      - dd if=/dev/zero of=/scratch/data.bin bs=1M count=100""",
            full = true
        ),
    }
)
public class Docker extends TaskRunner<Docker.DockerTaskRunnerDetailResult> {
    private static final ReadableBytesTypeConverter READABLE_BYTES_TYPE_CONVERTER = new ReadableBytesTypeConverter();
    private static final Pattern NEWLINE_PATTERN = Pattern.compile("([^\\r\\n]+)[\\r\\n]+");

    private static final String VOLUME_ENABLED_CONFIG = "volume-enabled";
    // Matches the wording of Docker Engine; other engines may word it differently and then surface their original exception.
    private static final String MISSING_BIND_SOURCE_MESSAGE = "bind source path does not exist";
    private static final List<String> DOCKER_SOCKET_ERROR_MESSAGES = List.of(
        "docker.sock",
        "no such file or directory",
        "Cannot connect to the Docker daemon"
    );

    @Schema(
        title = "Docker API URI."
    )
    @PluginProperty(dynamic = true)
    private String host;

    @Schema(
        title = "Docker configuration file.",
        description = "Docker configuration file that can set access credentials to private container registries. Usually located in `~/.docker/config.json`.",
        anyOf = { String.class, Map.class }
    )
    @PluginProperty(dynamic = true)
    private Object config;

    @Schema(
        title = "Credentials for a private container registry."
    )
    @PluginProperty(dynamic = true)
    private Credentials credentials;

    // used for backward compatibility with the old task runner facility
    @Schema(hidden = true)
    protected String image;

    @Schema(
        title = "User in the Docker container."
    )
    @PluginProperty(dynamic = true)
    protected String user;

    @Schema(
        title = "Docker entrypoint to use."
    )
    @PluginProperty(dynamic = true)
    @Builder.Default
    protected List<String> entryPoint = List.of("");

    @Schema(
        title = "Extra hostname mappings to the container network interface configuration."
    )
    @PluginProperty(dynamic = true)
    protected List<String> extraHosts;

    @Schema(
        title = "DNS servers to use for the container.",
        description = "List of DNS server IP addresses (IPv4 or IPv6). Overrides the Docker daemon default for this container. " +
            "Docker may ignore this setting in some network modes, such as `host`; user-defined networks use Docker's embedded DNS resolver, which forwards external queries to these servers."
    )
    @PluginProperty(dynamic = true)
    protected List<String> dns;

    @Schema(
        title = "Docker network mode to use e.g. `host`, `none`, etc."
    )
    @PluginProperty(dynamic = true)
    protected String networkMode;

    @Schema(
        title = "List of port bindings.",
        description = "Corresponds to the `--publish` (`-p`) option of the docker run CLI command using the format `ip:dockerHostPort:containerPort/protocol`.\n" +
            "Possible example :\n" +
            "- `8080:80/udp`" +
            "- `127.0.0.1:8080:80`" +
            "- `127.0.0.1:8080:80/udp`"
    )
    @PluginProperty(dynamic = true)
    protected List<String> portBindings;

    @Schema(
        title = "List of volumes to mount.",
        description = """
            Make sure to provide a map of a local path to a container path in the format: `/home/local/path:/app/container/path`.
            Volume mounts are disabled by default for security reasons — if you are sure you want to use them,
            enable that feature in the [plugin configuration](https://kestra.io/docs/configuration-guide/plugins)
            by setting `volume-enabled` to `true`.

            Here is how you can add that setting to your kestra configuration:
            ```yaml
            kestra:
              plugins:
                configurations:
                  - type: io.kestra.plugin.scripts.runner.docker.Docker
                    values:
                      volume-enabled: true
            ```"""
    )
    @PluginProperty(dynamic = true)
    protected List<String> volumes;

    @Schema(
        title = "In-memory (tmpfs) mounts.",
        description = """
            Map of an absolute container path to its mount options, the same as the `--tmpfs` option of the docker run CLI command,
            for example `/scratch: "rw,size=512m"`. Supported options are `size` (bytes with an optional k, m or g suffix, or a percentage),
            `mode` (octal), `uid`, `gid`, `nr_inodes` and `nr_blocks` (non-negative integers, the last two with an optional k, m or g suffix),
            `mpol` (`default`, `prefer`, `bind`, `interleave` or `local`), and the standard mount flags such as `ro`, `rw`, `exec` and `noexec`.
            `mpol` needs a NUMA-enabled kernel, so the container fails to start with it on Docker Desktop.
            Docker mounts tmpfs with `noexec`, `nosuid` and `nodev` by default, so add `exec` to run scripts or binaries from the mount.

            The content lives in memory and is discarded when the container stops. Its size counts toward the container memory limit
            (`memory.memory`), so always set `size`: without it, the mount can grow up to half of the host memory.
            tmpfs mounts are only available on Linux Docker engines, which includes Docker Desktop.

            This does not keep `inputFiles` and `outputFiles` in memory with the default `VOLUME` file handling strategy,
            since Docker cannot copy files into or out of a tmpfs mount. With `VOLUME`, when the task has files to copy, a tmpfs mount at,
            inside or above the working directory is rejected; with `MOUNT`, only one exactly at the working directory is rejected.
            To keep them in memory, see `fileHandlingStrategy`."""
    )
    private Property<Map<String, String>> tmpfs;

    @Schema(
        title = "The pull policy for a container image.",
        description = """
            Use the `IF_NOT_PRESENT` pull policy to avoid pulling already existing images.
            Use the `ALWAYS` pull policy to pull the latest version of an image
            even if an image with the same tag already exists."""
    )
    @Builder.Default
    protected Property<PullPolicy> pullPolicy = Property.ofValue(PullPolicy.IF_NOT_PRESENT);

    @Schema(
        title = "A list of device requests to be sent to device drivers."
    )
    @PluginProperty
    protected List<DeviceRequest> deviceRequests;

    @Schema(
        title = "Limits the CPU usage to a given maximum threshold value.",
        description = "By default, each container’s access to the host machine’s CPU cycles is unlimited. " +
            "You can set various constraints to limit a given container’s access to the host machine’s CPU cycles."
    )
    @PluginProperty
    protected Cpu cpu;

    @Schema(
        title = "Limits memory usage to a given maximum threshold value.",
        description = "Docker can enforce hard memory limits, which allow the container to use no more than a " +
            "given amount of user or system memory, or soft limits, which allow the container to use as much " +
            "memory as it needs unless certain conditions are met, such as when the kernel detects low memory " +
            "or contention on the host machine. Some of these options have different effects when used alone or " +
            "when more than one option is set."
    )
    @PluginProperty
    protected Memory memory;

    @Schema(
        title = "Size of `/dev/shm` in bytes.",
        description = "The size must be greater than 0. If omitted, the system uses 64MB."
    )
    @PluginProperty(dynamic = true)
    private String shmSize;

    @Schema(
        title = "Give extended privileges to this container."
    )
    private Property<Boolean> privileged;

    @Schema(
        title = "File handling strategy.",
        description = """
            How to handle local files (input files, output files, namespace files, ...).
            By default, we create a volume and copy the file into the volume bind path.
            Configuring it to `MOUNT` will mount the working directory instead.
            When the worker runs in a container, bind-mount `kestra.tasks.tmp-dir.path` from the Docker host at the same path
            (`/tmp/kestra-wd:/tmp/kestra-wd` in the Kestra docker-compose file). To keep task files in memory, make that host directory a tmpfs."""
    )
    @NotNull
    @Builder.Default
    private Property<FileHandlingStrategy> fileHandlingStrategy = Property.ofValue(FileHandlingStrategy.VOLUME);

    @Schema(
        title = "Whether the container should be deleted upon completion."
    )
    @NotNull
    @Builder.Default
    private Property<Boolean> delete = Property.ofValue(true);

    @Builder.Default
    @Schema(
        title = "Whether to wait for the container to exit."
    )
    @NotNull
    private Property<Boolean> wait = Property.ofValue(true);

    @Builder.Default
    @NotNull
    @Schema(
        title = "When a task is killed, this property sets the grace period before killing the container.",
        description = "By default, we kill the container immediately when a task is killed. Optionally, you can configure a grace period so the container is stopped with a grace period instead."
    )
    private Duration killGracePeriod = Duration.ZERO;

    @Builder.Default
    @Schema(
        title = "Whether to resume an existing matching container on restart.",
        description = "If enabled, the runner will search for an existing container labeled with the current execution/task identifiers and reattach to it instead of creating a new container."
    )
    @PluginProperty
    private Property<Boolean> resume = Property.ofValue(true);

    /**
     * Convenient default instance to be used as task default value for a 'taskRunner' property.
     **/
    public static Docker instance() {
        return Docker.builder().type(Docker.class.getName()).build();
    }

    public static Docker from(DockerOptions dockerOptions) {
        if (dockerOptions == null) {
            return Docker.builder().build();
        }

        return Docker.builder()
            .type(Docker.class.getName())
            .host(dockerOptions.getHost())
            .config(dockerOptions.getConfig())
            .credentials(dockerOptions.getCredentials())
            .image(dockerOptions.getImage())
            .user(dockerOptions.getUser())
            .entryPoint(dockerOptions.getEntryPoint())
            .extraHosts(dockerOptions.getExtraHosts())
            .dns(dockerOptions.getDns())
            .networkMode(dockerOptions.getNetworkMode())
            .volumes(dockerOptions.getVolumes())
            .pullPolicy(dockerOptions.getPullPolicy())
            .deviceRequests(dockerOptions.getDeviceRequests())
            .cpu(dockerOptions.getCpu())
            .memory(dockerOptions.getMemory())
            .shmSize(dockerOptions.getShmSize())
            .privileged(dockerOptions.getPrivileged())
            .build();
    }

    @Override
    public TaskRunnerResult<DockerTaskRunnerDetailResult> run(RunContext runContext, TaskCommands taskCommands, List<String> filesToDownload) throws Exception {
        Boolean renderedDelete = runContext.render(delete).as(Boolean.class).orElseThrow();

        if (taskCommands.getContainerImage() == null && this.image == null) {
            throw new IllegalArgumentException("This task runner needs the `containerImage` property to be set");
        }
        if (this.image == null) {
            this.image = taskCommands.getContainerImage();
        }

        Logger logger = runContext.logger();
        AbstractLogConsumer defaultLogConsumer = taskCommands.getLogConsumer();

        Map<String, Object> additionalVars = this.additionalVars(runContext, taskCommands);

        String image = runContext.render(this.image, additionalVars);

        String resolvedHost = DockerService.findHost(runContext, this.host);
        Map<String, String> labels = ScriptService.labels(runContext, "kestra.io/");

        try (DockerClient dockerClient = dockerClient(runContext, image, resolvedHost)) {
            AtomicReference<String> containerIdRef = new AtomicReference<>();

            onKill(() ->
            {
                if (containerIdRef.get() != null) {
                    kill(dockerClient, containerIdRef.get(), logger);
                }
            });

            // evaluate resume (task property overrides plugin configuration if set)
            Boolean resumeProp = runContext.render(this.resume).as(Boolean.class).orElse(Boolean.FALSE);
            boolean resumeEnabled = Boolean.TRUE.equals(resumeProp);

            String containerId = null;

            if (resumeEnabled) {
                List<Container> existing = dockerClient.listContainersCmd()
                    .withShowAll(true)
                    .withLabelFilter(labels)
                    .exec();

                if (!existing.isEmpty()) {
                    containerId = existing.getFirst().getId();
                    containerIdRef.set(containerId);
                    logger.debug("Resuming existing container: {}", containerId);
                }
            }

            List<Path> relativeWorkingDirectoryFilesPaths = taskCommands.relativeWorkingDirectoryFilesPaths(true);
            boolean hasFilesToUpload = !ListUtils.isEmpty(relativeWorkingDirectoryFilesPaths);
            boolean hasFilesToDownload = !ListUtils.isEmpty(filesToDownload);
            boolean outputDirectoryEnabled = taskCommands.outputDirectoryEnabled();
            boolean needVolume = hasFilesToDownload || hasFilesToUpload || outputDirectoryEnabled;
            String filesVolumeName = null;
            var strategy = runContext.render(this.fileHandlingStrategy).as(FileHandlingStrategy.class).orElse(null);

            // Everything below that can leave a container behind (create or resume) must clean it up if it
            // throws — e.g. a raw Thread.interrupt() landing on a blocking Docker HTTP call here would otherwise
            // leak the container, since the attach/wait phase's cleanup finally hasn't been entered yet.
            try {
                // pull image only if we will create a new container
                if (containerId == null) {
                    var rTmpfs = runContext.render(this.tmpfs).asMap(String.class, String.class, additionalVars);
                    var validatedTmpfs = rTmpfs.isEmpty() ? Map.<String, String> of() : Tmpfs.mounts(
                        rTmpfs,
                        windowsToUnixPath(taskCommands.getWorkingDirectory().toString()),
                        strategy,
                        needVolume
                    );

                    var renderedPolicy = runContext.render(this.getPullPolicy()).as(PullPolicy.class).orElseThrow();
                    if (!PullPolicy.NEVER.equals(renderedPolicy)) {
                        pullImage(dockerClient, image, renderedPolicy, logger);
                    }

                    // we check, if killed during image pull.
                    checkKilled("Execution was killed during image pull.");

                    // create container
                    CreateContainerCmd container = configure(taskCommands, dockerClient, runContext, additionalVars, validatedTmpfs);
                    String mountSource = FileHandlingStrategy.MOUNT.equals(strategy) && taskCommands.getWorkingDirectory() != null
                        ? windowsToUnixPath(taskCommands.getWorkingDirectory().toString())
                        : null;
                    CreateContainerResponse exec;
                    try {
                        exec = container.exec();
                    } catch (DockerException e) {
                        if (isMissingBindSource(e, mountSource)) {
                            throw new IllegalStateException(missingMountSourceMessage(mountSource), e);
                        }
                        throw e;
                    }
                    containerId = exec.getId();
                    containerIdRef.set(containerId);

                    if (logger.isTraceEnabled()) {
                        logger.trace("Container created: {}", containerId);
                    }

                    // create a volume if we need to handle files
                    if (needVolume && FileHandlingStrategy.VOLUME.equals(strategy)) {
                        CreateVolumeCmd files = dockerClient.createVolumeCmd()
                            .withLabels(labels);
                        filesVolumeName = files.exec().getName();
                        if (logger.isTraceEnabled()) {
                            logger.trace("Volume created: {}", filesVolumeName);
                        }

                        String remotePath = windowsToUnixPath(taskCommands.getWorkingDirectory().toString());

                        // first, create an archive
                        Path fileArchive = runContext.workingDir().createFile("inputFiles.tar");
                        try (
                            FileOutputStream fos = new FileOutputStream(fileArchive.toString());
                            TarArchiveOutputStream out = new TarArchiveOutputStream(fos)
                        ) {
                            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX); // allow long file name
                            out.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX); // allow large archive name

                            for (Path file : relativeWorkingDirectoryFilesPaths) {
                                Path resolvedFile = runContext.workingDir().resolve(file);
                                TarArchiveEntry entry = out.createArchiveEntry(resolvedFile.toFile(), file.toString());
                                // Preserve POSIX permissions if supported
                                try {
                                    Set<PosixFilePermission> perms = Files.getPosixFilePermissions(resolvedFile);
                                    entry.setMode(UnixModeToPosixFilePermissions.fromPosixFilePermissions(perms));
                                } catch (UnsupportedOperationException | IOException ignore) {
                                    // Skipping unix file permission
                                }
                                out.putArchiveEntry(entry);
                                if (!Files.isDirectory(resolvedFile)) {
                                    try (InputStream fis = Files.newInputStream(resolvedFile)) {
                                        IOUtils.copy(fis, out);
                                    }
                                }
                                out.closeArchiveEntry();
                            }
                            out.finish();
                        }

                        // then send it to the container
                        try (InputStream is = new FileInputStream(fileArchive.toString())) {
                            CopyArchiveToContainerCmd copyArchiveToContainerCmd = dockerClient.copyArchiveToContainerCmd(containerId)
                                .withTarInputStream(is)
                                .withRemotePath(remotePath);
                            copyArchiveToContainerCmd.exec();
                        }

                        Files.delete(fileArchive);

                        // create the outputDir if needed
                        if (taskCommands.outputDirectoryEnabled()) {
                            CopyArchiveToContainerCmd copyArchiveToContainerCmd = dockerClient.copyArchiveToContainerCmd(containerId)
                                .withHostResource(taskCommands.getOutputDirectory().toString())
                                .withRemotePath(remotePath);
                            copyArchiveToContainerCmd.exec();
                        }
                    }

                    // we check, if killed before container start
                    checkKilled("Execution was killed before starting the container.");

                    // start container
                    dockerClient.startContainerCmd(containerId).exec();

                    List<String> renderedCommands = runContext.render(taskCommands.getCommands()).asList(String.class);

                    if (logger.isDebugEnabled()) {
                        logger.debug(
                            "Starting command with container id {} [{}]",
                            containerId,
                            TaskLogLineMatcher.redactEncryptedOutputs(String.join(" ", renderedCommands))
                        );
                    }
                } else {
                    // resumed path: do not re-create or start the container, just attach and wait
                    if (logger.isDebugEnabled()) {
                        logger.debug("Attaching to logs of container {}", containerId);
                    }
                    if (needVolume && FileHandlingStrategy.VOLUME.equals(strategy)) {
                        List<String> labelsList = labels.entrySet()
                            .stream()
                            .map(entry -> String.join("=", entry.getKey(), entry.getValue()))
                            .toList();
                        var volumes = dockerClient.listVolumesCmd()
                            .withFilter("label", labelsList).exec();
                        if (volumes.getVolumes() == null || volumes.getVolumes().isEmpty()) {
                            logger.error("No volume found for resumed container {}", containerId);
                            throw new TaskException(1, defaultLogConsumer);
                        } else {
                            var volume = volumes.getVolumes().get(0);
                            filesVolumeName = volume.getName();
                            logger.debug("Volume found with name {} for resumed container {}", filesVolumeName, containerId);
                        }
                    }

                }
            } catch (Exception e) {
                if (containerId != null) {
                    cleanupContainer(dockerClient, containerId, needVolume, strategy, filesVolumeName, renderedDelete, logger);
                }
                throw e;
            }

            final String runContainerId = containerId;

            if (!Boolean.TRUE.equals(runContext.render(wait).as(Boolean.class).orElseThrow())) {
                return TaskRunnerResult.<DockerTaskRunnerDetailResult> builder()
                    .exitCode(0)
                    .logConsumer(defaultLogConsumer)
                    .details(DockerTaskRunnerDetailResult.builder().containerId(runContainerId).build())
                    .build();
            }

            AtomicBoolean ended = new AtomicBoolean(false);

            try {
                dockerClient.logContainerCmd(runContainerId)
                    .withFollowStream(true)
                    .withStdErr(true)
                    .withStdOut(true)
                    .exec(new ResultCallback.Adapter<Frame>() {
                        private final Map<StreamType, StringBuilder> logBuffers = new HashMap<>();

                        @SneakyThrows
                        @Override
                        public void onNext(Frame frame) {
                            String frameStr = new String(frame.getPayload());

                            Matcher newLineMatcher = NEWLINE_PATTERN.matcher(frameStr);
                            logBuffers.computeIfAbsent(frame.getStreamType(), streamType -> new StringBuilder());

                            int lastIndex = 0;
                            while (newLineMatcher.find()) {
                                String fragment = newLineMatcher.group(0);
                                logBuffers.get(frame.getStreamType())
                                    .append(fragment);

                                StringBuilder logBuffer = logBuffers.get(frame.getStreamType());
                                this.send(logBuffer.toString(), frame.getStreamType() == StreamType.STDERR);
                                logBuffer.setLength(0);

                                lastIndex = newLineMatcher.end();
                            }

                            if (lastIndex < frameStr.length()) {
                                logBuffers.get(frame.getStreamType())
                                    .append(frameStr.substring(lastIndex));
                            }
                        }

                        private void send(String logBuffer, Boolean isStdErr) {
                            List.of(logBuffer.split("\n"))
                                .forEach(s -> defaultLogConsumer.accept(s, isStdErr));
                        }

                        @Override
                        public void onComplete() {
                            // Still flush last line even if there is no newline at the end
                            try {
                                logBuffers.entrySet().stream().filter(entry -> !entry.getValue().isEmpty()).forEach(throwConsumer(entry ->
                                {
                                    String log = entry.getValue().toString();
                                    this.send(log, entry.getKey() == StreamType.STDERR);
                                }));
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }

                            ended.set(true);
                            super.onComplete();
                        }
                    });

                WaitContainerResultCallback result = dockerClient.waitContainerCmd(runContainerId).start();

                Integer exitCode = result.awaitStatusCode();
                Await.await().forever().until(ended::get);

                if (exitCode != 0) {
                    TaskException failure = new TaskException(exitCode, defaultLogConsumer);
                    if (isContainerOomKilled(dockerClient, runContainerId, logger)) {
                        failure = new TaskException(
                            "A process in container '%s' was killed by the out-of-memory killer (exit code %d). Increase the Docker task runner memory.memory limit (or the host's available memory), or reduce the task's memory usage."
                                .formatted(runContainerId, exitCode),
                            exitCode,
                            defaultLogConsumer
                        );
                    }

                    if (FileHandlingStrategy.VOLUME.equals(strategy) && (filesVolumeName != null || !defaultLogConsumer.getOutputFiles().isEmpty())) {
                        try {
                            downloadOutputFiles(
                                runContainerId, dockerClient, runContext, taskCommands, hasFilesToDownload || outputDirectoryEnabled || !defaultLogConsumer.getOutputFiles().isEmpty()
                            );
                        } catch (IOException e) {
                            failure.setOutputFilesException(e);
                            failure.addSuppressed(e);
                            logger.warn("Unable to download output files after the command failed", e);
                        }
                    }

                    throw failure;
                } else if (logger.isDebugEnabled()) {
                    logger.debug("Command succeed with exit code {}", exitCode);
                }

                if (FileHandlingStrategy.VOLUME.equals(strategy) && (filesVolumeName != null || !defaultLogConsumer.getOutputFiles().isEmpty())) {
                    downloadOutputFiles(runContainerId, dockerClient, runContext, taskCommands, hasFilesToDownload || outputDirectoryEnabled || !defaultLogConsumer.getOutputFiles().isEmpty());
                }

                return TaskRunnerResult.<DockerTaskRunnerDetailResult> builder()
                    .exitCode(exitCode)
                    .logConsumer(defaultLogConsumer)
                    .details(DockerTaskRunnerDetailResult.builder().containerId(runContainerId).build())
                    .build();
            } finally {
                cleanupContainer(dockerClient, runContainerId, needVolume, strategy, filesVolumeName, renderedDelete, logger);
            }
        } catch (RuntimeException e) {
            if (isDockerSocketAccessError(e)) {
                throw new IllegalStateException(
                    dockerSocketNotAccessibleMessage(resolvedHost),
                    e
                );
            }
            throw e;
        }
    }

    static boolean isContainerOomKilled(InspectContainerResponse container) {
        return container != null
            && container.getState() != null
            && Boolean.TRUE.equals(container.getState().getOOMKilled());
    }

    private boolean isContainerOomKilled(DockerClient dockerClient, String containerId, Logger logger) {
        try {
            return isContainerOomKilled(dockerClient.inspectContainerCmd(containerId).exec());
        } catch (RuntimeException e) {
            logger.debug("Unable to inspect container '{}' for OOM termination; preserving the original exit-code failure.", containerId, e);
            return false;
        }
    }

    /**
     * Kills the running container (via the registered {@code onKill} runnable) and, if {@code renderedDelete}
     * is true, removes the container and its files volume. Clears the thread's interrupted flag beforehand so
     * these cleanup HTTP calls are not themselves rejected by a lingering interrupt, then restores it afterward.
     * <p>
     * Called both when the run is interrupted before reaching the attach/wait phase (setup-phase catch) and
     * during normal completion cleanup (attach/wait phase finally), so a container is never leaked regardless
     * of where in {@link #run} the interruption or failure occurs.
     */
    private void cleanupContainer(DockerClient dockerClient, String containerId, boolean needVolume, FileHandlingStrategy strategy, String filesVolumeName, Boolean renderedDelete,
        Logger logger) {
        // Clear the interrupted flag so Docker HTTP cleanup calls are not rejected.
        boolean wasInterrupted = Thread.interrupted();
        try {
            kill();

            if (Boolean.TRUE.equals(renderedDelete)) {
                dockerClient.removeContainerCmd(containerId).exec();
                if (logger.isTraceEnabled()) {
                    logger.trace("Container deleted: {}", containerId);
                }

                if (needVolume && FileHandlingStrategy.VOLUME.equals(strategy) && filesVolumeName != null) {
                    dockerClient.removeVolumeCmd(filesVolumeName).exec();

                    if (logger.isTraceEnabled()) {
                        logger.trace("Volume deleted: {}", filesVolumeName);
                    }
                }
            }
        } catch (Exception ignored) {

        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static boolean isDockerSocketAccessError(final Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;

        while (current != null && visited.add(current)) {
            if (current instanceof NoSuchFileException) {
                return true;
            }

            String message = current.getMessage();
            if (message != null) {
                String normalizedMessage = message.toLowerCase(Locale.ROOT);
                if (DOCKER_SOCKET_ERROR_MESSAGES.stream().anyMatch(pattern -> normalizedMessage.contains(pattern.toLowerCase(Locale.ROOT)))) {
                    return true;
                }
            }

            current = current.getCause();
        }

        return false;
    }

    // A structured bind mount, unlike a legacy bind, makes the daemon reject a missing source instead of silently creating an empty directory.
    static Mount workingDirectoryMount(final String path) {
        return new Mount()
            .withType(MountType.BIND)
            .withSource(path)
            .withTarget(path)
            .withReadOnly(false);
    }

    static boolean isMissingBindSource(final Throwable throwable, @Nullable final String source) {
        if (source == null) {
            return false;
        }

        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;

        while (current != null && visited.add(current)) {
            String message = current.getMessage();
            if (message != null && message.contains(MISSING_BIND_SOURCE_MESSAGE) && message.contains(source)) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    private static String missingMountSourceMessage(final String source) {
        return ("Unable to create the Docker container because the MOUNT working directory '%s' does not exist on the Docker daemon host. "
            + "The MOUNT file handling strategy requires the Docker daemon to access the worker task temporary directory at the same absolute path. "
            + "When Kestra runs in a container, bind-mount 'kestra.tasks.tmp-dir.path' from the Docker host at that same path, for example '/tmp/kestra-wd:/tmp/kestra-wd'. "
            + "If the Docker daemon cannot access the worker filesystem, use the VOLUME file handling strategy instead.").formatted(source);
    }

    // The product tour matches the first sentence verbatim, see ui/src/components/onboarding/tour/tourDocker.ts.
    static String dockerSocketNotAccessibleMessage(final String resolvedHost) {
        return "Docker execution failed because Docker socket is not accessible.\n\n" +
            "Fix:\n" +
            "- Mount docker socket:\n" +
            "  -v /var/run/docker.sock:/var/run/docker.sock\n" +
            "- OR use Process runner:\n" +
            "  taskRunner:\n" +
            "    type: io.kestra.plugin.core.runner.Process\n\n" +
            "Tried Docker host: " + resolvedHost;
    }

    /**
     * Syncs the container working directory back into the local working directory after the command has run.
     * <p>
     * A files volume is created as soon as the task uploads input files, so this sync runs even for a task that
     * declares no output. That is intentional: besides collecting declared outputs, the sync is what lets a
     * subsequent run reusing the same working directory (e.g. a {@code WorkingDirectory} task passing files between
     * its subtasks) see what was produced here — the container volume itself is not shared across runs.
     * <p>
     * On a large or flaky working directory the archive stream can be truncated
     * ({@code org.apache.hc.core5.http.TruncatedChunkException}, an {@link IOException}). When the task declared
     * outputs we surface the failure — the caller is waiting for those files. When it declared none, the download is
     * only a best-effort working-directory sync, so we log and continue rather than fail an otherwise successful run.
     *
     * @param outputsDeclared whether the task declared or announced output files, or enabled the output directory
     */
    private void downloadOutputFiles(String execId, DockerClient dockerClient, RunContext runContext, TaskCommands taskCommands, boolean outputsDeclared) throws IOException {
        Set<Path> announcedFiles = new HashSet<>();
        for (String filename : taskCommands.getLogConsumer().getOutputFiles()) {
            if (filename == null) {
                throw new IOException("Announced output file paths must not be null.");
            }
            try {
                announcedFiles.add(Path.of(filename).normalize());
            } catch (InvalidPathException e) {
                throw new IOException("Announced output file has an invalid path.", e);
            }
        }
        CopyArchiveFromContainerCmd copyArchiveFromContainerCmd = dockerClient.copyArchiveFromContainerCmd(execId, windowsToUnixPath(taskCommands.getWorkingDirectory().toString()));
        try (InputStream is = copyArchiveFromContainerCmd.exec(); TarArchiveInputStream tar = new TarArchiveInputStream(is)) {
            extractOutputFiles(tar, runContext, announcedFiles);
        } catch (IOException e) {
            if (outputsDeclared) {
                throw e;
            }
            runContext.logger().warn("Unable to sync the working directory back from the container; the task declares no output files, so continuing without failing the run.", e);
        }
    }

    static void extractOutputFiles(TarArchiveInputStream tar, RunContext runContext, Set<Path> announcedFiles) throws IOException {
        Set<Path> pendingFiles = new HashSet<>(announcedFiles);
        Path staging = null;
        boolean dynamic = !announcedFiles.isEmpty();
        try (var root = dynamic ? FilesService.openSecureDirectory(runContext.workingDir().path()) : null) {
            if (dynamic) {
                staging = Files.createTempDirectory(runContext.workingDir().path().toAbsolutePath().normalize().getParent(), "kestra-extract-");
            }
            try (var staged = dynamic ? FilesService.openSecureDirectory(staging) : null) {
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    Path relative = runContext.workingDir().path().getFileSystem().getPath(entry.getName().substring(runContext.workingDir().id().length() + 1));
                    if (relative.isAbsolute()) {
                        throw new IOException("Container output paths must be relative.");
                    }
                    for (Path part : relative) {
                        if (part.toString().equals("..")) {
                            throw new IOException("Container output paths must not contain parent traversal.");
                        }
                    }
                    relative = relative.normalize();
                    if (relative.toString().isEmpty()) {
                        continue;
                    }
                    boolean directory = entry.isDirectory() && entry.getLinkFlag() == TarConstants.LF_DIR;
                    boolean regular = entry.getLinkFlag() == TarConstants.LF_NORMAL || entry.getLinkFlag() == TarConstants.LF_OLDNORM ||
                        entry.getLinkFlag() == TarConstants.LF_CONTIG || entry.isSparse();
                    if (!directory && !regular) {
                        Path unsupported = relative;
                        if (announcedFiles.stream().anyMatch(path -> path.startsWith(unsupported))) {
                            throw new IOException("Announced output files must not use non-regular archive entries: '%s'.".formatted(relative));
                        }
                        continue;
                    }
                    if (directory && announcedFiles.contains(relative)) {
                        throw new IOException("Announced output file '%s' must be a regular archive file.".formatted(relative));
                    }
                    if (dynamic) {
                        extractEntry(tar, entry, directory, root, relative, staged, staging);
                    } else {
                        Path target = runContext.workingDir().path().resolve(relative);
                        if (directory) {
                            Files.createDirectories(target);
                        } else {
                            Files.createDirectories(target.getParent());
                            Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING);
                            try {
                                Files.setPosixFilePermissions(target, UnixModeToPosixFilePermissions.toPosixPermissions(entry.getMode()));
                            } catch (UnsupportedOperationException | IOException ignored) {
                                // Preserve ordinary downloads on filesystems without POSIX permissions.
                            }
                        }
                    }
                    if (!directory) {
                        pendingFiles.remove(relative);
                    }
                }
            }
            if (!pendingFiles.isEmpty()) {
                throw new IOException("Announced output files were not returned by Docker: %s.".formatted(pendingFiles));
            }
        } finally {
            if (staging != null) {
                try (var paths = Files.walk(staging)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                } catch (IOException | UncheckedIOException e) {
                    runContext.logger().warn("Unable to remove output extraction staging directory '{}'", staging, e);
                }
            }
        }
    }

    private static void extractEntry(InputStream input, TarArchiveEntry entry, boolean isDirectory, SecureDirectoryStream<Path> parent,
        Path relative, SecureDirectoryStream<Path> staged, Path staging) throws IOException {
        if (relative.getNameCount() > 1) {
            try (var child = openOrCreateDirectory(parent, relative.getName(0), staged, staging)) {
                extractEntry(input, entry, isDirectory, child, relative.subpath(1, relative.getNameCount()), staged, staging);
            }
        } else if (isDirectory) {
            try (var ignored = openOrCreateDirectory(parent, relative, staged, staging)) {
            }
        } else {
            Path temporary = Files.createTempFile(staging, "file-", null).getFileName();
            try (
                var channel = staged.newByteChannel(temporary, Set.of(StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS));
                var output = Channels.newOutputStream(channel)
            ) {
                input.transferTo(output);
            }
            try {
                var permissions = staged.getFileAttributeView(temporary, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                if (permissions != null) {
                    permissions.setPermissions(UnixModeToPosixFilePermissions.toPosixPermissions(entry.getMode()));
                }
            } catch (UnsupportedOperationException | IOException ignored) {
                // Match existing best-effort permission preservation on non-POSIX filesystems.
            }
            staged.move(temporary, parent, relative);
        }
    }

    private static SecureDirectoryStream<Path> openOrCreateDirectory(SecureDirectoryStream<Path> parent, Path name,
        SecureDirectoryStream<Path> staged, Path staging) throws IOException {
        try {
            return parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            Path temporary = Files.createDirectory(staging.resolve(IdUtils.create())).getFileName();
            try {
                staged.move(temporary, parent, name);
            } catch (FileAlreadyExistsException | DirectoryNotEmptyException ignored) {
                // A concurrent creator must still pass the no-follow directory open below.
            }
            return parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
        }
    }

    /**
     * Kill the container immediately or attempts to gracefully stop the specified Docker container if a `killGracePeriod` is set.
     * See <a href="https://docs.docker.com/reference/cli/docker/container/stop/">{@code docker container stop}</a>.
     *
     * @param dockerClient client for the Docker Engine API
     * @param containerId container to kill
     * @param logger standard logger
     */
    private void kill(final DockerClient dockerClient, final String containerId, final Logger logger) {
        try {
            InspectContainerResponse inspect = dockerClient.inspectContainerCmd(containerId).exec();
            if (Boolean.TRUE.equals(inspect.getState().getRunning())) {
                if (killGracePeriod.isPositive()) {
                    dockerClient.stopContainerCmd(containerId).withTimeout((int) killGracePeriod.toSeconds()).exec();
                } else {
                    dockerClient.killContainerCmd(containerId).exec();
                }

                if (logger.isTraceEnabled()) {
                    logger.trace("Container was killed.");
                }
            }
        } catch (NotFoundException ignore) {
            // silently ignore - container does not exist anymore
        } catch (Exception e) {
            logger.error("Failed to kill running container.", e);
        }
    }

    @Override
    public Map<String, Object> runnerAdditionalVars(RunContext runContext, TaskCommands taskCommands) {
        Map<String, Object> vars = new HashMap<>();
        vars.put(ScriptService.VAR_WORKING_DIR, taskCommands.getWorkingDirectory());

        if (taskCommands.outputDirectoryEnabled()) {
            vars.put(ScriptService.VAR_OUTPUT_DIR, taskCommands.getOutputDirectory());
        }

        return vars;
    }

    private DockerClient dockerClient(RunContext runContext, String image, String host) throws IOException, IllegalVariableEvaluationException {
        DefaultDockerClientConfig.Builder dockerClientConfigBuilder = DefaultDockerClientConfig.createDefaultConfigBuilder()
            .withDockerHost(host);

        if (this.getConfig() != null || this.getCredentials() != null) {
            Path config = DockerService.createConfig(
                runContext,
                this.getConfig(),
                this.getCredentials() != null ? List.of(this.getCredentials()) : null,
                image
            );

            dockerClientConfigBuilder.withDockerConfig(config.toFile().getAbsolutePath());
        }

        DockerClientConfig dockerClientConfig = dockerClientConfigBuilder.build();

        return DockerService.client(dockerClientConfig);
    }

    private CreateContainerCmd configure(TaskCommands taskCommands, DockerClient dockerClient, RunContext runContext, Map<String, Object> additionalVars,
        Map<String, String> validatedTmpfs) throws IllegalVariableEvaluationException, IOException {
        boolean volumesEnabled = runContext.<Boolean> pluginConfiguration(VOLUME_ENABLED_CONFIG).orElse(false);

        Path workingDirectory = taskCommands.getWorkingDirectory();
        String image = runContext.render(this.image, additionalVars);

        CreateContainerCmd container = dockerClient.createContainerCmd(image)
            .withLabels(ScriptService.labels(runContext, "kestra.io/"));

        HostConfig hostConfig = new HostConfig();

        container.withEnv(
            this.env(runContext, taskCommands)
                .entrySet()
                .stream()
                .map(r -> r.getKey() + "=" + r.getValue())
                .toList()
        );

        if (workingDirectory != null) {
            container.withWorkingDir(windowsToUnixPath(workingDirectory.toAbsolutePath().toString()));
        }

        if (this.getUser() != null) {
            container.withUser(runContext.render(this.getUser(), additionalVars));
        }

        if (this.getEntryPoint() != null) {
            container.withEntrypoint(runContext.render(this.getEntryPoint(), additionalVars));
        }

        if (this.getExtraHosts() != null) {
            hostConfig.withExtraHosts(
                runContext.render(this.getExtraHosts(), additionalVars)
                    .toArray(String[]::new)
            );
        }

        if (this.getDns() != null) {
            String[] dnsServers = runContext.render(this.getDns(), additionalVars)
                .stream()
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toArray(String[]::new);
            if (dnsServers.length > 0) {
                hostConfig.withDns(dnsServers);
            }
        }

        if (FileHandlingStrategy.MOUNT.equals(runContext.render(this.fileHandlingStrategy).as(FileHandlingStrategy.class).orElse(null)) && workingDirectory != null) {
            hostConfig.withMounts(List.of(workingDirectoryMount(windowsToUnixPath(workingDirectory.toString()))));
        }
        if (volumesEnabled && this.getVolumes() != null) {
            hostConfig.withBinds(
                runContext.render(this.getVolumes())
                    .stream()
                    .map(Bind::parse)
                    .toList()
            );
        }
        if (!validatedTmpfs.isEmpty()) {
            hostConfig.withTmpFs(validatedTmpfs);
        }

        if (this.getDeviceRequests() != null) {
            hostConfig.withDeviceRequests(
                this
                    .getDeviceRequests()
                    .stream()
                    .map(
                        throwFunction(
                            deviceRequest -> new com.github.dockerjava.api.model.DeviceRequest()
                                .withDriver(runContext.render(deviceRequest.getDriver()).as(String.class).orElse(null))
                                .withCount(runContext.render(deviceRequest.getCount()).as(Integer.class).orElse(null))
                                .withDeviceIds(runContext.render(deviceRequest.getDeviceIds()).asList(String.class))
                                .withCapabilities(runContext.render(deviceRequest.getCapabilities()).asList(List.class))
                                .withOptions(runContext.render(deviceRequest.getOptions()).asMap(String.class, String.class))
                        )
                    )
                    .toList()
            );
        }

        if (this.getCpu() != null && this.getCpu().getCpus() != null) {
            Double cpuValue = runContext.render(this.getCpu().getCpus()).as(Double.class).orElseThrow();
            hostConfig.withNanoCPUs((long) (cpuValue * 1_000_000_000L));
        }

        if (this.getMemory() != null) {
            if (this.getMemory().getMemory() != null) {
                hostConfig.withMemory(convertBytes(runContext.render(this.getMemory().getMemory()).as(String.class).orElse(null)));
            }

            if (this.getMemory().getMemorySwap() != null) {
                hostConfig.withMemorySwap(convertBytes(runContext.render(this.getMemory().getMemorySwap()).as(String.class).orElse(null)));
            }

            if (this.getMemory().getMemorySwappiness() != null) {
                hostConfig.withMemorySwappiness(convertBytes(runContext.render(this.getMemory().getMemorySwappiness()).as(String.class).orElse(null)));
            }

            if (this.getMemory().getMemoryReservation() != null) {
                hostConfig.withMemoryReservation(convertBytes(runContext.render(this.getMemory().getMemoryReservation()).as(String.class).orElse(null)));
            }

            if (this.getMemory().getKernelMemory() != null) {
                hostConfig.withKernelMemory(convertBytes(runContext.render(this.getMemory().getKernelMemory()).as(String.class).orElse(null)));
            }

            if (this.getMemory().getOomKillDisable() != null) {
                hostConfig.withOomKillDisable(runContext.render(this.getMemory().getOomKillDisable()).as(Boolean.class).orElse(null));
            }
        }

        if (this.getShmSize() != null) {
            hostConfig.withShmSize(convertBytes(runContext.render(this.getShmSize())));
        }

        if (this.getPrivileged() != null) {
            hostConfig.withPrivileged(runContext.render(this.getPrivileged()).as(Boolean.class).orElseThrow());
        }

        if (this.getNetworkMode() != null) {
            hostConfig.withNetworkMode(runContext.render(this.getNetworkMode(), additionalVars));
        }

        if (this.getPortBindings() != null) {
            hostConfig.withPortBindings(
                runContext.render(this.getPortBindings(), additionalVars)
                    .stream()
                    .map(PortBinding::parse)
                    .toList()
            );
        }

        return container
            .withHostConfig(hostConfig)
            .withCmd(runContext.render(taskCommands.getCommands()).asList(String.class))
            .withAttachStderr(true)
            .withAttachStdout(true);
    }

    private static Long convertBytes(String bytes) {
        return READABLE_BYTES_TYPE_CONVERTER.convert(bytes, Number.class)
            .orElseThrow(() -> new IllegalArgumentException("Invalid size with value '" + bytes + "'"))
            .longValue();
    }

    private void pullImage(DockerClient dockerClient, String image, PullPolicy policy, Logger logger) {
        var reference = DockerService.parseImageReference(image);

        if (policy.equals(PullPolicy.IF_NOT_PRESENT)) {
            try {
                dockerClient.inspectImageCmd(image).exec();
                return;
            } catch (NotFoundException ignored) {

            }
        }

        // pullImageCmd without the tag (= repository) to avoid being redundant with withTag below
        // and prevent errors with Podman trying to pull "image:tag:tag"
        try (var pull = dockerClient.pullImageCmd(reference.repos)) {
            RetryUtils.<Boolean, InternalServerErrorException> of(
                Exponential.builder()
                    .delayFactor(2.0)
                    .interval(Duration.ofSeconds(5))
                    .maxInterval(Duration.ofSeconds(120))
                    .maxAttempts(5)
                    .build()
            ).run(
                (bool, throwable) -> throwable instanceof InternalServerErrorException ||
                    throwable.getCause() instanceof ConnectionClosedException,
                () ->
                {
                    pull
                        .withTag(reference.tag)
                        .exec(new PullImageResultCallback())
                        .awaitCompletion();

                    if (logger.isTraceEnabled()) {
                        logger.trace("Image pulled [{}:{}]", reference.repos, reference.tag);
                    }

                    return true;
                }
            );
        }
    }

    @SuperBuilder
    @Getter
    public static class DockerTaskRunnerDetailResult extends TaskRunnerDetailResult {
        private String containerId;
    }

    public enum FileHandlingStrategy {
        MOUNT,
        VOLUME
    }
}
