package io.kestra.repository.postgres;

import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.repositories.AbstractKvMetadataRepositoryTest;

import jakarta.inject.Inject;
import jakarta.inject.Named;

public class PostgresKvMetadataRepositoryTest extends AbstractKvMetadataRepositoryTest {
    @Inject
    @Named("kvMetadata")
    private PostgresRepository<PersistedKvMetadata> jdbcRepository;

    @Override
    protected void storeAsIs(PersistedKvMetadata row) {
        jdbcRepository.persist(row);
    }
}
