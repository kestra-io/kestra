package io.kestra.core.storages;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.kestra.core.exceptions.ResourceAccessDeniedException;
import io.kestra.core.models.executions.Execution;
import io.kestra.core.services.NamespaceService;
import io.kestra.core.utils.IdUtils;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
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
        NamespaceService namespaceService = denying("company", "company.team", "company.team.my-flow", "parent");
        InternalStorage storage = guardedStorage(mock(StorageInterface.class), namespaceService, "company.team", "/parent/flow/executions/parent1/");

        assertThatCode(() ->
        {
            storage.getFile(URI.create("kestra:///company/team/my-flow/executions/oldexec/tasks/task/run/out.ion"));
            storage.deleteFile(URI.create("kestra:///company/team/my-flow/working-dir/cache/cache.zip"));
            storage.putFile(new ByteArrayInputStream(new byte[0]), URI.create("kestra:///company/team/_files/a.txt"));
            storage.getFile(URI.create("kestra:///company/team/states/key"));
            storage.getFile(URI.create("kestra:///company/team/other-flow/executions/exec/out.ion"));
            storage.getFile(URI.create("kestra:///parent/flow/executions/parent1/inputs/file/a.txt"));
        }).doesNotThrowAnyException();
        assertThatThrownBy(() -> storage.getFile(URI.create("kestra:///parent/flow/executions/parent2/inputs/file/a.txt"))).isInstanceOf(ResourceAccessDeniedException.class);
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
        return new InternalStorage(
            LoggerFactory.getLogger(InternalStorageTest.class),
            StorageContext.forTask(MAIN_TENANT, namespace, "my-flow", "exec1", "task", "taskrun", null),
            storage,
            namespaceService,
            mock(NamespaceFactory.class),
            triggeringExecutionPrefix
        );
    }

    private InternalStorage storageForNamespace(String namespace) {
        return new InternalStorage(context(namespace), storageInterface, namespaceFactory);
    }

    private static StorageContext context(String namespace) {
        return StorageContext.forExecution(
            Execution.builder().tenantId(MAIN_TENANT).id("executionid").namespace(namespace).flowId("flowid").build()
        );
    }
}
