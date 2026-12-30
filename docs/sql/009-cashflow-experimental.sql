-- 仅供隔离测试，未在 MySQL/RDS 执行，不是正式生产迁移。
CREATE TABLE cash_category (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    direction VARCHAR(7) NOT NULL,
    name VARCHAR(80) NOT NULL,
    active SMALLINT NOT NULL,
    PRIMARY KEY (user_id, id),
    CONSTRAINT fk_cash_category_user FOREIGN KEY (user_id) REFERENCES auth_user (id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_rule (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    category_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    PRIMARY KEY (user_id, id),
    CONSTRAINT fk_cash_rule_category FOREIGN KEY (user_id, category_id) REFERENCES cash_category (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_version (
    user_id CHAR(36) NOT NULL,
    rule_id CHAR(36) NOT NULL,
    start_month INT NOT NULL,
    end_month INT NULL,
    amount DECIMAL(28,8) NOT NULL,
    expected_day INT NOT NULL,
    PRIMARY KEY (user_id, rule_id, start_month),
    CONSTRAINT fk_cash_version_rule FOREIGN KEY (user_id, rule_id) REFERENCES cash_fixed_rule (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_fixed_override (
    user_id CHAR(36) NOT NULL,
    rule_id CHAR(36) NOT NULL,
    target_month INT NOT NULL,
    skipped SMALLINT NOT NULL,
    amount DECIMAL(28,8) NULL,
    reason VARCHAR(300) NOT NULL,
    PRIMARY KEY (user_id, rule_id, target_month),
    CONSTRAINT fk_cash_override_rule FOREIGN KEY (user_id, rule_id) REFERENCES cash_fixed_rule (user_id, id)
) ENGINE=InnoDB;

CREATE TABLE cash_single_entry (
    user_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    category_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    amount DECIMAL(28,8) NOT NULL,
    occurred_on DATE NOT NULL,
    PRIMARY KEY (user_id, id),
    KEY ix_cash_single_month (user_id, occurred_on),
    CONSTRAINT fk_cash_single_category FOREIGN KEY (user_id, category_id) REFERENCES cash_category (user_id, id)
) ENGINE=InnoDB;
