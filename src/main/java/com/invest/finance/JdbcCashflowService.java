package com.invest.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/** 人民币收支实验服务；userId 必须由可信的服务端认证上下文提供。 */
public final class JdbcCashflowService {
    private final DataSource source;
    private final java.time.Clock clock;
    public JdbcCashflowService(DataSource source) { this(source, java.time.Clock.systemUTC()); }
    JdbcCashflowService(DataSource source, java.time.Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    public record Category(String id, CashDirection direction, String name, boolean active, int revision) { }
    public record Entry(String id, String categoryId, String name, String amount, LocalDate occurredOn,
                        String note, int revision) { }
    public record MonthView(java.util.List<Category> categories, java.util.List<Entry> entries,
                            String income, String expense, java.util.List<FixedItem> fixed) { }
    public static final class Conflict extends RuntimeException { }

    public String addCategory(String userId, CashDirection direction, String name) throws SQLException {
        String id = UUID.randomUUID().toString();
        saveCategory(userId, new Category(id, direction, name, true, 0));
        return id;
    }

    /** 同用户分类写入先锁用户，避免并发创建同方向同名类型。方向不可改，防止历史收支反转。 */
    public void saveCategory(String user, Category item) throws SQLException {
        validateUser(user);
        validateId(item.id());
        String name = text(item.name(), 80);
        if (item.direction() == null || item.revision() < 0 || (item.revision() == 0 && !item.active()))
            throw new IllegalArgumentException("invalid category");
        transaction(c -> {
            try (var p = c.prepareStatement("SELECT id FROM auth_user WHERE id=? FOR UPDATE")) {
                p.setString(1, user);
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw new IllegalArgumentException("unknown user");
                }
            }
            try (var p = c.prepareStatement("SELECT id FROM cash_category WHERE user_id=? AND direction=? AND name=? AND id<>?")) {
                p.setString(1, user);
                p.setString(2, item.direction().name());
                p.setString(3, name);
                p.setString(4, item.id());
                try (var r = p.executeQuery()) { if (r.next()) throw new Conflict(); }
            }
            if (item.revision() > 0) {
                snapshot(c, user, item.id(), item.revision(), true);
            }
            String sql = item.revision() == 0
                    ? "INSERT INTO cash_category(name,active,user_id,id,direction) VALUES(?,?,?,?,?)"
                    : "UPDATE cash_category SET name=?,active=?,revision=revision+1 WHERE user_id=? AND id=? AND direction=?";
            try (var p = c.prepareStatement(sql)) {
                p.setString(1, name);
                p.setInt(2, item.active() ? 1 : 0);
                p.setString(3, user);
                p.setString(4, item.id());
                p.setString(5, item.direction().name());
                executeWrite(p);
            }
            return null;
        });
    }

    /** 主键防重复新增，修订锁定当前版本后在同一事务保存旧值。 */
    public void saveEntry(String user, Entry item) throws SQLException {
        validateUser(user);
        validateId(item.id());
        validateId(item.categoryId());
        String name = text(item.name(), 100);
        if (item.revision() < 0 || item.occurredOn() == null || item.amount() == null
                || !item.amount().matches("[0-9]{1,20}(\\.[0-9]{1,8})?"))
            throw new IllegalArgumentException("invalid entry");
        month(YearMonth.from(item.occurredOn()));
        BigDecimal value = amount(new BigDecimal(item.amount()));
        String note = item.note() == null || item.note().isBlank() ? null : text(item.note(), 300);
        transaction(c -> {
            // 原分类停用后仍允许更正历史金额，但不能把其他记录转入停用分类。
            String previous = item.revision() == 0 ? null : snapshot(c, user, item.id(), item.revision(), false);
            if (!item.categoryId().equals(previous)) lockCategory(c, user, item.categoryId());
            String sql = item.revision() == 0
                    ? "INSERT INTO cash_single_entry(category_id,name,amount,occurred_on,note,user_id,id) VALUES(?,?,?,?,?,?,?)"
                    : "UPDATE cash_single_entry SET category_id=?,name=?,amount=?,occurred_on=?,note=?,revision=revision+1 WHERE user_id=? AND id=?";
            try (var p = c.prepareStatement(sql)) {
                p.setString(1, item.categoryId());
                p.setString(2, name);
                p.setBigDecimal(3, value);
                p.setDate(4, Date.valueOf(item.occurredOn()));
                p.setString(5, note);
                p.setString(6, user);
                p.setString(7, item.id());
                executeWrite(p);
            }
            return null;
        });
    }

    private static void executeWrite(PreparedStatement p) throws SQLException {
        try {
            if (p.executeUpdate() != 1) throw new Conflict();
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062 || "23505".equals(e.getSQLState())) throw new Conflict();
            throw e;
        }
    }

    private static String snapshot(Connection c, String user, String id, int expected, boolean category) throws SQLException {
        String table = category ? "cash_category" : "cash_single_entry";
        String columns = category ? "direction,active" : "category_id,amount,occurred_on,note";
        String previous;
        try (var p = c.prepareStatement("SELECT revision," + columns + " FROM " + table + " WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1, user);
            p.setString(2, id);
            try (var r = p.executeQuery()) {
                if (!r.next() || r.getInt(1) != expected) throw new Conflict();
                previous = r.getString(2);
            }
        }
        String sql = "INSERT INTO cash_revision(user_id,entity_kind,entity_id,revision,name,replaced_seconds," + columns
                + ") SELECT user_id,?,id,revision,name,?," + columns + " FROM " + table + " WHERE user_id=? AND id=?";
        try (var p = c.prepareStatement(sql)) {
            p.setString(1, category ? "CATEGORY" : "ENTRY");
            p.setLong(2, java.time.Instant.now().getEpochSecond());
            p.setString(3, user);
            p.setString(4, id);
            if (p.executeUpdate() != 1) throw new SQLException("cash revision missing");
        }
        return previous;
    }

    /** 同一快照返回分类、单次明细和含固定项目的月汇总。金额以十进制文本传输。 */
    public MonthView view(String user, YearMonth target) throws SQLException {
        validateUser(user);
        month(target);
        return transaction(c -> {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var categories = new java.util.ArrayList<Category>();
            var entries = new java.util.ArrayList<Entry>();
            try (var p = c.prepareStatement("SELECT id,direction,name,active,revision FROM cash_category WHERE user_id=? ORDER BY direction,name,id")) {
                p.setString(1, user);
                try (var r = p.executeQuery()) {
                    while (r.next()) categories.add(new Category(r.getString(1), CashDirection.valueOf(r.getString(2)),
                            r.getString(3), r.getBoolean(4), r.getInt(5)));
                }
            }
            String sql = "SELECT id,category_id,name,amount,occurred_on,note,revision FROM cash_single_entry "
                    + "WHERE user_id=? AND occurred_on BETWEEN ? AND ? ORDER BY occurred_on DESC,id";
            try (var p = c.prepareStatement(sql)) {
                p.setString(1, user);
                p.setDate(2, Date.valueOf(target.atDay(1)));
                p.setDate(3, Date.valueOf(target.atEndOfMonth()));
                try (var r = p.executeQuery()) {
                    while (r.next()) entries.add(new Entry(r.getString(1), r.getString(2), r.getString(3),
                            decimal(r.getBigDecimal(4)), r.getDate(5).toLocalDate(), r.getString(6), r.getInt(7)));
                }
            }
            var summary = summarizeOnConnection(c, user, target.atEndOfMonth()).summary();
            return new MonthView(categories, entries, decimal(summary.income()), decimal(summary.expense()), fixedItems(c, user, target));
        });
    }

    private static String decimal(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    public record FixedPlan(String id, String categoryId, String name, BigDecimal amount,
                            YearMonth start, YearMonth end, int expectedDay, boolean investment) { }
    public record FixedItem(String id, String categoryId, String name, int revision, String start, String end,
                            int expectedDay, LocalDate due, String planned, String effective, String status,
                            String reason, boolean latest, boolean investment) { }
    public enum Adjustment { ADJUST, SKIP, RESTORE }

    public String addFixed(String user, String category, String name, BigDecimal value,
                           YearMonth start, int day) throws SQLException {
        String id = UUID.randomUUID().toString();
        createFixed(user, new FixedPlan(id, category, name, value, start, null, day, false));
        return id;
    }

    /** 定投只登记安排，不生成流水或参与固定收支汇总。 */
    public void createFixed(String user, FixedPlan plan) throws SQLException {
        validateUser(user);
        validateId(plan.id());
        validateId(plan.categoryId());
        String name = text(plan.name(), 100);
        BigDecimal value = amount(plan.amount());
        int start = month(plan.start());
        Integer end = endMonth(plan.start(), plan.end());
        validateDay(plan.expectedDay());
        transaction(c -> {
            String direction = lockCategory(c, user, plan.categoryId());
            if (plan.investment() && !"EXPENSE".equals(direction)) throw new IllegalArgumentException("expense required");
            try (var p = c.prepareStatement("INSERT INTO cash_fixed_rule(user_id,id,category_id,name,investment) VALUES(?,?,?,?,?)")) {
                p.setString(1, user);
                p.setString(2, plan.id());
                p.setString(3, plan.categoryId());
                p.setString(4, name);
                p.setInt(5, plan.investment() ? 1 : 0);
                executeWrite(p);
            }
            insertVersion(c, user, plan.id(), start, end, value, plan.expectedDay());
            return null;
        });
    }

    private static Integer endMonth(YearMonth start, YearMonth end) {
        if (end == null) return null;
        if (end.isBefore(start)) throw new IllegalArgumentException("invalid end month");
        return month(end);
    }

    /** 仅追加新版或调整末版结束月；不能覆盖旧版本或使已登记例外失去归属。 */
    public void reviseFixed(String user, String rule, int revision, YearMonth start, YearMonth end,
                            BigDecimal amount, int day) throws SQLException {
        validateUser(user);
        validateId(rule);
        int from = month(start);
        Integer through = endMonth(start, end);
        BigDecimal value = amount(amount);
        validateDay(day);
        transaction(c -> {
            boolean investment = lockRule(c, user, rule, revision);
            int latest;
            try (var p = c.prepareStatement("SELECT start_month,end_month,amount,expected_day FROM cash_fixed_version "
                    + "WHERE user_id=? AND rule_id=? ORDER BY start_month DESC LIMIT 1")) {
                p.setString(1, user);
                p.setString(2, rule);
                try (var r = p.executeQuery()) {
                    if (!r.next()) throw new Conflict();
                    latest = r.getInt(1);
                    if (from < latest || (r.getObject(2) != null && from > r.getInt(2))
                            || (from == latest && (value.compareTo(r.getBigDecimal(3)) != 0 || day != r.getInt(4))))
                        throw new IllegalArgumentException("invalid version boundary");
                }
            }
            if (through != null) {
                // 不能缩短至已关联计划月之前，旧成交修订版本不占用计划。
                if (investment) {
                    try (var p = c.prepareStatement(PAID + " AND f.rule_id=? AND f.plan_month>? LIMIT 1")) {
                        p.setString(1,user);
                        p.setString(2,rule);
                        p.setInt(3,through);
                        try (var r = p.executeQuery()) { if (r.next()) throw new Conflict(); }
                    }
                }
                try (var p = c.prepareStatement("SELECT 1 FROM cash_fixed_override WHERE user_id=? AND rule_id=? AND target_month>?")) {
                    p.setString(1, user);
                    p.setString(2, rule);
                    p.setInt(3, through);
                    try (var r = p.executeQuery()) { if (r.next()) throw new Conflict(); }
                }
            }
            auditFixed(c, user, rule, latest, from, "VERSION");
            try (var p = c.prepareStatement("UPDATE cash_fixed_version SET end_month=? WHERE user_id=? AND rule_id=? AND start_month=?")) {
                p.setObject(1, from == latest ? through : Integer.valueOf(month(start.minusMonths(1))), java.sql.Types.INTEGER);
                p.setString(2, user);
                p.setString(3, rule);
                p.setInt(4, latest);
                p.executeUpdate();
            }
            if (from > latest) insertVersion(c, user, rule, from, through, value, day);
            return null;
        });
    }

    /** 手动例外优先于自动认定。先保存旧快照，再原子替换或恢复本月。 */
    public void adjustFixed(String user, String rule, int revision, YearMonth target, Adjustment action,
                            BigDecimal amount, String reason) throws SQLException {
        validateUser(user);
        validateId(rule);
        int key = month(target);
        if (action == null || (action == Adjustment.ADJUST) != (amount != null))
            throw new IllegalArgumentException("invalid adjustment");
        BigDecimal value = amount == null ? null : amount(amount);
        String note = action == Adjustment.RESTORE ? null : text(reason, 300);
        transaction(c -> {
            if (lockRule(c, user, rule, revision)) throw new IllegalArgumentException("pending investment");
            auditFixed(c, user, rule, key, key, action.name());
            try (var p = c.prepareStatement("DELETE FROM cash_fixed_override WHERE user_id=? AND rule_id=? AND target_month=?")) {
                p.setString(1, user);
                p.setString(2, rule);
                p.setInt(3, key);
                if (p.executeUpdate() == 0 && action == Adjustment.RESTORE) throw new Conflict();
            }
            if (action != Adjustment.RESTORE) {
                try (var p = c.prepareStatement("INSERT INTO cash_fixed_override(user_id,rule_id,target_month,skipped,amount,reason) VALUES(?,?,?,?,?,?)")) {
                    p.setString(1, user);
                    p.setString(2, rule);
                    p.setInt(3, key);
                    p.setInt(4, action == Adjustment.SKIP ? 1 : 0);
                    p.setBigDecimal(5, value);
                    p.setString(6, note);
                    p.executeUpdate();
                }
            }
            return null;
        });
    }

    private static boolean lockRule(Connection c, String user, String rule, int revision) throws SQLException {
        try (var p = c.prepareStatement("SELECT revision,investment FROM cash_fixed_rule WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1, user);
            p.setString(2, rule);
            try (var r = p.executeQuery()) {
                if (!r.next() || r.getInt(1) != revision) throw new Conflict();
                return r.getBoolean(2);
            }
        }
    }

    private void auditFixed(Connection c, String user, String rule, int lookup, int target, String operation) throws SQLException {
        String sql = """
                INSERT INTO cash_fixed_history(user_id,rule_id,revision,operation,target_month,start_month,end_month,
                    amount,expected_day,skipped,override_amount,reason,changed_seconds)
                SELECT r.user_id,r.id,r.revision,?,?,v.start_month,v.end_month,v.amount,v.expected_day,o.skipped,o.amount,o.reason,?
                FROM cash_fixed_rule r JOIN cash_fixed_version v ON v.user_id=r.user_id AND v.rule_id=r.id
                LEFT JOIN cash_fixed_override o ON o.user_id=r.user_id AND o.rule_id=r.id AND o.target_month=?
                WHERE r.user_id=? AND r.id=? AND v.start_month<=? AND (v.end_month IS NULL OR v.end_month>=?)
                """;
        try (var p = c.prepareStatement(sql)) {
            p.setString(1, operation);
            p.setInt(2, target);
            p.setLong(3, clock.instant().getEpochSecond());
            p.setInt(4, target);
            p.setString(5, user);
            p.setString(6, rule);
            p.setInt(7, lookup);
            p.setInt(8, lookup);
            if (p.executeUpdate() != 1) throw new IllegalArgumentException("inactive month");
        }
        try (var p = c.prepareStatement("UPDATE cash_fixed_rule SET revision=revision+1 WHERE user_id=? AND id=?")) {
            p.setString(1, user);
            p.setString(2, rule);
            executeWrite(p);
        }
    }

    private static String formatMonth(int key) { return YearMonth.of(key / 100, key % 100).toString(); }

    /** 按成交当前版本联结，杜绝修订前后和计划、流水重复累计。 */
    private static final String PAID = """
            SELECT r.category_id,t.net_settlement,f.rule_id FROM invest_fill f
            JOIN invest_book b ON b.user_id=f.user_id AND b.id=f.book_id
            JOIN ledger_trade t ON t.owner_id=f.user_id AND t.account_id=b.account_id AND t.security_id=f.book_id
                AND t.currency='CNY' AND t.trade_id=f.trade_id AND t.version=f.trade_version
            JOIN cash_fixed_rule r ON r.user_id=f.user_id AND r.id=f.rule_id
            WHERE f.user_id=? AND t.side='BUY' AND r.investment=1
            """;

    /** 月初计入与预计日后的状态变更分开计算，无需后台任务。 */
    private java.util.List<FixedItem> fixedItems(Connection c, String user, YearMonth target) throws SQLException {
        int key = month(target);
        LocalDate today = LocalDate.now(clock.withZone(java.time.ZoneId.of("Asia/Shanghai")));
        var items = new java.util.ArrayList<FixedItem>();
        // 计划进度以关联月份展示，跨月成交的实际支出归属由汇总查询单独决定。
        Map<String,BigDecimal> paid = new HashMap<>();
        try (var p = c.prepareStatement(PAID + " AND f.plan_month=?")) {
            p.setString(1,user);
            p.setInt(2,key);
            try (var r = p.executeQuery()) {
                while (r.next()) paid.merge(r.getString(3),r.getBigDecimal(2),BigDecimal::add);
            }
        }
        String sql = """
                SELECT r.id,r.category_id,r.name,r.revision,r.investment,v.start_month,v.end_month,v.amount,v.expected_day,
                       o.skipped,o.amount AS adjusted,o.reason,
                       NOT EXISTS (SELECT 1 FROM cash_fixed_version n WHERE n.user_id=v.user_id AND n.rule_id=v.rule_id
                                   AND n.start_month>v.start_month) AS is_latest
                FROM cash_fixed_rule r JOIN cash_fixed_version v ON v.user_id=r.user_id AND v.rule_id=r.id
                LEFT JOIN cash_fixed_override o ON o.user_id=r.user_id AND o.rule_id=r.id AND o.target_month=?
                WHERE r.user_id=? AND v.start_month<=? AND (v.end_month IS NULL OR v.end_month>=?)
                ORDER BY v.expected_day,r.name,r.id
                """;
        try (var p = c.prepareStatement(sql)) {
            p.setInt(1, key);
            p.setString(2, user);
            p.setInt(3, key);
            p.setInt(4, key);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    int day = r.getInt("expected_day");
                    LocalDate due = target.atDay(Math.min(day, target.lengthOfMonth()));
                    boolean investment = r.getBoolean("investment");
                    String planned = decimal(r.getBigDecimal("amount"));
                    String status = today.isAfter(due) ? "AUTO" : "EXPECTED";
                    String effective = planned;
                    if (investment) {
                        BigDecimal linked = paid.get(r.getString("id"));
                        status = linked == null ? "PENDING" : "LINKED";
                        effective = linked == null ? null : decimal(linked);
                    } else if (r.getObject("skipped") != null) {
                        boolean skipped = r.getBoolean("skipped");
                        status = skipped ? "SKIPPED" : "ADJUSTED";
                        effective = skipped ? "0" : decimal(r.getBigDecimal("adjusted"));
                    }
                    items.add(new FixedItem(r.getString("id"), r.getString("category_id"), r.getString("name"),
                            r.getInt("revision"), formatMonth(r.getInt("start_month")),
                            r.getObject("end_month") == null ? null : formatMonth(r.getInt("end_month")),
                            day, due, planned, effective, status, r.getString("reason"), r.getBoolean("is_latest"), investment));
                }
            }
        }
        return items;
    }

    public String addSingle(String userId, String categoryId, String name, BigDecimal value, LocalDate occurredOn) throws SQLException {
        String id = UUID.randomUUID().toString();
        saveEntry(userId, new Entry(id, categoryId, name, decimal(amount(value)), occurredOn, null, 0));
        return id;
    }

    /** 固定项目月初计入；单次项目仅计入当月截至指定日期的记录。 */
    public CashSummary summarize(String userId, LocalDate asOf) throws SQLException {
        try (Connection c = source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                CashSummary result = summarizeOnConnection(c, userId, asOf).summary();
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    /** 调用者负责连接及事务；保留未发生的有效固定规则作为明确零值证据。 */
    PeriodData summarizeOnConnection(Connection c, String userId, LocalDate asOf) throws SQLException {
        validateUser(userId); Objects.requireNonNull(asOf);
        int month = month(YearMonth.from(asOf));
        Map<String, BigDecimal> income = new HashMap<>(), expense = new HashMap<>();
        Map<String, Integer> evidence = new HashMap<>();
        // 未到账是一条零收入证据，与完全未记录的月份区分。
        boolean incomeRecorded = false;
        String fixed = "SELECT r.category_id,c.direction,v.amount,o.skipped,o.amount FROM cash_fixed_rule r JOIN cash_category c ON c.user_id=r.user_id AND c.id=r.category_id JOIN cash_fixed_version v ON v.user_id=r.user_id AND v.rule_id=r.id LEFT JOIN cash_fixed_override o ON o.user_id=r.user_id AND o.rule_id=r.id AND o.target_month=? WHERE r.user_id=? AND r.investment=0 AND v.start_month<=? AND (v.end_month IS NULL OR v.end_month>=?)";
        try (PreparedStatement p = c.prepareStatement(fixed)) {
            p.setInt(1, month); p.setString(2, userId); p.setInt(3, month); p.setInt(4, month);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    if ("EXPENSE".equals(r.getString(2))) evidence.merge(r.getString(1), 1, Integer::sum);
                    else incomeRecorded = true;
                    if (r.getObject(4) != null && r.getInt(4) == 1) continue;
                    BigDecimal value = r.getObject(4) == null ? r.getBigDecimal(3) : r.getBigDecimal(5);
                    collect(income, expense, r.getString(1), r.getString(2), value);
                }
            }
        }
        String single = "SELECT e.category_id,c.direction,e.amount FROM cash_single_entry e JOIN cash_category c ON c.user_id=e.user_id AND c.id=e.category_id WHERE e.user_id=? AND e.occurred_on>=? AND e.occurred_on<=?";
        try (PreparedStatement p = c.prepareStatement(single)) {
            p.setString(1, userId); p.setDate(2, Date.valueOf(asOf.withDayOfMonth(1))); p.setDate(3, Date.valueOf(asOf));
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    if ("EXPENSE".equals(r.getString(2))) evidence.merge(r.getString(1), 1, Integer::sum);
                    else incomeRecorded = true;
                    collect(income, expense, r.getString(1), r.getString(2), r.getBigDecimal(3));
                }
            }
        }
        // 定投仅以实际成交月的含费人民币净支出入账，不生成第二笔单次支出。
        try (var p = c.prepareStatement(PAID + " AND f.trade_date BETWEEN ? AND ?")) {
            p.setString(1,userId);
            p.setDate(2,Date.valueOf(asOf.withDayOfMonth(1)));
            p.setDate(3,Date.valueOf(asOf));
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    evidence.merge(r.getString(1),1,Integer::sum);
                    expense.merge(r.getString(1),r.getBigDecimal(2),BigDecimal::add);
                }
            }
        }
        return new PeriodData(new CashSummary(asOf, total(income), total(expense), income, expense), evidence, incomeRecorded);
    }

    record PeriodData(CashSummary summary, Map<String, Integer> expenseEvidence, boolean incomeRecorded) { }

    private static void collect(Map<String,BigDecimal> in, Map<String,BigDecimal> out, String category, String direction, BigDecimal value) {
        if (value == null) throw new IllegalStateException("cashflow amount missing");
        Map<String,BigDecimal> target = CashDirection.valueOf(direction)==CashDirection.INCOME?in:out;
        target.merge(category,value,BigDecimal::add);
    }
    private static BigDecimal total(Map<String,BigDecimal> items) { return items.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add); }
    private static void insertVersion(Connection c,String user,String rule,int start,Integer end,BigDecimal value,int day) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("INSERT INTO cash_fixed_version (user_id,rule_id,start_month,end_month,amount,expected_day) VALUES (?,?,?,?,?,?)")) {
            p.setString(1,user); p.setString(2,rule); p.setInt(3,start); if(end==null)p.setNull(4,java.sql.Types.INTEGER);else p.setInt(4,end); p.setBigDecimal(5,value); p.setInt(6,day); p.executeUpdate();
        }
    }
    private static String lockCategory(Connection c,String user,String category) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("SELECT active,direction FROM cash_category WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1,user);p.setString(2,category);try(ResultSet r=p.executeQuery()){if(!r.next()||r.getInt(1)!=1)throw new IllegalArgumentException("category unavailable"); return r.getString(2);}
        }
    }
    private <T> T transaction(Work<T> work) throws SQLException {
        try(Connection c=source.getConnection()) { c.setAutoCommit(false); try { T value=work.run(c);c.commit();return value; }
            catch(SQLException|RuntimeException e){try{c.rollback();}catch(SQLException rollback){e.addSuppressed(rollback);}throw e;} }
    }
    private static void validateUser(String user){validateId(user);}
    private static void validateId(String value){try{if(value==null||!UUID.fromString(value).toString().equals(value))throw new IllegalArgumentException();}catch(IllegalArgumentException e){throw new IllegalArgumentException("invalid identifier");}}
    private static String text(String value,int max){if(value==null||value.isBlank()||value.strip().length()>max)throw new IllegalArgumentException("name or reason required");return value.strip();}
    private static int month(YearMonth value){Objects.requireNonNull(value);if(value.getYear()<1000||value.getYear()>9999)throw new IllegalArgumentException("invalid month");return value.getYear()*100+value.getMonthValue();}
    private static void validateDay(int day){if(day<1||day>31)throw new IllegalArgumentException("invalid expected day");}
    private static BigDecimal amount(BigDecimal value){Objects.requireNonNull(value);if(value.signum()<=0)throw new IllegalArgumentException("amount must be positive");try{BigDecimal n=value.setScale(8,RoundingMode.UNNECESSARY);if(n.precision()>28)throw new IllegalArgumentException("amount precision exceeded");return n;}catch(ArithmeticException e){throw new IllegalArgumentException("amount scale exceeded",e);}}
    @FunctionalInterface private interface Work<T>{T run(Connection c)throws SQLException;}
}
