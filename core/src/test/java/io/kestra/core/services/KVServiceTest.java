package io.kestra.core.services;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.repositories.KvMetadataRepositoryInterface;
import io.kestra.core.runners.KVMetadataStateStore;
import io.kestra.core.storages.StorageInterface;
import io.kestra.core.storages.kv.InternalKVStore;
import io.kestra.core.storages.kv.KVEntry;
import io.kestra.core.storages.kv.KVStore;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.utils.IdUtils;

import jakarta.inject.Inject;

import static io.kestra.core.tenant.TenantService.MAIN_TENANT;
import static org.assertj.core.api.Assertions.assertThat;

@KestraTest
class KVServiceTest {

    @Inject
    KVMetadataStateStore kvMetadataStateStore;

    @Inject
    KVService kvService;

    @Inject
    StorageInterface storageInterface;

    @Inject
    KvMetadataRepositoryInterface kvMetadataRepository;

    @Test
    void shouldPurgeKVStoreForSpecificVersions() throws IOException {
        KVStore kvStore = new InternalKVStore(MAIN_TENANT, IdUtils.create(), storageInterface, kvMetadataStateStore);
        String key = IdUtils.create();

        kvStore.put(key, new KVValueAndMetadata(null, "value1"));
        kvStore.put(key, new KVValueAndMetadata(null, "value2"));
        kvStore.put(key, new KVValueAndMetadata(null, "value3"));
        List<KVEntry> revisions = kvService.listAll(MAIN_TENANT, kvStore.namespace());
        List<KVEntry> toPurge = revisions.stream().filter(entry -> entry.revision() != 2).toList();

        kvService.purge(MAIN_TENANT, kvStore.namespace(), toPurge);

        List<KVEntry> kvEntries = kvService.listAll(MAIN_TENANT, kvStore.namespace());
        assertThat(kvEntries).hasSize(1);
        assertThat(kvEntries.getFirst().revision()).isEqualTo(2);
        assertThat(toPurge).allSatisfy(entry -> assertThat(exists(kvStore, entry.valueFileName())).isFalse());
        assertThat(exists(kvStore, kvEntries.getFirst().valueFileName())).isTrue();
    }

    @Test
    void shouldPurgeTheFileOfARevisionSavedWithoutValueFile() throws IOException {
        // Given
        KVStore kvStore = new InternalKVStore(MAIN_TENANT, IdUtils.create(), storageInterface, kvMetadataStateStore);
        kvMetadataRepository.save(PersistedKvMetadata.builder().tenantId(MAIN_TENANT).namespace(kvStore.namespace()).name("key").build());
        write(kvStore, "key.ion");

        // When
        kvService.purge(MAIN_TENANT, kvStore.namespace(), kvService.listAll(MAIN_TENANT, kvStore.namespace()));

        // Then
        assertThat(kvService.listAll(MAIN_TENANT, kvStore.namespace())).isEmpty();
        assertThat(exists(kvStore, "key.ion")).isFalse();
    }

    private boolean exists(KVStore kvStore, String valueFile) throws IOException {
        return storageInterface.exists(MAIN_TENANT, kvStore.namespace(), KVStore.valueUri(kvStore.namespace(), valueFile));
    }

    private void write(KVStore kvStore, String valueFile) throws IOException {
        storageInterface.put(MAIN_TENANT, kvStore.namespace(), KVStore.valueUri(kvStore.namespace(), valueFile), new ByteArrayInputStream("\"orphan\"".getBytes()));
    }
}
