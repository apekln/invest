package com.invest.persistence;

import com.invest.ledger.Trade;
import java.util.Objects;

/** 已保存成交及其并发版本。 */
public record StoredTrade(Trade trade, long version) {
    public StoredTrade {
        Objects.requireNonNull(trade, "trade");
        if (version < 0) throw new IllegalArgumentException("version must not be negative");
    }
}
