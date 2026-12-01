package io.kestra.repository.h2;

import io.kestra.core.models.executions.SpanEntry;
import io.kestra.core.repositories.RepositoryBean;
import io.kestra.jdbc.repository.AbstractJdbcSpanRepository;

import jakarta.inject.Inject;
import jakarta.inject.Named;

@RepositoryBean
@H2RepositoryEnabled
public class H2SpanRepository extends AbstractJdbcSpanRepository {
    @Inject
    public H2SpanRepository(@Named("spans") H2Repository<SpanEntry> repository) {
        super(repository);
    }
}
