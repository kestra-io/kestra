package io.kestra.jdbc.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jooq.*;
import org.jooq.Record;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.jooq.impl.DSL;

import com.google.common.base.Throwables;

import io.kestra.core.models.FetchVersion;
import io.kestra.core.models.QueryFilter;
import io.kestra.core.models.TenantAndNamespace;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.models.tasks.retrys.Random;
import io.kestra.core.repositories.ArrayListTotal;
import io.kestra.core.repositories.KvMetadataRepositoryInterface;
import io.kestra.core.storages.kv.KVStoreException;
import io.kestra.core.utils.RetryUtils;

import io.micronaut.data.model.Pageable;
import jakarta.annotation.Nullable;

public abstract class AbstractJdbcKvMetadataRepository extends AbstractJdbcCrudRepository<PersistedKvMetadata> implements KvMetadataRepositoryInterface {
    // Bounded by time, not attempts: a writer can lose once per concurrent writer, and the random delay spreads the losers out.
    private static final RetryUtils.Retryer REVISION_CONFLICT_RETRYER = RetryUtils
        .<Object, KVStoreException> of(
            Random.builder()
                .minInterval(Duration.ofMillis(1))
                .maxInterval(Duration.ofMillis(100))
                .maxAttempts(-1)
                .maxDuration(Duration.ofSeconds(10))
                .build(),
            KVStoreException::new
        )
        .retryerIf(AbstractJdbcKvMetadataRepository::isConstraintViolation);

    public AbstractJdbcKvMetadataRepository(
        io.kestra.jdbc.AbstractJdbcRepository<PersistedKvMetadata> jdbcRepository) {
        super(jdbcRepository);
    }

    @Override
    protected Condition defaultFilter(String tenantId, boolean allowDeleted) {
        return super.defaultFilter(tenantId, allowDeleted).and(aclCondition(QueryFilter.Resource.KV_METADATA));
    }

    private static Condition lastCondition(boolean isLast) {
        return field("last").eq(isLast);
    }

    private static Condition lastCondition() {
        return lastCondition(true);
    }

    abstract protected Condition findCondition(String query);

    @Override
    protected Condition findQueryCondition(String query) {
        return findCondition(query);
    }

    @Override
    public Set<String> findDistinctNamespace(String tenantId) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(
                configuration -> new HashSet<>(
                    DSL
                        .using(configuration)
                        .select(field("namespace"))
                        .from(this.jdbcRepository.getTable())
                        .where(this.defaultFilter(tenantId, false))
                        .and(lastCondition())
                        .groupBy(field("namespace"))
                        .fetch()
                        .map(record -> record.getValue("namespace", String.class))
                )
            );
    }

    @Override
    public Optional<PersistedKvMetadata> findByName(String tenantId, String namespace, String name) {
        var condition = field("namespace").eq(namespace)
            .and(field("name").eq(name))
            .and(lastCondition());
        return findOne(tenantId, condition, true);
    }

    private Condition findSelect(
        @Nullable List<QueryFilter> filters,
        boolean allowExpired,
        FetchVersion fetchBehavior) {
        var condition = allowExpired ? DSL.noCondition()
            : DSL.or(
                field("expiration_date").greaterThan(Instant.now()),
                field("expiration_date").isNull()
            );

        condition = condition.and(this.filter(filters, "updated", QueryFilter.Resource.KV_METADATA));

        switch (fetchBehavior) {
            case LATEST -> condition = condition.and(lastCondition());
            case OLD -> condition = condition.and(lastCondition(false));
        }

        return condition;
    }

    @Override
    public ArrayListTotal<PersistedKvMetadata> find(Pageable pageable, String tenantId, List<QueryFilter> filters, boolean allowDeleted, boolean allowExpired, FetchVersion fetchBehavior) {
        var condition = findSelect(filters, allowExpired, fetchBehavior);
        return this.findPage(pageable, tenantId, condition, allowDeleted);
    }

    @Override
    public PersistedKvMetadata delete(PersistedKvMetadata persistedKvMetadata) {
        return this.save(persistedKvMetadata.toDeleted());
    }

    @Override
    public Integer purge(List<PersistedKvMetadata> persistedKvsMetadata) {
        return this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                DSLContext context = DSL.using(configuration);

                Map<TenantAndNamespace, List<PersistedKvMetadata>> byTenantNamespace = persistedKvsMetadata.stream().collect(
                    Collectors.toMap(
                        kvMetadata -> new TenantAndNamespace(kvMetadata.getTenantId(), kvMetadata.getNamespace()),
                        List::of,
                        (kv1, kv2) -> Stream.concat(kv1.stream(), kv2.stream()).toList()
                    )
                );

                return byTenantNamespace.entrySet().stream().reduce(0, (totalForTenantNamespace, e) ->
                {
                    DeleteConditionStep<Record> deleteCondition = context.delete(this.jdbcRepository.getTable())
                        .where(this.defaultFilter(e.getKey().tenantId(), true))
                        .and(field("namespace").eq(e.getKey().namespace()))
                        .and(field("last").in(true, false));
                    if (e.getValue().getFirst().getRevision() == null) {
                        deleteCondition = deleteCondition.and(field("name").in(persistedKvsMetadata.stream().map(PersistedKvMetadata::getName).toList()));
                    } else {
                        deleteCondition = deleteCondition.and(
                            DSL.or(
                                e.getValue().stream().map(
                                    kvMetadata -> DSL.and(
                                        field("name").eq(kvMetadata.getName()),
                                        field("version").eq(
                                            kvMetadata.getRevision()
                                        )
                                    )
                                ).toList()
                            )
                        );
                    }

                    int deletedAmount = deleteCondition.execute();

                    return totalForTenantNamespace + deletedAmount;
                }, Integer::sum);
            });
    }

    @Override
    public PersistedKvMetadata save(PersistedKvMetadata kvMetadata) {
        return REVISION_CONFLICT_RETRYER.run(() -> this.jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration -> saveKvMetadata(DSL.using(configuration), kvMetadata))
        );
    }

    @Override
    public void setValueFileIfAbsent(PersistedKvMetadata item, String valueFile) {
        this.jdbcRepository
            .getDslContextWrapper()
            .transaction(configuration ->
            {
                DSLContext context = DSL.using(configuration);
                // Locks the row and re-reads it, so a concurrent save that flipped `last` or `deleted` is kept.
                this.jdbcRepository.fetchOne(
                    context.select(VALUE_FIELD)
                        .from(this.jdbcRepository.getTable())
                        .where(KEY_FIELD.eq(this.jdbcRepository.key(item)))
                        .forUpdate()
                )
                    .filter(stored -> stored.getValueFile() == null)
                    .ifPresent(stored ->
                    {
                        PersistedKvMetadata migrated = stored.toBuilder().valueFile(valueFile).build();
                        this.jdbcRepository.persist(migrated, context, this.jdbcRepository.persistFields(migrated));
                    });
            });
    }

    private PersistedKvMetadata saveKvMetadata(DSLContext context, PersistedKvMetadata kvMetadata) {
        // One read for both the revision and the row to retire, so a concurrent writer can only make the insert below conflict.
        Optional<PersistedKvMetadata> highest = highestRevision(context, kvMetadata);
        Optional<PersistedKvMetadata> maybePrevious = highest.filter(PersistedKvMetadata::isLast);
        if (kvMetadata.isDeleted() && maybePrevious.isPresent()) {
            PersistedKvMetadata deleted = maybePrevious.get().toBuilder().deleted(true).updated(Instant.now()).build();
            this.jdbcRepository.persist(deleted, context, this.jdbcRepository.persistFields(deleted));
            return deleted;
        }

        // The highest stored revision, not the last one: a purge can remove the last row and keep older ones.
        int highestRevision = highest.map(PersistedKvMetadata::getRevision).orElse(0);
        PersistedKvMetadata kvMetadataToPersist = kvMetadata.asLastAfter(highestRevision);
        maybePrevious.ifPresent(previous ->
        {
            PersistedKvMetadata previousAsNotLast = previous.toBuilder().last(false).build();
            this.jdbcRepository.persist(previousAsNotLast, context, this.jdbcRepository.persistFields(previousAsNotLast));
        });

        // A plain insert, not an upsert, so a concurrent writer of the same revision fails instead of overwriting it.
        context.insertInto(this.jdbcRepository.getTable())
            .set(KEY_FIELD, this.jdbcRepository.key(kvMetadataToPersist))
            .set(this.jdbcRepository.persistFields(kvMetadataToPersist))
            .execute();
        return kvMetadataToPersist;
    }

    private Optional<PersistedKvMetadata> highestRevision(DSLContext context, PersistedKvMetadata kvMetadata) {
        return this.jdbcRepository.fetchOne(
            context.select(VALUE_FIELD)
                .from(this.jdbcRepository.getTable())
                .where(this.defaultFilter(kvMetadata.getTenantId(), true))
                .and(field("namespace").eq(kvMetadata.getNamespace()))
                .and(field("name").eq(kvMetadata.getName()))
                .and(field("last").in(true, false))
                .orderBy(field("version").desc())
                .limit(1)
        );
    }

    private static boolean isConstraintViolation(Throwable e) {
        return Throwables.getCausalChain(e).stream().anyMatch(IntegrityConstraintViolationException.class::isInstance);
    }
}
