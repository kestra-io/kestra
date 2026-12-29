package io.kestra.repository.postgres.migration;

import io.kestra.jdbc.migration.AbstractV2_2_02WidenFlowIdMigration;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.util.List;

@Singleton
@Requires(property = "kestra.repository.type", pattern = "postgres")
public class V2_2_02WidenFlowIdMigration extends AbstractV2_2_02WidenFlowIdMigration {
    private final DataSource dataSource;

    @Inject
    public V2_2_02WidenFlowIdMigration(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource dataSource() {
        return dataSource;
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.2.02-widen-flow-id-postgres.sql");
    }
}
