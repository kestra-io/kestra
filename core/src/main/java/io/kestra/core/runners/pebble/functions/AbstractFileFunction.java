package io.kestra.core.runners.pebble.functions;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.cronutils.utils.VisibleForTesting;

import io.kestra.core.runners.LocalPath;
import io.kestra.core.runners.LocalPathFactory;
import io.kestra.core.runners.configuration.LocalFilesConfiguration;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.*;
import io.kestra.core.utils.FileUtils;
import io.kestra.core.utils.Slugify;

import io.pebbletemplates.pebble.error.PebbleException;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

abstract class AbstractFileFunction implements KestraFunction {
    static final String SCHEME_NOT_SUPPORTED_ERROR = "Cannot process the URI %s: scheme not supported.";
    static final String KESTRA_SCHEME = "kestra:///";
    static final String TRIGGER = "trigger";
    static final String NAMESPACE = "namespace";
    static final String TENANT_ID = "tenantId";
    static final String ID = "id";
    static final String PATH = "path";
    static final String REVISION = "revision";

    private static final Pattern URI_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:.*");
    private static final Pattern EXECUTION_FILE = Pattern.compile(".*/.*/executions/.*/tasks/.*/.*");

    @Inject
    protected Provider<NamespaceService> namespaceService;

    @Inject
    protected Provider<StorageInterface> storageInterface;

    @Inject
    protected Provider<LocalPathFactory> localPathFactory;

    @Inject
    protected Provider<NamespaceFactory> namespaceFactory;

    @Inject
    protected LocalFilesConfiguration localFilesConfiguration;

    //    @Value("${kestra.server-type:}") // default to empty as tests didn't set this property
    //    private String serverType;

    @SuppressWarnings("unchecked")
    @Override
    public Object execute(Map<String, Object> args, PebbleTemplate self, EvaluationContext context, int lineNumber) {
        // TODO it will be enabled on the next release so the code is kept commented out
        //  don't forget to also re-enabled the test
        //        if (!calledOnWorker()) {
        //            throw new PebbleException(null, "The 'read' function can only be used in the Worker as it access the internal storage.", lineNumber, self.getName());
        //        }

        if (!args.containsKey(PATH)) {
            throw new PebbleException(null, getErrorMessage(), lineNumber, self.getName());
        }

        Object path = args.get(PATH);

        try {
            URI fileUri;
            String namespace;
            Map<String, String> flow = (Map<String, String>) context.getVariable("flow");
            String tenantId = flow.get(TENANT_ID);

            if (path instanceof URI uri) {
                fileUri = uri;
                namespace = checkAllowedFileAndReturnNamespace(context, fileUri);
            } else if (path instanceof String str) {
                if (str.startsWith(KESTRA_SCHEME)) {
                    fileUri = URI.create(str);
                    namespace = checkAllowedFileAndReturnNamespace(context, fileUri);
                } else if (str.startsWith(LocalPath.FILE_PROTOCOL)) {
                    fileUri = URI.create(str);
                    namespace = checkEnabledLocalFileAndReturnNamespace(args, flow);
                } else if (str.startsWith(Namespace.NAMESPACE_FILE_SCHEME + ":")) {
                    fileUri = URI.create(str);
                    namespace = checkedAllowedNamespaceAndReturnNamespace(args, fileUri, tenantId, flow);
                } else if (URI_PATTERN.matcher(str).matches()) {
                    // it is an unsupported URI
                    throw new IllegalArgumentException(SCHEME_NOT_SUPPORTED_ERROR.formatted(str));
                } else {
                    fileUri = new URI(Namespace.NAMESPACE_FILE_SCHEME, "", "/" + str, null);
                    namespace = (String) Optional.ofNullable(args.get(NAMESPACE)).orElse(flow.get(NAMESPACE));
                    namespaceService.get().checkAllowedNamespace(tenantId, namespace, tenantId, flow.get(NAMESPACE));
                }
            } else {
                throw new PebbleException(null, "Unable to read the file " + path, lineNumber, self.getName());
            }
            return fileFunction(context, fileUri, namespace, tenantId, args);
        } catch (IOException | IllegalArgumentException | URISyntaxException e) { // IllegalArgumentException may be thrown for path traversal, catch it to have proper error handling
            throw new PebbleException(e, e.getMessage(), lineNumber, self.getName());
        }
    }

    @Override
    public List<String> getArgumentNames() {
        return List.of(PATH, NAMESPACE);
    }

    @Override
    public Map<String, String> getArgumentDefaults() {
        return Map.of(
            PATH, "outputs.download.uri",
            NAMESPACE, "flow.namespace"
        );
    }

    protected abstract String getErrorMessage();

    protected abstract Object fileFunction(EvaluationContext context, URI path, String namespace, String tenantId, Map<String, Object> args) throws IOException;

    // functionName names the caller in the 'revision' argument's error message.
    protected InputStream openStream(String functionName, URI path, String namespace, String tenantId, Map<String, Object> args) throws IOException {
        return switch (path.getScheme()) {
            case StorageContext.KESTRA_SCHEME -> StorageContext.isInNamespaceFiles(namespace, path)
                ? namespaceFactory.get().of(tenantId, namespace).getFileContentFromStorageUri(path)
                : storageInterface.get().get(tenantId, namespace, path);
            case LocalPath.FILE_SCHEME -> localPathFactory.get().createLocalPath().get(path);
            case Namespace.NAMESPACE_FILE_SCHEME -> namespaceFileContentInputStream(functionName, path, namespace, tenantId, args);
            default -> throw new IllegalArgumentException(SCHEME_NOT_SUPPORTED_ERROR.formatted(path));
        };
    }

    /**
     * Fails when the URI is under the namespace files but no live namespace file holds the object, so that its size or existence is not disclosed.
     */
    protected void requireLiveNamespaceFile(URI path, String namespace, String tenantId) throws IOException {
        if (StorageContext.isInNamespaceFiles(namespace, path)) {
            namespaceFactory.get().of(tenantId, namespace).getFileFromStorageUri(path);
        }
    }

    private InputStream namespaceFileContentInputStream(String functionName, URI path, String namespace, String tenantId, Map<String, Object> args) throws IOException {
        Namespace namespaceStorage = namespaceFactory.get().of(tenantId, namespace);

        if (args.containsKey(REVISION)) {
            Integer revision;
            try {
                revision = Integer.parseInt(args.get(REVISION).toString());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("The '" + functionName + "' function expects the 'revision' argument to be a valid integer.");
            }
            return namespaceStorage.getFileContent(NamespaceFile.normalize(Path.of(path.getPath())), revision);
        }

        return namespaceStorage.getFileContent(NamespaceFile.normalize(Path.of(path.getPath())));
    }

    boolean isFileUriValid(String namespace, String flowId, String executionId, String storagePath) {
        // Internal storage URI should be: kestra:///$namespace/$flowId/executions/$executionId/tasks/$taskName/$taskRunId/$random.ion or kestra:///$namespace/$flowId/executions/$executionId/trigger/$triggerName/$random.ion
        // Namespace file URI should be: kestra:///$namespace/_files/$random'
        // We check that the file is for the given flow execution
        if (namespace == null || flowId == null || executionId == null) {
            return false;
        }

        String namespacePath = canonicalNamespacePath(namespace);
        String executionAuthorizedBasePath = namespacePath + "/" + Slugify.of(flowId) + "/executions/" + executionId + "/";
        String nsFileAuthorizedBasePath = namespacePath + "/_files/";
        return storagePath.startsWith(executionAuthorizedBasePath) || storagePath.startsWith(nsFileAuthorizedBasePath);
    }

    @SuppressWarnings("unchecked")
    private String checkAllowedFileAndReturnNamespace(EvaluationContext context, URI path) {
        if (path.getPath() == null || FileUtils.isParentTraversal(path)) {
            throw new IllegalArgumentException("The internal storage URI '%s' must have a path without parent directory traversal.".formatted(path));
        }
        // the checks must see the object the storage will reach, not the raw URI that may encode it differently
        String storagePath = StorageContext.canonicalPath(path.getPath());
        Map<String, String> flow = (Map<String, String>) context.getVariable("flow");
        Map<String, String> execution = (Map<String, String>) context.getVariable("execution");

        // check if the file is from the current execution, the parent execution or an allowed namespaces
        boolean isFileFromCurrentExecution = isFileUriValid(flow.get(NAMESPACE), flow.get(ID), execution.get(ID), storagePath);
        if (isFileFromCurrentExecution) {
            return flow.get(NAMESPACE);
        } else {
            if (isFileFromParentExecution(context, storagePath)) {
                Map<String, String> trigger = (Map<String, String>) context.getVariable(TRIGGER);
                return trigger.get(NAMESPACE);
            } else {
                return checkIfFileFromAllowedNamespaceAndReturnIt(path, flow.get(TENANT_ID), flow.get(NAMESPACE));
            }
        }
    }

    private boolean isFileFromParentExecution(EvaluationContext context, String storagePath) {
        // if there is a trigger of type execution, we also allow accessing a file from the parent execution
        if (context.getVariable(TRIGGER) instanceof Map<?, ?> trigger
            && StorageContext.triggeringExecutionPrefix(Map.of(TRIGGER, trigger)) != null) {
            return isFileUriValid((String) trigger.get(NAMESPACE), (String) trigger.get("flowId"), (String) trigger.get("executionId"), storagePath);
        }
        return false;
    }

    // a legacy namespace such as 'team.' has an empty segment, which the canonical storage path no longer has
    private static String canonicalNamespacePath(String namespace) {
        return StorageContext.canonicalPath(StorageContext.namespaceAsPath(namespace));
    }

    private String checkIfFileFromAllowedNamespaceAndReturnIt(URI path, String tenantId, String fromNamespace) {

        String executionNamespace = extractNamespace(path);
        // a namespace file of a parent namespace can take the shape of an execution file of a child namespace named _files
        String namespace = StorageContext.candidateNamespaces(StorageContext.canonicalPath(path.getPath())).stream()
            .filter(candidate -> StorageContext.isInNamespaceFiles(candidate, path))
            .findFirst()
            .orElse(executionNamespace);
        if (canonicalNamespacePath(namespace).equals(canonicalNamespacePath(fromNamespace))) {
            return fromNamespace;
        }
        namespaceService.get().checkAllowedNamespace(tenantId, namespace, tenantId, fromNamespace);
        return namespace;
    }

    private String checkEnabledLocalFileAndReturnNamespace(Map<String, Object> args, Map<String, String> flow) {
        if (!localFilesConfiguration.enableFileFunctions()) {
            throw new SecurityException("The file:// protocol has been disabled inside the Kestra configuration.");
        }

        return (String) Optional.ofNullable(args.get(NAMESPACE)).orElse(flow.get(NAMESPACE));
    }

    private String checkedAllowedNamespaceAndReturnNamespace(Map<String, Object> args, URI nsFileUri, String tenantId, Map<String, String> flow) {
        if (args.get(NAMESPACE) != null && nsFileUri.getAuthority() != null) {
            throw new IllegalArgumentException("You cannot set a namespace both as the function argument and inside the URI");
        }

        // we will transform nsfile URI into a kestra URI so it is handled seamlessly by all functions
        String customNs = Optional.ofNullable((String) args.get(NAMESPACE)).orElse(nsFileUri.getAuthority());
        if (customNs != null) {
            namespaceService.get().checkAllowedNamespace(tenantId, customNs, tenantId, flow.get(NAMESPACE));
        }
        return Optional.ofNullable(customNs).orElse(flow.get(NAMESPACE));
    }

    @VisibleForTesting
    String extractNamespace(URI path) {
        // Extract namespace from the path, it should be of the form: kestra:///{namespace}/{flowId}/executions/{executionId}/tasks/{taskId}/{taskRunId}/{fileName}'
        // To extract the namespace, we must do it step by step as namespace and taskId can contain the words 'executions' and 'tasks'
        String namespace = StorageContext.canonicalPath(path.getPath()).substring(1);
        if (!EXECUTION_FILE.matcher(namespace).matches()) {
            throw new IllegalArgumentException("Unable to read the file '" + path + "' as it is not an execution file");
        }
        // 1. remove everything after tasks
        namespace = namespace.substring(0, namespace.lastIndexOf("/tasks/"));
        // 2. remove everything after executions
        namespace = namespace.substring(0, namespace.lastIndexOf("/executions/"));
        // 3. remove the flowId
        namespace = namespace.substring(0, namespace.lastIndexOf('/'));
        // 4. replace '/' with '.'
        namespace = namespace.replace("/", ".");

        return namespace;
    }
}
