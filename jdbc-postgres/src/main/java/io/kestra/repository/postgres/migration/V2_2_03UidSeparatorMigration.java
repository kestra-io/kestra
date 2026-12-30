package io.kestra.repository.postgres.migration;

import java.util.List;

import javax.sql.DataSource;

import io.kestra.core.migration.OtherVersionGuard;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.jdbc.migration.AbstractV2_2_03UidSeparatorMigration;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@Requires(property = "kestra.repository.type", pattern = "postgres")
public class V2_2_03UidSeparatorMigration extends AbstractV2_2_03UidSeparatorMigration {

    private final DataSource dataSource;

    @Inject
    public V2_2_03UidSeparatorMigration(
        final DataSource dataSource,
        final JooqDSLContextWrapper dslContextWrapper,
        final OtherVersionGuard otherVersionGuard
    ) {
        super(dslContextWrapper, otherVersionGuard);
        this.dataSource = dataSource;
    }

    @Override
    protected DataSource dataSource() {
        return dataSource;
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.2.03-uid-separator-postgres.sql");
    }
}
