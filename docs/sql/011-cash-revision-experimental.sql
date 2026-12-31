-- 仅用于已完成 010 的隔离实验库。停止写入并备份，DDL 会隐式提交。
ALTER TABLE cash_category ADD COLUMN revision INT NOT NULL DEFAULT 1;
ALTER TABLE cash_single_entry ADD COLUMN revision INT NOT NULL DEFAULT 1;
ALTER TABLE cash_single_entry ADD COLUMN note VARCHAR(300) NULL;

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
-- 回滚优先恢复备份。仅在停写、导出历史及备注并确认可舍弃这些数据后，随旧版应用执行：
-- DROP TABLE cash_revision;
-- ALTER TABLE cash_single_entry DROP COLUMN note;
-- ALTER TABLE cash_single_entry DROP COLUMN revision;
-- ALTER TABLE cash_category DROP COLUMN revision;
