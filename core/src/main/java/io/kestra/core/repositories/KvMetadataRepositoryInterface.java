package io.kestra.core.repositories;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import io.kestra.core.models.FetchVersion;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.kv.PersistedKvMetadata;

import io.micronaut.data.model.Pageable;

public interface KvMetadataRepositoryInterface {
    Set<String> findDistinctNamespace(String tenantId);

    Optional<PersistedKvMetadata> findByName(
        String tenantId,
        String namespace,
        String name) throws IOException;

    default ArrayListTotal<PersistedKvMetadata> find(
        Pageable pageable,
        String tenantId,
        List<QueryFilter> filters,
        boolean allowDeleted,
        boolean allowExpired) {
        return this.find(pageable, tenantId, filters, allowDeleted, allowExpired, FetchVersion.LATEST);
    }

    ArrayListTotal<PersistedKvMetadata> find(
        Pageable pageable,
        String tenantId,
        List<QueryFilter> filters,
        boolean allowDeleted,
        boolean allowExpired,
        FetchVersion fetchBehavior);

    PersistedKvMetadata save(PersistedKvMetadata item);

    /**
     * Records the value file on the stored row only if it has none, keeping every other stored field so a concurrent save is never reverted.
     */
    void setValueFileIfAbsent(PersistedKvMetadata item, String valueFile);

    default PersistedKvMetadata delete(PersistedKvMetadata persistedKvMetadata) throws IOException {
        return this.save(persistedKvMetadata.toDeleted());
    }

    /**
     * Purge (hard delete) a list of persisted kv metadata. If no version is specified, all versions are purged.
     * 
     * @param persistedKvsMetadata the list of persisted kv metadata to purge
     * @return the number of purged persisted kv metadata
     */
    Integer purge(List<PersistedKvMetadata> persistedKvsMetadata);
}
