package io.kestra.jdbc.migration;

public abstract class AbstractV2_2_02WidenFlowIdMigration extends AbstractSQLMigrationScript {
    @Override
    public String scriptId() {
        return "2.2.02-widen-flow-id";
    }

    @Override
    public String description() {
        return "Flows: widen the id column to 150 to match the flow id size limit";
    }
}
