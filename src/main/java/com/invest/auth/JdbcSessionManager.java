package com.invest.auth;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * 不对外暴露的会话组件。issue 仅可接收服务端刚认证成功的用户 ID。
 * 会话认证、Cookie 安全属性、CSRF、防刷与接口鉴权仍需接入层实现。
 */
public final class JdbcSessionManager {
    private final DataSource source;
    private final Clock clock;
    private final SecureRandom random;
    private final long ttlSeconds;
    private final long rememberTtlSeconds;

    public JdbcSessionManager(DataSource source, Clock clock, SecureRandom random, long ttlSeconds) {
        this(source, clock, random, ttlSeconds, Math.max(ttlSeconds, 7L * 24 * 3600));
    }

    /** 记住登录有效期由服务端配置；不得由客户端指定具体秒数。 */
    public JdbcSessionManager(DataSource source, Clock clock, SecureRandom random, long ttlSeconds, long rememberTtlSeconds) {
        this.source = Objects.requireNonNull(source, "source");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.random = Objects.requireNonNull(random, "random");
        long maximum = 30L * 24 * 3600;
        if (ttlSeconds < 1 || ttlSeconds > maximum || rememberTtlSeconds < ttlSeconds || rememberTtlSeconds > maximum)
            throw new IllegalArgumentException("invalid session lifetime");
        this.ttlSeconds = ttlSeconds;
        this.rememberTtlSeconds = rememberTtlSeconds;
    }

    /** 调用方必须先完成认证；由数据库复核用户仍然启用。 */
    public IssuedSession issue(String authenticatedUserId) throws SQLException {
        return issue(authenticatedUserId, false);
    }

    /** 记住登录仍受服务端到期、注销及用户状态控制。 */
    public IssuedSession issue(String authenticatedUserId, boolean remember) throws SQLException {
        if (authenticatedUserId == null || authenticatedUserId.isBlank() || authenticatedUserId.length() > 36)
            throw new IllegalArgumentException("invalid authenticated user");
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String digest = hash(raw);
        java.util.Arrays.fill(raw, (byte) 0);
        long now = clock.instant().getEpochSecond();
        long expires = Math.addExact(now, remember ? rememberTtlSeconds : ttlSeconds);
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT status FROM auth_user WHERE id=? FOR UPDATE")) {
                    ps.setString(1, authenticatedUserId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next() || !"ACTIVE".equals(rs.getString(1))) throw new AuthRejectedException();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_session (token_digest,user_id,created_seconds,expires_seconds,revoked_seconds) VALUES (?,?,?,?,NULL)")) {
                    ps.setString(1, digest); ps.setString(2, authenticatedUserId); ps.setLong(3, now); ps.setLong(4, expires);
                    ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException ex) {
                try { c.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                throw ex;
            }
        }
        return new IssuedSession(token, Instant.ofEpochSecond(expires), remember);
    }

    /** 只返回当前有效、未撤销且属于启用用户的会话。 */
    public Optional<String> authenticate(String token) throws SQLException {
        String digest = tokenDigest(token);
        if (digest == null) return Optional.empty();
        String sql = "SELECT s.user_id FROM auth_session s JOIN auth_user u ON u.id=s.user_id "
                + "WHERE s.token_digest=? AND s.revoked_seconds IS NULL AND s.expires_seconds>? AND u.status='ACTIVE'";
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, digest); ps.setLong(2, clock.instant().getEpochSecond());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty(); }
        }
    }

    /** 注销当前令牌，重复注销无副作用。 */
    public void revoke(String token) throws SQLException {
        String digest = tokenDigest(token);
        if (digest == null) return;
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE auth_session SET revoked_seconds=? WHERE token_digest=? AND revoked_seconds IS NULL")) {
            ps.setLong(1, clock.instant().getEpochSecond()); ps.setString(2, digest); ps.executeUpdate();
        }
    }

    /** 撤销指定用户的全部会话；userId 必须来自已认证的服务端上下文。 */
    public void revokeAll(String authenticatedUserId) throws SQLException {
        if (authenticatedUserId == null || authenticatedUserId.isBlank() || authenticatedUserId.length() > 36)
            throw new IllegalArgumentException("invalid authenticated user");
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try {
                // 与签发共用用户行锁，明确两者的执行先后顺序。
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM auth_user WHERE id=? FOR UPDATE")) {
                    ps.setString(1, authenticatedUserId);
                    try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) throw new AuthRejectedException(); }
                }
                try (PreparedStatement ps = c.prepareStatement("UPDATE auth_session SET revoked_seconds=? WHERE user_id=? AND revoked_seconds IS NULL")) {
                    ps.setLong(1, clock.instant().getEpochSecond()); ps.setString(2, authenticatedUserId); ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException | RuntimeException ex) {
                try { c.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                throw ex;
            }
        }
    }

    private static String tokenDigest(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        try {
            byte[] raw = Base64.getUrlDecoder().decode(token);
            if (raw.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(token)) return null;
            String result = hash(raw);
            java.util.Arrays.fill(raw, (byte) 0);
            return result;
        } catch (IllegalArgumentException e) { return null; }
    }

    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
}
