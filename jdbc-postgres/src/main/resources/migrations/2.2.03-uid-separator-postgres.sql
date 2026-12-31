-- Storage keys: the parts of a key are now joined with '|', which no validated id accepts, instead of '_', which most do.
-- Each key is rebuilt from the columns it is made of, so running this script again leaves the keys unchanged.

UPDATE flows SET "key" = CONCAT_WS('|', tenant_id, namespace, id, revision)
WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, id, revision);

UPDATE triggers SET "key" = CONCAT_WS('|', tenant_id, namespace, flow_id, trigger_id)
WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, flow_id, trigger_id);

UPDATE multipleconditions SET "key" = CONCAT_WS('|', tenant_id, namespace, flow_id, condition_id)
WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, flow_id, condition_id);

UPDATE worker_job_running
SET "key" = CONCAT_WS('|', value #>> '{data,tenantId}', value #>> '{data,namespace}', value #>> '{data,flowId}', value #>> '{trigger,id}')
WHERE value ->> 'type' = 'trigger'
  AND value #>> '{data,flowId}' IS NOT NULL
  AND "key" <> CONCAT_WS('|', value #>> '{data,tenantId}', value #>> '{data,namespace}', value #>> '{data,flowId}', value #>> '{trigger,id}');

UPDATE execution_queued SET "key" = CONCAT_WS('|', tenant_id, namespace, flow_id, value #>> '{execution,id}')
WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, flow_id, value #>> '{execution,id}');

UPDATE sla_monitor SET "key" = CONCAT_WS('|', execution_id, sla_id)
WHERE "key" <> CONCAT_WS('|', execution_id, sla_id);

-- The trigger that stamps "updated" is disabled in the same transaction, so a rewritten key does not change the date the entry is filtered on.
DO $$
BEGIN
    ALTER TABLE kv_metadata DISABLE TRIGGER kv_metadata_updated;
    UPDATE kv_metadata SET "key" = CONCAT_WS('|', tenant_id, namespace, name, version)
    WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, name, version);
    ALTER TABLE kv_metadata ENABLE TRIGGER kv_metadata_updated;

    ALTER TABLE namespace_file_metadata DISABLE TRIGGER namespace_file_metadata_updated;
    UPDATE namespace_file_metadata SET "key" = CONCAT_WS('|', tenant_id, namespace, path, version)
    WHERE "key" <> CONCAT_WS('|', tenant_id, namespace, path, version);
    ALTER TABLE namespace_file_metadata ENABLE TRIGGER namespace_file_metadata_updated;

    ALTER TABLE mcp DISABLE TRIGGER mcp_updated;
    UPDATE mcp SET "key" = CONCAT_WS('|', tenant_id, id)
    WHERE "key" <> CONCAT_WS('|', tenant_id, id);
    ALTER TABLE mcp ENABLE TRIGGER mcp_updated;

    ALTER TABLE dashboards DISABLE TRIGGER dashboard_updated;
    UPDATE dashboards SET "key" = CONCAT_WS('|', tenant_id, id)
    WHERE "key" <> CONCAT_WS('|', tenant_id, id);
    ALTER TABLE dashboards ENABLE TRIGGER dashboard_updated;
END $$;

-- Leases share this table and keep their tenant, which locks do not have.
UPDATE locks SET "key" = CONCAT_WS('|', category, tenant_id, id)
WHERE "key" <> CONCAT_WS('|', category, tenant_id, id);

UPDATE checkpoints SET "key" = CONCAT_WS('|', tenant_id, execution_id, task_run_id, checkpoint_key)
WHERE "key" <> CONCAT_WS('|', tenant_id, execution_id, task_run_id, checkpoint_key);

UPDATE mcp_session SET "key" = CONCAT_WS('|', tenant_id, server_id, session_id)
WHERE "key" <> CONCAT_WS('|', tenant_id, server_id, session_id);

-- A topology row also embeds the uid of both flows, which nodes are compared on.
UPDATE flow_topologies
SET "key" = CONCAT_WS('|', destination_tenant_id, destination_namespace, destination_id) || '|' || CONCAT_WS('|', source_tenant_id, source_namespace, source_id),
    value = jsonb_set(
        jsonb_set(value, '{source,uid}', to_jsonb(CONCAT_WS('|', source_tenant_id, source_namespace, source_id))),
        '{destination,uid}', to_jsonb(CONCAT_WS('|', destination_tenant_id, destination_namespace, destination_id))
    )
WHERE "key" <> CONCAT_WS('|', destination_tenant_id, destination_namespace, destination_id) || '|' || CONCAT_WS('|', source_tenant_id, source_namespace, source_id);
