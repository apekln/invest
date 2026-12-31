-- 014 基线。停写、备份后执行，DDL 可能隐式提交。旧实验流水不猜测归属。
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
-- 回退优先恢复停写前备份。新账本还写入 ledger_scope、ledger_trade 及审计，禁止用删除扩展表代替数据恢复。
-- 以下仅供无业务写入的隔离库验证结构回退：
-- DROP TABLE invest_t_leg;
-- DROP TABLE invest_record;
-- DROP TABLE invest_fill;
-- DROP TABLE invest_book;
