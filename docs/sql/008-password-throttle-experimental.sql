-- 实验用；未在 MySQL / RDS 执行，不得用于生产。
CREATE TABLE auth_login_throttle (
    dimension VARCHAR(16) NOT NULL,
    subject_digest CHAR(64) NOT NULL,
    window_start_seconds BIGINT NOT NULL,
    attempt_count INT NOT NULL,
    PRIMARY KEY (dimension, subject_digest)
) ENGINE=InnoDB;
