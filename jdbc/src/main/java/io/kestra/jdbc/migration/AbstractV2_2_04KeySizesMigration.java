package io.kestra.jdbc.migration;

public abstract class AbstractV2_2_04KeySizesMigration extends AbstractSQLMigrationScript {
    @Override
    public String scriptId() {
        return "2.2.04-key-sizes";
    }

    @Override
    public String description() {
        return "Widen the key columns to the longest key their parts allow";
    }
}
