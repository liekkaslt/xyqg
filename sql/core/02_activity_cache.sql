-- Incremental migration for the existing xyqg_core database. Keeps all orders and stock.
USE xyqg_core;
SET @activity_cache_ddl = (
    SELECT IF(COUNT(*)=0,
        'ALTER TABLE tb_seckill_voucher ADD COLUMN detail_version BIGINT NOT NULL DEFAULT 1',
        'SELECT 1')
    FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='tb_seckill_voucher' AND column_name='detail_version'
);
PREPARE activity_cache_stmt FROM @activity_cache_ddl;
EXECUTE activity_cache_stmt;
DEALLOCATE PREPARE activity_cache_stmt;
CREATE TABLE IF NOT EXISTS tb_activity_cache_task (
    voucher_id BIGINT NOT NULL,
    detail_version BIGINT NOT NULL,
    task_type VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(voucher_id,detail_version,task_type),
    KEY idx_activity_cache_due(status,next_attempt_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
