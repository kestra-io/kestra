package io.kestra.jdbc.repository;

import java.util.List;
import java.util.Set;

import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.impl.DSL;

import io.kestra.core.events.EventWaiter;
import io.kestra.core.events.WaiterStateStore;

/**
 * Writes commit on their own connection: the scheduler writes from the event queue poll transaction, which must not
 * hold waiter rows nor roll back a write the scheduler cache already applied.
 */
public abstract class AbstractJdbcWaiterStateStore extends AbstractJdbcRepository implements WaiterStateStore {
    private static final Field<Integer> VNODE_FIELD = field("vnode", Integer.class);
    private static final Field<String> PARTITION_KEY_FIELD = field("partition_key", String.class);

    protected final io.kestra.jdbc.AbstractJdbcRepository<EventWaiter> jdbcRepository;

    protected AbstractJdbcWaiterStateStore(io.kestra.jdbc.AbstractJdbcRepository<EventWaiter> jdbcRepository) {
        this.jdbcRepository = jdbcRepository;
    }

    @Override
    public void save(EventWaiter waiter) {
        this.jdbcRepository.getDslContextWrapper().requireNewTransaction(
            configuration -> this.jdbcRepository.persist(waiter, DSL.using(configuration), null)
        );
    }

    @Override
    public List<EventWaiter> find(String partitionKey) {
        return fetch(PARTITION_KEY_FIELD.eq(partitionKey));
    }

    @Override
    public List<EventWaiter> findAllForVNodes(Set<Integer> vNodes) {
        return fetch(VNODE_FIELD.in(vNodes));
    }

    @Override
    public void delete(String taskRunId) {
        this.jdbcRepository
            .getDslContextWrapper()
            .requireNewTransaction(configuration -> DSL.using(configuration)
                .delete(this.jdbcRepository.getTable())
                .where(KEY_FIELD.eq(taskRunId))
                .execute()
            );
    }

    private List<EventWaiter> fetch(Condition condition) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration -> this.jdbcRepository.fetch(
                DSL.using(configuration)
                    .select(VALUE_FIELD)
                    .from(this.jdbcRepository.getTable())
                    .where(condition)
            ));
    }
}
