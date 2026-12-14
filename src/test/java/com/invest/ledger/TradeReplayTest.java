package com.invest.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

class TradeReplayTest {
    private static final Currency CNY = Currency.getInstance("CNY");
    private static final Instant T1 = Instant.parse("2026-12-01T02:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-02T02:00:00Z");
    private final TradeReplay replay = new TradeReplay();

    private Trade trade(String id, Instant at, long order, Trade.Side side, String qty, String net) {
        return new Trade(id, "account", "stock", CNY, at, order, side, new BigDecimal(qty), new BigDecimal(net));
    }
    private Position calculate(List<Trade> trades) {
        return replay.replay("account", "stock", CNY, Position.empty(), null, trades);
    }
    private void equal(String expected, BigDecimal value) {
        assertEquals(0, new BigDecimal(expected).compareTo(value));
    }

    @Test
    void replaysUnorderedTradesAndRecalculatesAfterCorrection() {
        Trade sell = trade("s", T2, 0, Trade.Side.SELL, "50", "597");
        Trade buy = trade("b", T1, 0, Trade.Side.BUY, "100", "1005");
        Position original = calculate(List.of(sell, buy));
        equal("502.5", original.getCost());
        equal("94.5", original.getRealizedProfit());
        Position corrected = calculate(List.of(sell, trade("b", T1, 0, Trade.Side.BUY, "100", "1105")));
        equal("552.5", corrected.getCost());
        equal("44.5", corrected.getRealizedProfit());
    }

    @Test
    void validatesOpeningCutoffAndInsufficientPosition() {
        Position opening = new Position(new BigDecimal("20"), new BigDecimal("200"), BigDecimal.ZERO);
        Trade sale = trade("s", T2, 0, Trade.Side.SELL, "10", "120");
        Position p = replay.replay("account", "stock", CNY, opening, T1, List.of(sale));
        equal("100", p.getCost());
        equal("20", p.getRealizedProfit());
        assertThrows(IllegalArgumentException.class, () -> replay.replay("account", "stock", CNY, opening, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> replay.replay("account", "stock", CNY, opening, T2, List.of(sale)));
        assertThrows(IllegalArgumentException.class, () -> calculate(List.of(sale)));
    }

    @Test
    void rejectsDuplicatesAmbiguousOrderAndMixedCurrency() {
        Trade a = trade("a", T1, 0, Trade.Side.BUY, "10", "100");
        Trade b = trade("b", T1, 0, Trade.Side.BUY, "10", "100");
        Trade foreign = new Trade("f", "account", "stock", Currency.getInstance("HKD"), T2, 0,
                Trade.Side.BUY, BigDecimal.ONE, BigDecimal.TEN);
        assertThrows(IllegalArgumentException.class, () -> calculate(List.of(a, a)));
        assertThrows(IllegalArgumentException.class, () -> calculate(List.of(a, b)));
        assertThrows(IllegalArgumentException.class, () -> calculate(List.of(a, foreign)));
    }

    @Test
    void usesExplicitSequenceForEqualTimestamps() {
        Trade sell = trade("s", T1, 2, Trade.Side.SELL, "10", "120");
        Trade buy = trade("b", T1, 1, Trade.Side.BUY, "10", "100");
        Position p = calculate(List.of(sell, buy));
        equal("0", p.getQuantity());
        equal("20", p.getRealizedProfit());
    }
}
