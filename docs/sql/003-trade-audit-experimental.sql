-- 实验库从 001 升级用，未应用；请勿用于生产。
-- 此表仅保存交易字段的前后快照，不等于完整用户审计。
CREATE TABLE ledger_trade_audit (
    audit_id CHAR(36) NOT NULL,
    owner_id VARCHAR(64) NOT NULL,
    account_id VARCHAR(64) NOT NULL,
    security_id VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    trade_id VARCHAR(64) NOT NULL,
    action VARCHAR(8) NOT NULL,
    recorded_seconds BIGINT NOT NULL,
    recorded_nanos INT NOT NULL,
    old_seconds BIGINT NULL,
    old_nanos INT NULL,
    old_order BIGINT NULL,
    old_side VARCHAR(4) NULL,
    old_quantity DECIMAL(28,8) NULL,
    old_net_settlement DECIMAL(28,8) NULL,
    new_seconds BIGINT NOT NULL,
    new_nanos INT NOT NULL,
    new_order BIGINT NOT NULL,
    new_side VARCHAR(4) NOT NULL,
    new_quantity DECIMAL(28,8) NOT NULL,
    new_net_settlement DECIMAL(28,8) NOT NULL,
    PRIMARY KEY (audit_id),
    KEY ix_ledger_trade_audit (owner_id, account_id, security_id, currency, trade_id, recorded_seconds)
) ENGINE=InnoDB;
