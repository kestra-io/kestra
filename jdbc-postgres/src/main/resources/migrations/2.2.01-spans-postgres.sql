-- New table: OpenTelemetry spans collected by Kestra. namespace, flow_id and execution_id are nullable on purpose,
-- since spans such as the ones of a webserver request do not always belong to a namespace or to an execution.
CREATE TABLE IF NOT EXISTS spans (
    key          VARCHAR(50)  NOT NULL PRIMARY KEY,
    value        JSONB        NOT NULL,
    tenant_id    VARCHAR(250) NOT NULL GENERATED ALWAYS AS (value ->> 'tenantId') STORED,
    namespace    VARCHAR(150)          GENERATED ALWAYS AS (value ->> 'namespace') STORED,
    flow_id      VARCHAR(150)          GENERATED ALWAYS AS (value ->> 'flowId') STORED,
    execution_id VARCHAR(150)          GENERATED ALWAYS AS (value ->> 'executionId') STORED,
    trace_id     VARCHAR(32)  NOT NULL GENERATED ALWAYS AS (value ->> 'traceId') STORED,
    start_date   TIMESTAMPTZ  NOT NULL GENERATED ALWAYS AS (PARSE_ISO8601_DATETIME(value ->> 'startDate')) STORED
);

CREATE INDEX IF NOT EXISTS spans_execution_id ON spans (execution_id);
CREATE INDEX IF NOT EXISTS spans_trace_id ON spans (trace_id);
CREATE INDEX IF NOT EXISTS spans_start_date ON spans (tenant_id, start_date);
