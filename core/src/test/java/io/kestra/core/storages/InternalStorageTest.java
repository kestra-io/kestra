package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.kv.KVBackend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InternalStorageTest {
    private static final String TENANT = "tenant";
    private static final String CALLER_NAMESPACE = "company.team";

    private StorageInterface storageInterface;
    private NamespaceService namespaceService;
    private NamespaceFactory namespaceFactory;
    private Namespace namespace;

    @BeforeEach
    void setUp() throws IOException {
        storageInterface = mock(StorageInterface.class);
        namespaceService = mock(NamespaceService.class);
        namespaceFactory = mock(NamespaceFactory.class);
        namespace = mock(Namespace.class);
        when(namespaceFactory.of(any(Logger.class), any(), any())).thenReturn(namespace);
        when(namespace.getFileContentFromStorageUri(any())).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(storageInterface.get(any(), any(), any())).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(storageInterface.exists(any(), any(), any())).thenReturn(true);
        when(namespaceService.isAllowedNamespace(any(), any(), any(), any())).thenReturn(false);
    }

    private void denyNamespace(String namespace) {
        when(namespaceService.isNamespaceExists(TENANT, namespace)).thenReturn(true);
        doThrow(new ResourceAccessDeniedException("Namespace %s is not allowed.".formatted(namespace)))
            .when(namespaceService).checkAllowedNamespace(eq(TENANT), eq(namespace), eq(TENANT), eq(CALLER_NAMESPACE));
    }

    private InternalStorage storage(String triggeringExecutionPrefix) {
        return new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(TENANT, "company.team", "my-flow", "exec1", "task", "taskrun", null),
            storageInterface,
            namespaceService,
            namespaceFactory,
            triggeringExecutionPrefix
        );
    }

    @Test
    void shouldNotCheckNamespaceForOwnFlowStorage() {
        InternalStorage storage = storage(null);

        assertThatCode(() -> {
            storage.getFile(URI.create("kestra:///company/team/my-flow/executions/oldexec/tasks/task/run/out.ion"));
            storage.deleteFile(URI.create("kestra:///company/team/my-flow/company/cache/cache.zip"));
            storage.putFile(new ByteArrayInputStream(new byte[0]), URI.create("kestra:///company/team/_files/a.txt"));
        }).doesNotThrowAnyException();

        verify(namespaceService, never()).checkAllowedNamespace(any(), any(), any(), any());
    }

    @Test
    void shouldNotCheckNamespaceForOwnStorageWhenTheNamespaceHasAnEmptySegment() {
        for (String namespace : List.of("team", "victim")) {
            when(namespaceService.isNamespaceExists(TENANT, namespace)).thenReturn(true);
            doThrow(new ResourceAccessDeniedException("Namespace %s is not allowed.".formatted(namespace)))
                .when(namespaceService).checkAllowedNamespace(TENANT, namespace, TENANT, "team.");
        }
        InternalStorage storage = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(TENANT, "team.", "my-flow", "exec1", "task", "taskrun", null),
            storageInterface,
            namespaceService,
            namespaceFactory
        );

        assertThatCode(() -> {
            storage.getFile(URI.create("kestra:///team//my-flow/executions/exec1/inputs/file/a.txt"));
            storage.getFile(URI.create("kestra:///team//_files/a.txt"));
        }).doesNotThrowAnyException();
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///victim/flow/executions/exec/a.txt"))).isInstanceOf(ResourceAccessDeniedException.class);
    }

    @Test
    void shouldReadNamespaceFilesThroughTheirNamespaceGivenAnyPathSpelling() throws IOException {
        InternalStorage storage = storage(null);
        List<URI> spellings = List.of(
            URI.create("kestra:///company//team/./_files/a.txt"),
            URI.create("kestra:///company%5Cteam%5C_files%5Ca.txt"),
            URI.create("kestra:///company/team%5C_files/a.txt"),
            URI.create("kestra:///company/team/_FILES/a.txt")
        );

        for (URI spelling : spellings) {
            storage.getFile(spelling);

            verify(namespace).getFileContentFromStorageUri(spelling);
        }
        verify(namespaceFactory, times(spellings.size())).of(any(Logger.class), eq(TENANT), eq("company.team"));
        verify(storageInterface, never()).get(any(), any(), any());
    }

    @Test
    void shouldNotDiscloseANamespaceFileObjectWhenNoLiveFileHoldsIt() throws IOException {
        InternalStorage storage = storage(null);
        URI untracked = URI.create("kestra:///company/team/_files/untracked.txt");
        when(namespace.getFileFromStorageUri(untracked)).thenThrow(new FileNotFoundException("not found"));

        assertThat(storage.isFileExist(untracked)).isFalse();
        assertThatThrownBy(() -> storage.getAttributes(untracked)).isInstanceOf(FileNotFoundException.class);
        verify(storageInterface, never()).exists(any(), any(), any());
        verify(storageInterface, never()).getAttributes(any(), any(), any());
    }

    @Test
    void shouldRefuseToListNamespaceFilesAndKvStoreFolders() throws IOException {
        InternalStorage storage = storage(null);

        for (String uri : List.of(
            "kestra:///company/team/_files",
            "kestra:///company/team/_files/",
            "kestra:///company/team/_files/folder/",
            "kestra:///company/team/_FILES/",
            "kestra:///company/team/_kv",
            "kestra:///company/team/_kv/",
            "kestra:///company/team/_kv/KEY.ion"
        )) {
            assertThatThrownBy(() -> storage.list(URI.create(uri))).as(uri).isInstanceOf(IllegalArgumentException.class);
        }
        verify(storageInterface, never()).list(any(), any(), any());

        URI ownExecution = URI.create("kestra:///company/team/my-flow/executions/exec1/");
        storage.list(ownExecution);
        verify(storageInterface).list(TENANT, CALLER_NAMESPACE, ownExecution);
    }

    @Test
    void shouldListTheOwnExecutionOfAFlowWhoseNamespaceHasAFilesSegment() throws IOException {
        InternalStorage storage = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(TENANT, "company._files", "my-flow", "exec1", "task", "taskrun", null),
            storageInterface,
            namespaceService,
            namespaceFactory
        );
        URI ownExecution = URI.create("kestra:///company/_files/my-flow/executions/exec1/");

        storage.list(ownExecution);

        verify(storageInterface).list(TENANT, "company._files", ownExecution);
    }

    @Test
    void shouldReadKvStoreValuesThroughTheKvBackendWhenOneIsGiven() throws IOException {
        KVBackend kvBackend = mock(KVBackend.class);
        URI value = URI.create("kestra:///company/team/_kv/KEY.ion");
        when(kvBackend.getRawValueFromStorageUri(any(), any(), any())).thenReturn(new ByteArrayInputStream(new byte[0]));
        InternalStorage withKvBackend = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(TENANT, CALLER_NAMESPACE, "my-flow", "exec1", "task", "taskrun", null),
            storageInterface,
            namespaceService,
            namespaceFactory,
            null,
            kvBackend
        );

        withKvBackend.getFile(value);

        verify(kvBackend).getRawValueFromStorageUri(TENANT, CALLER_NAMESPACE, value);
        URI valueOfANamespaceWithAFilesSegment = URI.create("kestra:///company/team/_files/_kv/KEY.ion");
        withKvBackend.getFile(valueOfANamespaceWithAFilesSegment);
        verify(kvBackend).getRawValueFromStorageUri(TENANT, "company.team._files", valueOfANamespaceWithAFilesSegment);
        assertThatThrownBy(() -> storage(null).getFile(value)).isInstanceOf(FileNotFoundException.class);
        assertThatThrownBy(() -> storage(null).getFile(URI.create("kestra:///company/team/_KV/KEY.ion"))).isInstanceOf(FileNotFoundException.class);
        verify(storageInterface, never()).get(any(), any(), any());
    }

    @Test
    void shouldNotCheckNamespaceForTriggeringExecution() {
        InternalStorage storage = storage("/other/ns/parent-flow/executions/parent1/");

        assertThatCode(() -> storage.getFile(URI.create("kestra:///other/ns/parent-flow/executions/parent1/inputs/file/a.txt")))
            .doesNotThrowAnyException();

        verify(namespaceService, never()).isAllowedNamespace(any(), any(), any(), any());
    }

    @Test
    void shouldDenyAnyAccessToANamespaceThatIsNotAllowed() throws IOException {
        URI foreign = URI.create("kestra:///victim/flow/executions/exec/tasks/task/run/out.ion");
        denyNamespace("victim");
        InternalStorage storage = storage(null);

        assertThatThrownBy(() -> storage.getFile(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.getAttributes(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.deleteFile(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.putFile(new ByteArrayInputStream(new byte[0]), foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.isFileExist(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.list(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        verify(storageInterface, never()).put(any(), any(), any(), any(InputStream.class));
        verify(storageInterface, never()).delete(any(), any(), any());
    }

    @Test
    void shouldCheckEveryNamespaceTheForeignPathMayBelongTo() {
        // "victim.executions" is a valid namespace name, so the path alone cannot tell where the namespace stops
        URI ambiguous = URI.create("kestra:///victim/executions/flow/executions/exec/tasks/task/run/out.ion");
        denyNamespace("victim.executions");

        assertThatThrownBy(() -> storage(null).getFile(ambiguous)).isInstanceOf(ResourceAccessDeniedException.class);
    }

    @Test
    void shouldNotCheckParentNamespacesForASiblingFlowStorage() {
        assertThatCode(() -> storage(null).getFile(URI.create("kestra:///company/team/other-flow/executions/exec/tasks/task/run/out.ion")))
            .doesNotThrowAnyException();

        verify(namespaceService, never()).isAllowedNamespace(any(), eq("company"), any(), any());
        verify(namespaceService, never()).isAllowedNamespace(any(), eq("company.team"), any(), any());
    }

    @Test
    void shouldDenyAccessToStorageOwnedDirectlyByAParentNamespace() throws IOException {
        URI parentOwned = URI.create("kestra:///company/prod-flow/wd/cache/cache.zip");
        denyNamespace("company");
        InternalStorage storage = storage(null);

        assertThatThrownBy(() -> storage.getFile(parentOwned)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.putFile(new ByteArrayInputStream(new byte[0]), parentOwned)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///company/team-x/flow/executions/exec/out.ion"))).isInstanceOf(ResourceAccessDeniedException.class);
        verify(storageInterface, never()).put(any(), any(), any(), any(InputStream.class));
    }

    @Test
    void shouldDenyAccessToTheStorageOfAParentFlowNamedLikeTheCallerNamespace() throws IOException {
        denyNamespace("company");
        InternalStorage storage = storage(null);

        for (String uri : List.of(
            "kestra:///company/team/",
            "kestra:///company/team/executions",
            "kestra:///company/team/executions/exec/tasks/task/run/out.ion",
            "kestra:///company/team/states/key",
            "kestra:///company/team/wd",
            "kestra:///company/team/wd/cache/cache.zip",
            "kestra:///company/team//executions/",
            "kestra:///company/team/./.",
            "kestra:///company/team/%5Cexecutions%5Cexec/out.ion",
            "kestra:///company/team/state:s/key"
        )) {
            assertThatThrownBy(() -> storage.getFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
        }
        verify(storageInterface, never()).delete(any(), any(), any());
    }

    @Test
    void shouldCheckChildNamespacesWhenTheOwnFlowStorageMayHoldTheirStorage() throws IOException {
        InternalStorage parentFlow = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(TENANT, "company", "team", "exec1", "task", "taskrun", null),
            storageInterface,
            namespaceService,
            namespaceFactory
        );
        when(namespaceService.isNamespaceExists(TENANT, "company.team")).thenReturn(true);
        doThrow(new ResourceAccessDeniedException("Namespace company.team is not allowed."))
            .when(namespaceService).checkAllowedNamespace(eq(TENANT), eq("company.team"), eq(TENANT), eq("company"));

        for (String uri : List.of(
            "kestra:///company/team/executions/",
            "kestra:///company/team/executions/executions/4Tnd2zrWGoHGrufwyt738j/tasks/task/2FOeylkRr5tktwIQqFh56w/out.ion",
            "kestra:///company/team/states/key"
        )) {
            assertThatThrownBy(() -> parentFlow.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
        }
        assertThatThrownBy(() -> parentFlow.getFile(URI.create("kestra:///company/team/executions/deleted-flow/executions/4Tnd2zrWGoHGrufwyt738j/out.ion")))
            .as("storage left by a flow of a child namespace that no longer exists")
            .isInstanceOf(ResourceAccessDeniedException.class);
        verify(storageInterface, never()).delete(any(), any(), any());

        clearInvocations(namespaceService);
        assertThatCode(() -> parentFlow.getFile(URI.create("kestra:///company/team/executions/4Tnd2zrWGoHGrufwyt738j/tasks/task/2FOeylkRr5tktwIQqFh56w/out.ion")))
            .doesNotThrowAnyException();
        verify(namespaceService, never()).isAllowedNamespace(any(), any(), any(), any());
    }

    @Test
    void shouldCheckParentNamespacesWhenTheOwnFlowCacheMayHoldTheirFlowStorage() {
        InternalStorage storage = storage(null);
        denyNamespace("company");

        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///company/team/my-flow/cache/cache/cache.zip")))
            .isInstanceOf(ResourceAccessDeniedException.class);
    }

    @Test
    void shouldDenyTheFolderOfANamespaceThatIsNotAllowed() throws IOException {
        denyNamespace("victim");
        denyNamespace("other.secret");
        InternalStorage storage = storage(null);

        for (String uri : List.of("kestra:///victim", "kestra:///victim/", "kestra:///other/secret", "kestra:///other/secret/")) {
            assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.list(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.getAttributes(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
        }
        verifyNoInteractions(storageInterface);
    }

    @Test
    void shouldDenyDeletingOrListingAFolderThatHoldsANamespaceThatIsNotAllowed() throws IOException {
        when(namespaceService.hasDeniedChildNamespace(TENANT, "other", TENANT, CALLER_NAMESPACE)).thenReturn(true);
        InternalStorage storage = storage(null);
        URI folder = URI.create("kestra:///other/");

        assertThatThrownBy(() -> storage.deleteFile(folder)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.list(folder)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatCode(() -> storage.deleteFile(URI.create("kestra:///other/flow/executions/exec/out.ion"))).doesNotThrowAnyException();
    }

    @Test
    void shouldDeleteWithoutTheQueryAndFragmentOfTheUri() throws IOException {
        InternalStorage storage = storage(null);

        for (String suffix : List.of("#", "#x", "?x", "?x#y")) {
            storage.deleteFile(URI.create("kestra:///other/a%20folder" + suffix));
        }

        verify(storageInterface, times(4)).delete(TENANT, "company.team", URI.create("kestra:///other/a%20folder"));
    }

    @Test
    void shouldRejectTheRootOfTheStorage() {
        InternalStorage storage = storage(null);

        for (String uri : List.of("kestra:///", "kestra:////", "kestra:///./", "kestra:///:", "kestra:///%5C")) {
            assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.list(URI.create(uri))).as(uri).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(storageInterface);
    }

    @Test
    void shouldRejectParentTraversalInTheNameOfAStoredFile() throws IOException {
        InternalStorage storage = storage(null);
        File file = File.createTempFile("internal-storage", ".txt");
        file.deleteOnExit();

        for (String name : List.of("../../../../../../victim/flow/executions/e/out.ion", "..\\..\\victim\\out.ion", "..", "..:/..:/victim/out.ion")) {
            assertThatThrownBy(() -> storage.putFile(new ByteArrayInputStream(new byte[0]), name)).as(name).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.putFile(file, name)).as(name).isInstanceOf(IllegalArgumentException.class);
        }
        verify(storageInterface, never()).put(any(), any(), any(), any(InputStream.class));
    }

    @Test
    void shouldRejectParentTraversalOutOfTheOwnFlowStorage() {
        URI traversal = URI.create("kestra:///company/team/my-flow/executions/../../../victim/flow/executions/e/out.ion");
        InternalStorage storage = storage(null);

        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///company/team/my-flow/executions/..:/..:/..:/victim/flow/executions/e/out.ion")))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> storage.getFile(traversal)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.list(traversal)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.isFileExist(traversal)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.putFile(new ByteArrayInputStream(new byte[0]), traversal)).isInstanceOf(IllegalArgumentException.class);
    }
}
