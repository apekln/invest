package com.invest.auth;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * 密码登录固定窗口频控，按用户名和客户端 IP 计数所有尝试。
 * 地址必须来自受信任入口，不得直接使用未经验证的 X-Forwarded-For。
 */
public final class JdbcLoginThrottle {
    private final DataSource source;
    private final IdentityDigests digests;
    private final Clock clock;
    private final long windowSeconds;
    private final int accountLimit;
    private final int ipLimit;

    public JdbcLoginThrottle(DataSource source, IdentityDigests digests, Clock clock,
                             long windowSeconds, int accountLimit, int ipLimit) {
        this.source = Objects.requireNonNull(source); this.digests = Objects.requireNonNull(digests);
        this.clock = Objects.requireNonNull(clock);
        if (windowSeconds < 1 || windowSeconds > 86400 || accountLimit < 1 || ipLimit < 1)
            throw new IllegalArgumentException("invalid throttle policy");
        this.windowSeconds = windowSeconds; this.accountLimit = accountLimit; this.ipLimit = ipLimit;
    }

    /** 在校验密码前占用配额；成功和失败都计数，避免并发穿透或成功后重置被滥用。 */
    public void reserve(String username, String trustedClientIp) throws SQLException {
        String account = normalizeUsername(username);
        String ip = normalizeIp(trustedClientIp);
        long now = clock.instant().getEpochSecond();
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                // 固定顺序锁定，以降低不同维度并发写入死锁风险。
                take(c, "ACCOUNT", digests.throttleSubject("ACCOUNT", account), accountLimit, now);
                take(c, "IP", digests.throttleSubject("IP", ip), ipLimit, now);
                c.commit();
            } catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }

    private void take(Connection c, String dimension, String digest, int limit, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT window_start_seconds,attempt_count FROM auth_login_throttle WHERE dimension=? AND subject_digest=? FOR UPDATE")) {
            ps.setString(1, dimension); ps.setString(2, digest);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    // 首次并发插入时唯一键冲突会拒绝该请求，不在认证前悄然放行。
                    try (PreparedStatement insert = c.prepareStatement("INSERT INTO auth_login_throttle (dimension,subject_digest,window_start_seconds,attempt_count) VALUES (?,?,?,?)")) {
                        insert.setString(1, dimension); insert.setString(2, digest); insert.setLong(3, now); insert.setInt(4, 1); insert.executeUpdate();
                    }
                    return;
                }
                long start = rs.getLong(1); int count = rs.getInt(2);
                // 服务器时间回拨时保守限制，避免绕过频控。
                if (now < start) throw new AuthRejectedException();
                boolean expired = now - start >= windowSeconds;
                if (!expired && count >= limit) throw new AuthRejectedException();
                try (PreparedStatement update = c.prepareStatement("UPDATE auth_login_throttle SET window_start_seconds=?,attempt_count=? WHERE dimension=? AND subject_digest=?")) {
                    update.setLong(1, expired ? now : start); update.setInt(2, expired ? 1 : count + 1);
                    update.setString(3, dimension); update.setString(4, digest); update.executeUpdate();
                }
            }
        }
    }

    private static String normalizeUsername(String username) {
        try { return JdbcAuthentication.usernameKey(username); }
        catch (IllegalArgumentException e) { return "<invalid>"; }
    }

    private static String normalizeIp(String value) {
        if (value == null || value.length() > 64 || (!value.contains(".") && !value.contains(":"))
                || !value.matches("[0-9A-Fa-f:.]+") || (!value.contains(":") && !value.matches("[0-9.]+")))
            throw new IllegalArgumentException("invalid client address");
        try { return HexFormat.of().formatHex(InetAddress.getByName(value).getAddress()); }
        catch (UnknownHostException e) { throw new IllegalArgumentException("invalid client address"); }
    }
}
