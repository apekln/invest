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
