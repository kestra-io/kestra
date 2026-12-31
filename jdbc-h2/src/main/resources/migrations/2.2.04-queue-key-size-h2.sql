-- The longest message key is a trigger uid: tenant 100, namespace 150, flow 150 and trigger 256, joined by three separators.
ALTER TABLE queues ALTER COLUMN "key" SET DATA TYPE VARCHAR(659);
