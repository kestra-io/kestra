-- The longest message key is a trigger uid: tenant 100, namespace 150, flow 150 and trigger 256, joined by three separators.
SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'queues' AND column_name = 'key');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'queues' AND column_name = 'key');
SET @sql = IF(@len IS NOT NULL AND @len < 659, CONCAT('ALTER TABLE queues MODIFY COLUMN `key` VARCHAR(659) CHARACTER SET utf8mb4 COLLATE ', @collation, ' NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
