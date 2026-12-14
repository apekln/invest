package com.invest.ledger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 从指定期初状态重放一组完整成交；不负责查询、写入、认证或并发控制。 */
public final class TradeReplay {
    private final MovingAverageCalculator calculator = new MovingAverageCalculator();

    /**
     * cutoff 为期初快照截止时间（包含该时刻）。如从空持仓及完整流水开始，cutoff 可为空。
     * 相同成交时间必须提供不同的顺序号，不能以交易标识猜测真实顺序。
     */
    public Position replay(String accountId, String securityId, Currency currency,
                           Position openingPosition, Instant cutoff, List<Trade> trades) {
        if (accountId == null || accountId.isBlank() || securityId == null || securityId.isBlank()) {
            throw new IllegalArgumentException("account and security are required");
        }
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(openingPosition, "openingPosition");
        Objects.requireNonNull(trades, "trades");
        if (cutoff == null && (openingPosition.getQuantity().signum() != 0
                || openingPosition.getCost().signum() != 0 || openingPosition.getRealizedProfit().signum() != 0)) {
            throw new IllegalArgumentException("a nonempty opening position requires a cutoff");
        }
        List<Trade> ordered = new ArrayList<>(trades);
        Set<String> ids = new HashSet<>();
        for (Trade trade : ordered) {
            Objects.requireNonNull(trade, "trade");
            if (!accountId.equals(trade.accountId()) || !securityId.equals(trade.securityId())
                    || !currency.equals(trade.currency())) {
                throw new IllegalArgumentException("trade account, security or currency does not match");
            }
            if (cutoff != null && !trade.executedAt().isAfter(cutoff)) {
                throw new IllegalArgumentException("trade must be after opening cutoff");
            }
            if (!ids.add(trade.id())) {
                throw new IllegalArgumentException("duplicate trade id");
            }
        }
        ordered.sort(Comparator.comparing(Trade::executedAt).thenComparingLong(Trade::orderAtSameTime));
        Position result = openingPosition;
        Trade previous = null;
        for (Trade trade : ordered) {
            if (previous != null && previous.executedAt().equals(trade.executedAt())
                    && previous.orderAtSameTime() == trade.orderAtSameTime()) {
                throw new IllegalArgumentException("trade order is ambiguous at the same timestamp");
            }
            result = trade.side() == Trade.Side.BUY
                    ? calculator.buy(result, trade.quantity(), trade.netSettlement())
                    : calculator.sell(result, trade.quantity(), trade.netSettlement());
            previous = trade;
        }
        return result;
    }
}
