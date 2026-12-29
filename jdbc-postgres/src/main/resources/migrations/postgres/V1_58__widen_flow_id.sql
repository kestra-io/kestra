-- Widen the generated id column from 100 to 150 to match AbstractFlow.id's @Size(max = 150).
ALTER TABLE flows ALTER COLUMN id TYPE VARCHAR(150);
ALTER TABLE templates ALTER COLUMN id TYPE VARCHAR(150);
