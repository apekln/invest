package com.invest.finance;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 人民币月度账本。账户与余额均按服务端身份访问，金额不写入应用日志。 */
public final class JdbcBalanceService {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcBalanceService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final DataSource source;
    private final Clock clock;

    public JdbcBalanceService(DataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    /** 基金在所属平台的 fund 中记录，FUND 仅用于独立持有的基金。 */
    public enum Kind {
        BANK, SECURITIES, ALIPAY, WECHAT, FUND, CASH, LOAN, CREDIT;
        public boolean debt() { return this == LOAN || this == CREDIT; }
    }
    public enum Mode { TOTAL, DETAIL, DEBT }
    public enum Status { MISSING, PENDING, CONFIRMED }
    public static final class Conflict extends RuntimeException { }

    /** 账户类别、起始月和币种创建后不可更换；结束月含当月。 */
    public record Account(String id, Kind kind, String name, String bank, YearMonth start, YearMonth end, int revision) { }
    /** 金额均以十进制字符串传输。前端不负责合计或决定已确认状态。 */
    public record Confirmation(int accountRevision, int revision, int previousRevision, Mode mode,
                               Map<String,String> values, LocalDate date, String source) { }
    public record Snapshot(int revision, Mode mode, Map<String,String> values, LocalDate date,
                           String source, long confirmedSeconds, String total) { }
    public record Row(Account account, Status status, Snapshot current, Snapshot previous) { }
    public record View(List<Row> rows, String assets, String liabilities, String net, int pending,
                       int missing, boolean mixedDates) { }

    /** 同用户名下同类账户名称唯一。停用不得让已经确认的月份被隐藏。 */
    public void saveAccount(String user, Account account) throws SQLException {
        checkId(user);
        checkId(account.id());
        String name = text(account.name(), 80);
        String bank = account.kind() == Kind.BANK ? text(account.bank(), 80) : null;
        if (account.kind() == null || (bank == null && account.bank() != null) || account.revision() < 0)
            throw new IllegalArgumentException("invalid account");
        int start = key(account.start());
        Integer end = account.end() == null ? null : key(account.end());
        if (end != null && end < start) throw new IllegalArgumentException("invalid interval");
        write(c -> {
            boolean create = account.revision() == 0;
            if (!create) {
                Account old = lock(c, user, account.id(), account.revision());
                if (old.kind() != account.kind() || !old.start().equals(account.start())) throw new Conflict();
                if (end != null) {
                    // 不允许账户结束月份截断当前成交和投资复盘。
                    if (old.kind() == Kind.SECURITIES) {
                        var last = Date.valueOf(account.end().atEndOfMonth());
                        String sql = """
                                SELECT 1 FROM invest_book b WHERE b.user_id=? AND b.account_id=? AND
                                (EXISTS (SELECT 1 FROM invest_fill f JOIN ledger_trade t ON t.owner_id=f.user_id
                                 AND t.account_id=b.account_id AND t.security_id=f.book_id AND t.currency='CNY'
                                 AND t.trade_id=f.trade_id AND t.version=f.trade_version
                                 WHERE f.user_id=b.user_id AND f.book_id=b.id AND f.trade_date>?)
                                 OR EXISTS (SELECT 1 FROM invest_record r WHERE r.user_id=b.user_id AND r.book_id=b.id AND r.record_date>?)
                                 OR b.cutoff_seconds>=?) LIMIT 1
                                """;
                        try (var p = c.prepareStatement(sql)) {
                            p.setString(1,user);
                            p.setString(2,account.id());
                            p.setDate(3,last);
                            p.setDate(4,last);
                            p.setLong(5,account.end().plusMonths(1).atDay(1).atStartOfDay(SHANGHAI).toEpochSecond());
                            try (var r = p.executeQuery()) { if (r.next()) throw new Conflict(); }
                        }
                    }
                    try (var p = c.prepareStatement("SELECT 1 FROM balance_snapshot WHERE user_id=? AND account_id=? AND target_month>? LIMIT 1")) {
                        p.setString(1, user);
                        p.setString(2, account.id());
                        p.setInt(3, end);
                        try (var r = p.executeQuery()) { if (r.next()) throw new Conflict(); }
                    }
                }
            }
            String sql = create
                    ? "INSERT INTO balance_account(name,bank_name,end_month,user_id,id,kind,start_month,currency,revision) VALUES(?,?,?,?,?,?,?,'CNY',1)"
                    : "UPDATE balance_account SET name=?,bank_name=?,end_month=?,revision=revision+1 WHERE user_id=? AND id=?";
            try (var p = c.prepareStatement(sql)) {
                p.setString(1, name);
                p.setString(2, bank);
                p.setObject(3, end, java.sql.Types.INTEGER);
                p.setString(4, user);
                p.setString(5, account.id());
                if (create) {
                    p.setString(6, account.kind().name());
                    p.setInt(7, start);
                }
                if (p.executeUpdate() != 1) throw new Conflict();
            }
        });
        LOG.info("Balance account committed operation={}", account.revision() == 0 ? "create" : "update");
    }

    /** 锁住本人账户后复核月份和版本。上月被修订时拒绝确认过时的带出值。 */
    public void confirm(String user, String id, YearMonth month, Confirmation input) throws SQLException {
        checkId(user);
        checkId(id);
        int target = key(month);
        String origin = text(input.source(), 100);
        if (input.date() == null || !month.equals(YearMonth.from(input.date()))
                || input.date().isAfter(LocalDate.now(clock.withZone(SHANGHAI))))
            throw new IllegalArgumentException("invalid balance date");
        write(c -> {
            var account = lock(c, user, id, input.accountRevision());
            if (month.isBefore(account.start()) || (account.end() != null && month.isAfter(account.end())))
                throw new Conflict();
            var amounts = validate(account.kind(), input.mode(), input.values());
            int current = revision(c, user, id, target);
            if (current != input.revision() || (current == 0 &&
                    revision(c, user, id, targetBefore(month)) != input.previousRevision())) throw new Conflict();
            String sql = """
                    INSERT INTO balance_snapshot(user_id,account_id,target_month,revision,balance_mode,
                        amount,cash_amount,holding_amount,fund_amount,principal,interest_amount,
                        balance_date,balance_source,confirmed_seconds) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """;
            try (var p = c.prepareStatement(sql)) {
                p.setString(1, user);
                p.setString(2, id);
                p.setInt(3, target);
                p.setInt(4, current + 1);
                p.setString(5, input.mode().name());
                int index = 6;
                for (String field : FIELDS) p.setBigDecimal(index++, amounts.get(field));
                p.setDate(12, Date.valueOf(input.date()));
                p.setString(13, origin);
                p.setLong(14, clock.instant().getEpochSecond());
                if (p.executeUpdate() != 1) throw new Conflict();
            }
        });
        LOG.info("Monthly balance committed operation={} mode={}", input.revision() == 0 ? "confirm" : "revise", input.mode());
    }

    // 固定顺序对应快照写入及查询列。缺字段与显式填零具有不同业务含义。
    private static final List<String> FIELDS = List.of("amount", "cash", "holding", "fund", "principal", "interest");

    /** 只接受该模式的完整金额集合，拒绝总额和明细混传以及负债重复计算。 */
    private static Map<String,BigDecimal> validate(Kind kind, Mode mode, Map<String,String> values) {
        if (mode == null || values == null || kind.debt() != (mode == Mode.DEBT))
            throw new IllegalArgumentException("invalid mode");
        Set<String> required = switch (mode) {
            case DEBT -> Set.of("principal", "interest");
            case TOTAL -> Set.of("amount");
            case DETAIL -> switch (kind) {
                case SECURITIES -> Set.of("cash", "holding", "fund");
                case ALIPAY, WECHAT, BANK -> Set.of("cash", "fund");
                default -> throw new IllegalArgumentException("unsupported detail");
            };
        };
        if (!values.keySet().equals(required)) throw new IllegalArgumentException("invalid components");
        Map<String,BigDecimal> result = new LinkedHashMap<>();
        values.forEach((field, raw) -> {
            if (raw == null || !raw.matches("[0-9]{1,20}(\\.[0-9]{1,8})?"))
                throw new IllegalArgumentException("invalid balance");
            result.put(field, new BigDecimal(raw));
        });
        return result;
    }

    /** 一次查询取得本月及紧邻上月的最终版本。历史确认不会因账户切换展示口径而重新计算。 */
    public View view(String user, YearMonth month) throws SQLException {
        checkId(user);
        try (var c = source.getConnection()) {
            return viewOnConnection(c, user, month.atEndOfMonth());
        }
    }

    /** 概览与收支共用同一快照，晚于截止日的本月确认值不计入该日余额。 */
    View viewOnConnection(Connection c, String user, LocalDate asOf) throws SQLException {
        YearMonth month = YearMonth.from(asOf);
        int target = key(month);
        String sql = """
                SELECT a.id,a.kind,a.name,a.bank_name,a.start_month,a.end_month,a.revision,
                       s.target_month,s.revision,s.balance_mode,s.amount,s.cash_amount,s.holding_amount,
                       s.fund_amount,s.principal,s.interest_amount,s.balance_date,s.balance_source,s.confirmed_seconds
                FROM balance_account a
                LEFT JOIN balance_snapshot s ON s.user_id=a.user_id AND s.account_id=a.id
                    AND s.target_month IN (?,?) AND NOT EXISTS (
                      SELECT 1 FROM balance_snapshot n WHERE n.user_id=s.user_id AND n.account_id=s.account_id
                      AND n.target_month=s.target_month AND n.revision>s.revision)
                WHERE a.user_id=? AND a.start_month<=? AND (a.end_month IS NULL OR a.end_month>=?)
                ORDER BY a.kind,a.name,a.id
                """;
        Map<String,Account> accounts = new LinkedHashMap<>();
        Map<String,Snapshot> current = new LinkedHashMap<>(), previous = new LinkedHashMap<>();
        try (var p = c.prepareStatement(sql)) {
            p.setInt(1, target);
            p.setInt(2, targetBefore(month));
            p.setString(3, user);
            p.setInt(4, target);
            p.setInt(5, target);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    Account account = account(r);
                    accounts.put(account.id(), account);
                    if (r.getObject(8) == null || r.getDate(17).toLocalDate().isAfter(asOf)) continue;
                    Map<String,String> values = new LinkedHashMap<>();
                    for (int i = 0; i < FIELDS.size(); i++) {
                        BigDecimal amount = r.getBigDecimal(11 + i);
                        if (amount != null) values.put(FIELDS.get(i), decimal(amount));
                    }
                    Mode mode = Mode.valueOf(r.getString(10));
                    var sum = validate(account.kind(), mode, values).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
                    var snapshot = new Snapshot(r.getInt(9), mode, values, r.getDate(17).toLocalDate(),
                            r.getString(18), r.getLong(19), decimal(sum));
                    (r.getInt(8) == target ? current : previous).put(account.id(), snapshot);
                }
            }
        }
        return summarize(accounts, current, previous);
    }

    /** 仅确认项进入小计。空账本、缺项或余额日期不一致均不发布完整净资产。 */
    private static View summarize(Map<String,Account> accounts, Map<String,Snapshot> current, Map<String,Snapshot> previous) {
        List<Row> rows = new ArrayList<>();
        Set<LocalDate> dates = new HashSet<>();
        BigDecimal assets = BigDecimal.ZERO, debt = BigDecimal.ZERO;
        int pending = 0, missing = 0, assetCount = 0, debtCount = 0;
        for (Account account : accounts.values()) {
            Snapshot now = current.get(account.id()), last = previous.get(account.id());
            Status status = now != null ? Status.CONFIRMED : last != null ? Status.PENDING : Status.MISSING;
            rows.add(new Row(account, status, now, last));
            if (now == null) {
                if (last == null) missing++; else pending++;
                continue;
            }
            dates.add(now.date());
            if (account.kind().debt()) {
                debt = debt.add(new BigDecimal(now.total()));
                debtCount++;
            } else {
                assets = assets.add(new BigDecimal(now.total()));
                assetCount++;
            }
        }
        boolean complete = !rows.isEmpty() && missing + pending == 0 && dates.size() == 1;
        return new View(rows, assetCount == 0 ? null : decimal(assets), debtCount == 0 ? null : decimal(debt),
                complete ? decimal(assets.subtract(debt)) : null, pending, missing, dates.size() > 1);
    }

    /** 账户行锁串行化同一账户的确认、修订和停用，不锁其他账户。 */
    private static Account lock(Connection c, String user, String id, int revision) throws SQLException {
        try (var p = c.prepareStatement("SELECT id,kind,name,bank_name,start_month,end_month,revision FROM balance_account WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1, user);
            p.setString(2, id);
            try (var r = p.executeQuery()) {
                if (!r.next() || r.getInt(7) != revision) throw new Conflict();
                return account(r);
            }
        }
    }

    /** 读取账户公共列，结束月为空表示持续生效。 */
    private static Account account(ResultSet r) throws SQLException {
        return new Account(r.getString(1), Kind.valueOf(r.getString(2)), r.getString(3), r.getString(4),
                parse(r.getInt(5)), r.getObject(6) == null ? null : parse(r.getInt(6)), r.getInt(7));
    }

    /** 无记录时返回版本 0，仅用于并发校验，不代表余额为 0。 */
    private static int revision(Connection c, String user, String id, int month) throws SQLException {
        try (var p = c.prepareStatement("SELECT MAX(revision) FROM balance_snapshot WHERE user_id=? AND account_id=? AND target_month=?")) {
            p.setString(1, user);
            p.setString(2, id);
            p.setInt(3, month);
            try (var r = p.executeQuery()) { r.next(); return r.getInt(1); }
        }
    }

    /** 唯一键冲突返回可识别的业务冲突；数据库异常原样上抛，日志禁止输出 SQL 参数。 */
    private void write(Work work) throws SQLException {
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                work.run(c);
                c.commit();
            } catch (SQLException | RuntimeException ex) {
                try { c.rollback(); }
                catch (SQLException rollback) {
                    LOG.error("Balance rollback failed sqlState={}", rollback.getSQLState());
                    ex.addSuppressed(rollback);
                }
                if (ex instanceof SQLException sql && (sql.getErrorCode() == 1062 || "23505".equals(sql.getSQLState())))
                    throw new Conflict();
                throw ex;
            }
        }
    }

    /** 统一校验规范 UUID，防止同一键出现多种文本形式。 */
    private static void checkId(String id) {
        if (id == null || !UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException("invalid id");
    }
    private static String text(String raw, int limit) {
        if (raw == null || raw.isBlank() || raw.strip().length() > limit) throw new IllegalArgumentException("invalid text");
        return raw.strip();
    }
    // 月份使用 YYYYMM 整数存储，跨年由 YearMonth 处理。
    private static int key(YearMonth month) {
        if (month == null || month.getYear() < 1000 || month.getYear() > 9999) throw new IllegalArgumentException("invalid month");
        return month.getYear() * 100 + month.getMonthValue();
    }
    private static int targetBefore(YearMonth month) {
        YearMonth previous = month.minusMonths(1);
        return previous.getYear() * 100 + previous.getMonthValue();
    }
    private static YearMonth parse(int key) { return YearMonth.of(key / 100, key % 100); }
    private static String decimal(BigDecimal n) { return n.stripTrailingZeros().toPlainString(); }
    @FunctionalInterface private interface Work { void run(Connection c) throws SQLException; }
}
