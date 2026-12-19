package io.kestra.repository.mysql;

import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.repositories.AbstractKvMetadataRepositoryTest;

import jakarta.inject.Inject;
import jakarta.inject.Named;

public class MysqlKvMetadataRepositoryTest extends AbstractKvMetadataRepositoryTest {
    @Inject
    @Named("kvMetadata")
    private MysqlRepository<PersistedKvMetadata> jdbcRepository;

    @Override
    protected void storeAsIs(PersistedKvMetadata row) {
        jdbcRepository.persist(row);
    }
}
