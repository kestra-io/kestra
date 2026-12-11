package io.kestra.repository.mysql.migration;

import java.util.List;

import javax.sql.DataSource;

import io.kestra.jdbc.migration.AbstractSQLMigrationScript;
import io.kestra.repository.mysql.MysqlRepositoryEnabled;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
@MysqlRepositoryEnabled
public class V2_2_01NotificationsJsonMigration extends AbstractSQLMigrationScript {

    private static final String SCRIPT_ID = "2.2.01-notifications-json";

    private final DataSource dataSource;

    @Inject
    public V2_2_01NotificationsJsonMigration(final DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public String scriptId() {
        return SCRIPT_ID;
    }

    @Override
    public String description() {
        return "OSS MySQL: store notifications.value and notification_items.value as JSON";
    }

    @Override
    protected DataSource dataSource() {
        return dataSource;
    }

    @Override
    public List<String> sqlResources() {
        return List.of("/migrations/2.2.01-notifications-json-mysql.sql");
    }
}
