package io.kestra.repository.postgres.migration;

import java.util.List;

import javax.sql.DataSource;

import io.kestra.jdbc.migration.AbstractV2_1_10EventWaitersMigration;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@Requires(property = "kestra.repository.type", pattern = "postgres")
public class V2_1_10EventWaitersMigration extends AbstractV2_1_10EventWaitersMigration {

    private final DataSource dataSource;

    @Inject
    public V2_1_10EventWaitersMigration(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource dataSource() {
        return dataSource;
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.1.10-event-waiters-postgres.sql");
    }
}
