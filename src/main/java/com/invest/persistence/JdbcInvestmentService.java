package com.invest.persistence;

import com.invest.ledger.Position;
import com.invest.ledger.Trade;
import com.invest.ledger.TradePairing;
import com.invest.ledger.TradeReplay;
import static com.invest.ledger.TradePairing.decimal;
import java.math.BigDecimal;
import java.math.MathContext;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 手工投资账本。唯一所有者来自认证会话，所有成本及收益按人民币净结算核算。 */
public final class JdbcInvestmentService {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcInvestmentService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Currency CNY = Currency.getInstance("CNY");
    private final DataSource source;
    private final Clock clock;
    private final JdbcTradeLedger ledger;

    public JdbcInvestmentService(DataSource source, Clock clock) {
        this.source = source;
        this.clock = clock;
        this.ledger = new JdbcTradeLedger(source);
    }

    public record Account(String id, String name, int start, Integer end) { }
    public record Book(String id, String accountId, String market, String code, String name, String quantity,
                       String cost, String cutoff, int revision) { }
    public record Plan(String id, String name, int start, Integer end) { }
    public record Catalog(List<Account> accounts, List<Book> books, List<Plan> plans) { }
    /** version 为成交版本，新建用 -1；bookRevision 另外用于整本并发控制。 */
    public record Fill(String id, long version, String time, int order, Trade.Side side, String quantity,
                       String price, String commission, String otherFee, String net, String ruleId,
                       String planMonth, String memo) { }
    public enum Kind { DECISION, HOLD, EXIT, T, DIVIDEND, VALUE }
    public record Note(String id, int revision, Kind kind, String date, String facts, String judgment,
                       String plan, String amount, Map<String,String> legs) {
        @Override public String toString() { return "Note[REDACTED]"; }
    }
    public record Analysis(Note note, TradePairing.Result pairing) { }
    public record Detail(Book book, List<Fill> trades, List<Analysis> records, String quantity, String cost,
                         String average, String realized, String dividends, String marketValue, String holdingProfit,
                         String totalProfit, Map<String,String> used) { }

    /** 本人证券账户、标的和定投计划版本。搜索只针对本人档案，无外部行情请求。 */
    public Catalog catalog(String user) throws SQLException {
        id(user);
        try (var c = source.getConnection()) {
            var accounts = new ArrayList<Account>();
            var books = new ArrayList<Book>();
            var plans = new ArrayList<Plan>();
            try (var p = c.prepareStatement("SELECT id,name,start_month,end_month FROM balance_account WHERE user_id=? AND kind='SECURITIES' AND currency='CNY' ORDER BY name")) {
                p.setString(1,user);
                try (var r = p.executeQuery()) {
                    while (r.next()) accounts.add(new Account(r.getString(1),r.getString(2),r.getInt(3),(Integer)r.getObject(4)));
                }
            }
            try (var p = c.prepareStatement(BOOK_SQL + " ORDER BY market,code")) {
                p.setString(1,user);
                try (var r = p.executeQuery()) { while (r.next()) books.add(book(r)); }
            }
            String sql = """
                    SELECT r.id,r.name,v.start_month,v.end_month FROM cash_fixed_rule r
                    JOIN cash_fixed_version v ON r.user_id=v.user_id AND r.id=v.rule_id
                    WHERE r.user_id=? AND r.investment=1 ORDER BY r.name,v.start_month
                    """;
            try (var p = c.prepareStatement(sql)) {
                p.setString(1,user);
                try (var r = p.executeQuery()) {
                    while (r.next()) plans.add(new Plan(r.getString(1),r.getString(2),r.getInt(3),(Integer)r.getObject(4)));
                }
            }
            return new Catalog(accounts,books,plans);
        }
    }

    /** 档案与成交范围一次创建。非空期初必须指明截止时点，禁止伪造成交。 */
    public void create(String user, Book b) throws SQLException {
        id(user); id(b.id()); id(b.accountId());
        if (!Set.of("SH","SZ","BJ","HK","FUND").contains(b.market()) || b.revision()!=0
                || !b.code().matches("HK".equals(b.market()) ? "[0-9]{5}" : "[0-9]{6}"))
            throw new IllegalArgumentException("invalid symbol");
        String name = text(b.name(),80,true);
        Position opening = opening(b);
        Instant cutoff = cutoff(b);
        if (opening.getQuantity().signum()>0 && cutoff == null) throw new IllegalArgumentException("opening cutoff required");
        transaction("create",c -> {
            Account a = lockAccount(c,user,b.accountId());
            if (cutoff != null) checkDate(a,cutoff.atZone(ZONE).toLocalDate());
            try (var p = c.prepareStatement("INSERT INTO invest_book(user_id,id,account_id,market,code,name,opening_qty,opening_cost,cutoff_seconds,revision) VALUES(?,?,?,?,?,?,?,?,?,1)")) {
                p.setString(1,user); p.setString(2,b.id()); p.setString(3,b.accountId());
                p.setString(4,b.market()); p.setString(5,b.code()); p.setString(6,name);
                p.setBigDecimal(7,opening.getQuantity()); p.setBigDecimal(8,opening.getCost());
                p.setObject(9,cutoff == null ? null : cutoff.getEpochSecond(),java.sql.Types.BIGINT);
                p.executeUpdate();
            }
            try (var p = c.prepareStatement("INSERT INTO ledger_scope(owner_id,account_id,security_id,currency) VALUES(?,?,?,'CNY')")) {
                p.setString(1,user); p.setString(2,b.accountId()); p.setString(3,b.id()); p.executeUpdate();
            }
        });
    }

    /** 统一锁顺序为证券账户、投资档案、成交范围、关联计划。修订和重放失败时全部回滚。 */
    public void saveTrade(String user, String bookId, int revision, Fill f, String reason) throws SQLException {
        id(f.id());
        if (f.version() < -1 || f.order()<0 || f.side()==null) throw new IllegalArgumentException("invalid fill");
        var time = instant(f.time());
        var date = time.atZone(ZONE).toLocalDate();
        var qty = number(f.quantity());
        var price = number(f.price());
        var commission = number(f.commission());
        var other = number(f.otherFee());
        var fees = commission.add(other);
        String memo = text(f.memo(),500,false);
        String change = text(reason,500,f.version()>=0);
        if (price.signum()<=0 || qty.signum()<=0) throw new IllegalArgumentException("invalid amount");
        mutate(user,bookId,revision,"trade",(c,a,b) -> {
            checkDate(a,date);
            // 港股通以交割单人民币含费净额为准，不通过港币价格推测汇率。
            BigDecimal net;
            if ("HK".equals(b.market())) {
                net = number(f.net());
            } else {
                BigDecimal gross = qty.multiply(price);
                net = f.side()==Trade.Side.BUY ? gross.add(fees) : gross.subtract(fees);
                if (!f.net().isEmpty() && number(f.net()).compareTo(net)!=0) throw new IllegalArgumentException("net mismatch");
            }
            var trade = new Trade(f.id(),a.id(),b.id(),CNY,time,f.order(),f.side(),qty,net);
            var scope = new LedgerScope(user,a.id(),b.id(),CNY);
            ledger.writeOnConnection(c,scope,trade,new AuditContext(user,change),f.version()<0 ? null : f.version(),opening(b),cutoff(b));
            Integer plan = null;
            if (!f.ruleId().isEmpty()) {
                id(f.ruleId());
                if (f.side()!=Trade.Side.BUY) throw new IllegalArgumentException("investment buy required");
                plan = month(YearMonth.parse(f.planMonth()));
                validatePlan(c,user,f.ruleId(),plan);
            } else if (!f.planMonth().isEmpty()) throw new IllegalArgumentException("missing plan");
            String sql = """
                    INSERT INTO invest_fill(user_id,book_id,trade_id,trade_version,trade_date,price,commission,
                        other_fee,rule_id,plan_month,memo) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """;
            try (var p = c.prepareStatement(sql)) {
                p.setString(1,user); p.setString(2,b.id()); p.setString(3,f.id()); p.setLong(4,f.version()+1);
                p.setDate(5,java.sql.Date.valueOf(date)); p.setBigDecimal(6,price); p.setBigDecimal(7,commission);
                p.setBigDecimal(8,other); p.setString(9,plan==null ? null : f.ruleId());
                p.setObject(10,plan,java.sql.Types.INTEGER); p.setString(11,memo); p.executeUpdate();
            }
        });
    }

    /** 定投只能关联本人真实有效的计划月；实际支出按成交日期入账。 */
    private static void validatePlan(Connection c, String user, String rule, int month) throws SQLException {
        String sql = """
                SELECT r.id FROM cash_fixed_rule r JOIN cash_fixed_version v ON r.user_id=v.user_id AND r.id=v.rule_id
                WHERE r.user_id=? AND r.id=? AND r.investment=1 AND v.start_month<=?
                  AND (v.end_month IS NULL OR v.end_month>=?) FOR UPDATE
                """;
        try (var p = c.prepareStatement(sql)) {
            p.setString(1,user); p.setString(2,rule); p.setInt(3,month); p.setInt(4,month);
            try (var r = p.executeQuery()) { if (!r.next()) throw new IllegalArgumentException("invalid plan"); }
        }
    }

    /** 复盘、到账分红和做 T 记录仅追加版本。清空已有关联代表解除，不删除原成交。 */
    public void saveNote(String user, String bookId, int revision, Note n) throws SQLException {
        id(n.id());
        var date = LocalDate.parse(n.date());
        var facts = text(n.facts(),2000,false);
        var judgment = text(n.judgment(),2000,false);
        var plan = text(n.plan(),2000,false);
        boolean numeric = n.kind()==Kind.DIVIDEND || n.kind()==Kind.VALUE;
        if (n.kind()==null || n.revision()<0 || numeric == n.amount().isEmpty()
                || (n.kind()!=Kind.T && !n.legs().isEmpty()) || (n.kind()==Kind.T && n.legs().isEmpty() && n.revision()==0)
                || (!numeric && facts.isEmpty() && judgment.isEmpty() && plan.isEmpty()))
            throw new IllegalArgumentException("invalid record");
        var value = numeric ? number(n.amount()) : null;
        if (numeric && facts.isBlank()) throw new IllegalArgumentException("source required");
        mutate(user,bookId,revision,"record",(c,a,b) -> {
            checkDate(a,date);
            if (numeric && cutoff(b)!=null && !date.isAfter(cutoff(b).atZone(ZONE).toLocalDate()))
                throw new IllegalArgumentException("outside opening scope");
            try (var p = c.prepareStatement("SELECT kind,revision FROM invest_record WHERE user_id=? AND book_id=? AND id=? ORDER BY revision DESC LIMIT 1")) {
                p.setString(1,user); p.setString(2,bookId); p.setString(3,n.id());
                try (var r = p.executeQuery()) {
                    if (r.next() ? !n.kind().name().equals(r.getString(1)) || n.revision()!=r.getInt(2) : n.revision()!=0)
                        throw new TradeConflictException();
                }
            }
            String sql = """
                    INSERT INTO invest_record(user_id,book_id,id,revision,kind,record_date,facts,judgment,action_plan,amount,saved_seconds)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """;
            try (var p = c.prepareStatement(sql)) {
                p.setString(1,user); p.setString(2,bookId); p.setString(3,n.id()); p.setInt(4,n.revision()+1);
                p.setString(5,n.kind().name()); p.setDate(6,java.sql.Date.valueOf(date));
                p.setString(7,facts); p.setString(8,judgment); p.setString(9,plan);
                p.setBigDecimal(10,value); p.setLong(11,clock.instant().getEpochSecond()); p.executeUpdate();
            }
            if (!n.legs().isEmpty()) {
                try (var p = c.prepareStatement("INSERT INTO invest_t_leg(user_id,book_id,record_id,revision,trade_id,quantity) VALUES(?,?,?,?,?,?)")) {
                    for (var leg : n.legs().entrySet()) {
                        id(leg.getKey());
                        p.setString(1,user); p.setString(2,bookId); p.setString(3,n.id()); p.setInt(4,n.revision()+1);
                        p.setString(5,leg.getKey()); p.setBigDecimal(6,number(leg.getValue())); p.addBatch();
                    }
                    p.executeBatch();
                }
            }
        });
    }

    /** 在同一可重复读事务内读取成交、有效复盘和持仓。 */
    public Detail detail(String user, String bookId) throws SQLException {
        id(user); id(bookId);
        try (var c = source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                var result = analyze(c,user,find(c,user,bookId,false));
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                rollback(c,e);
                throw e;
            }
        }
    }

    /** 只按真实成交重放一次收益。校验每笔跨组占用总量，成交修订也执行同样的检查。 */
    private Detail analyze(Connection c, String user, Book b) throws SQLException {
        var fills = new ArrayList<Fill>();
        var raw = new ArrayList<TradePairing.Fill>();
        var available = new HashMap<String,BigDecimal>();
        String sql = """
                SELECT t.trade_id,t.version,t.executed_seconds,t.time_order,t.side,t.quantity,t.net_settlement,
                       f.price,f.commission,f.other_fee,f.rule_id,f.plan_month,f.memo
                FROM ledger_trade t JOIN invest_fill f ON t.owner_id=f.user_id AND t.security_id=f.book_id
                    AND t.trade_id=f.trade_id AND t.version=f.trade_version
                WHERE t.owner_id=? AND t.account_id=? AND t.security_id=? AND t.currency='CNY'
                ORDER BY t.executed_seconds,t.executed_nanos,t.time_order
                """;
        try (var p = c.prepareStatement(sql)) {
            p.setString(1,user); p.setString(2,b.accountId()); p.setString(3,b.id());
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    var t = new Trade(r.getString(1),b.accountId(),b.id(),CNY,Instant.ofEpochSecond(r.getLong(3)),
                            r.getInt(4),Trade.Side.valueOf(r.getString(5)),r.getBigDecimal(6),r.getBigDecimal(7));
                    raw.add(new TradePairing.Fill(t,r.getBigDecimal(9).add(r.getBigDecimal(10))));
                    available.put(t.id(),t.quantity());
                    int m = r.getInt(12);
                    fills.add(new Fill(t.id(),r.getLong(2),local(t.executedAt()),r.getInt(4),t.side(),decimal(t.quantity()),
                            decimal(r.getBigDecimal(8)),decimal(r.getBigDecimal(9)),decimal(r.getBigDecimal(10)),decimal(t.netSettlement()),
                            r.getString(11),m==0 ? null : YearMonth.of(m/100,m%100).toString(),r.getString(13)));
                }
            }
        }
        Position pos = new TradeReplay().replay(b.accountId(),b.id(),CNY,opening(b),cutoff(b),
                raw.stream().map(TradePairing.Fill::trade).toList());
        var used = new HashMap<String,BigDecimal>();
        var records = new ArrayList<Analysis>();
        BigDecimal dividends = BigDecimal.ZERO, value = null;
        LocalDate latestTrade = raw.isEmpty() ? null : raw.get(raw.size()-1).trade().executedAt().atZone(ZONE).toLocalDate();
        var dates = new HashSet<String>();
        for (var n : notes(c,user,b.id())) {
            TradePairing.Result pairing = null;
            if (n.kind()==Kind.DIVIDEND) dividends = dividends.add(number(n.amount()));
            if (n.kind()==Kind.VALUE) {
                if (!dates.add(n.date())) throw new TradeConflictException();
                // 成交后的持仓不能沿用早于末笔成交的市值。
                if (value == null && (latestTrade==null || !LocalDate.parse(n.date()).isBefore(latestTrade))) value = number(n.amount());
            }
            if (n.kind()==Kind.T && !n.legs().isEmpty()) {
                var selected = new HashMap<String,BigDecimal>();
                for (var leg : n.legs().entrySet()) {
                    var qty = number(leg.getValue());
                    if (!available.containsKey(leg.getKey()) || qty.signum()==0 ||
                            used.merge(leg.getKey(),qty,BigDecimal::add).compareTo(available.get(leg.getKey()))>0)
                        throw new TradeConflictException();
                    selected.put(leg.getKey(),qty);
                }
                pairing = TradePairing.calculate(raw,selected);
            }
            records.add(new Analysis(n,pairing));
        }
        var usedText = new HashMap<String,String>();
        used.forEach((id,qty) -> usedText.put(id,decimal(qty)));
        boolean flat = pos.getQuantity().signum()==0;
        if (flat) value = BigDecimal.ZERO;
        var holding = value==null ? null : value.subtract(pos.getCost());
        return new Detail(b,fills,records,decimal(pos.getQuantity()),decimal(pos.getCost()),
                flat ? null : decimal(pos.getCost().divide(pos.getQuantity(),MathContext.DECIMAL128)),
                decimal(pos.getRealizedProfit()),decimal(dividends),decimal(value),decimal(holding),
                holding==null ? null : decimal(holding.add(pos.getRealizedProfit()).add(dividends)),usedText);
    }

    /** 只联结每个记录的最新版本，解除的旧关联不再占用数量。 */
    private List<Note> notes(Connection c, String user, String book) throws SQLException {
        var result = new LinkedHashMap<String,Note>();
        String sql = """
                SELECT r.id,r.revision,r.kind,r.record_date,r.facts,r.judgment,r.action_plan,r.amount,l.trade_id,l.quantity
                FROM invest_record r LEFT JOIN invest_t_leg l ON l.user_id=r.user_id AND l.book_id=r.book_id
                    AND l.record_id=r.id AND l.revision=r.revision
                WHERE r.user_id=? AND r.book_id=? AND NOT EXISTS (
                    SELECT 1 FROM invest_record n WHERE n.user_id=r.user_id AND n.book_id=r.book_id
                    AND n.id=r.id AND n.revision>r.revision)
                ORDER BY r.record_date DESC,r.saved_seconds DESC,r.id
                """;
        try (var p = c.prepareStatement(sql)) {
            p.setString(1,user); p.setString(2,book);
            try (var r = p.executeQuery()) {
                while (r.next()) {
                    String key = r.getString(1);
                    if (!result.containsKey(key)) result.put(key,new Note(key,r.getInt(2),Kind.valueOf(r.getString(3)),
                            r.getDate(4).toString(),r.getString(5),r.getString(6),r.getString(7),decimal(r.getBigDecimal(8)),new LinkedHashMap<>()));
                    if (r.getString(9)!=null) result.get(key).legs().put(r.getString(9),decimal(r.getBigDecimal(10)));
                }
            }
        }
        return List.copyOf(result.values());
    }

    /** 所有写入以账户和档案为串行边界，复核页面读取的版本，旧表单不允许覆盖。 */
    private void mutate(String user, String bookId, int revision, String operation, Mutation mutation) throws SQLException {
        id(user); id(bookId);
        transaction(operation,c -> {
            var account = lockAccount(c,user,find(c,user,bookId,false).accountId());
            var book = find(c,user,bookId,true);
            if (book.revision()!=revision) throw new TradeConflictException();
            mutation.run(c,account,book);
            analyze(c,user,book);
            try (var p = c.prepareStatement("UPDATE invest_book SET revision=revision+1 WHERE user_id=? AND id=? AND revision=?")) {
                p.setString(1,user); p.setString(2,bookId); p.setInt(3,revision);
                if (p.executeUpdate()!=1) throw new TradeConflictException();
            }
        });
    }

    /** 初次定位不建立旧快照，取锁后重新读取最新已提交版本。 */
    private void transaction(String operation, Work work) throws SQLException {
        try (var c = source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            c.setAutoCommit(false);
            try {
                work.run(c);
                c.commit();
                LOG.info("Investment committed operation={}",operation);
            } catch (SQLException | RuntimeException e) {
                rollback(c,e);
                if (e instanceof SQLException sql && ("23505".equals(sql.getSQLState()) || sql.getErrorCode()==1062))
                    throw new TradeConflictException();
                throw e;
            }
        }
    }

    private static void rollback(Connection c, Exception e) {
        try { c.rollback(); }
        catch (SQLException error) {
            e.addSuppressed(error);
            LOG.error("Investment rollback failed sqlState={}",error.getSQLState());
        }
    }

    /** 只允许本人证券账户。银行卡、现金等账户不能用作交易账户。 */
    private static Account lockAccount(Connection c, String user, String account) throws SQLException {
        try (var p = c.prepareStatement("SELECT name,start_month,end_month FROM balance_account WHERE user_id=? AND id=? AND kind='SECURITIES' AND currency='CNY' FOR UPDATE")) {
            p.setString(1,user); p.setString(2,account);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new TradeConflictException();
                return new Account(account,r.getString(1),r.getInt(2),(Integer)r.getObject(3));
            }
        }
    }

    private static final String BOOK_SQL = "SELECT id,account_id,market,code,name,opening_qty,opening_cost,cutoff_seconds,revision FROM invest_book WHERE user_id=?";
    private static Book find(Connection c, String user, String key, boolean lock) throws SQLException {
        try (var p = c.prepareStatement(BOOK_SQL + " AND id=?" + (lock ? " FOR UPDATE" : ""))) {
            p.setString(1,user); p.setString(2,key);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new TradeConflictException();
                return book(r);
            }
        }
    }

    private static Book book(java.sql.ResultSet r) throws SQLException {
        return new Book(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                decimal(r.getBigDecimal(6)),decimal(r.getBigDecimal(7)),
                r.getObject(8)==null ? "" : local(Instant.ofEpochSecond(r.getLong(8))),r.getInt(9));
    }

    /** 统一上海时间、秒级成交顺序，拒绝未来和超范围记录。 */
    private void checkDate(Account a, LocalDate date) {
        int key = month(YearMonth.from(date));
        if (date.isAfter(LocalDate.now(clock.withZone(ZONE))) || key<a.start() || (a.end()!=null && key>a.end()))
            throw new IllegalArgumentException("outside account period");
    }
    private Instant instant(String raw) {
        var time = LocalDateTime.parse(raw);
        var result = time.atZone(ZONE).toInstant();
        if (time.getNano()!=0 || result.isAfter(clock.instant())) throw new IllegalArgumentException("invalid time");
        return result;
    }
    private static String local(Instant value) { return value.atZone(ZONE).toLocalDateTime().toString(); }
    private Instant cutoff(Book b) { return b.cutoff().isEmpty() ? null : instant(b.cutoff()); }
    private static Position opening(Book b) { return new Position(number(b.quantity()),number(b.cost()),BigDecimal.ZERO); }
    private static int month(YearMonth m) {
        if (m.getYear()<1000 || m.getYear()>9999) throw new IllegalArgumentException("invalid month");
        return m.getYear()*100+m.getMonthValue();
    }
    private static void id(String value) {
        if (value==null || !UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException("invalid key");
    }
    private static String text(String value, int max, boolean required) {
        if (value==null || value.length()>max || (required && value.isBlank())) throw new IllegalArgumentException("invalid text");
        return value.strip();
    }
    private static BigDecimal number(String raw) {
        if (raw==null || !raw.matches("[0-9]{1,20}(\\.[0-9]{1,8})?")) throw new IllegalArgumentException("invalid decimal");
        return new BigDecimal(raw);
    }
    @FunctionalInterface private interface Work { void run(Connection c) throws SQLException; }
    @FunctionalInterface private interface Mutation { void run(Connection c, Account a, Book b) throws SQLException; }
}
