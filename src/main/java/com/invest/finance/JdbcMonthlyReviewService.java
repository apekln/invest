package com.invest.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 本人财务概览与月度复盘。复盘文字独立保存，实时查询不改写历史判断。 */
public final class JdbcMonthlyReviewService {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcMonthlyReviewService.class);
    private final DataSource source;
    private final JdbcCashflowService cash;
    private final JdbcBalanceService balances;
    private final Clock clock;

    public JdbcMonthlyReviewService(DataSource source, JdbcCashflowService cash, JdbcBalanceService balances, Clock clock) {
        this.source = source;
        this.cash = cash;
        this.balances = balances;
        this.clock = clock;
    }

    public record Category(String name, String amount, String percent) { }
    public record Review(int revision, String facts, String judgment, String plan, long savedSeconds) {
        /** 避免框架调试日志输出个人文字。 */
        @Override public String toString() { return "Review[REDACTED]"; }
    }
    public record Overview(LocalDate asOf, String income, String expense, String surplus, List<Category> categories,
                           String assets, String liabilities, String net, int pending, int missing, boolean mixedDates,
                           LocalDate firstDate, LocalDate lastDate, Review review) { }

    /** 同一事务读取收支、分类、账户和当前复盘，避免同次概览跨版本。 */
    public Overview view(String user, LocalDate asOf) throws SQLException {
        int month = validate(user, YearMonth.from(asOf));
        if (asOf.isAfter(today())) throw new IllegalArgumentException("future cutoff");
        try (var c = source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                var period = cash.summarizeOnConnection(c, user, asOf);
                var summary = period.summary();
                var account = balances.viewOnConnection(c, user, asOf);
                var dates = account.rows().stream().filter(row -> row.current() != null)
                        .map(row -> row.current().date()).sorted().toList();
                boolean hasExpenses = !period.expenseEvidence().isEmpty();
                var result = new Overview(asOf, period.incomeRecorded() ? decimal(summary.income()) : null,
                        hasExpenses ? decimal(summary.expense()) : null,
                        period.incomeRecorded() && hasExpenses ? decimal(summary.balance()) : null,
                        categories(c, user, period), account.assets(), account.liabilities(), account.net(),
                        account.pending(), account.missing(), account.mixedDates(),
                        dates.isEmpty() ? null : dates.get(0), dates.isEmpty() ? null : dates.get(dates.size()-1),
                        latest(c, user, month));
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                rollback(c, e);
                throw e;
            }
        }
    }

    /** 分类统计只展示有记录的支出，停用项保留，分母为零时不计算比例。 */
    private List<Category> categories(Connection c, String user, JdbcCashflowService.PeriodData period) throws SQLException {
        var result = new ArrayList<Category>();
        var summary = period.summary();
        try (var p = c.prepareStatement("SELECT id,name FROM cash_category WHERE user_id=? AND direction='EXPENSE' ORDER BY name,id")) {
            p.setString(1, user);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    String id = r.getString(1);
                    if (!period.expenseEvidence().containsKey(id)) continue;
                    var value = summary.expenseByCategory().getOrDefault(id, BigDecimal.ZERO);
                    String percent = summary.expense().signum() == 0 ? null :
                            value.movePointRight(2).divide(summary.expense(),2,RoundingMode.HALF_UP).toPlainString();
                    result.add(new Category(r.getString(2), decimal(value), percent));
                }
            }
        }
        return result;
    }

    /** 只允许从当前最新版本追加。并发首次写入由联合主键裁决，冲突需要重新核对。 */
    public void save(String user, YearMonth target, int revision, String facts, String judgment, String plan) throws SQLException {
        int month = validate(user, target);
        String f = clean(facts), j = clean(judgment), a = clean(plan);
        if (revision < 0 || (f.isEmpty() && j.isEmpty() && a.isEmpty())) throw new IllegalArgumentException("empty review");
        try (var c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                var current = latest(c, user, month);
                if (revision != (current == null ? 0 : current.revision())) throw new JdbcCashflowService.Conflict();
                try (var p = c.prepareStatement("INSERT INTO finance_month_review(user_id,target_month,revision,facts,judgment,action_plan,saved_seconds) VALUES(?,?,?,?,?,?,?)")) {
                    p.setString(1,user);
                    p.setInt(2,month);
                    p.setInt(3,revision + 1);
                    p.setString(4,f);
                    p.setString(5,j);
                    p.setString(6,a);
                    p.setLong(7,clock.instant().getEpochSecond());
                    if (p.executeUpdate() != 1) throw new JdbcCashflowService.Conflict();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                rollback(c, e);
                if (e instanceof SQLException sql && (sql.getErrorCode() == 1062 || "23505".equals(sql.getSQLState())))
                    throw new JdbcCashflowService.Conflict();
                throw e;
            }
        }
        LOG.info("Monthly review committed operation={}", revision == 0 ? "create" : "revise");
    }

    /** 只返回本人指定月的最新文字，不对外传输账户明细。 */
    private Review latest(Connection c, String user, int month) throws SQLException {
        try (var p = c.prepareStatement("SELECT revision,facts,judgment,action_plan,saved_seconds FROM finance_month_review WHERE user_id=? AND target_month=? ORDER BY revision DESC LIMIT 1")) {
            p.setString(1,user);
            p.setInt(2,month);
            try (var r = p.executeQuery()) {
                return r.next() ? new Review(r.getInt(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5)) : null;
            }
        }
    }

    /** 失败保留原始异常，日志不输出正文和数据库参数。 */
    private static void rollback(Connection c, Exception failure) {
        try { c.rollback(); }
        catch (SQLException e) {
            failure.addSuppressed(e);
            LOG.error("Monthly review rollback failed sqlState={}",e.getSQLState());
        }
    }

    /** 月份以北京时间为准，拒绝未来月和无效所有者。 */
    private int validate(String user, YearMonth month) {
        if (user == null || !UUID.fromString(user).toString().equals(user) || month.getYear() < 1000
                || month.isAfter(YearMonth.from(today()))) throw new IllegalArgumentException("invalid scope");
        return month.getYear() * 100 + month.getMonthValue();
    }
    private LocalDate today() { return LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))); }
    private static String decimal(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }
    private static String clean(String value) {
        if (value == null || value.length() > 2000) throw new IllegalArgumentException("invalid review field");
        return value.strip();
    }
}
