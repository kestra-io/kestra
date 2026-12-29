-- Widen the generated id column from 100 to 150 to match AbstractFlow.id's @Size(max = 150).
ALTER TABLE flows MODIFY COLUMN `id` VARCHAR(150) GENERATED ALWAYS AS (value ->> '$.id') STORED NOT NULL;
ALTER TABLE templates MODIFY COLUMN `id` VARCHAR(150) GENERATED ALWAYS AS (value ->> '$.id') STORED NOT NULL;
