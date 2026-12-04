package io.kestra.repository.postgres.migration;

import java.util.List;

import javax.sql.DataSource;

import io.kestra.jdbc.migration.AbstractV2_2_01SpansMigration;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@Requires(property = "kestra.repository.type", pattern = "postgres")
public class V2_2_01SpansMigration extends AbstractV2_2_01SpansMigration {
    private final DataSource dataSource;

    @Inject
    public V2_2_01SpansMigration(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource dataSource() {
        return dataSource;
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.2.01-spans-postgres.sql");
    }
}
