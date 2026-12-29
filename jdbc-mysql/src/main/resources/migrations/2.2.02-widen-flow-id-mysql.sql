-- Keeps the column's collation: utf8mb4_bin once 2.2.01-case-sensitive-identifiers has run, utf8mb4_unicode_ci before.
SET @len = (SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flows' AND column_name = 'id');
SET @collation = (SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'flows' AND column_name = 'id');
SET @sql = IF(@len IS NOT NULL AND @len < 150, CONCAT('ALTER TABLE flows MODIFY COLUMN `id` VARCHAR(150) CHARACTER SET utf8mb4 COLLATE ', @collation, ' GENERATED ALWAYS AS (value ->> ''$.id'') STORED NOT NULL'), 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
