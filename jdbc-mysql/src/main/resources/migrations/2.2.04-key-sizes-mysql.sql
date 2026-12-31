-- Each key column fits the longest key its parts allow: tenant 100, namespace 150, flow 150, trigger 256, revision 10, execution 22, plus one '|' per separator.
-- Each column keeps its collation: utf8mb4_bin where the case-sensitive migration converted it, utf8mb4_unicode_ci elsewhere.

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flows' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flows' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 413, CONCAT('ALTER TABLE flows MODIFY COLUMN `key` VARCHAR(413) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'triggers' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'triggers' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 659, CONCAT('ALTER TABLE triggers MODIFY COLUMN `key` VARCHAR(659) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'worker_job_running' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'worker_job_running' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 659, CONCAT('ALTER TABLE worker_job_running MODIFY COLUMN `key` VARCHAR(659) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- A Flow trigger condition id is 'depends_on_' followed by the trigger id.
-- The index takes the first 100 characters of tenant_id, the tenant id limit, to stay within MySQL's 3072-byte index key limit.
SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'multipleconditions' AND column_name = 'condition_id');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'multipleconditions' AND column_name = 'condition_id');
SET @sql = IF(@len IS NOT NULL AND @len < 267, CONCAT('ALTER TABLE multipleconditions MODIFY COLUMN `condition_id` VARCHAR(267) CHARACTER SET utf8mb4 COLLATE ', @collation, ' GENERATED ALWAYS AS (value ->> ''$.conditionId'') STORED NOT NULL, DROP INDEX `ix_namespace__flow_id__condition_id`, ADD INDEX `ix_namespace__flow_id__condition_id` (`tenant_id`(100), `namespace`, `flow_id`, `condition_id`)'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'multipleconditions' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'multipleconditions' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 670, CONCAT('ALTER TABLE multipleconditions MODIFY COLUMN `key` VARCHAR(670) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'execution_queued' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'execution_queued' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 425, CONCAT('ALTER TABLE execution_queued MODIFY COLUMN `key` VARCHAR(425) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'concurrency_limit' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'concurrency_limit' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 402, CONCAT('ALTER TABLE concurrency_limit MODIFY COLUMN `key` VARCHAR(402) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 805 characters exceed the 768 that fit a utf8mb4 primary key, so this key is stored as ASCII: every part of it is a tenant, namespace or flow id, which only accept ASCII.
SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flow_topologies' AND column_name = 'key');
SET @charset = (SELECT CHARACTER_SET_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flow_topologies' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND (@len < 805 OR @charset <> 'ascii'), 'ALTER TABLE flow_topologies MODIFY COLUMN `key` VARCHAR(805) CHARACTER SET ascii COLLATE ascii_bin NOT NULL', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'mcp' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'mcp' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 351, CONCAT('ALTER TABLE mcp MODIFY COLUMN `key` VARCHAR(351) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'mcp_session' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'mcp_session' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 288, CONCAT('ALTER TABLE mcp_session MODIFY COLUMN `key` VARCHAR(288) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
