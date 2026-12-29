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
