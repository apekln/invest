package com.invest.assistant;

import com.invest.finance.JdbcExpenseComparison;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Objects;
import javax.sql.DataSource;

/** 财务助手只读工具，缺省拒绝；身份必须由受信任的认证入口提供。 */
public final class JdbcFinanceAssistant {
    private final DataSource source;
    private final JdbcExpenseComparison comparison;
    public JdbcFinanceAssistant(DataSource source, JdbcExpenseComparison comparison) {
        this.source = Objects.requireNonNull(source); this.comparison = Objects.requireNonNull(comparison);
    }
    public record Permission(boolean assistantEnabled, boolean toolEnabled, boolean scopeEnabled) {
        public boolean allowed() { return assistantEnabled && toolEnabled && scopeEnabled; }
    }
    public static final class DeniedException extends RuntimeException { }

    public Permission permission(String user) throws SQLException {
        try (Connection c=source.getConnection()) { return read(c,user,false); }
    }
    /** 当前用户自己设置；不存在的权限默认关闭，所有写入串行化。 */
    public void setPermission(String user, Permission permission) throws SQLException {
        Objects.requireNonNull(permission);
        try (Connection c=source.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement p=c.prepareStatement("SELECT id FROM auth_user WHERE id=? AND status='ACTIVE' FOR UPDATE")) {
                    p.setString(1,user); try (ResultSet r=p.executeQuery()) { if (!r.next()) throw new DeniedException(); }
                }
                int changed;
                try (PreparedStatement p=c.prepareStatement("UPDATE assistant_finance_permission SET assistant_enabled=?,tool_enabled=?,scope_enabled=? WHERE user_id=?")) {
                    p.setInt(1,permission.assistantEnabled()?1:0); p.setInt(2,permission.toolEnabled()?1:0); p.setInt(3,permission.scopeEnabled()?1:0); p.setString(4,user); changed=p.executeUpdate();
                }
                // MySQL 可能在值未变化时返回 0，先确认记录是否存在。
                if (changed==0 && !exists(c,user)) try (PreparedStatement p=c.prepareStatement("INSERT INTO assistant_finance_permission (user_id,assistant_enabled,tool_enabled,scope_enabled) VALUES (?,?,?,?)")) {
                    p.setString(1,user); p.setInt(2,permission.assistantEnabled()?1:0); p.setInt(3,permission.toolEnabled()?1:0); p.setInt(4,permission.scopeEnabled()?1:0); p.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException e) { try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); } throw e; }
        }
    }
    public JdbcExpenseComparison.Comparison compare(String user, LocalDate date, String category) throws SQLException {
        try (Connection c=source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            try {
                // 锁住权限行直至完成读取；停用与执行按数据库锁的先后次序生效。
                if (!read(c,user,true).allowed()) throw new DeniedException();
                var result=comparison.compareOnConnection(c,user,date,category);
                c.commit(); return result;
            } catch (SQLException | RuntimeException e) { try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); } throw e; }
        }
    }
    private static boolean exists(Connection c,String user) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("SELECT user_id FROM assistant_finance_permission WHERE user_id=?")) {
            p.setString(1,user); try(ResultSet r=p.executeQuery()){return r.next();}
        }
    }
    private static Permission read(Connection c,String user,boolean lock) throws SQLException {
        try (PreparedStatement p=c.prepareStatement("SELECT assistant_enabled,tool_enabled,scope_enabled FROM assistant_finance_permission WHERE user_id=?"+(lock?" FOR UPDATE":""))) {
            p.setString(1,user); try(ResultSet r=p.executeQuery()){return r.next()?new Permission(r.getInt(1)==1,r.getInt(2)==1,r.getInt(3)==1):new Permission(false,false,false);}
        }
    }
}
