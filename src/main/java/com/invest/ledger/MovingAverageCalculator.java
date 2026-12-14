package com.invest.ledger;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Objects;

/**
 * 单账户、单证券、单结算币种的移动加权平均成本计算。
 * 成交净额必须由调用方根据实际结算和费用计算，不推测未知费用或汇率。
 */
public final class MovingAverageCalculator {
    private static final MathContext PRECISION = MathContext.DECIMAL128;

    /** 买入净支出包括已确认的费用；不得重复叠加费用。 */
    public Position buy(Position position, BigDecimal quantity, BigDecimal netOutflow) {
        Objects.requireNonNull(position, "position");
        positive(quantity, "quantity");
        positive(netOutflow, "netOutflow");
        return new Position(position.getQuantity().add(quantity), position.getCost().add(netOutflow),
                position.getRealizedProfit());
    }

    /** 卖出净收入应已扣除实际费用；不支持超过已有数量的卖出。 */
    public Position sell(Position position, BigDecimal quantity, BigDecimal netProceeds) {
        Objects.requireNonNull(position, "position");
        positive(quantity, "quantity");
        Position.nonNegative(netProceeds, "netProceeds");
        int comparison = quantity.compareTo(position.getQuantity());
        if (comparison > 0) {
            throw new IllegalArgumentException("sell quantity exceeds position");
        }
        // 清仓时转出全部剩余成本，避免精度残差造成零股仍有成本。
        BigDecimal allocatedCost = comparison == 0 ? position.getCost()
                : position.getCost().multiply(quantity).divide(position.getQuantity(), PRECISION);
        return new Position(position.getQuantity().subtract(quantity), position.getCost().subtract(allocatedCost),
                position.getRealizedProfit().add(netProceeds.subtract(allocatedCost)));
    }

    private static void positive(BigDecimal value, String name) {
        Position.nonNegative(value, name);
        if (value.signum() == 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
