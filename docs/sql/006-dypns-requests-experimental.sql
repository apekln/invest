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
