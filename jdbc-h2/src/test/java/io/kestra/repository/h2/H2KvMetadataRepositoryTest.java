package io.kestra.repository.h2;

import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.repositories.AbstractKvMetadataRepositoryTest;

import jakarta.inject.Inject;
import jakarta.inject.Named;

public class H2KvMetadataRepositoryTest extends AbstractKvMetadataRepositoryTest {
    @Inject
    @Named("kvMetadata")
    private H2Repository<PersistedKvMetadata> jdbcRepository;

    @Override
    protected void storeAsIs(PersistedKvMetadata row) {
        jdbcRepository.persist(row);
    }
}
