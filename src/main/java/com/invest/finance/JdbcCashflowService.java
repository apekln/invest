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
    public JdbcCashflowService(DataSource source) { this.source = Objects.requireNonNull(source); }

    public String addCategory(String userId, CashDirection direction, String name) throws SQLException {
        validateUser(userId); Objects.requireNonNull(direction); name = text(name, 80);
        String id = UUID.randomUUID().toString();
        try (Connection c = source.getConnection(); PreparedStatement p = c.prepareStatement(
                "INSERT INTO cash_category (user_id,id,direction,name,active) VALUES (?,?,?,?,1)")) {
            p.setString(1, userId); p.setString(2, id); p.setString(3, direction.name()); p.setString(4, name); p.executeUpdate();
        }
        return id;
    }

    /** 新建固定收支及首个版本，不支持无结束版本以外的跨币种金额。 */
    public String addFixed(String userId, String categoryId, String name, BigDecimal amount,
                           YearMonth start, int expectedDay) throws SQLException {
        validateUser(userId); validateId(categoryId); name = text(name, 100); amount = amount(amount);
        int month = month(start); validateDay(expectedDay);
        final String ruleName = name; final BigDecimal fixedAmount = amount;
        return transaction(c -> {
            lockCategory(c, userId, categoryId);
            String id = UUID.randomUUID().toString();
            try (PreparedStatement p = c.prepareStatement("INSERT INTO cash_fixed_rule (user_id,id,category_id,name) VALUES (?,?,?,?)")) {
                p.setString(1,userId); p.setString(2,id); p.setString(3,categoryId); p.setString(4,ruleName); p.executeUpdate();
            }
            insertVersion(c, userId, id, month, null, fixedAmount, expectedDay);
            return id;
        });
    }

    /** 从未来生效月变更金额/日期；锁规则行，保留该月以前的版本。 */
    public void changeFixedFrom(String userId, String ruleId, YearMonth start, BigDecimal newAmount,
                                int expectedDay) throws SQLException {
        validateUser(userId); validateId(ruleId); int newMonth = month(start); newAmount = amount(newAmount); validateDay(expectedDay);
        final BigDecimal normalized = newAmount;
        transaction(c -> {
            lockRule(c,userId,ruleId);
            int latest;
            try (PreparedStatement p = c.prepareStatement("SELECT start_month FROM cash_fixed_version WHERE user_id=? AND rule_id=? ORDER BY start_month DESC")) {
                p.setString(1,userId); p.setString(2,ruleId);
                try (ResultSet r=p.executeQuery()) { if (!r.next()) throw new IllegalStateException("missing fixed rule version"); latest=r.getInt(1); }
            }
            if (newMonth <= latest) throw new IllegalArgumentException("new version must start after latest version");
            int previousMonth = month(start.minusMonths(1));
            try (PreparedStatement p=c.prepareStatement("UPDATE cash_fixed_version SET end_month=? WHERE user_id=? AND rule_id=? AND start_month=? AND end_month IS NULL")) {
                p.setInt(1,previousMonth); p.setString(2,userId); p.setString(3,ruleId); p.setInt(4,latest);
                if (p.executeUpdate()!=1) throw new IllegalStateException("fixed rule is not open");
            }
            insertVersion(c,userId,ruleId,newMonth,null,normalized,expectedDay);
            return null;
        });
    }

    /** 设置某月例外；再次提交会覆盖该月例外，审计与版本控制尚未实现。 */
    public void setMonthlyOverride(String userId, String ruleId, YearMonth month, boolean skipped,
                                   BigDecimal overrideAmount, String reason) throws SQLException {
        validateUser(userId); validateId(ruleId); int target=month(month); String note=text(reason,300);
        if (skipped && overrideAmount != null) throw new IllegalArgumentException("skipped override cannot have an amount");
        BigDecimal value = skipped ? null : amount(overrideAmount);
        transaction(c -> {
            lockRule(c,userId,ruleId);
            try (PreparedStatement p=c.prepareStatement("SELECT start_month FROM cash_fixed_version WHERE user_id=? AND rule_id=? AND start_month<=? AND (end_month IS NULL OR end_month>=?)")) {
                p.setString(1,userId); p.setString(2,ruleId); p.setInt(3,target); p.setInt(4,target);
                try (ResultSet r=p.executeQuery()) { if (!r.next()) throw new IllegalArgumentException("no rule version for month"); }
            }
            int changed;
            try (PreparedStatement p=c.prepareStatement("UPDATE cash_fixed_override SET skipped=?,amount=?,reason=? WHERE user_id=? AND rule_id=? AND target_month=?")) {
                p.setInt(1,skipped?1:0); p.setBigDecimal(2,value); p.setString(3,note); p.setString(4,userId); p.setString(5,ruleId); p.setInt(6,target); changed=p.executeUpdate();
            }
            if (changed==0) {
                // 避免 MySQL useAffectedRows 在值未变化时返回 0 后重复插入。
                try (PreparedStatement p=c.prepareStatement("SELECT target_month FROM cash_fixed_override WHERE user_id=? AND rule_id=? AND target_month=?")) {
                    p.setString(1,userId); p.setString(2,ruleId); p.setInt(3,target);
                    try (ResultSet r=p.executeQuery()) { if (r.next()) return null; }
                }
                try (PreparedStatement p=c.prepareStatement("INSERT INTO cash_fixed_override (user_id,rule_id,target_month,skipped,amount,reason) VALUES (?,?,?,?,?,?)")) {
                    p.setString(1,userId); p.setString(2,ruleId); p.setInt(3,target); p.setInt(4,skipped?1:0); p.setBigDecimal(5,value); p.setString(6,note); p.executeUpdate();
                }
            }
            return null;
        });
    }

    public String addSingle(String userId, String categoryId, String name, BigDecimal value, LocalDate occurredOn) throws SQLException {
        validateUser(userId); validateId(categoryId); name=text(name,100); value=amount(value); Objects.requireNonNull(occurredOn);
        final String entryName=name; final BigDecimal entryAmount=value;
        return transaction(c -> {
            lockCategory(c,userId,categoryId);
            String id=UUID.randomUUID().toString();
            try (PreparedStatement p=c.prepareStatement("INSERT INTO cash_single_entry (user_id,id,category_id,name,amount,occurred_on) VALUES (?,?,?,?,?,?)")) {
                p.setString(1,userId); p.setString(2,id); p.setString(3,categoryId); p.setString(4,entryName); p.setBigDecimal(5,entryAmount); p.setDate(6,Date.valueOf(occurredOn)); p.executeUpdate();
            }
            return id;
        });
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
        String fixed = "SELECT r.category_id,c.direction,v.amount,o.skipped,o.amount FROM cash_fixed_rule r JOIN cash_category c ON c.user_id=r.user_id AND c.id=r.category_id JOIN cash_fixed_version v ON v.user_id=r.user_id AND v.rule_id=r.id LEFT JOIN cash_fixed_override o ON o.user_id=r.user_id AND o.rule_id=r.id AND o.target_month=? WHERE r.user_id=? AND v.start_month<=? AND (v.end_month IS NULL OR v.end_month>=?)";
        try (PreparedStatement p = c.prepareStatement(fixed)) {
            p.setInt(1, month); p.setString(2, userId); p.setInt(3, month); p.setInt(4, month);
            try (ResultSet r = p.executeQuery()) {
                while (r.next()) {
                    if ("EXPENSE".equals(r.getString(2))) evidence.merge(r.getString(1), 1, Integer::sum);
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
                    collect(income, expense, r.getString(1), r.getString(2), r.getBigDecimal(3));
                }
            }
        }
        return new PeriodData(new CashSummary(asOf, total(income), total(expense), income, expense), evidence);
    }

    record PeriodData(CashSummary summary, Map<String, Integer> expenseEvidence) { }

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
    private static void lockCategory(Connection c,String user,String category) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("SELECT active FROM cash_category WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1,user);p.setString(2,category);try(ResultSet r=p.executeQuery()){if(!r.next()||r.getInt(1)!=1)throw new IllegalArgumentException("category unavailable");}
        }
    }
    private static void lockRule(Connection c,String user,String rule) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("SELECT id FROM cash_fixed_rule WHERE user_id=? AND id=? FOR UPDATE")) {
            p.setString(1,user);p.setString(2,rule);try(ResultSet r=p.executeQuery()){if(!r.next())throw new IllegalArgumentException("rule unavailable");}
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
