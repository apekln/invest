-- 设计评审片段：仅展示核心关系，不是正式迁移或完整建表脚本。
-- 禁止直接应用到生产；不兼容并不替代 001 实验表；MySQL 版本及字符集待验证。
CREATE TABLE draft_app_user (
    id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '应用生成的用户标识',
    phone_cipher VARBINARY(512) NOT NULL COMMENT '加密手机号，密钥不存数据库',
    phone_lookup BINARY(32) NOT NULL COMMENT '经安全设计的手机号查找值',
    status VARCHAR(16) NOT NULL COMMENT '用户状态',
    created_at DATETIME(6) NOT NULL COMMENT 'UTC创建时间',
    updated_at DATETIME(6) NOT NULL COMMENT 'UTC更新时间',
    PRIMARY KEY (id), UNIQUE KEY uk_user_phone_lookup (phone_lookup)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户示意；认证及密钥方案待评审';

CREATE TABLE draft_finance_account (
    id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(100) NOT NULL,
    account_type VARCHAR(32) NOT NULL COMMENT '账户类别；分类表待定',
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_account_owner_id (user_id,id),
    CONSTRAINT fk_draft_account_user FOREIGN KEY (user_id) REFERENCES draft_app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户示意；非完整正式表';

CREATE TABLE draft_security (
    id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    market VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(100) NOT NULL,
    instrument_type VARCHAR(24) NOT NULL,
    quote_currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_security_market_code (market,code), KEY ix_security_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='证券示意；跨市场代码单独识别';

CREATE TABLE draft_trade_record (
    id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    security_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    side VARCHAR(4) NOT NULL COMMENT 'BUY 或 SELL，服务端验证',
    executed_at DATETIME(6) NOT NULL COMMENT 'UTC成交时间',
    time_order BIGINT UNSIGNED NOT NULL COMMENT '同时间交易真实顺序',
    quantity DECIMAL(28,8) NOT NULL,
    price DECIMAL(28,8) NOT NULL,
    trade_currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    gross_amount DECIMAL(28,8) NOT NULL,
    settlement_currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    net_settlement DECIMAL(28,8) DEFAULT NULL COMMENT '未知时为空',
    fee_status VARCHAR(16) NOT NULL COMMENT '费用已知/未知等',
    settlement_fee_included VARCHAR(16) NOT NULL COMMENT '包含/不包含/未知',
    status VARCHAR(16) NOT NULL,
    version BIGINT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_trade_owner_id (user_id,id),
    UNIQUE KEY uk_trade_sequence (user_id,account_id,security_id,executed_at,time_order),
    CONSTRAINT fk_draft_trade_account FOREIGN KEY (user_id,account_id) REFERENCES draft_finance_account(user_id,id),
    CONSTRAINT fk_draft_trade_security FOREIGN KEY (security_id) REFERENCES draft_security(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='成交示意；不覆盖审计和迁移设计';

CREATE TABLE draft_trade_fee (
    id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    trade_id CHAR(26) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fee_type VARCHAR(32) NOT NULL,
    amount DECIMAL(28,8) DEFAULT NULL COMMENT '未知为空，已知零为0',
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    value_source VARCHAR(16) NOT NULL COMMENT '估算、人工、账单等',
    PRIMARY KEY (id), UNIQUE KEY uk_trade_fee (user_id,trade_id,fee_type,currency),
    CONSTRAINT fk_draft_fee_trade FOREIGN KEY (user_id,trade_id) REFERENCES draft_trade_record(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='费用示意';
