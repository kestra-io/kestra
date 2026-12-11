package io.kestra.jdbc.repository;

import java.util.List;
import java.util.Map;

import org.jooq.Condition;
import org.jooq.impl.DSL;

import io.kestra.core.notification.NotificationItemRepositoryInterface;
import io.kestra.core.notification.model.NotificationItem;
import io.kestra.core.notification.model.NotificationItemOutcome;
import io.kestra.core.repositories.ArrayListTotal;

import io.micronaut.data.model.Pageable;

/**
 * {@code notification_items} is not tenant-scoped the way most tables are: like {@code notifications}
 * (see {@link AbstractJdbcNotificationRepository}), every query builds its own condition instead of
 * relying on the inherited {@code defaultFilter(tenantId)}/{@code defaultFilter()}, which are
 * neutralized here.
 * <p>
 * Every operation-scoped lookup (tallying, purge) filters through the {@code (tenant_id,
 * operation_id)} index rather than the physical {@code "key"} column.
 */
public class AbstractJdbcNotificationItemRepository extends AbstractJdbcCrudRepository<NotificationItem> implements NotificationItemRepositoryInterface {

    public AbstractJdbcNotificationItemRepository(io.kestra.jdbc.AbstractJdbcRepository<NotificationItem> jdbcRepository) {
        super(jdbcRepository);
    }

    @Override
    public List<NotificationItem> create(List<NotificationItem> items) {
        saveBatch(items);
        return items;
    }

    @Override
    public NotificationItem update(NotificationItem item) {
        return save(item);
    }

    @Override
    public Map<NotificationItemOutcome, Long> countUpToDateOperationOutcomesByOperationId(String tenantId, String operationId) {
        return countOperationOutcomesByOperationId(tenantId, operationId);
    }

    @Override
    public Map<NotificationItemOutcome, Long> countOperationOutcomesByOperationId(String tenantId, String operationId) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> DSL
                    .using(configuration)
                    .select(field("outcome", String.class), DSL.count())
                    .from(this.jdbcRepository.getTable())
                    .where(tenantAndOperationCondition(tenantId, operationId))
                    .groupBy(field("outcome"))
                    .fetchMap(r -> NotificationItemOutcome.valueOf(r.value1()), r -> r.value2().longValue())
            );
    }

    @Override
    public List<String> findResourceIds(String tenantId, String operationId, NotificationItemOutcome outcome) {
        Condition condition = operationOutcomeCondition(tenantId, operationId, outcome);

        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> DSL
                    .using(configuration)
                    .select(field("resource_id", String.class))
                    .from(this.jdbcRepository.getTable())
                    .where(condition)
                    .fetch(r -> r.value1())
            );
    }

    @Override
    public List<NotificationItem> findByOperationId(String tenantId, String operationId) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> this.jdbcRepository.fetch(
                    DSL
                        .using(configuration)
                        .select(field("value"))
                        .from(this.jdbcRepository.getTable())
                        .where(tenantAndOperationCondition(tenantId, operationId))
                )
            );
    }

    @Override
    public ArrayListTotal<NotificationItem> findByOperationId(Pageable pageable, String tenantId, String operationId, NotificationItemOutcome outcome) {
        return findPage(pageable, DSL.noCondition(), operationOutcomeCondition(tenantId, operationId, outcome), field("resource_id").asc());
    }

    @Override
    public int deleteByOperationIds(List<TenantOperationId> operationIds) {
        if (operationIds.isEmpty()) {
            return 0;
        }

        Condition condition = operationIds.stream()
            .map(ref -> tenantAndOperationCondition(ref.tenantId(), ref.operationId()))
            .reduce(Condition::or)
            .orElseThrow();

        return purge(DSL.noCondition(), condition);
    }

    private Condition operationOutcomeCondition(String tenantId, String operationId, NotificationItemOutcome outcome) {
        Condition condition = tenantAndOperationCondition(tenantId, operationId);
        return outcome == null ? condition : condition.and(field("outcome").eq(outcome.name()));
    }

    private Condition tenantAndOperationCondition(String tenantId, String operationId) {
        Condition tenantCondition = tenantId == null ? field("tenant_id").isNull() : field("tenant_id").eq(tenantId);
        return tenantCondition.and(field("operation_id").eq(operationId));
    }

    @Override
    protected Condition defaultFilter(String tenantId) {
        return DSL.noCondition();
    }

    @Override
    protected Condition defaultFilter() {
        return DSL.noCondition();
    }
}
