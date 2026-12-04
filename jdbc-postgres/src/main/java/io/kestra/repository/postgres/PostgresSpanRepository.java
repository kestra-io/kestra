package io.kestra.repository.postgres;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.RepositoryBean;
import io.kestra.jdbc.repository.AbstractJdbcSpanRepository;

import jakarta.inject.Inject;
import jakarta.inject.Named;

@RepositoryBean
@PostgresRepositoryEnabled
public class PostgresSpanRepository extends AbstractJdbcSpanRepository {
    @Inject
    public PostgresSpanRepository(@Named("spans") PostgresRepository<SpanEntry> repository) {
        super(repository);
    }
}
