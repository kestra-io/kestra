package io.kestra.core.storages;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.google.common.annotations.VisibleForTesting;

import io.kestra.core.models.executions.Execution;
import io.kestra.core.models.executions.TaskRun;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.namespaces.NamespaceInterface;
import io.kestra.core.utils.FileUtils;
import io.kestra.core.utils.Hashing;
import io.kestra.core.utils.Slugify;
import io.kestra.core.utils.WindowsUtils;
import io.kestra.plugin.core.flow.Subflow;
import io.kestra.plugin.core.trigger.Flow;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;

/**
 * Context used for storing and retrieving data from Kestra's internal storage.
 */
@Getter
public class StorageContext {

    public static final String KESTRA_SCHEME = "kestra";
    public static final String KESTRA_PROTOCOL = KESTRA_SCHEME + "://";
    public static final String PREFIX_MESSAGES = "/_messages";

    static final Pattern NAMESPACE_ID = Pattern.compile(NamespaceInterface.ID_PATTERN);

    /**
     * Whether {@code uri} uses the Kestra storage scheme.
     */
    public static boolean isKestraScheme(URI uri) {
        return uri != null && uri.getScheme() != null && uri.getScheme().equalsIgnoreCase(KESTRA_SCHEME);
    }

    /**
     * Storage path of {@code uri}. A Kestra authority is the first path segment, so
     * {@code kestra://namespace/file} and legacy {@code kestra:///namespace/file} are the same key.
     * Any other scheme keeps {@link URI#getPath()}.
     *
     * @throws IllegalArgumentException when a Kestra URI is opaque, or has a user-info, a port, or {@code :} or {@code @} in its authority
     */
    public static String logicalPath(URI uri) {
        if (uri == null) {
            return "/";
        }
        if (!isKestraScheme(uri)) {
            return uri.getPath() == null ? "" : uri.getPath();
        }
        if (uri.isOpaque() || uri.getPath() == null) {
            throw new IllegalArgumentException("Invalid Kestra storage URI '%s'.".formatted(uri));
        }
        if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
            throw new IllegalArgumentException("Invalid Kestra storage URI '%s'.".formatted(uri));
        }
        String authority = uri.getAuthority();
        if (authority != null && !authority.isEmpty()) {
            if (authority.indexOf(':') >= 0 || authority.indexOf('@') >= 0) {
                throw new IllegalArgumentException("Invalid Kestra storage URI '%s'.".formatted(uri));
            }
            return "/" + authority + uri.getPath();
        }
        return uri.getPath();
    }

    /**
     * Canonical Kestra URI {@code kestra://<first-segment>/<rest>}. A path with no first segment stays {@code kestra:///<path>}.
     *
     * @param absolutePath decoded absolute storage path, with or without a leading slash
     * @throws IllegalArgumentException when the path is not a legal URI, or its first segment contains {@code :} or {@code @}
     */
    public static URI toKestraUri(String absolutePath) {
        if (absolutePath == null || absolutePath.isEmpty()) {
            absolutePath = "/";
        }
        absolutePath = absolutePath.replace('\\', '/');
        if (!absolutePath.startsWith("/")) {
            absolutePath = "/" + absolutePath;
        }
        String rest = absolutePath.substring(1);
        int slash = rest.indexOf('/');
        String first = slash < 0 ? rest : rest.substring(0, slash);
        // ':' and '@' are authority grammar, and the five-argument constructor does not escape them.
        // logicalPath rejects that URI on read, so refuse it here instead of writing a key that cannot be opened.
        if (first.indexOf(':') >= 0 || first.indexOf('@') >= 0) {
            throw new IllegalArgumentException("Invalid Kestra storage path '%s'.".formatted(absolutePath));
        }
        try {
            if (first.isEmpty()) {
                // Root and extra leading slashes have no segment to put in the authority.
                // An empty authority keeps the whole path in getPath(), which is kestra:///<path>.
                return new URI(KESTRA_SCHEME, "", absolutePath, null, null);
            }
            String tail = slash < 0 ? null : rest.substring(slash);
            // Five-argument constructor: a namespace segment may contain '_' or a trailing '-',
            // which the host constructor rejects.
            return new URI(KESTRA_SCHEME, first, tail, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid Kestra storage path '%s'.".formatted(absolutePath), e);
        }
    }

    /**
     * {@link #toKestraUri(String)} of {@link #logicalPath(URI)}, or {@code uri} when it is not a Kestra URI.
     */
    public static URI toKestraUri(URI uri) {
        if (!isKestraScheme(uri)) {
            return uri;
        }
        return toKestraUri(logicalPath(uri));
    }

    /**
     * Legacy {@code kestra:///} form whose {@link URI#getPath()} is the full storage key.
     * Released storage plugins still resolve objects from {@link URI#getPath()} alone.
     */
    public static URI legacyKestraUri(URI uri) {
        if (!isKestraScheme(uri)) {
            return uri;
        }
        String path = logicalPath(uri);
        if (path.isEmpty()) {
            path = "/";
        }
        try {
            return new URI(KESTRA_SCHEME, "", path, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid Kestra storage path '%s'.".formatted(path), e);
        }
    }

    /** Per-flow subdir that holds execution storage. */
    public static final String EXECUTIONS_DIR_NAME = "executions";
    public static final String STATES_DIR_NAME = "states";
    public static final String CACHE_DIR_NAME = "cache";

    /** Prefix of namespace-level metadata directories ({@code _files}, {@code _kv}, …). */
    public static final String RESERVED_NAMESPACE_DIR_PREFIX = "_";

    // only these set namespace, flowId and executionId from the engine, a plugin trigger output could carry the same keys
    private static final Set<String> EXECUTION_TRIGGER_TYPES = Set.of(Flow.class.getName(), Subflow.class.getName());

    // /{namespace}/_files
    static final String PREFIX_FORMAT_NAMESPACE_FILE = "/%s/_files";
    // /{namespace}/_kv
    static final String PREFIX_FORMAT_KV = "/%s/_kv";
    // /{namespace}/{flow-id}
    static final String PREFIX_FORMAT_FLOWS = "/%s/%s";
    // /{namespace}/{flow-id}/executions/{execution-id}
    static final String PREFIX_FORMAT_EXECUTIONS = "/%s/%s/executions/%s";
    // /{namespace}/{flow-id}/executions/{execution-id}/tasks/{task-id}/{task-run-id}
    static final String PREFIX_FORMAT_TASK = "/%s/%s/executions/%s/tasks/%s/%s";
    // /{namespace}/{flow-id}/executions/{execution-id}/trigger/{trigger-id}
    static final String PREFIX_FORMAT_TRIGGER = "/%s/%s/executions/%s/trigger/%s";
    // /{namespace}/{flow-id}/executions/{execution-id}/inputs/{input-name}/{file-name}
    static final String PREFIX_FORMAT_INPUTS = "/%s/%s/executions/%s/inputs/%s/%s";
    // /{namespace}/{flow-id}/{cache-id}/cache/{object-id}/cache.zip
    static final String PREFIX_FORMAT_CACHE_OBJECT = "/%s/%s/%s/cache/%s/cache.zip";
    // /{namespace}/{flow-id}/{cache-id}/cache/cache.zip
    static final String PREFIX_FORMAT_CACHE = "/%s/%s/%s/cache/cache.zip";

    /**
     * {@code kestra://<namespace-as-path>/} — namespace root, flow dirs as direct children.
     */
    public static URI namespaceRootUri(@NotNull String namespace) {
        requireNoEmptySegment(namespace);
        return toKestraUri("/" + namespaceAsPath(namespace) + "/");
    }

    /**
     * {@code kestra://<namespace-as-path>/<flow-slug>/executions/} — a flow's executions subdir.
     */
    public static URI executionsRootUri(@NotNull String namespace, @NotNull String flowId) {
        Objects.requireNonNull(flowId, "flowId");
        requireNoEmptySegment(namespace);
        return toKestraUri("/" + namespaceAsPath(namespace) + "/" + Slugify.of(flowId) + "/" + EXECUTIONS_DIR_NAME + "/");
    }

    /**
     * Returns a decoded storage path as the storage resolves it, with backslashes turned into separators, colons
     * dropped and empty and {@code .} segments removed, so that an access check sees the object that will be reached.
     *
     * @throws IllegalArgumentException if the path has a parent directory segment once resolved, such as {@code ..:}
     */
    public static String canonicalPath(String path) {
        String unixPath = WindowsUtils.windowsToUnixPath(path);
        if (FileUtils.isParentTraversal(unixPath)) {
            throw new IllegalArgumentException("The storage path '%s' must not contain parent directory traversal.".formatted(path));
        }
        return Arrays.stream(unixPath.split("/"))
            .filter(segment -> !segment.isEmpty() && !".".equals(segment))
            .collect(Collectors.joining("/", "/", ""));
    }

    /**
     * Static counterpart of {@link #getNamespaceAsPath()}.
     */
    public static String namespaceAsPath(@NotNull String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        return namespace.replace(".", "/");
    }

    /**
     * Guards the paths made of the namespace alone, where a namespace with an empty segment such as {@code team.}
     * would share its objects with {@code team}. Paths that hold an execution id are unique and need no guard, so
     * the data of existing executions stays readable and purgeable.
     *
     * @throws IllegalArgumentException if the namespace has an empty segment.
     */
    private static void requireNoEmptySegment(String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        if (namespace.startsWith(".") || namespace.endsWith(".") || namespace.contains("..")) {
            throw new IllegalArgumentException(
                "The namespace '%s' cannot be used as a storage path: it must not start or end with a dot or contain consecutive dots.".formatted(namespace)
            );
        }
    }

    /**
     * Lists every namespace the given storage path may belong to, as each leading run of segments is a possible
     * namespace: a namespace can contain words such as {@code executions}, so the path alone is ambiguous.
     * Checking all of them is the only way to never miss the real one. The full path is one of them, as the folder of a
     * namespace can be accessed directly, unless it cannot be a namespace id: it is most often a file.
     */
    public static List<String> candidateNamespaces(URI path) {
        String[] segments = Arrays.stream(logicalPath(path).split("/")).filter(s -> !s.isEmpty()).toArray(String[]::new);
        List<String> namespaces = new ArrayList<>(segments.length);
        for (int end = 1; end <= segments.length; end++) {
            String namespace = String.join(".", Arrays.copyOfRange(segments, 0, end));
            if (end < segments.length || NAMESPACE_ID.matcher(namespace).matches()) {
                namespaces.add(namespace);
            }
        }
        return namespaces;
    }

    /**
     * Gets the storage path prefix of the execution that triggered the current one (parent of a subflow, upstream
     * of a flow trigger), read from the {@code trigger} variable of a run context.
     *
     * @return the prefix, or {@code null} when the current execution was not triggered by another execution.
     */
    @Nullable
    public static String triggeringExecutionPrefix(Map<String, Object> variables) {
        if (
            !(variables.get("trigger") instanceof Map<?, ?> trigger)
                || !(trigger.get("_context") instanceof Map<?, ?> triggerContext)
                || !EXECUTION_TRIGGER_TYPES.contains(triggerContext.get("type"))
                || !(trigger.get("namespace") instanceof String namespace)
                || !(trigger.get("flowId") instanceof String flowId)
                || !(trigger.get("executionId") instanceof String executionId)
        ) {
            return null;
        }
        return canonicalPath(namespaceAsPath(namespace)) + "/" + Slugify.of(flowId) + "/" + EXECUTIONS_DIR_NAME + "/" + executionId + "/";
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given {@link TaskRun}.
     */
    public static StorageContext forTask(TaskRun taskRun) {
        return new StorageContext.Task(
            taskRun.getTenantId(),
            taskRun.getNamespace(),
            taskRun.getFlowId(),
            taskRun.getExecutionId(),
            taskRun.getTaskId(),
            taskRun.getId(),
            taskRun.getValue()
        );
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given {@link FlowId}.
     */
    public static StorageContext forFlow(FlowId flow) {
        return new StorageContext(flow.getTenantId(), flow.getNamespace(), flow.getId());
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given {@link Execution}.
     */
    public static StorageContext forExecution(Execution execution) {
        return forExecution(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), execution.getId());
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given Execution.
     */
    public static StorageContext forExecution(@Nullable String tenantId,
        String namespace,
        String flowId,
        String executionId) {
        return new StorageContext(tenantId, namespace, flowId, executionId);
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given {@link Execution} and input.
     */
    public static StorageContext.Input forInput(Execution execution,
        String inputName,
        String fileName) {
        return new StorageContext.Input(execution.getTenantId(), execution.getNamespace(), execution.getFlowId(), execution.getId(), inputName, fileName);
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given Task.
     */
    public static StorageContext.Task forTask(@Nullable String tenantId,
        String namespace,
        String flowId,
        String executionId,
        String taskId,
        String taskRunId,
        @Nullable String taskRunValue) {
        return new StorageContext.Task(tenantId, namespace, flowId, executionId, taskId, taskRunId, taskRunValue);
    }

    /**
     * Factory method for constructing a new {@link StorageContext} scoped to a given Trigger.
     */
    public static StorageContext.Trigger forTrigger(@Nullable String tenantId,
        String namespace,
        String flowId,
        String executionId,
        String triggerId) {
        return new StorageContext.Trigger(tenantId, namespace, flowId, executionId, triggerId);
    }

    private final String tenantId;
    private final String namespace;
    private final String flowId;
    private final String executionId;

    @VisibleForTesting
    public StorageContext() {
        this.tenantId = null;
        this.namespace = null;
        this.flowId = null;
        this.executionId = null;
    }

    private StorageContext(final @Nullable String tenantId,
        final String namespace,
        final String flowId) {
        this.tenantId = tenantId;
        this.namespace = Objects.requireNonNull(namespace, "namespace cannot be null");
        this.flowId = Objects.requireNonNull(flowId, "flowId cannot be null");
        this.executionId = null;
    }

    private StorageContext(final @Nullable String tenantId,
        final String namespace,
        final String flowId,
        final String executionId) {
        this.tenantId = tenantId;
        this.namespace = Objects.requireNonNull(namespace, "namespace cannot be null");
        this.flowId = Objects.requireNonNull(flowId, "flowId cannot be null");
        this.executionId = Objects.requireNonNull(executionId, "executionId cannot be null");
    }

    public static Optional<String> extractExecutionId(URI path) {
        Pattern pattern = Pattern.compile("^/(.+)/executions/([^/]+)/", Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(logicalPath(path));

        if (!matcher.find() || matcher.group(2).isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(matcher.group(2));
    }

    /**
     * Tells whether the path points inside the storage folder of the given execution.
     */
    public static boolean isInExecutionStorage(Execution execution, URI path) {
        String executionPrefix = logicalPath(forExecution(execution).getExecutionStorageURI()) + "/";
        return logicalPath(path).startsWith(executionPrefix);
    }

    /**
     * Tells whether the path is under the namespace files prefix of the given namespace, without parent traversal.
     * <p>
     * This only checks the prefix: a child namespace named {@code _files} stores its flows under the same one, so
     * the file must still be resolved through {@link Namespace}.
     */
    public static boolean isInNamespaceFiles(String namespace, URI path) {
        if (path.getPath() == null) {
            return false;
        }
        String logicalPath = logicalPath(path);
        return !FileUtils.isParentTraversal(logicalPath)
            && logicalPath.startsWith(String.format(PREFIX_FORMAT_NAMESPACE_FILE, namespaceAsPath(namespace)) + "/");
    }

    /**
     * Gets the storage URI of the given cacheID, and optionally the given objectID.
     *
     * @param cacheId the ID of the cache.
     * @param objectId the ID object cached object (optional).
     * @return the URI
     */
    public URI getCacheURI(final String cacheId, @Nullable final String objectId) {
        Objects.requireNonNull(cacheId, "Cannot create URI with id null");
        requireNoEmptySegment(getNamespace());

        final String prefix;
        if (objectId == null) {
            prefix = String.format(
                PREFIX_FORMAT_CACHE,
                getNamespaceAsPath(),
                Slugify.of(getFlowId()),
                Slugify.of(cacheId)
            );
        } else {
            String hashedObjectId = Hashing.hashToString(objectId);
            prefix = String.format(
                PREFIX_FORMAT_CACHE_OBJECT,
                getNamespaceAsPath(),
                Slugify.of(getFlowId()),
                Slugify.of(cacheId),
                hashedObjectId
            );
        }
        return URI.create(prefix);
    }

    public String getNamespaceAsPath() {
        return namespaceAsPath(getNamespace());
    }

    /**
     * Gets the storage prefix for the given state store ID.
     *
     * @param id the primary ID of the state.
     * @param isNamespace specify whether the state is on namespace or flow level.
     * @param value the secondary ID (e.g., the runTaskValue).
     * @return the storage prefix.
     */
    public String getStateStorePrefix(String id, Boolean isNamespace, String value) {
        requireNoEmptySegment(getNamespace());
        ArrayList<String> paths = new ArrayList<>(List.of(getNamespaceAsPath()));

        if (!isNamespace) {
            paths.add(Slugify.of(getFlowId()));
        }

        paths.add(STATES_DIR_NAME);

        if (id != null) {
            paths.add(id);
        }

        if (value != null) {
            paths.add(Hashing.hashToString(value));
        }

        return "/" + String.join("/", paths);
    }

    /**
     * Gets the base storage URI for the current {@link FlowId}.
     *
     * @return the {@link URI}.
     */
    public URI getFlowStorageURI() {
        try {
            var prefix = String.format(PREFIX_FORMAT_FLOWS, getNamespaceAsPath(), Slugify.of(getFlowId()));
            return new URI("//" + prefix);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Gets the base storage URI for the current {@link Execution}.
     *
     * @return the {@link URI}.
     */
    public URI getExecutionStorageURI() {
        return getExecutionStorageURI(null);
    }

    /**
     * Gets the base storage URI for the current {@link Execution}.
     *
     * @param scheme The scheme name.
     * @return the {@link URI}.
     */
    public URI getExecutionStorageURI(@Nullable String scheme) {
        var prefix = String.format(
            PREFIX_FORMAT_EXECUTIONS,
            getNamespaceAsPath(),
            Slugify.of(flowId),
            executionId
        );
        if (scheme == null) {
            try {
                return new URI("//" + prefix);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }
        String schemePrefix = scheme.endsWith("://") ? scheme : scheme + "://";
        if (KESTRA_PROTOCOL.equals(schemePrefix) || KESTRA_SCHEME.equalsIgnoreCase(scheme)) {
            return toKestraUri(prefix);
        }
        try {
            return new URI(schemePrefix + prefix);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Gets the base storage URI for this context.
     *
     * @return the {@link URI}.
     */
    public URI getContextStorageURI() {
        return getExecutionStorageURI();
    }

    /**
     * {@inheritDoc}
     **/
    @Override
    public String toString() {
        return "StorageContext::Execution";
    }

    public static String namespaceFilePrefix(String namespace) {
        requireNoEmptySegment(namespace);
        return String.format(PREFIX_FORMAT_NAMESPACE_FILE, namespaceAsPath(namespace));
    }

    public static String kvPrefix(String namespace) {
        requireNoEmptySegment(namespace);
        return String.format(PREFIX_FORMAT_KV, namespaceAsPath(namespace));
    }

    /**
     * A storage context scoped to a Task.
     */
    @Getter
    public static class Task extends StorageContext {

        private final String taskId;
        private final String taskRunId;
        private final String taskRunValue;

        private Task(final String tenantId,
            final String namespace,
            final String flowId,
            final String executionId,
            final String taskId,
            final String taskRunId,
            @Nullable final String taskRunValue) {
            super(tenantId, namespace, flowId, executionId);
            this.taskId = Objects.requireNonNull(taskId, "taskID cannot be null");
            this.taskRunId = Objects.requireNonNull(taskRunId, "taskRunID cannot be null");
            this.taskRunValue = taskRunValue;
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public URI getContextStorageURI() {
            try {
                var prefix = String.format(
                    PREFIX_FORMAT_TASK,
                    getNamespaceAsPath(),
                    Slugify.of(getFlowId()),
                    getExecutionId(),
                    Slugify.of(getTaskId()),
                    getTaskRunId()
                );
                return new URI("//" + prefix);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public String toString() {
            return "StorageContext::Task";
        }
    }

    /**
     * A storage context scoped to a Trigger.
     */
    @Getter
    public static class Trigger extends StorageContext {

        private final String triggerId;

        private Trigger(final String tenantId,
            final String namespace,
            final String flowId,
            final String executionId,
            final String triggerId) {
            super(tenantId, namespace, flowId, executionId);
            this.triggerId = Objects.requireNonNull(triggerId, "triggerId cannot be null");
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public URI getContextStorageURI() {
            try {
                String prefix = String.format(
                    PREFIX_FORMAT_TRIGGER,
                    getNamespaceAsPath(),
                    Slugify.of(getFlowId()),
                    getExecutionId(),
                    Slugify.of(getTriggerId())
                );
                return new URI("//" + prefix);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public String toString() {
            return "StorageContext::Trigger";
        }
    }

    /**
     * A storage context scoped to a Trigger.
     */
    @Getter
    public static class Input extends StorageContext {

        private final String inputName;
        private final String fileName;

        private Input(final String tenantId,
            final String namespace,
            final String flowId,
            final String executionId,
            final String inputName,
            final String fileName) {
            super(tenantId, namespace, flowId, executionId);
            this.inputName = Objects.requireNonNull(inputName, "inputName cannot be null");
            this.fileName = Objects.requireNonNull(fileName, "fileName cannot be null");
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public URI getContextStorageURI() {
            try {
                var prefix = String.format(
                    PREFIX_FORMAT_INPUTS,
                    getNamespaceAsPath(),
                    Slugify.of(getFlowId()),
                    getExecutionId(),
                    inputName,
                    fileName
                );
                return new URI(null, "", prefix, null);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }

        /**
         * {@inheritDoc}
         **/
        @Override
        public String toString() {
            return "StorageContext::Input";
        }
    }
}
