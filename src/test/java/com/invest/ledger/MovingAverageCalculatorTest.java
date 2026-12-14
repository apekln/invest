package com.invest.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MovingAverageCalculatorTest {
    private final MovingAverageCalculator calculator = new MovingAverageCalculator();
    private BigDecimal d(String value) { return new BigDecimal(value); }
    private void equal(String expected, BigDecimal actual) { assertEquals(0, d(expected).compareTo(actual)); }

    @Test
    void buysAndPartiallySellsUsingNetAmounts() {
        Position p = calculator.buy(Position.empty(), d("100"), d("1005"));
        p = calculator.sell(p, d("50"), d("597"));
        equal("50", p.getQuantity());
        equal("502.5", p.getCost());
        equal("94.5", p.getRealizedProfit());
    }

    @Test
    void multipleBuysAndFullSellLeaveNoResidualCost() {
        Position p = calculator.buy(Position.empty(), d("2"), d("20"));
        p = calculator.buy(p, d("1"), d("11"));
        p = calculator.sell(p, d("1"), d("12"));
        p = calculator.sell(p, d("2"), d("18"));
        equal("0", p.getQuantity());
        equal("0", p.getCost());
        equal("-1", p.getRealizedProfit());
    }

    @Test
    void rejectsMissingAmountsAndOverselling() {
        Position p = calculator.buy(Position.empty(), d("100"), d("1000"));
        assertThrows(NullPointerException.class, () -> calculator.buy(p, d("1"), null));
        assertThrows(IllegalArgumentException.class, () -> calculator.sell(p, d("101"), d("100")));
        assertThrows(IllegalArgumentException.class, () -> calculator.buy(p, d("0"), d("1")));
        assertThrows(IllegalArgumentException.class, () -> calculator.sell(p, d("1"), d("-1")));
    }
}
