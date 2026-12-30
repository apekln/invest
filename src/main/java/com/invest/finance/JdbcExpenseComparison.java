package com.invest.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/** 本人已登记人民币支出的同期比较；调用方必须先认证用户。 */
public final class JdbcExpenseComparison {
    private final DataSource source;
    private final JdbcCashflowService cashflow;

    public JdbcExpenseComparison(DataSource source, JdbcCashflowService cashflow) {
        this.source = Objects.requireNonNull(source);
        this.cashflow = Objects.requireNonNull(cashflow);
    }

    public Comparison compare(String userId, LocalDate asOf, String categoryId) throws SQLException {
        try (Connection c = source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                Comparison result = compareOnConnection(c, userId, asOf, categoryId);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    /** 供可信的服务端事务复用；调用者必须认证并管理连接、权限及事务。 */
    public Comparison compareOnConnection(Connection c, String userId, LocalDate asOf, String categoryId) throws SQLException {
        validateId(userId);
        if (categoryId != null) validateId(categoryId);
        Objects.requireNonNull(asOf);
        LocalDate previousEnd = asOf.minusMonths(1);
        if (previousEnd.getYear() < 1000 || asOf.getYear() > 9999) throw new IllegalArgumentException("invalid date");
        List<Category> categories = categories(c, userId);
        if (categoryId != null && categories.stream().noneMatch(item -> item.id().equals(categoryId)))
            throw new CategoryUnavailableException();
        Period current = period(cashflow.summarizeOnConnection(c, userId, asOf), categoryId);
        Period previous = period(cashflow.summarizeOnConnection(c, userId, previousEnd), categoryId);
        return build(current, previous, categories);
    }

    private static List<Category> categories(Connection c, String user) throws SQLException {
        List<Category> result = new ArrayList<>();
        try (PreparedStatement p = c.prepareStatement("SELECT id,name,active FROM cash_category WHERE user_id=? AND direction='EXPENSE' ORDER BY name,id")) {
            p.setString(1, user);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) result.add(new Category(r.getString(1), r.getString(2), r.getInt(3) == 1));
            }
        }
        return List.copyOf(result);
    }

    private static Period period(JdbcCashflowService.PeriodData data, String category) {
        CashSummary summary = data.summary();
        boolean recorded = category == null ? !data.expenseEvidence().isEmpty() : data.expenseEvidence().containsKey(category);
        BigDecimal amount = category == null ? summary.expense() : summary.expenseByCategory().getOrDefault(category, BigDecimal.ZERO);
        return new Period(summary.asOf().withDayOfMonth(1).toString(), summary.asOf().toString(),
                recorded ? "RECORDED" : "NO_RECORDS", recorded ? amount.toPlainString() : null);
    }

    private static Comparison build(Period current, Period previous, List<Category> categories) {
        if (current.amount() == null || previous.amount() == null)
            return new Comparison("CNY", "RECORDED_CNY", current, previous, null, null, "MISSING_PERIOD", categories);
        BigDecimal before = new BigDecimal(previous.amount());
        BigDecimal delta = new BigDecimal(current.amount()).subtract(before);
        if (before.signum() == 0)
            return new Comparison("CNY", "RECORDED_CNY", current, previous, delta.toPlainString(), null, "ZERO_BASE", categories);
        String percent = delta.multiply(BigDecimal.valueOf(100)).divide(before, 2, RoundingMode.HALF_UP).toPlainString();
        return new Comparison("CNY", "RECORDED_CNY", current, previous, delta.toPlainString(), percent, "AVAILABLE", categories);
    }

    private static void validateId(String id) {
        try { if (id == null || !UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException(); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("invalid identifier"); }
    }

    public record Category(String id, String name, boolean active) { }
    public record Period(String start, String end, String status, String amount) { }
    public record Comparison(String currency, String scope, Period current, Period previous,
                             String deltaAmount, String deltaPercent, String percentStatus, List<Category> categories) { }
    public static final class CategoryUnavailableException extends RuntimeException { }
}
