-- 实验结构完整初始化脚本，非正式生产基线；仅供隔离环境验证。
-- 草案：仅供人工评审及测试环境手动执行，未应用于 RDS。
-- scope 由未来的账户与证券授权模块创建；当前服务不提供公开接口。
CREATE TABLE ledger_scope (
    owner_id VARCHAR(64) NOT NULL,
    account_id VARCHAR(64) NOT NULL,
    security_id VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    PRIMARY KEY (owner_id, account_id, security_id, currency)
) ENGINE=InnoDB;

CREATE TABLE ledger_trade (
    owner_id VARCHAR(64) NOT NULL,
    account_id VARCHAR(64) NOT NULL,
    security_id VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    trade_id VARCHAR(64) NOT NULL,
    executed_seconds BIGINT NOT NULL,
    executed_nanos INT NOT NULL,
    time_order BIGINT NOT NULL,
    side VARCHAR(4) NOT NULL,
    quantity DECIMAL(28,8) NOT NULL,
    net_settlement DECIMAL(28,8) NOT NULL,
    PRIMARY KEY (owner_id, account_id, security_id, currency, trade_id),
    CONSTRAINT fk_trade_scope FOREIGN KEY (owner_id, account_id, security_id, currency)
        REFERENCES ledger_scope (owner_id, account_id, security_id, currency),
    CONSTRAINT uk_trade_order UNIQUE (owner_id, account_id, security_id, currency, executed_seconds, executed_nanos, time_order)
) ENGINE=InnoDB;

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

-- 实验库在 001、003 之后使用；尚未在 MySQL 执行，不可用于生产。
-- 历史审计操作者未知，因此允许 NULL，不能回填猜测身份。
ALTER TABLE ledger_trade ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE ledger_trade_audit ADD COLUMN actor_id VARCHAR(64) NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN change_reason VARCHAR(500) NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN old_version BIGINT NULL;
ALTER TABLE ledger_trade_audit ADD COLUMN new_version BIGINT NULL;
-- 本地实验架构，不能用于生产；用户手机号仅保存带密钥的检索摘要。
CREATE TABLE auth_user (
    id CHAR(36) NOT NULL,
    username_key VARCHAR(32) NOT NULL,
    phone_digest CHAR(64) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_seconds BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_auth_username UNIQUE (username_key),
    CONSTRAINT uk_auth_phone UNIQUE (phone_digest)
) ENGINE=InnoDB;

CREATE TABLE auth_challenge (
    id CHAR(36) NOT NULL,
    phone_digest CHAR(64) NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    code_digest CHAR(64) NOT NULL,
    expires_seconds BIGINT NOT NULL,
    attempts_remaining INT NOT NULL,
    consumed SMALLINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB;
-- 实验用，未在 MySQL 或 RDS 执行。不得用于生产。
CREATE TABLE auth_sms_guard (
    phone_digest CHAR(64) NOT NULL,
    next_send_seconds BIGINT NOT NULL,
    PRIMARY KEY (phone_digest)
) ENGINE=InnoDB;

CREATE TABLE auth_sms_request (
    request_id VARCHAR(45) NOT NULL,
    phone_digest CHAR(64) NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    state VARCHAR(24) NOT NULL,
    attempts_remaining INT NOT NULL,
    expires_seconds BIGINT NOT NULL,
    created_seconds BIGINT NOT NULL,
    PRIMARY KEY (request_id),
    KEY ix_sms_phone_time (phone_digest, created_seconds)
) ENGINE=InnoDB;
-- 本地实验结构，未在 MySQL / RDS 验证或部署；不得用于生产。
CREATE TABLE auth_session (
    token_digest CHAR(64) NOT NULL,
    user_id CHAR(36) NOT NULL,
    created_seconds BIGINT NOT NULL,
    expires_seconds BIGINT NOT NULL,
    revoked_seconds BIGINT NULL,
    PRIMARY KEY (token_digest),
    KEY ix_auth_session_user (user_id, expires_seconds),
    CONSTRAINT fk_auth_session_user FOREIGN KEY (user_id) REFERENCES auth_user(id)
) ENGINE=InnoDB;
-- 实验用；未在 MySQL / RDS 执行，不得用于生产。
CREATE TABLE auth_login_throttle (
    dimension VARCHAR(16) NOT NULL,
    subject_digest CHAR(64) NOT NULL,
    window_start_seconds BIGINT NOT NULL,
    attempt_count INT NOT NULL,
    PRIMARY KEY (dimension, subject_digest)
) ENGINE=InnoDB;
-- 仅供隔离测试，未在 MySQL/RDS 执行，不是正式生产迁移。
CREATE TABLE cash_category (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    direction VARCHAR(7) NOT NULL,
    name VARCHAR(80) NOT NULL,
    active SMALLINT NOT NULL,
    PRIMARY KEY (user_id, id),
    CONSTRAINT fk_cash_category_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_rule (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    category_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    PRIMARY KEY (user_id, id),
    CONSTRAINT fk_cash_rule_category FOREIGN KEY (user_id, category_id) REFERENCES cash_category (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_version (
    user_id CHAR(36) NOT NULL,
    rule_id CHAR(36) NOT NULL,
    start_month INT NOT NULL,
    end_month INT NULL,
    amount DECIMAL(28,8) NOT NULL,
    expected_day INT NOT NULL,
    PRIMARY KEY (user_id, rule_id, start_month),
    CONSTRAINT fk_cash_version_rule FOREIGN KEY (user_id, rule_id) REFERENCES cash_fixed_rule (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_override (
    user_id CHAR(36) NOT NULL,
    rule_id CHAR(36) NOT NULL,
    target_month INT NOT NULL,
    skipped SMALLINT NOT NULL,
    amount DECIMAL(28,8) NULL,
    reason VARCHAR(300) NOT NULL,
    PRIMARY KEY (user_id, rule_id, target_month),
    CONSTRAINT fk_cash_override_rule FOREIGN KEY (user_id, rule_id) REFERENCES cash_fixed_rule (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_single_entry (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    category_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    amount DECIMAL(28,8) NOT NULL,
    occurred_on DATE NOT NULL,
    PRIMARY KEY (user_id, id),
    KEY ix_cash_single_month (user_id, occurred_on),
    CONSTRAINT fk_cash_single_category FOREIGN KEY (user_id, category_id) REFERENCES cash_category (user_id, id)
) ENGINE=InnoDB;
-- 仅供隔离测试；缺行默认拒绝。未在 MySQL/RDS 执行。
CREATE TABLE assistant_finance_permission (
    user_id CHAR(36) NOT NULL,
    assistant_enabled SMALLINT NOT NULL,
    tool_enabled SMALLINT NOT NULL,
    scope_enabled SMALLINT NOT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT fk_assistant_finance_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;
