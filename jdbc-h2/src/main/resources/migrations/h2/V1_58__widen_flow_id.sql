-- Widen the generated id column from 100 to 150 to match AbstractFlow.id's @Size(max = 150).
ALTER TABLE flows ALTER COLUMN "id" VARCHAR(150) NOT NULL GENERATED ALWAYS AS (JQ_STRING("value", '.id'));
ALTER TABLE templates ALTER COLUMN "id" VARCHAR(150) NOT NULL GENERATED ALWAYS AS (JQ_STRING("value", '.id'));
