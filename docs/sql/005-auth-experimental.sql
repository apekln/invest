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
