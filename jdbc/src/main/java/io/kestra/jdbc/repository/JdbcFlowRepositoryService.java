package io.kestra.jdbc.repository;

import org.jooq.*;
import org.jooq.Record;
import org.jooq.impl.DSL;

import io.kestra.core.models.flows.FlowInterface;
import io.kestra.jdbc.AbstractJdbcRepository;

import static io.kestra.jdbc.repository.AbstractJdbcRepository.field;

public abstract class JdbcFlowRepositoryService {
    private static final String LATEST_ALIAS = "latest_rev_ft";
    private static final String GROUP_ALIAS = "rev_group";
    private static final String REVISION_ALIAS = "rev";

    public static Table<Record> lastRevision(AbstractJdbcRepository<? extends FlowInterface> jdbcRepository, boolean asterisk) {
        return lastRevision(jdbcRepository, asterisk, DSL.noCondition());
    }

    /**
     * Same as {@link #lastRevision(AbstractJdbcRepository, boolean)} but lets the caller restrict the
     * rows the latest revision is computed over.
     * <p>
     * The condition is applied <em>before</em> the grouping, so it can turn a table-wide aggregation
     * into one that only reads the rows it needs. Only columns that are constant for every revision of
     * a flow ({@code tenant_id}, {@code namespace}, {@code id}) may be used here: filtering on
     * {@code deleted} or {@code revision} would change which row is considered the latest one, and
     * for {@code deleted} that silently resurrects deleted flows (the tombstone row is the latest
     * revision, so it must stay inside the aggregation and be filtered out by the caller afterwards).
     */
    public static Table<Record> lastRevision(AbstractJdbcRepository<? extends FlowInterface> jdbcRepository, boolean asterisk, Condition pushDown) {
        return lastRevision(jdbcRepository, asterisk, false, pushDown);
    }

    /**
     * Same shape as {@link #lastRevision(AbstractJdbcRepository, boolean)} but, when
     * {@code excludeDraft} is true, ignores draft revisions before resolving the latest revision.
     * A flow whose latest revision is a draft therefore resolves to its most recent non-draft
     * revision, and a flow with only draft revisions returns no row at all. This is the lookup
     * used when starting a new execution without an explicit revision.
     */
    public static Table<Record> lastNonDraftRevision(AbstractJdbcRepository<? extends FlowInterface> jdbcRepository, boolean asterisk) {
        return lastRevision(jdbcRepository, asterisk, true, DSL.noCondition());
    }

    /**
     * Same as {@link #lastNonDraftRevision(AbstractJdbcRepository, boolean)} with a caller supplied
     * condition, see {@link #lastRevision(AbstractJdbcRepository, boolean, Condition)} for what may
     * safely be pushed down.
     */
    public static Table<Record> lastNonDraftRevision(AbstractJdbcRepository<? extends FlowInterface> jdbcRepository, boolean asterisk, Condition pushDown) {
        return lastRevision(jdbcRepository, asterisk, true, pushDown);
    }

    /**
     * Resolves the latest revision of every flow with a grouped aggregate rather than a window
     * function.
     * <p>
     * {@code ROW_NUMBER() OVER (PARTITION BY tenant_id, namespace, id ORDER BY revision DESC)} has to
     * sort the whole result set before it can drop all but the first row of each partition, and the
     * sort cannot be served by the index because it asks for descending order. {@code MAX(revision)}
     * asks the same question without requiring any particular order, so no sort is needed.
     * <p>
     * The returned table keeps the shape callers already rely on ({@code key} + {@code revision}, or
     * every column when {@code asterisk} is true), so it can still be selected from or joined on
     * {@code key} exactly as before.
     */
    private static Table<Record> lastRevision(AbstractJdbcRepository<? extends FlowInterface> jdbcRepository, boolean asterisk, boolean excludeDraft, Condition pushDown) {
        return jdbcRepository
            .getDslContextWrapper()
            .transactionResult(configuration ->
            {
                DSLContext context = DSL.using(configuration);

                Table<?> table = jdbcRepository.getTable();
                Table<?> latest = table.as(LATEST_ALIAS);

                Condition filter = DSL.noCondition();
                if (excludeDraft) {
                    filter = filter.and(field("draft", Boolean.class).isFalse());
                }
                if (pushDown != null) {
                    filter = filter.and(pushDown);
                }

                Field<String> tenantIdField = field("tenant_id", String.class);
                Field<String> namespaceField = field("namespace", String.class);
                Field<String> idField = field("id", String.class);
                Field<Integer> revisionField = field("revision", Integer.class);

                Table<?> grouped = context
                    .select(
                        tenantIdField.as("tenant_id"),
                        namespaceField.as("namespace"),
                        idField.as("id"),
                        DSL.max(revisionField).as("revision")
                    )
                    .from(table)
                    .where(filter)
                    .groupBy(tenantIdField, namespaceField, idField)
                    .asTable(GROUP_ALIAS);

                // an aliased table does not resolve bare column names, so the join has to use qualified ones
                // tenant_id is nullable, and a plain equality would never match those rows
                Condition on = qualified(LATEST_ALIAS, "tenant_id", String.class)
                    .isNotDistinctFrom(qualified(GROUP_ALIAS, "tenant_id", String.class))
                    .and(qualified(LATEST_ALIAS, "namespace", String.class).eq(qualified(GROUP_ALIAS, "namespace", String.class)))
                    .and(qualified(LATEST_ALIAS, "id", String.class).eq(qualified(GROUP_ALIAS, "id", String.class)))
                    .and(qualified(LATEST_ALIAS, "revision", Integer.class).eq(qualified(GROUP_ALIAS, "revision", Integer.class)));

                // There is an issue in jOOQ with MySQL due to some limitations on MySQL.
                // So we need to qualify the asterisk see https://github.com/jOOQ/jOOQ/issues/15975.
                SelectFieldOrAsterisk[] outerFields = asterisk
                    ? new SelectFieldOrAsterisk[]{ latest.asterisk() }
                    : new SelectFieldOrAsterisk[]{
                        qualified(LATEST_ALIAS, "key", String.class),
                        qualified(LATEST_ALIAS, "revision", Integer.class),
                    };

                return context
                    .select(outerFields)
                    .from(grouped)
                    .join(latest)
                    .on(on)
                    .asTable(REVISION_ALIAS);
            });
    }

    private static <T> Field<T> qualified(String tableAlias, String column, Class<T> type) {
        return DSL.field(DSL.quotedName(tableAlias, column), type);
    }
}
