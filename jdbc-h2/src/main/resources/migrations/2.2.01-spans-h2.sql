-- New table: OpenTelemetry spans collected by Kestra. namespace, flow_id and execution_id are nullable on purpose,
-- since spans such as the ones of a webserver request do not always belong to a namespace or to an execution.
CREATE TABLE IF NOT EXISTS spans (
    "key"          VARCHAR(50)  NOT NULL PRIMARY KEY,
    "value"        TEXT         NOT NULL,
    "tenant_id"    VARCHAR(250) NOT NULL GENERATED ALWAYS AS (JQ_STRING("value", '.tenantId')),
    "namespace"    VARCHAR(150)          GENERATED ALWAYS AS (JQ_STRING("value", '.namespace')),
    "flow_id"      VARCHAR(150)          GENERATED ALWAYS AS (JQ_STRING("value", '.flowId')),
    "execution_id" VARCHAR(150)          GENERATED ALWAYS AS (JQ_STRING("value", '.executionId')),
    "trace_id"     VARCHAR(32)  NOT NULL GENERATED ALWAYS AS (JQ_STRING("value", '.traceId')),
    "start_date"   TIMESTAMP    NOT NULL GENERATED ALWAYS AS (PARSEDATETIME(LEFT(JQ_STRING("value", '.startDate'), 23) || '+00:00', 'yyyy-MM-dd''T''HH:mm:ss.SSSXXX'))
);

CREATE INDEX IF NOT EXISTS spans_execution_id ON spans ("execution_id");
CREATE INDEX IF NOT EXISTS spans_trace_id ON spans ("trace_id");
CREATE INDEX IF NOT EXISTS spans_start_date ON spans ("tenant_id", "start_date");
