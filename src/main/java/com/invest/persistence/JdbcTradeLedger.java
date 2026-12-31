package com.invest.persistence;

import com.invest.ledger.Position;
import com.invest.ledger.Trade;
import com.invest.ledger.TradeReplay;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * JDBC 交易存储，供授权后的服务在同一事务内调用。调用者必须传入经过服务端认证授权的 scope。
 * 写入锁定范围行，重放通过后才提交；调用方不得在外部事务中复用此连接。
 */
public final class JdbcTradeLedger {
    private final DataSource dataSource;
    private final TradeReplay replay = new TradeReplay();

    public JdbcTradeLedger(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** 写入一笔新成交；当前仅支持从空持仓开始的完整流水。 */
    public Position insert(LedgerScope scope, Trade trade, AuditContext audit) throws SQLException {
        return write(scope, trade, audit, null);
    }

    /** 修改同一笔成交，先重新计算完整流水；范围和成交 ID 不可在此操作中变更。 */
    public Position replace(LedgerScope scope, Trade trade, long expectedVersion, AuditContext audit) throws SQLException {
        if (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE) {
            throw new IllegalArgumentException("invalid expected version");
        }
        if (audit == null || audit.reason() == null || audit.reason().isBlank()) {
            throw new IllegalArgumentException("a change reason is required");
        }
        return write(scope, trade, audit, expectedVersion);
    }

    private Position write(LedgerScope scope, Trade trade, AuditContext audit, Long expectedVersion) throws SQLException {
        validate(scope, trade);
        Objects.requireNonNull(audit, "audit");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Position result = writeOnConnection(connection, scope, trade, audit, expectedVersion, Position.empty(), null);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        }
    }

    /** 由已校验所有权的投资服务管理事务，确保成交、扩展费用和配对校验一起提交或回滚。 */
    Position writeOnConnection(Connection connection, LedgerScope scope, Trade trade, AuditContext audit,
                               Long expectedVersion, Position opening, Instant cutoff) throws SQLException {
        validate(scope, trade);
        boolean replace = expectedVersion != null;
        if (replace && (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE ||
                audit.reason() == null || audit.reason().isBlank())) throw new IllegalArgumentException("invalid revision");
        lockScope(connection, scope);
        StoredTrade before = replace ? readTrade(connection, scope, trade.id()) : null;
        if (replace && before == null) {
            throw new IllegalArgumentException("trade does not exist");
        }
        if (replace && before.version() != expectedVersion) {
            throw new TradeConflictException();
        }
        int updated = replace ? update(connection, scope, trade, expectedVersion) : insertTrade(connection, scope, trade);
        if (updated != 1) {
            throw new TradeConflictException();
        }
        Position result = replay.replay(scope.accountId(), scope.securityId(), scope.currency(),
                opening, cutoff, readTrades(connection, scope));
        writeAudit(connection, scope, before, trade, audit);
        return result;
    }

    /** 读取版本供调用者编辑前使用；范围需由服务端认证授权后提供。 */
    public StoredTrade find(LedgerScope scope, String tradeId) throws SQLException {
        Objects.requireNonNull(scope, "scope");
        if (tradeId == null || tradeId.isBlank() || tradeId.length() > 64) {
            throw new IllegalArgumentException("tradeId is invalid");
        }
        try (Connection connection = dataSource.getConnection()) {
            return readTrade(connection, scope, tradeId);
        }
    }

    private static void validate(LedgerScope scope, Trade trade) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(trade, "trade");
        if (!scope.accountId().equals(trade.accountId()) || !scope.securityId().equals(trade.securityId())
                || !scope.currency().equals(trade.currency()) || trade.id().length() > 64) {
            throw new IllegalArgumentException("trade does not match scope");
        }
        // MySQL DECIMAL(28,8)：拒绝数据库静默截断或四舍五入。
        checkDecimal(trade.quantity());
        checkDecimal(trade.netSettlement());
    }

    private static void checkDecimal(BigDecimal value) {
        try {
            BigDecimal normalized = value.setScale(8, RoundingMode.UNNECESSARY);
            if (normalized.precision() > 28) {
                throw new IllegalArgumentException("decimal exceeds storage precision");
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("decimal exceeds storage scale", e);
        }
    }

    private static int bindScope(PreparedStatement statement, LedgerScope scope, int index) throws SQLException {
        statement.setString(index++, scope.ownerId());
        statement.setString(index++, scope.accountId());
        statement.setString(index++, scope.securityId());
        statement.setString(index++, scope.currency().getCurrencyCode());
        return index;
    }

    private static void lockScope(Connection connection, LedgerScope scope) throws SQLException {
        String sql = "SELECT owner_id FROM ledger_scope WHERE owner_id=? AND account_id=? AND security_id=? AND currency=? FOR UPDATE";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindScope(statement, scope, 1);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalArgumentException("ledger scope unavailable");
                }
            }
        }
    }

    private static StoredTrade readTrade(Connection connection, LedgerScope scope, String tradeId) throws SQLException {
        String sql = "SELECT executed_seconds,executed_nanos,time_order,side,quantity,net_settlement,version FROM ledger_trade WHERE owner_id=? AND account_id=? AND security_id=? AND currency=? AND trade_id=?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = bindScope(statement, scope, 1);
            statement.setString(i, tradeId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) return null;
                return new StoredTrade(new Trade(tradeId, scope.accountId(), scope.securityId(), scope.currency(),
                        Instant.ofEpochSecond(rs.getLong(1), rs.getInt(2)), rs.getLong(3),
                        Trade.Side.valueOf(rs.getString(4)), rs.getBigDecimal(5), rs.getBigDecimal(6)), rs.getLong(7));
            }
        }
    }

    /** 和成交写入、重放共用事务；不会把交易内容写入应用日志。 */
    private static void writeAudit(Connection connection, LedgerScope scope, StoredTrade before, Trade after, AuditContext audit) throws SQLException {
        String sql = "INSERT INTO ledger_trade_audit (audit_id,owner_id,account_id,security_id,currency,trade_id,action,recorded_seconds,recorded_nanos,old_seconds,old_nanos,old_order,old_side,old_quantity,old_net_settlement,new_seconds,new_nanos,new_order,new_side,new_quantity,new_net_settlement,actor_id,change_reason,old_version,new_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = 1;
            statement.setString(i++, UUID.randomUUID().toString());
            i = bindScope(statement, scope, i);
            statement.setString(i++, after.id());
            statement.setString(i++, before == null ? "INSERT" : "UPDATE");
            Instant recordedAt = Instant.now();
            statement.setLong(i++, recordedAt.getEpochSecond());
            statement.setInt(i++, recordedAt.getNano());
            if (before == null) {
                statement.setNull(i++, Types.BIGINT);
                statement.setNull(i++, Types.INTEGER);
                statement.setNull(i++, Types.BIGINT);
                statement.setNull(i++, Types.VARCHAR);
                statement.setNull(i++, Types.DECIMAL);
                statement.setNull(i++, Types.DECIMAL);
            } else {
                i = bindValues(statement, before.trade(), i);
            }
            i = bindValues(statement, after, i);
            statement.setString(i++, audit.actorId());
            statement.setString(i++, audit.reason());
            if (before == null) statement.setNull(i++, Types.BIGINT);
            else statement.setLong(i++, before.version());
            statement.setLong(i, before == null ? 0 : before.version() + 1);
            statement.executeUpdate();
        }
    }

    private static int insertTrade(Connection connection, LedgerScope scope, Trade trade) throws SQLException {
        String sql = "INSERT INTO ledger_trade (owner_id,account_id,security_id,currency,trade_id,executed_seconds,executed_nanos,time_order,side,quantity,net_settlement) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = bindScope(statement, scope, 1);
            statement.setString(i++, trade.id());
            bindValues(statement, trade, i);
            return statement.executeUpdate();
        }
    }

    private static int update(Connection connection, LedgerScope scope, Trade trade, long expectedVersion) throws SQLException {
        String sql = "UPDATE ledger_trade SET executed_seconds=?,executed_nanos=?,time_order=?,side=?,quantity=?,net_settlement=?,version=version+1 WHERE owner_id=? AND account_id=? AND security_id=? AND currency=? AND trade_id=? AND version=?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int i = bindValues(statement, trade, 1);
            i = bindScope(statement, scope, i);
            statement.setString(i++, trade.id());
            statement.setLong(i, expectedVersion);
            return statement.executeUpdate();
        }
    }

    private static int bindValues(PreparedStatement statement, Trade trade, int i) throws SQLException {
        statement.setLong(i++, trade.executedAt().getEpochSecond());
        statement.setInt(i++, trade.executedAt().getNano());
        statement.setLong(i++, trade.orderAtSameTime());
        statement.setString(i++, trade.side().name());
        statement.setBigDecimal(i++, trade.quantity());
        statement.setBigDecimal(i++, trade.netSettlement());
        return i;
    }

    private static List<Trade> readTrades(Connection connection, LedgerScope scope) throws SQLException {
        String sql = "SELECT trade_id,executed_seconds,executed_nanos,time_order,side,quantity,net_settlement FROM ledger_trade WHERE owner_id=? AND account_id=? AND security_id=? AND currency=? ORDER BY executed_seconds,executed_nanos,time_order";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindScope(statement, scope, 1);
            try (ResultSet rs = statement.executeQuery()) {
                List<Trade> trades = new ArrayList<>();
                while (rs.next()) {
                    trades.add(new Trade(rs.getString(1), scope.accountId(), scope.securityId(), scope.currency(),
                            Instant.ofEpochSecond(rs.getLong(2), rs.getInt(3)), rs.getLong(4),
                            Trade.Side.valueOf(rs.getString(5)), rs.getBigDecimal(6), rs.getBigDecimal(7)));
                }
                return trades;
            }
        }
    }

}
