package io.kestra.jdbc.migration;

public abstract class AbstractV2_1_10EventWaitersMigration extends AbstractSQLMigrationScript {
    @Override
    public String scriptId() {
        return "2.1.10-event-waiters";
    }

    @Override
    public String description() {
        return "Events: store the waiters registered by WaitForEvent tasks, per vNode";
    }
}
