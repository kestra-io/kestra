package io.kestra.repository.mysql;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.RepositoryBean;
import io.kestra.jdbc.repository.AbstractJdbcSpanRepository;

import jakarta.inject.Inject;
import jakarta.inject.Named;

@RepositoryBean
@MysqlRepositoryEnabled
public class MysqlSpanRepository extends AbstractJdbcSpanRepository {
    @Inject
    public MysqlSpanRepository(@Named("spans") MysqlRepository<SpanEntry> repository) {
        super(repository);
    }
}
