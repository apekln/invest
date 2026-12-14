package com.invest.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.invest.ledger.Position;
import com.invest.ledger.Trade;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.Currency;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcTradeLedgerTest {
    private final Currency cny = Currency.getInstance("CNY");
    private final LedgerScope alice = new LedgerScope("alice", "account", "stock", cny);
    private final LedgerScope bob = new LedgerScope("bob", "account", "stock", cny);
    private JdbcDataSource dataSource;
    private JdbcTradeLedger ledger;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE ledger_scope (owner_id VARCHAR(64),account_id VARCHAR(64),security_id VARCHAR(64),currency CHAR(3),PRIMARY KEY(owner_id,account_id,security_id,currency))");
            s.execute("CREATE TABLE ledger_trade (owner_id VARCHAR(64),account_id VARCHAR(64),security_id VARCHAR(64),currency CHAR(3),trade_id VARCHAR(64),executed_seconds BIGINT,executed_nanos INT,time_order BIGINT,side VARCHAR(4),quantity DECIMAL(28,8),net_settlement DECIMAL(28,8),version BIGINT NOT NULL DEFAULT 0,PRIMARY KEY(owner_id,account_id,security_id,currency,trade_id),UNIQUE(owner_id,account_id,security_id,currency,executed_seconds,executed_nanos,time_order),FOREIGN KEY(owner_id,account_id,security_id,currency) REFERENCES ledger_scope(owner_id,account_id,security_id,currency))");
            s.execute("CREATE TABLE ledger_trade_audit (audit_id CHAR(36) PRIMARY KEY,owner_id VARCHAR(64),account_id VARCHAR(64),security_id VARCHAR(64),currency CHAR(3),trade_id VARCHAR(64),action VARCHAR(8),recorded_seconds BIGINT,recorded_nanos INT,old_seconds BIGINT,old_nanos INT,old_order BIGINT,old_side VARCHAR(4),old_quantity DECIMAL(28,8),old_net_settlement DECIMAL(28,8),new_seconds BIGINT,new_nanos INT,new_order BIGINT,new_side VARCHAR(4),new_quantity DECIMAL(28,8),new_net_settlement DECIMAL(28,8),actor_id VARCHAR(64),change_reason VARCHAR(500),old_version BIGINT,new_version BIGINT)");
            s.execute("INSERT INTO ledger_scope VALUES ('alice','account','stock','CNY'),('bob','account','stock','CNY')");
        }
        ledger = new JdbcTradeLedger(dataSource);
    }

    private Trade trade(String id, String date, Trade.Side side, String qty, String amount) {
        return new Trade(id, "account", "stock", cny, Instant.parse(date), 0, side,
                new BigDecimal(qty), new BigDecimal(amount));
    }

    private Position insert(LedgerScope scope, Trade trade) throws java.sql.SQLException {
        return ledger.insert(scope, trade, new AuditContext("actor", null));
    }

    private Position replace(LedgerScope scope, Trade trade) throws java.sql.SQLException {
        StoredTrade old = ledger.find(scope, trade.id());
        return ledger.replace(scope, trade, old == null ? 0 : old.version(), new AuditContext("actor", "对账修正"));
    }

    @Test
    void insertAndReplaceRecomputeInTransaction() throws Exception {
        insert(alice, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1005"));
        replace(alice, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1005"));
        Position sold = insert(alice, trade("sell", "2026-12-02T02:00:00Z", Trade.Side.SELL, "50", "597"));
        assertEquals(0, new BigDecimal("94.5").compareTo(sold.getRealizedProfit()));
        Position revised = replace(alice, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1105"));
        assertEquals(0, new BigDecimal("44.5").compareTo(revised.getRealizedProfit()));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT old_net_settlement,new_net_settlement FROM ledger_trade_audit WHERE action='UPDATE' AND trade_id='buy' AND old_net_settlement<>new_net_settlement")) {
            org.junit.jupiter.api.Assertions.assertTrue(rs.next());
            assertEquals(0, new BigDecimal("1005").compareTo(rs.getBigDecimal(1)));
            assertEquals(0, new BigDecimal("1105").compareTo(rs.getBigDecimal(2)));
        }
    }

    @Test
    void invalidHistoricalCorrectionRollsBackAndOtherUserRemainsIsolated() throws Exception {
        insert(alice, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1005"));
        insert(alice, trade("sell", "2026-12-02T02:00:00Z", Trade.Side.SELL, "50", "597"));
        insert(bob, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "1", "9"));
        assertThrows(IllegalArgumentException.class, () -> replace(alice, trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "10", "100")));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT owner_id,quantity FROM ledger_trade WHERE trade_id='buy' ORDER BY owner_id")) {
            rs.next(); assertEquals("alice", rs.getString(1)); assertEquals(0, new BigDecimal("100").compareTo(rs.getBigDecimal(2)));
            rs.next(); assertEquals("bob", rs.getString(1)); assertEquals(0, BigDecimal.ONE.compareTo(rs.getBigDecimal(2)));
        }
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM ledger_trade_audit WHERE owner_id='alice'")) {
            rs.next(); assertEquals(2, rs.getInt(1));
        }
        assertThrows(IllegalArgumentException.class, () -> replace(new LedgerScope("mallory", "account", "stock", cny), trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "1", "1")));
    }

    @Test
    void staleVersionRejectsUpdateWithoutChangingAudit() throws Exception {
        Trade initial = trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1005");
        insert(alice, initial);
        assertEquals(0, ledger.find(alice, "buy").version());
        Trade revised = trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "100", "1105");
        ledger.replace(alice, revised, 0, new AuditContext("actor", "对账修正"));
        assertThrows(TradeConflictException.class, () -> ledger.replace(alice, initial, 0, new AuditContext("actor", "旧数据")));
        assertEquals(1, ledger.find(alice, "buy").version());
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT actor_id,change_reason,old_version,new_version FROM ledger_trade_audit WHERE action='UPDATE'")) {
            org.junit.jupiter.api.Assertions.assertTrue(rs.next());
            assertEquals("actor", rs.getString(1)); assertEquals("对账修正", rs.getString(2));
            assertEquals(0, rs.getLong(3)); assertEquals(1, rs.getLong(4));
            org.junit.jupiter.api.Assertions.assertFalse(rs.next());
        }
    }

    @Test
    void auditFailureRollsBackTradeInsert() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE ledger_trade_audit");
        }
        assertThrows(java.sql.SQLException.class, () -> insert(alice,
                trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "1", "10")));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM ledger_trade")) {
            rs.next(); assertEquals(0, rs.getInt(1));
        }
    }

    @Test
    void refusesExcessPrecisionWithoutWriting() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> insert(alice,
                trade("buy", "2026-12-01T02:00:00Z", Trade.Side.BUY, "1.000000001", "1")));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM ledger_trade")) {
            rs.next(); assertEquals(0, rs.getInt(1));
        }
    }
}
