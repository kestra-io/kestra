-- New table: the waiters registered by WaitForEvent tasks, keyed by task run, loaded per vNode by the scheduler.
CREATE TABLE IF NOT EXISTS event_waiters (
    key           VARCHAR(250) NOT NULL PRIMARY KEY,
    value         JSONB        NOT NULL,
    vnode         INTEGER      NOT NULL GENERATED ALWAYS AS (CAST(value ->> 'vNode' AS INTEGER)) STORED,
    partition_key VARCHAR(250) NOT NULL GENERATED ALWAYS AS (value ->> 'partitionKey') STORED
);

CREATE INDEX IF NOT EXISTS event_waiters__vnode ON event_waiters (vnode);
CREATE INDEX IF NOT EXISTS event_waiters__partition_key ON event_waiters (partition_key);
