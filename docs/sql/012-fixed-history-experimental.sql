-- 仅用于已完成 011 的隔离实验库。停写并备份，DDL 隐式提交。
ALTER TABLE cash_fixed_rule ADD COLUMN revision INT NOT NULL DEFAULT 1;
ALTER TABLE cash_fixed_rule ADD COLUMN investment SMALLINT NOT NULL DEFAULT 0;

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
-- 回退优先恢复停写备份。仅在隔离库确认无定投规则、已导出历史且可丢弃版本审计时执行以下语句。
-- DROP TABLE cash_fixed_history;
-- ALTER TABLE cash_fixed_rule DROP COLUMN investment;
-- ALTER TABLE cash_fixed_rule DROP COLUMN revision;
