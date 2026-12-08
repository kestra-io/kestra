package io.kestra.repository.h2;

import io.kestra.core.events.EventWaiter;
import io.kestra.jdbc.repository.AbstractJdbcWaiterStateStore;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
@H2RepositoryEnabled
public class H2WaiterStateStore extends AbstractJdbcWaiterStateStore {
    public H2WaiterStateStore(@Named("eventwaiters") H2Repository<EventWaiter> repository) {
        super(repository);
    }
}
