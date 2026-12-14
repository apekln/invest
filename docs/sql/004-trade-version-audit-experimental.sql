-- 实验库在 001、003 之后使用；尚未在 MySQL 执行，不可用于生产。
-- 历史审计操作者未知，因此允许 NULL，不能回填猜测身份。
ALTER TABLE ledger_trade ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE ledger_trade_audit ADD COLUMN actor_id VARCHAR(64) NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN change_reason VARCHAR(500) NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN old_version BIGINT NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN new_version BIGINT NULL;
