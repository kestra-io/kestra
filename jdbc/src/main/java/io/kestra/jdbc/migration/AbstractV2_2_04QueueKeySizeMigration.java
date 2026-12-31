package io.kestra.jdbc.migration;

public abstract class AbstractV2_2_04QueueKeySizeMigration extends AbstractSQLMigrationScript {
    @Override
    public String scriptId() {
        return "2.2.04-queue-key-size";
    }

    @Override
    public String description() {
        return "Queue: widen the key column to the longest message key";
    }
}
