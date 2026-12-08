-- New table: the waiters registered by WaitForEvent tasks, keyed by task run, loaded per vNode by the scheduler.
CREATE TABLE IF NOT EXISTS event_waiters (
    `key`           VARCHAR(250) NOT NULL PRIMARY KEY,
    `value`         JSON         NOT NULL,
    `vnode`         INT          GENERATED ALWAYS AS (CAST(value ->> '$.vNode' AS SIGNED)) STORED NOT NULL,
    `partition_key` VARCHAR(250) GENERATED ALWAYS AS (value ->> '$.partitionKey') STORED NOT NULL,
    INDEX event_waiters__vnode (`vnode`),
    INDEX event_waiters__partition_key (`partition_key`)
);
