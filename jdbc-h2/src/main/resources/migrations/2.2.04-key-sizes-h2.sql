-- Each key column fits the longest key its parts allow: tenant 100, namespace 150, flow 150, trigger 256, revision 10, execution 22, plus one '|' per separator.
ALTER TABLE flows ALTER COLUMN "key" SET DATA TYPE VARCHAR(413);
ALTER TABLE triggers ALTER COLUMN "key" SET DATA TYPE VARCHAR(659);
ALTER TABLE worker_job_running ALTER COLUMN "key" SET DATA TYPE VARCHAR(659);
-- A Flow trigger condition id is 'depends_on_' followed by the trigger id.
ALTER TABLE multipleconditions ALTER COLUMN "condition_id" VARCHAR(267) NOT NULL GENERATED ALWAYS AS (JQ_STRING("value", '.conditionId'));
ALTER TABLE multipleconditions ALTER COLUMN "key" SET DATA TYPE VARCHAR(670);
ALTER TABLE execution_queued ALTER COLUMN "key" SET DATA TYPE VARCHAR(425);
ALTER TABLE concurrency_limit ALTER COLUMN "key" SET DATA TYPE VARCHAR(402);
ALTER TABLE flow_topologies ALTER COLUMN "key" SET DATA TYPE VARCHAR(805);
ALTER TABLE mcp ALTER COLUMN "key" SET DATA TYPE VARCHAR(351);
ALTER TABLE mcp_session ALTER COLUMN "key" SET DATA TYPE VARCHAR(288);
