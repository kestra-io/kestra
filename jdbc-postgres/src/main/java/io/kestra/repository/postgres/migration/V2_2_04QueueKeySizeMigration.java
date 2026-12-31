package io.kestra.repository.postgres.migration;

import java.util.List;

import javax.sql.DataSource;

import io.kestra.jdbc.QueueJdbcDataSourceProvider;
import io.kestra.jdbc.migration.AbstractV2_2_04QueueKeySizeMigration;
import io.kestra.repository.postgres.PostgresQueueEnabled;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@PostgresQueueEnabled
public class V2_2_04QueueKeySizeMigration extends AbstractV2_2_04QueueKeySizeMigration {
    private final QueueJdbcDataSourceProvider queueJdbcDataSourceProvider;

    @Inject
    public V2_2_04QueueKeySizeMigration(final QueueJdbcDataSourceProvider queueJdbcDataSourceProvider) {
        this.queueJdbcDataSourceProvider = queueJdbcDataSourceProvider;
    }

    @Override
    protected DataSource dataSource() {
        return queueJdbcDataSourceProvider.dataSource();
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.2.04-queue-key-size-postgres.sql");
    }
}
