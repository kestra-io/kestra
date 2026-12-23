package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.services.KVStoreService;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.utils.IdUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@MicronautTest
class InternalStorageTest {

    @Inject
    private StorageInterface storageInterface;

    @Inject
    private NamespaceFactory namespaceFactory;

    @Test
    void shouldRejectCacheWritesButNotReadsGivenNamespaceWithAnEmptySegment() throws IOException {
        InternalStorage storage = storageForNamespace("team.");
        String cacheId = IdUtils.create();

        assertThatThrownBy(() -> storage.putCacheFile(new File("cache.zip"), cacheId, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.deleteCacheFile(cacheId, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(storage.getCacheFile(cacheId, null, null)).isEmpty();
    }

    @Test
    void shouldTreatAnExpiredCacheAsAMissWithoutDeletingItGivenNamespaceWithAnEmptySegment() throws IOException, InterruptedException {
        InternalStorage storage = storageForNamespace("team.");
        String cacheId = IdUtils.create();
        URI uri = context("team.").getCacheURI(cacheId, null);
        storageInterface.put(MAIN_TENANT, "team.", uri, new ByteArrayInputStream("cached".getBytes()));
        Thread.sleep(10);

        assertThat(storage.getCacheFile(cacheId, null, Duration.ofMillis(1))).isEmpty();
        assertThat(storageInterface.exists(MAIN_TENANT, "team.", uri)).isTrue();

        storageInterface.delete(MAIN_TENANT, "team.", uri);
    }

    @Test
    void shouldDenyAnyAccessToANamespaceThatIsNotAllowed() {
        StorageInterface storageMock = mock(StorageInterface.class);
        InternalStorage storage = guardedStorage(storageMock, denying("victim"), "company.team", null);

        for (String spelling : new String[] { "victim", "%76ictim", "vic:tim", "/victim" }) {
            URI foreign = URI.create("kestra:///" + spelling + "/flow/executions/exec/tasks/task/run/out.ion");
            assertThatThrownBy(() -> storage.getFile(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.getAttributes(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.deleteFile(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.putFile(new ByteArrayInputStream(new byte[0]), foreign)).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.isFileExist(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.list(foreign)).isInstanceOf(ResourceAccessDeniedException.class);
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldRejectParentTraversalOutOfTheOwnFlowStorage() {
        StorageInterface storageMock = mock(StorageInterface.class);
        InternalStorage storage = guardedStorage(storageMock, mock(NamespaceService.class), "company.team", null);

        for (String parent : new String[] { "..", "..:", "%2E%2E", "..%5C.." }) {
            URI traversal = URI.create("kestra:///company/team/my-flow/executions/" + parent + "/" + parent + "/victim/out.ion");
            assertThatThrownBy(() -> storage.getFile(traversal)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> storage.list(traversal)).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldCheckEveryNamespaceAPathMayBelongTo() {
        InternalStorage storage = guardedStorage(mock(StorageInterface.class), denying("victim.executions", "company", "company.team.my-flow"), "company.team", null);

        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///victim/executions/flow/executions/exec/out.ion"))).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///company/other-flow/executions/exec/out.ion"))).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.deleteFile(URI.create("kestra:///victim/executions"))).isInstanceOf(ResourceAccessDeniedException.class);
        // a child namespace named like the flow of the caller
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///company/team/my-flow/_files/a.txt"))).isInstanceOf(ResourceAccessDeniedException.class);
    }

    @Test
    void shouldAllowItsOwnStorageItsNamespaceAndTheTriggeringExecution() {
        NamespaceService namespaceService = denying("company", "company.team", "parent");
        InternalStorage storage = guardedStorage(mock(StorageInterface.class), namespaceService, "company.team", "/parent/flow/executions/parent1/");

        assertThatCode(() ->
        {
            storage.getFile(URI.create("kestra:///company/team/my-flow/executions/oldexec/tasks/task/run/out.ion"));
            storage.deleteFile(URI.create("kestra:///company/team/my-flow/working-dir/cache/cache.zip"));
            storage.putFile(new ByteArrayInputStream(new byte[0]), URI.create("kestra:///company/team/_files/a.txt"));
            storage.getFile(URI.create("kestra:///company/team/my-flow/states/key"));
            storage.getFile(URI.create("kestra:///company/team/other-flow/executions/exec/out.ion"));
            storage.getFile(URI.create("kestra:///parent/flow/executions/parent1/inputs/file/a.txt"));
        }).doesNotThrowAnyException();
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///parent/flow/executions/parent2/inputs/file/a.txt"))).isInstanceOf(ResourceAccessDeniedException.class);
    }

    @Test
    void shouldDenyAccessToTheStorageOfAParentFlowNamedLikeTheCallerNamespace() {
        StorageInterface storageMock = mock(StorageInterface.class);

        for (String namespace : List.of("company.team", "company.team.")) {
            NamespaceService namespaceService = denying("company");
            // as in EE, a namespace always allows itself
            when(namespaceService.isAllowedNamespace(any(), eq(namespace), any(), eq(namespace))).thenReturn(true);
            InternalStorage storage = guardedStorage(storageMock, namespaceService, namespace, null);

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
                "kestra:///company/team/state:s/key",
                // the cache of the own flow is also the one of a parent flow
                "kestra:///company/team/my-flow/cache/cache/cache.zip"
            )) {
                assertThatThrownBy(() -> storage.getFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
                assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            }
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldDenyTheStorageOfAChildNamespaceNamedLikeTheCallerFlow() {
        StorageInterface storageMock = mock(StorageInterface.class);
        NamespaceService namespaceService = denying("company.team.my-flow");
        InternalStorage storage = guardedStorage(storageMock, namespaceService, "company.team", null);

        for (String uri : List.of(
            "kestra:///company/team/my-flow/executions/",
            "kestra:///company/team/my-flow/executions/executions/4Tnd2zrWGoHGrufwyt738j/tasks/task/2FOeylkRr5tktwIQqFh56w/out.ion",
            // storage left by a flow of a child namespace that no longer exists
            "kestra:///company/team/my-flow/executions/deleted-flow/executions/4Tnd2zrWGoHGrufwyt738j/out.ion",
            "kestra:///company/team/my-flow/states/key"
        )) {
            assertThatThrownBy(() -> storage.getFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
        }
        verifyNoInteractions(storageMock);

        clearInvocations(namespaceService);
        assertThatCode(() -> storage.getFile(URI.create("kestra:///company/team/my-flow/executions/4Tnd2zrWGoHGrufwyt738j/tasks/task/2FOeylkRr5tktwIQqFh56w/out.ion")))
            .doesNotThrowAnyException();
        verifyNoInteractions(namespaceService);
    }

    @Test
    void shouldAlwaysReachItsOwnCache() throws IOException {
        InternalStorage storage = guardedStorage(storageInterface, denying("company", "company.team.my-flow"), "company.team", null);

        // 'cache' is the id for which the cache of the own flow is also the one of a flow of the parent namespace
        for (String cacheId : List.of("cache", "working-dir")) {
            File file = File.createTempFile("cache", ".zip");
            storage.putCacheFile(file, cacheId, null);

            assertThat(storage.getCacheFile(cacheId, null, Duration.ofHours(1))).isPresent();
            assertThat(storage.deleteCacheFile(cacheId, null)).contains(true);
        }
    }

    @Test
    void shouldReachItsOwnFilesWhenTheNamespaceHasAnEmptySegment() {
        InternalStorage storage = guardedStorage(mock(StorageInterface.class), denying("company", "company.team"), "company.team.", null);

        assertThatCode(() -> {
            storage.getFile(URI.create("kestra:///company/team//my-flow/executions/4Tnd2zrWGoHGrufwyt738j/tasks/task/run/out.ion"));
            storage.getFile(URI.create("kestra:///company/team//_files/a.txt"));
        }).doesNotThrowAnyException();
    }

    @Test
    void shouldOnlyLookupOnceWhenThePathIsAllowed() throws IOException {
        NamespaceService namespaceService = mock(NamespaceService.class);
        when(namespaceService.isAllowedNamespace(any(), any(), any(), any())).thenReturn(true);

        guardedStorage(mock(StorageInterface.class), namespaceService, "company.team", null)
            .getFile(URI.create("kestra:///other/team/flow/executions/exec/tasks/task/run/out.ion"));

        verify(namespaceService, times(1)).isAllowedNamespace(any(), any(), any(), any());
        verifyNoMoreInteractions(namespaceService);
    }

    @Test
    void shouldDenyTheFolderOfANamespaceThatIsNotAllowed() {
        StorageInterface storageMock = mock(StorageInterface.class);
        InternalStorage storage = guardedStorage(storageMock, denying("victim", "other.secret"), "company.team", null);

        for (String uri : List.of("kestra:///victim", "kestra:///victim/", "kestra:///other/secret", "kestra:///other/secret/")) {
            assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.list(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
            assertThatThrownBy(() -> storage.getAttributes(URI.create(uri))).as(uri).isInstanceOf(ResourceAccessDeniedException.class);
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldDenyDeletingOrListingAFolderThatHoldsANamespaceThatIsNotAllowed() {
        NamespaceService namespaceService = denying();
        when(namespaceService.hasDeniedChildNamespace(MAIN_TENANT, "other", MAIN_TENANT, "company.team")).thenReturn(true);
        InternalStorage storage = guardedStorage(mock(StorageInterface.class), namespaceService, "company.team", null);
        URI folder = URI.create("kestra:///other/");

        assertThatThrownBy(() -> storage.deleteFile(folder)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatThrownBy(() -> storage.list(folder)).isInstanceOf(ResourceAccessDeniedException.class);
        assertThatCode(() -> storage.deleteFile(URI.create("kestra:///other/flow/executions/exec/out.ion"))).doesNotThrowAnyException();
    }

    @Test
    void shouldDeleteWithoutTheQueryAndFragmentOfTheUri() throws IOException {
        StorageInterface storageMock = mock(StorageInterface.class);
        InternalStorage storage = guardedStorage(storageMock, mock(NamespaceService.class), "company.team", null);

        for (String suffix : List.of("#", "#x", "?x", "?x#y")) {
            storage.deleteFile(URI.create("kestra:///other/a%20folder" + suffix));
        }

        verify(storageMock, times(4)).delete(MAIN_TENANT, "company.team", URI.create("kestra:///other/a%20folder"));
    }

    @Test
    void shouldRejectTheRootOfTheStorage() {
        StorageInterface storageMock = mock(StorageInterface.class);

        for (InternalStorage storage : List.of(
            guardedStorage(storageMock, mock(NamespaceService.class), "company.team", null),
            new InternalStorage(context("company.team"), storageMock, mock(NamespaceFactory.class))
        )) {
            for (String uri : List.of("kestra:///", "kestra:////", "kestra:///./", "kestra:///:", "kestra:///%5C")) {
                assertThatThrownBy(() -> storage.deleteFile(URI.create(uri))).as(uri).isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> storage.list(URI.create(uri))).as(uri).isInstanceOf(IllegalArgumentException.class);
            }
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldReachNamespaceFilesOnlyThroughTheirMetadataGivenAnyPathSpelling() throws IOException {
        StorageInterface storageMock = mock(StorageInterface.class);
        when(storageMock.exists(any(), any(), any())).thenReturn(true);
        NamespaceFactory factory = mock(NamespaceFactory.class);
        Namespace namespace = mock(Namespace.class);
        when(factory.of(any(Logger.class), eq(MAIN_TENANT), eq("company.team"), any())).thenReturn(namespace);
        when(namespace.getFileFromStorageUri(any())).thenThrow(new FileNotFoundException("not found"));
        InternalStorage storage = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class), taskContext("company.team"), storageMock, mock(NamespaceService.class), factory
        );

        for (String uri : List.of(
            "kestra:///company//team/./_files/a.txt",
            "kestra:///company%5Cteam%5C_files%5Ca.txt",
            "kestra:///company/team%5C_files/a.txt",
            "kestra:///company/team/_FILES/a.txt"
        )) {
            assertThatThrownBy(() -> storage.getFile(URI.create(uri))).as(uri).isInstanceOf(FileNotFoundException.class);
            assertThatThrownBy(() -> storage.getAttributes(URI.create(uri))).as(uri).isInstanceOf(FileNotFoundException.class);
            assertThat(storage.isFileExist(URI.create(uri))).as(uri).isFalse();
        }
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldRefuseToListNamespaceFilesAndKvStoreFolders() throws IOException {
        StorageInterface storageMock = mock(StorageInterface.class);
        InternalStorage storage = guardedStorage(storageMock, mock(NamespaceService.class), "company.team", null);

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
        verifyNoInteractions(storageMock);
    }

    @Test
    void shouldListTheOwnExecutionOfAFlowWhoseNamespaceHasAFilesSegment() throws IOException {
        StorageInterface storageMock = mock(StorageInterface.class);
        URI ownExecution = URI.create("kestra:///company/_files/my-flow/executions/exec1/");

        guardedStorage(storageMock, mock(NamespaceService.class), "company._files", null).list(ownExecution);

        verify(storageMock).list(MAIN_TENANT, "company._files", ownExecution);
    }

    @Test
    void shouldReadKvStoreValuesOnlyWhenTheKvStoreHoldsThemAsCurrent() throws IOException {
        StorageInterface storageMock = mock(StorageInterface.class);
        KVStore live = mock(KVStore.class);
        KVStore dead = mock(KVStore.class);
        when(dead.getKeyFromStorageUri(any())).thenThrow(new FileNotFoundException("not found"));
        KVStoreService kvStoreService = mock(KVStoreService.class);
        when(kvStoreService.get(MAIN_TENANT, "company.team", "company.team")).thenReturn(dead);
        when(kvStoreService.get(MAIN_TENANT, "company.team._files", "company.team._files")).thenReturn(live);
        InternalStorage storage = new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class), taskContext("company.team"), storageMock, mock(NamespaceService.class), mock(NamespaceFactory.class), null, kvStoreService
        );

        for (String uri : List.of("kestra:///company/team/_kv/KEY.ion", "kestra:///company/team/_KV/KEY.ion")) {
            assertThatThrownBy(() -> storage.getFile(URI.create(uri))).as(uri).isInstanceOf(FileNotFoundException.class);
            assertThatThrownBy(() -> guardedStorage(storageMock, mock(NamespaceService.class), "company.team", null).getFile(URI.create(uri)))
                .as(uri + " without a K/V store service").isInstanceOf(FileNotFoundException.class);
        }
        verifyNoInteractions(storageMock);

        URI liveValue = URI.create("kestra:///company/team/_files/_kv/KEY.ion");
        storage.getFile(liveValue);
        verify(storageMock).get(MAIN_TENANT, "company.team", liveValue);
    }

    private static NamespaceService denying(String... namespaces) {
        NamespaceService namespaceService = mock(NamespaceService.class);
        when(namespaceService.isAllowedNamespace(any(), any(), any(), any())).thenReturn(false);
        for (String namespace : namespaces) {
            when(namespaceService.isNamespaceExists(MAIN_TENANT, namespace)).thenReturn(true);
            doThrow(new ResourceAccessDeniedException("Namespace %s is not allowed.".formatted(namespace)))
                .when(namespaceService).checkAllowedNamespace(eq(MAIN_TENANT), eq(namespace), eq(MAIN_TENANT), any());
        }
        return namespaceService;
    }

    private static InternalStorage guardedStorage(StorageInterface storage, NamespaceService namespaceService, String namespace, String triggeringExecutionPrefix) {
        NamespaceFactory namespaceFactory = mock(NamespaceFactory.class);
        when(namespaceFactory.of(any(Logger.class), any(), any(), any())).thenReturn(mock(Namespace.class));
        return new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            taskContext(namespace),
            storage,
            namespaceService,
            namespaceFactory,
            triggeringExecutionPrefix
        );
    }

    private InternalStorage storageForNamespace(String namespace) {
        return new InternalStorage(context(namespace), storageInterface, namespaceFactory);
    }

    private static StorageContext taskContext(String namespace) {
        return StorageContext.forTask(MAIN_TENANT, namespace, "my-flow", "exec1", "task", "taskrun", null);
    }

    private static StorageContext context(String namespace) {
        return StorageContext.forExecution(
            Execution.builder().tenantId(MAIN_TENANT).id("executionid").namespace(namespace).flowId("flowid").build()
        );
    }
}
