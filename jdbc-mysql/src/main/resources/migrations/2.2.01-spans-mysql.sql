-- New table: OpenTelemetry spans collected by Kestra. namespace, flow_id and execution_id are nullable on purpose,
-- since spans such as the ones of a webserver request do not always belong to a namespace or to an execution.
CREATE TABLE IF NOT EXISTS spans (
    `key`          VARCHAR(50)  NOT NULL PRIMARY KEY,
    `value`        JSON         NOT NULL,
    `tenant_id`    VARCHAR(250) GENERATED ALWAYS AS (value ->> '$.tenantId') STORED NOT NULL,
    `namespace`    VARCHAR(150) GENERATED ALWAYS AS (value ->> '$.namespace') STORED NULL,
    `flow_id`      VARCHAR(150) GENERATED ALWAYS AS (value ->> '$.flowId') STORED NULL,
    `execution_id` VARCHAR(150) GENERATED ALWAYS AS (value ->> '$.executionId') STORED NULL,
    `trace_id`     VARCHAR(32)  GENERATED ALWAYS AS (value ->> '$.traceId') STORED NOT NULL,
    `start_date`   DATETIME(6)  GENERATED ALWAYS AS (STR_TO_DATE(value ->> '$.startDate', '%Y-%m-%dT%H:%i:%s.%fZ')) STORED NOT NULL,
    INDEX spans_execution_id (`execution_id`),
    INDEX spans_trace_id (`trace_id`),
    INDEX spans_start_date (`tenant_id`, `start_date`)
) ENGINE INNODB CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
