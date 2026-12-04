package io.kestra.jdbc.migration;

public abstract class AbstractV2_2_01SpansMigration extends AbstractSQLMigrationScript {
    @Override
    public String scriptId() {
        return "2.2.01-spans";
    }

    @Override
    public String description() {
        return "Traces: store OpenTelemetry spans collected by Kestra";
    }
}
