-- A TEXT `value` is capped at 64 KB, too small for the worker operation result a notification item now carries.

SET @type = (SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'notifications' AND column_name = 'value');
SET @sql = IF(@type IS NOT NULL AND @type <> 'json', 'ALTER TABLE notifications MODIFY COLUMN `value` JSON NOT NULL', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @type = (SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'notification_items' AND column_name = 'value');
SET @sql = IF(@type IS NOT NULL AND @type <> 'json', 'ALTER TABLE notification_items MODIFY COLUMN `value` JSON NOT NULL', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
