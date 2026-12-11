package io.kestra.repository.mysql;

import io.kestra.core.events.EventWaiter;
import io.kestra.jdbc.repository.AbstractJdbcWaiterStateStore;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
@MysqlRepositoryEnabled
public class MysqlWaiterStateStore extends AbstractJdbcWaiterStateStore {
    public MysqlWaiterStateStore(@Named("eventwaiters") MysqlRepository<EventWaiter> repository) {
        super(repository);
    }
}
