-- 015 基线，停写并备份后执行。按本人账本隔离，不回写成交或估值。
CREATE TABLE invest_snapshot (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    source_name VARCHAR(80) NOT NULL,
    observed_at BIGINT NOT NULL,
    fetched_at BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    price DECIMAL(24,8) NOT NULL,
    cny_rate DECIMAL(24,8),
    rate_at BIGINT,
    notice_title VARCHAR(200) NOT NULL,
    notice_url VARCHAR(512) NOT NULL,
    published_at BIGINT NOT NULL,
    PRIMARY KEY (user_id,book_id,source_name,observed_at),
    CONSTRAINT fk_snapshot_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id)
) ENGINE=InnoDB;

-- 每次上传保留独立原件和页序，用散列避免同一档案重复上传。
CREATE TABLE invest_report (
    user_id CHAR(36) NOT NULL,
    book_id CHAR(36) NOT NULL,
    id CHAR(36) NOT NULL,
    period_name VARCHAR(12) NOT NULL,
    uploaded_at BIGINT NOT NULL,
    digest CHAR(64) NOT NULL,
    original_file MEDIUMBLOB NOT NULL,
    page_text MEDIUMTEXT NOT NULL,
    parse_state VARCHAR(16) NOT NULL,
    PRIMARY KEY (user_id,book_id,id),
    UNIQUE KEY uk_report_content (user_id,book_id,digest),
    CONSTRAINT fk_report_book FOREIGN KEY (user_id,book_id) REFERENCES invest_book(user_id,id)
) ENGINE=InnoDB;
-- 有业务写入时恢复一致备份。仅空库结构回退，确认无数据并停写后执行：
-- DROP TABLE invest_report;
-- DROP TABLE invest_snapshot;
