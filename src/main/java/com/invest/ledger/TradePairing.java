package com.invest.ledger;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.HashSet;

/** 做 T 仅分析已选成交。按时间消耗对向最早未配数量，净额中已含费用。 */
public final class TradePairing {
    private TradePairing() { }

    public record Fill(Trade trade, BigDecimal fees) { }
    public record Match(String buyId, String sellId, String quantity, String fees, String difference) { }
    public record Result(String matched, String unmatched, String fees, String difference, List<Match> matches) { }
    private record Lot(Fill fill, BigDecimal remaining) { }

    /** 传入单一授权范围的成交流水；禁止未知成交、非正数量及超量关联。 */
    public static Result calculate(List<Fill> fills, Map<String,BigDecimal> selected) {
        var ordered = fills.stream().sorted(Comparator.comparing((Fill f) -> f.trade().executedAt())
                .thenComparingLong(f -> f.trade().orderAtSameTime())).toList();
        var queue = new ArrayDeque<Lot>();
        var remainingIds = new HashSet<>(selected.keySet());
        var matches = new java.util.ArrayList<Match>();
        BigDecimal total = BigDecimal.ZERO, fees = BigDecimal.ZERO, profit = BigDecimal.ZERO;
        for (var fill : ordered) {
            var trade = fill.trade();
            if (!remainingIds.remove(trade.id())) continue;
            var left = selected.get(trade.id());
            if (left.signum() <= 0 || left.compareTo(trade.quantity()) > 0) throw new IllegalArgumentException("invalid allocation");
            while (left.signum() > 0 && !queue.isEmpty() && queue.peek().fill().trade().side() != trade.side()) {
                var earlier = queue.removeFirst();
                BigDecimal quantity = left.min(earlier.remaining());
                var buy = trade.side() == Trade.Side.BUY ? fill : earlier.fill();
                var sell = trade.side() == Trade.Side.SELL ? fill : earlier.fill();
                var cost = share(buy.trade().netSettlement(), quantity, buy);
                var proceeds = share(sell.trade().netSettlement(), quantity, sell);
                var allocated = share(buy.fees(), quantity, buy).add(share(sell.fees(), quantity, sell));
                var difference = proceeds.subtract(cost);
                matches.add(new Match(buy.trade().id(), sell.trade().id(), decimal(quantity), decimal(allocated), decimal(difference)));
                total = total.add(quantity);
                fees = fees.add(allocated);
                profit = profit.add(difference);
                left = left.subtract(quantity);
                if (quantity.compareTo(earlier.remaining()) < 0)
                    queue.addFirst(new Lot(earlier.fill(), earlier.remaining().subtract(quantity)));
            }
            if (left.signum() > 0) queue.addLast(new Lot(fill, left));
        }
        if (!remainingIds.isEmpty()) throw new IllegalArgumentException("unknown trade");
        var open = queue.stream().map(Lot::remaining).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Result(decimal(total), decimal(open), decimal(fees), matches.isEmpty() ? null : decimal(profit), matches);
    }

    /** 在分摊前不截断单价，汇总后才做展示舍入。 */
    private static BigDecimal share(BigDecimal value, BigDecimal qty, Fill fill) {
        return value.multiply(qty).divide(fill.trade().quantity(), MathContext.DECIMAL128);
    }

    public static String decimal(BigDecimal value) {
        return value == null ? null : value.setScale(8, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
