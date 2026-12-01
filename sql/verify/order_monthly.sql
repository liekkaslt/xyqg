-- Read-only verification AFTER the upgraded core application has completed migration.
-- Do not run 01_schema_and_demo.sql again on an existing database.
USE xyqg_core;
SELECT * FROM tb_order_month_migration;
SELECT month_key FROM tb_order_month_catalog ORDER BY month_key;
SELECT COUNT(*) AS archived_orders FROM tb_voucher_order_legacy;
SELECT COUNT(*) AS user_index_0 FROM tb_user_order_index_0;
SELECT COUNT(*) AS user_index_1 FROM tb_user_order_index_1;
SELECT TABLE_NAME, ENGINE FROM information_schema.TABLES
WHERE TABLE_SCHEMA=DATABASE() AND
 (TABLE_NAME REGEXP '^tb_voucher_order_[0-9]{6}$' OR TABLE_NAME LIKE 'tb_user_order_index_%');
SELECT voucher_id, stock, core_redis_initialized FROM tb_seckill_voucher ORDER BY voucher_id;
SELECT status, redis_synced, COUNT(*) FROM tb_order_process GROUP BY status, redis_synced;
