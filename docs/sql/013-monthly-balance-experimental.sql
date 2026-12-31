-- 仅供完成 012 的隔离库使用。DDL 会隐式提交，先停写、备份并核对基线。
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
-- 优先恢复停写备份。仅在隔离环境确认可舍弃全部账户和审计历史后按下列顺序回退。
-- DROP TABLE balance_snapshot;
-- DROP TABLE balance_account;
