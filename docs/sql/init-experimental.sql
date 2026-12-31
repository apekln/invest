-- 实验结构完整初始化脚本，非正式生产基线；仅供隔离环境验证。
-- 草案：仅供人工评审及测试环境手动执行，未应用于 RDS。
-- 本人证券档案与 ledger_scope 在同一事务建立。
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
    revision INT NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id, id),
    CONSTRAINT fk_cash_category_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_rule (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    category_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    revision INT NOT NULL DEFAULT 1,
    investment SMALLINT NOT NULL DEFAULT 0,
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
    revision INT NOT NULL DEFAULT 1,
    note VARCHAR(300) NULL,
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

CREATE TABLE cash_revision (
    user_id CHAR(36) NOT NULL,
    entity_kind VARCHAR(8) NOT NULL,
    entity_id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    name VARCHAR(100) NOT NULL,
    direction VARCHAR(7) NULL,
    active SMALLINT NULL,
    category_id CHAR(36) NULL,
    amount DECIMAL(28,8) NULL,
    occurred_on DATE NULL,
    note VARCHAR(300) NULL,
    replaced_seconds BIGINT NOT NULL,
    PRIMARY KEY (user_id, entity_kind, entity_id, revision),
    CONSTRAINT fk_cash_revision_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_history (
    user_id CHAR(36) NOT NULL,
    rule_id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    operation VARCHAR(12) NOT NULL,
    target_month INT NOT NULL,
    start_month INT NOT NULL,
    end_month INT NULL,
    amount DECIMAL(28,8) NOT NULL,
    expected_day INT NOT NULL,
    skipped SMALLINT NULL,
    override_amount DECIMAL(28,8) NULL,
    reason VARCHAR(300) NULL,
    changed_seconds BIGINT NOT NULL,
    PRIMARY KEY (user_id, rule_id, revision),
    CONSTRAINT fk_fixed_history_rule FOREIGN KEY (user_id, rule_id) REFERENCES cash_fixed_rule (user_id, id)
) ENGINE=InnoDB;

-- 账户按用户隔离，起止月份均包含在录入范围内。银行仅存机构名称。
CREATE TABLE balance_account (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    name VARCHAR(80) NOT NULL,
    bank_name VARCHAR(80) NULL,
    currency CHAR(3) NOT NULL,
    start_month INT NOT NULL,
    end_month INT NULL,
    revision INT NOT NULL,
    PRIMARY KEY (user_id, id),
    UNIQUE KEY uk_balance_name (user_id, kind, name),
    CONSTRAINT fk_balance_account_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

-- 每次确认追加一个版本；未确认不落库，月份读取仅使用该月最大版本。
CREATE TABLE balance_snapshot (
    user_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    target_month INT NOT NULL,
    revision INT NOT NULL,
    balance_mode VARCHAR(10) NOT NULL,
    amount DECIMAL(28,8) NULL,
    cash_amount DECIMAL(28,8) NULL,
    holding_amount DECIMAL(28,8) NULL,
    fund_amount DECIMAL(28,8) NULL,
    principal DECIMAL(28,8) NULL,
    interest_amount DECIMAL(28,8) NULL,
    balance_date DATE NOT NULL,
    balance_source VARCHAR(100) NOT NULL,
    confirmed_seconds BIGINT NOT NULL,
    PRIMARY KEY (user_id, account_id, target_month, revision),
    KEY ix_balance_month (user_id, target_month, account_id, revision),
    CONSTRAINT fk_balance_snapshot_account FOREIGN KEY (user_id, account_id) REFERENCES balance_account (user_id, id)
) ENGINE=InnoDB;

-- 月度复盘按版本追加。
CREATE TABLE finance_month_review (
    user_id CHAR(36) NOT NULL,
    target_month INT NOT NULL,
    revision INT NOT NULL,
    facts TEXT NOT NULL,
    judgment TEXT NOT NULL,
    action_plan TEXT NOT NULL,
    saved_seconds BIGINT NOT NULL,
    PRIMARY KEY (user_id, target_month, revision),
    CONSTRAINT fk_month_review_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

-- 每一证券账户的市场和代码唯一。期初成本为人民币总成本，空仓可不填截止时间。
CREATE TABLE invest_book (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    market VARCHAR(8) NOT NULL,
    code VARCHAR(20) NOT NULL,
    name VARCHAR(80) NOT NULL,
    opening_qty DECIMAL(28,8) NOT NULL,
    opening_cost DECIMAL(28,8) NOT NULL,
    cutoff_seconds BIGINT NULL,
    revision INT NOT NULL,
    PRIMARY KEY (user_id,id),
    UNIQUE KEY uk_invest_symbol (user_id,account_id,market,code),
    CONSTRAINT fk_book_account FOREIGN KEY (user_id,account_id) REFERENCES balance_account(user_id,id)
) ENGINE=InnoDB;

-- 价格和费用按成交版本追加。当前版本由 ledger_trade.version 决定，不汇总旧版。
CREATE TABLE invest_fill (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    trade_id CHAR(36) NOT NULL,
    trade_version BIGINT NOT NULL,
    trade_date DATE NOT NULL,
    price DECIMAL(28,8) NOT NULL,
    commission DECIMAL(28,8) NOT NULL,
    other_fee DECIMAL(28,8) NOT NULL,
    rule_id CHAR(36) NULL,
    plan_month INT NULL,
    memo VARCHAR(500) NOT NULL,
    PRIMARY KEY (user_id,book_id,trade_id,trade_version),
    KEY ix_invest_paid (user_id,trade_date,rule_id),
    CONSTRAINT fk_fill_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id),
    CONSTRAINT fk_fill_rule FOREIGN KEY (user_id,rule_id) REFERENCES cash_fixed_rule(user_id,id)
) ENGINE=InnoDB;

-- 复盘、做 T、税后到账分红和手工市值分别记录，按 ID 追加修订。
CREATE TABLE invest_record (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    record_date DATE NOT NULL,
    facts TEXT NOT NULL,
    judgment TEXT NOT NULL,
    action_plan TEXT NOT NULL,
    amount DECIMAL(28,8) NULL,
    saved_seconds BIGINT NOT NULL,
    PRIMARY KEY (user_id,book_id,id,revision),
    CONSTRAINT fk_invest_record_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id)
) ENGINE=InnoDB;

-- 仅记录用户选定的原成交和占用数量，不会生成新成交。
CREATE TABLE invest_t_leg (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    record_id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    trade_id CHAR(36) NOT NULL,
    quantity DECIMAL(28,8) NOT NULL,
    PRIMARY KEY (user_id,book_id,record_id,revision,trade_id),
    CONSTRAINT fk_invest_leg_record FOREIGN KEY (user_id,book_id,record_id,revision)
        REFERENCES invest_record(user_id,book_id,id,revision)
) ENGINE=InnoDB;

-- 015 基线，停写并备份后执行。按本人账本隔离，不回写成交或估值。
CREATE TABLE invest_snapshot (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    source_name VARCHAR(80) NOT NULL,
    observed_at BIGINT NOT NULL,
    fetched_at BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    price DECIMAL(24,8) NOT NULL,
    cny_rate DECIMAL(24,8),
    rate_at BIGINT,
    notice_title VARCHAR(200) NOT NULL,
    notice_url VARCHAR(512) NOT NULL,
    published_at BIGINT NOT NULL,
    PRIMARY KEY (user_id,book_id,source_name,observed_at),
    CONSTRAINT fk_snapshot_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id)
) ENGINE=InnoDB;

-- 每次上传保留独立原件和页序，用散列避免同一档案重复上传。
CREATE TABLE invest_report (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    period_name VARCHAR(12) NOT NULL,
    uploaded_at BIGINT NOT NULL,
    digest CHAR(64) NOT NULL,
    original_file MEDIUMBLOB NOT NULL,
    page_text MEDIUMTEXT NOT NULL,
    parse_state VARCHAR(16) NOT NULL,
    PRIMARY KEY (user_id,book_id,id),
    UNIQUE KEY uk_report_content (user_id,book_id,digest),
    CONSTRAINT fk_report_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id)
) ENGINE=InnoDB;
