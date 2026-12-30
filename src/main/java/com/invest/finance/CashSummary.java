package com.invest.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/** 截至指定日期的人民币收支汇总，包含月初计入的固定计划。 */
public record CashSummary(LocalDate asOf, BigDecimal income, BigDecimal expense,
                          Map<String, BigDecimal> incomeByCategory, Map<String, BigDecimal> expenseByCategory) {
    public CashSummary {
        incomeByCategory = Map.copyOf(incomeByCategory);
        expenseByCategory = Map.copyOf(expenseByCategory);
    }
    public BigDecimal balance() { return income.subtract(expense); }
}
