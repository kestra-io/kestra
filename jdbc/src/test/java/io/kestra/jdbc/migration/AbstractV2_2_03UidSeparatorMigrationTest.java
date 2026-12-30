package io.kestra.jdbc.migration;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.kestra.core.checkpoint.Checkpoint;
import io.kestra.core.lock.Lock;
import io.kestra.core.mcp.models.McpServer;
import io.kestra.core.mcp.models.McpSession;
import io.kestra.core.models.flows.FlowId;
import io.kestra.core.models.flows.sla.SLAMonitor;
import io.kestra.core.models.kv.PersistedKvMetadata;
import io.kestra.core.models.namespaces.files.NamespaceFileMetadata;
import io.kestra.core.models.topologies.FlowNode;
import io.kestra.core.models.topologies.FlowRelation;
import io.kestra.core.models.topologies.FlowTopology;
import io.kestra.core.models.triggers.TriggerId;
import io.kestra.core.models.triggers.multipleflows.MultipleConditionWindow;
import io.kestra.core.serializers.JacksonMapper;
import io.kestra.core.utils.Hashing;
import io.kestra.core.utils.IdUtils;
import io.kestra.jdbc.JooqDSLContextWrapper;
import io.kestra.plugin.core.trigger.Flow;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(transactional = false)
@Execution(ExecutionMode.SAME_THREAD)
public abstract class AbstractV2_2_03UidSeparatorMigrationTest {

    private static final ObjectMapper MAPPER = JacksonMapper.ofJson();
    private static final String TENANT_ID = "uidsep_tenant";
    private static final String NAMESPACE = "io.kestra.uid_separator";
    private static final Field<Object> KEY_FIELD = DSL.field(DSL.quotedName("key"));
    private static final Field<Object> VALUE_FIELD = DSL.field(DSL.quotedName("value"));
    private static final List<String> TABLES = List.of(
        "flows", "triggers", "multipleconditions", "worker_job_running", "execution_queued", "sla_monitor", "kv_metadata",
        "namespace_file_metadata", "locks", "mcp", "mcp_session", "dashboards", "checkpoints", "flow_topologies"
    );

    @Inject
    JooqDSLContextWrapper dslContextWrapper;

    @Inject
    AbstractV2_2_03UidSeparatorMigration migration;

    @BeforeEach
    void cleanup() {
        dslContextWrapper.transaction(configuration ->
        {
            for (String table : TABLES) {
                DSL.using(configuration).deleteFrom(DSL.table(table)).where(KEY_FIELD.like("uidsep%")).execute();
            }
        });
    }

    @Test
    void shouldRewriteEveryKeyToTheUidOfItsEntity() throws Exception {
        // Given rows stored under the keys the previous version computed
        insert("flows", legacy(TENANT_ID, NAMESPACE, "daily_report", "3"),
            Map.of("tenantId", TENANT_ID, "namespace", NAMESPACE, "id", "daily_report", "revision", 3, "deleted", false),
            Map.of("source_code", "id: daily_report"));
        insert("triggers", legacy(TENANT_ID, NAMESPACE, "daily_report", "every_day"),
            Map.of("tenantId", TENANT_ID, "namespace", NAMESPACE, "flowId", "daily_report", "triggerId", "every_day", "disabled", false));

        MultipleConditionWindow window = MultipleConditionWindow.builder()
            .tenantId(TENANT_ID).namespace(NAMESPACE).flowId("daily_report").conditionId("both_done")
            .start(ZonedDateTime.parse("2026-12-21T00:00:00Z")).end(ZonedDateTime.parse("2026-12-22T00:00:00Z"))
            .results(Map.of())
            .build();
        insert("multipleconditions", legacy(TENANT_ID, NAMESPACE, "daily_report", "both_done"), window);

        insert("worker_job_running", legacy(TENANT_ID, NAMESPACE, "daily_report", "every_day"), Map.of(
            "type", "trigger",
            "workerInstance", Map.of("uid", "worker-1"),
            "trigger", Map.of("id", "every_day", "type", "io.kestra.plugin.core.trigger.Schedule"),
            "data", Map.of("tenantId", TENANT_ID, "namespace", NAMESPACE, "flowId", "daily_report")
        ));
        insert("execution_queued", legacy(TENANT_ID, NAMESPACE, "daily_report", "uidsep_exec"), Map.of(
            "tenantId", TENANT_ID, "namespace", NAMESPACE, "flowId", "daily_report",
            "execution", Map.of("id", "uidsep_exec"),
            "date", Instant.parse("2026-12-21T10:00:00.123Z")
        ));

        SLAMonitor slaMonitor = SLAMonitor.builder().executionId("uidsep_exec").slaId("max_duration").deadline(Instant.parse("2026-12-21T10:00:00.123Z")).build();
        insert("sla_monitor", legacy("uidsep_exec", "max_duration"), slaMonitor);

        PersistedKvMetadata kv = PersistedKvMetadata.builder()
            .tenantId(TENANT_ID).namespace(NAMESPACE).name("api_token").revision(2).last(true)
            .created(Instant.parse("2026-12-21T10:00:00.123Z")).updated(Instant.parse("2026-12-21T10:00:00.123Z"))
            .build();
        insert("kv_metadata", legacy(TENANT_ID, NAMESPACE, "api_token", "2"), kv);

        NamespaceFileMetadata file = NamespaceFileMetadata.builder()
            .tenantId(TENANT_ID).namespace(NAMESPACE).path("/scripts/run_me.py").revision(1).last(true).size(1L)
            .created(Instant.parse("2026-12-21T10:00:00.123Z")).updated(Instant.parse("2026-12-21T10:00:00.123Z"))
            .build();
        insert("namespace_file_metadata", legacy(TENANT_ID, NAMESPACE, "/scripts/run_me.py", "1"), file);

        Lock lock = Lock.builder().category("uidsep_lock").id("daily_report").owner("owner-1").createdAt(Instant.now()).build();
        insert("locks", legacy("uidsep_lock", "daily_report"), lock);

        Map<String, Object> lease = MAPPER.convertValue(Lock.builder().category("uidsep_lease").id("worker_1").owner("owner-1").createdAt(Instant.now()).build(), Map.class);
        lease.put("tenantId", TENANT_ID);
        String leaseKey = IdUtils.fromParts("uidsep_lease", TENANT_ID, "worker_1");
        insert("locks", leaseKey, lease);

        McpServer mcpServer = new McpServer(TENANT_ID, "ops_tools", null, null, null, null, null, null, false, false, false, null, null);
        insert("mcp", legacy(TENANT_ID, "ops_tools"), mcpServer);

        McpSession mcpSession = new McpSession(TENANT_ID, "ops_tools", "session1", "node-1", "user-1", false);
        insert("mcp_session", legacy(TENANT_ID, "ops_tools", "session1"), mcpSession);

        insert("dashboards", legacy(TENANT_ID, "ops_overview"),
            Map.of("tenantId", TENANT_ID, "id", "ops_overview", "title", "Ops overview", "deleted", false),
            Map.of("source_code", "id: ops_overview"));

        Checkpoint checkpoint = new Checkpoint(TENANT_ID, "uidsep_exec", "taskrun1", "last_offset", "{}");
        insertCheckpoint(checkpoint);

        // When
        migration.migrate();

        // Then
        assertRekeyed("flows", legacy(TENANT_ID, NAMESPACE, "daily_report", "3"), FlowId.uid(TENANT_ID, NAMESPACE, "daily_report", Optional.of(3)));
        assertRekeyed("triggers", legacy(TENANT_ID, NAMESPACE, "daily_report", "every_day"), TriggerId.of(TENANT_ID, NAMESPACE, "daily_report", "every_day").uid());
        assertRekeyed("multipleconditions", legacy(TENANT_ID, NAMESPACE, "daily_report", "both_done"), window.uid());
        assertRekeyed("worker_job_running", legacy(TENANT_ID, NAMESPACE, "daily_report", "every_day"), IdUtils.fromParts(TENANT_ID, NAMESPACE, "daily_report", "every_day"));
        assertRekeyed("execution_queued", legacy(TENANT_ID, NAMESPACE, "daily_report", "uidsep_exec"), IdUtils.fromParts(TENANT_ID, NAMESPACE, "daily_report", "uidsep_exec"));
        assertRekeyed("sla_monitor", legacy("uidsep_exec", "max_duration"), slaMonitor.uid());
        assertRekeyed("kv_metadata", legacy(TENANT_ID, NAMESPACE, "api_token", "2"), kv.uid());
        assertRekeyed("namespace_file_metadata", legacy(TENANT_ID, NAMESPACE, "/scripts/run_me.py", "1"), file.uid());
        assertRekeyed("locks", legacy("uidsep_lock", "daily_report"), lock.uid());
        assertRekeyed("locks", leaseKey, leaseKey);
        assertRekeyed("mcp", legacy(TENANT_ID, "ops_tools"), mcpServer.uid());
        assertRekeyed("mcp_session", legacy(TENANT_ID, "ops_tools", "session1"), mcpSession.uid());
        assertRekeyed("dashboards", legacy(TENANT_ID, "ops_overview"), IdUtils.fromParts(TENANT_ID, "ops_overview"));
        assertRekeyed("checkpoints", legacy(TENANT_ID, "uidsep_exec", "taskrun1", "last_offset"), checkpoint.uid());
    }

    @Test
    void shouldRewriteTheFlowUidsEmbeddedInATopology() throws Exception {
        // Given a topology stored by the previous version, its nodes carrying the uid it computed
        FlowNode legacySource = FlowNode.builder().uid(legacy(TENANT_ID, NAMESPACE, "parent_flow")).tenantId(TENANT_ID).namespace(NAMESPACE).id("parent_flow").build();
        FlowNode legacyDestination = FlowNode.builder().uid(legacy(TENANT_ID, NAMESPACE, "child_flow")).tenantId(TENANT_ID).namespace(NAMESPACE).id("child_flow").build();
        FlowTopology legacyTopology = FlowTopology.builder().source(legacySource).relation(FlowRelation.FLOW_TASK).destination(legacyDestination).build();
        insert("flow_topologies", legacyTopology.uid(), legacyTopology);

        // When
        migration.migrate();

        // Then
        String sourceUid = FlowId.uidWithoutRevision(TENANT_ID, NAMESPACE, "parent_flow");
        String destinationUid = FlowId.uidWithoutRevision(TENANT_ID, NAMESPACE, "child_flow");
        String expectedKey = destinationUid + "|" + sourceUid;
        assertRekeyed("flow_topologies", legacyTopology.uid(), expectedKey);

        FlowTopology migrated = MAPPER.readValue(value("flow_topologies", expectedKey), FlowTopology.class);
        assertThat(migrated.getSource().getUid()).isEqualTo(sourceUid);
        assertThat(migrated.getDestination().getUid()).isEqualTo(destinationUid);
        assertThat(migrated.uid()).isEqualTo(expectedKey);
    }

    @Test
    void shouldKeepTheProgressOfAnOpenDependsOnWindow() throws Exception {
        // the dependencies of the last executable revision count, not the ones of the draft above it
        insert("flows", legacy(TENANT_ID, NAMESPACE, "report", "1"), flow(1, false, "orders_load"), Map.of("source_code", "id: report"));
        insert("flows", legacy(TENANT_ID, NAMESPACE, "report", "2"), flow(2, true, "draft_load"), Map.of("source_code", "id: report"));
        MultipleConditionWindow window = MultipleConditionWindow.builder()
            .tenantId(TENANT_ID).namespace(NAMESPACE).flowId("report").conditionId("depends_on_all_loaded")
            .start(ZonedDateTime.parse("2026-12-21T00:00:00Z")).end(ZonedDateTime.parse("2026-12-22T00:00:00Z"))
            .results(Map.of(Hashing.hashToString(NAMESPACE + "_orders_loadtrueSUCCESS,WARNINGteam:data"), true, "changed", true))
            .outputs(Map.of("rows", 12))
            .build();
        insert("multipleconditions", legacy(TENANT_ID, NAMESPACE, "report", "depends_on_all_loaded"), window);
        String expectedHash = Flow.builder()
            .id("all_loaded")
            .dependsOn(List.of(MAPPER.convertValue(dependency("orders_load"), Flow.Dependency.class)))
            .build()
            .dependsOnAsMultipleCondition().getConditions().keySet().iterator().next();

        migration.migrate();
        migration.migrate();

        MultipleConditionWindow migrated = MAPPER.readValue(value("multipleconditions", window.uid()), MultipleConditionWindow.class);
        assertThat(migrated.getResults()).containsOnly(Map.entry(expectedHash, true), Map.entry("changed", true));
        assertThat(migrated.getOutputs()).isEqualTo(Map.of("rows", 12));
        assertThat(migrated.getEnd().toInstant()).isEqualTo(window.getEnd().toInstant());
    }

    private static Map<String, Object> flow(int revision, boolean draft, String upstream) {
        return Map.of(
            "tenantId", TENANT_ID, "namespace", NAMESPACE, "id", "report", "revision", revision, "draft", draft, "deleted", false,
            "triggers", List.of(Map.of("id", "all_loaded", "type", Flow.class.getName(), "dependsOn", List.of(dependency(upstream), Map.of("flowId", "other"))))
        );
    }

    private static Map<String, Object> dependency(String flowId) {
        return Map.of("namespace", NAMESPACE, "flowId", flowId, "when", "true", "states", List.of("WARNING", "SUCCESS"), "labels", Map.of("team", "data"));
    }

    private static String legacy(String... parts) {
        return IdUtils.routingKeyFromParts(parts);
    }

    private void insert(String table, String key, Object entity) throws Exception {
        insert(table, key, entity, Map.of());
    }

    private void insert(String table, String key, Object entity, Map<String, Object> otherColumns) throws Exception {
        String json = MAPPER.writeValueAsString(entity);
        dslContextWrapper.transaction(configuration ->
        {
            var insert = DSL.using(configuration)
                .insertInto(DSL.table(table))
                .set(KEY_FIELD, (Object) key)
                .set(VALUE_FIELD, (Object) JSONB.valueOf(json));
            for (var column : otherColumns.entrySet()) {
                insert = insert.set(DSL.field(DSL.quotedName(column.getKey())), column.getValue());
            }
            insert.execute();
        });
    }

    private void insertCheckpoint(Checkpoint checkpoint) {
        dslContextWrapper.transaction(configuration -> DSL.using(configuration)
            .insertInto(DSL.table("checkpoints"))
            .set(KEY_FIELD, (Object) legacy(checkpoint.tenantId(), checkpoint.executionId(), checkpoint.taskRunId(), checkpoint.key()))
            .set(DSL.field(DSL.quotedName("tenant_id")), (Object) checkpoint.tenantId())
            .set(DSL.field(DSL.quotedName("execution_id")), (Object) checkpoint.executionId())
            .set(DSL.field(DSL.quotedName("task_run_id")), (Object) checkpoint.taskRunId())
            .set(DSL.field(DSL.quotedName("checkpoint_key")), (Object) checkpoint.key())
            .set(VALUE_FIELD, (Object) checkpoint.value())
            .execute()
        );
    }

    private void assertRekeyed(String table, String legacyKey, String expectedKey) {
        List<String> keys = dslContextWrapper.transactionResult(configuration -> DSL.using(configuration)
            .select(KEY_FIELD)
            .from(DSL.table(table))
            .where(KEY_FIELD.in(legacyKey, expectedKey))
            .fetch(KEY_FIELD, String.class)
        );
        assertThat(keys).as(table).containsExactly(expectedKey);
    }

    private String value(String table, String key) {
        return dslContextWrapper.transactionResult(configuration -> DSL.using(configuration)
            .select(VALUE_FIELD)
            .from(DSL.table(table))
            .where(KEY_FIELD.eq(key))
            .fetchOne(VALUE_FIELD, String.class)
        );
    }
}
