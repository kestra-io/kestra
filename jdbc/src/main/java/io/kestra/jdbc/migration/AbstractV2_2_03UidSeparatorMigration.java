package io.kestra.jdbc.migration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.impl.DSL;

import com.fasterxml.jackson.databind.JsonNode;

import io.kestra.core.migration.OtherVersionGuard;
import io.kestra.core.models.triggers.multipleflows.DependsOnHashMigrationMapper;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.jdbc.JooqDSLContextWrapper;

public abstract class AbstractV2_2_03UidSeparatorMigration extends AbstractSQLMigrationScript {

    public static final String SCRIPT_ID = "2.2.03-uid-separator";

    private static final Table<Record> WINDOWS_TABLE = DSL.table("multipleconditions");
    private static final Field<Object> KEY_FIELD = field("key");
    private static final Field<Object> VALUE_FIELD = field("value");

    private final JooqDSLContextWrapper dslContextWrapper;
    private final OtherVersionGuard otherVersionGuard;

    protected AbstractV2_2_03UidSeparatorMigration(
        final JooqDSLContextWrapper dslContextWrapper,
        final OtherVersionGuard otherVersionGuard
    ) {
        this.dslContextWrapper = dslContextWrapper;
        this.otherVersionGuard = otherVersionGuard;
    }

    @Override
    public String scriptId() {
        return SCRIPT_ID;
    }

    @Override
    public String description() {
        return "Storage keys: join the parts of every key with '|' so that distinct entities can no longer share one";
    }

    @Override
    public void migrate() throws Exception {
        otherVersionGuard.ensureNoOtherVersionRunning(scriptId(), serviceInstances());

        super.migrate();
        rewriteDependsOnHashes();
    }

    /**
     * The results of an open window are keyed by a hash of each dependency, which SQL can neither compute nor revert.
     */
    private void rewriteDependsOnHashes() {
        List<String> keys = dslContextWrapper.transactionResult(configuration -> DSL.using(configuration)
            .select(KEY_FIELD)
            .from(WINDOWS_TABLE)
            .where(field("condition_id").startsWith(DependsOnHashMigrationMapper.CONDITION_ID_PREFIX))
            .fetch(KEY_FIELD, String.class)
        );
        for (String key : keys) {
            dslContextWrapper.transaction(configuration ->
            {
                DSLContext context = DSL.using(configuration);
                Map<String, Object> window = JacksonMapper.toMap(context.select(VALUE_FIELD).from(WINDOWS_TABLE).where(KEY_FIELD.eq(key)).fetchOne(VALUE_FIELD, String.class));
                if (!DependsOnHashMigrationMapper.hasResults(window)) {
                    return;
                }
                String flow = lastExecutableFlow(context, window);
                if (flow != null) {
                    DependsOnHashMigrationMapper.rewriteResults(window, JacksonMapper.toMap(flow));
                    context.update(WINDOWS_TABLE)
                        .set(VALUE_FIELD, (Object) JSONB.valueOf(JacksonMapper.ofJson().writeValueAsString(window)))
                        .where(KEY_FIELD.eq(key))
                        .execute();
                }
            });
        }
    }

    private static String lastExecutableFlow(DSLContext context, Map<String, Object> window) {
        Object tenantId = window.get("tenantId");
        return context.select(VALUE_FIELD)
            .from(DSL.table("flows"))
            .where(tenantId == null ? field("tenant_id").isNull() : field("tenant_id").eq(tenantId))
            .and(field("namespace").eq(window.get("namespace")))
            .and(field("id").eq(window.get("flowId")))
            .and(DSL.field(DSL.quotedName("draft"), Boolean.class).isFalse())
            .orderBy(field("revision").desc())
            .limit(1)
            .fetchOne(VALUE_FIELD, String.class);
    }

    private static Field<Object> field(String name) {
        return DSL.field(DSL.quotedName(name));
    }

    private List<JsonNode> serviceInstances() {
        return dslContextWrapper.transactionResult(configuration ->
        {
            List<JsonNode> instances = new ArrayList<>();
            for (String json : DSL.using(configuration).select(VALUE_FIELD).from(DSL.table("service_instance")).fetch(VALUE_FIELD, String.class)) {
                instances.add(JacksonMapper.ofJson().readTree(json));
            }
            return instances;
        });
    }
}
