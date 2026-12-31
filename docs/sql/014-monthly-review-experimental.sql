-- 013 基线停写并备份后执行。每次修订保留原文，按用户和月份读取最新版本。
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
-- 回退优先恢复备份。仅在业务停写、导出历史且确认可丢弃全部复盘后执行：
-- DROP TABLE finance_month_review;
