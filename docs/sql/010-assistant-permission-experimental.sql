-- 仅供隔离测试；缺行默认拒绝。未在 MySQL/RDS 执行。
CREATE TABLE assistant_finance_permission (
    user_id CHAR(36) NOT NULL,
    assistant_enabled SMALLINT NOT NULL,
    tool_enabled SMALLINT NOT NULL,
    scope_enabled SMALLINT NOT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT fk_assistant_finance_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;
-- 回滚说明：先停止助手入口及授权写入，备份并确认保留要求；仅在隔离库验证后回滚。
-- 删除本表会丢失全部用户授权设置；恢复后默认拒绝，正式环境应优先从备份恢复。
-- DROP TABLE assistant_finance_permission;
