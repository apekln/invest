package com.invest.ledger;

import java.math.BigDecimal;
import java.util.Objects;

/** 某账户某证券的持仓汇总，金额必须使用同一结算币种。 */
public final class Position {
    private final BigDecimal quantity;
    private final BigDecimal cost;
    private final BigDecimal realizedProfit;

    public Position(BigDecimal quantity, BigDecimal cost, BigDecimal realizedProfit) {
        this.quantity = nonNegative(quantity, "quantity");
        this.cost = nonNegative(cost, "cost");
        this.realizedProfit = Objects.requireNonNull(realizedProfit, "realizedProfit");
        if (quantity.signum() == 0 && cost.signum() != 0) {
            throw new IllegalArgumentException("zero quantity must have zero cost");
        }
    }

    public static Position empty() {
        return new Position(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    static BigDecimal nonNegative(BigDecimal value, String name) {
        Objects.requireNonNull(value, name);
        if (value.signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
        return value;
    }

    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getCost() { return cost; }
    public BigDecimal getRealizedProfit() { return realizedProfit; }
}
