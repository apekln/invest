package com.invest.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;

/** 单笔已确认成交；净额须与结算币种一致，费用不重复计算。 */
public record Trade(String id, String accountId, String securityId, Currency currency,
                    Instant executedAt, long orderAtSameTime, Side side,
                    BigDecimal quantity, BigDecimal netSettlement) {
    public enum Side { BUY, SELL }

    public Trade {
        id = requireText(id, "id");
        accountId = requireText(accountId, "accountId");
        securityId = requireText(securityId, "securityId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(executedAt, "executedAt");
        Objects.requireNonNull(side, "side");
        Position.nonNegative(quantity, "quantity");
        Position.nonNegative(netSettlement, "netSettlement");
        if (quantity.signum() == 0 || (side == Side.BUY && netSettlement.signum() == 0)) {
            throw new IllegalArgumentException("quantity and buy net settlement must be positive");
        }
        if (orderAtSameTime < 0) {
            throw new IllegalArgumentException("orderAtSameTime must not be negative");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
