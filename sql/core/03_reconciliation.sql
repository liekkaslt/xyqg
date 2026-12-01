-- Additive migration only. Do not re-import 01_schema_and_demo.sql.
USE xyqg_core;

CREATE TABLE IF NOT EXISTS tb_core_reconcile_issue (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,issue_key CHAR(64) NOT NULL UNIQUE,
      voucher_id BIGINT NOT NULL,order_id BIGINT NOT NULL DEFAULT 0,trace_id BIGINT NOT NULL DEFAULT 0,user_id BIGINT NULL,
      issue_type VARCHAR(40) NOT NULL,subject VARCHAR(128) NOT NULL DEFAULT '',status VARCHAR(16) NOT NULL DEFAULT 'PENDING',detail VARCHAR(512) NOT NULL,
      attempts INT NOT NULL DEFAULT 0,lease_token VARCHAR(36) NOT NULL DEFAULT '',lease_until TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
      next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,first_seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
      last_seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
      INDEX reconcile_due(status,next_attempt_at,id),INDEX reconcile_lease(status,lease_until,id),INDEX reconcile_user(user_id,id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_core_reconcile_cursor (
      scan_key VARCHAR(32) PRIMARY KEY,resource_key VARCHAR(64) NOT NULL DEFAULT '',last_id BIGINT NOT NULL DEFAULT 0,
      last_user_id BIGINT NOT NULL DEFAULT 0,redis_cursor VARCHAR(64) NOT NULL DEFAULT '0',pending_traces TEXT,
      pending_next_cursor VARCHAR(64) NOT NULL DEFAULT '0',completed_cycles BIGINT NOT NULL DEFAULT 0,
      lease_token VARCHAR(36) NOT NULL DEFAULT '',lease_until TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
      updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,last_error VARCHAR(512) NOT NULL DEFAULT ''
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
