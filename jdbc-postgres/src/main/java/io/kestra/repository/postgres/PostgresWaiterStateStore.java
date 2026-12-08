package io.kestra.repository.postgres;

import io.kestra.core.events.EventWaiter;
import io.kestra.jdbc.repository.AbstractJdbcWaiterStateStore;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
@PostgresRepositoryEnabled
public class PostgresWaiterStateStore extends AbstractJdbcWaiterStateStore {
    public PostgresWaiterStateStore(@Named("eventwaiters") PostgresRepository<EventWaiter> repository) {
        super(repository);
    }
}
