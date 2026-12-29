package com.invest.auth;

import com.invest.auth.sms.AliyunDypnsSmsGateway;
import com.invest.auth.sms.SmsProviderException;
import com.invest.auth.sms.SmsPurpose;
import com.invest.auth.sms.SmsVerificationGateway;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dypns 本地请求状态编排。远程调用不持有数据库锁；无 HTTP/会话入口。
 * 认证、IP 限流、异常映射、请求清理和生产配置均需在接入前补齐。
 */
public final class JdbcDypnsAuthentication {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcDypnsAuthentication.class);
    private final DataSource source;
    private final IdentityDigests digests;
    private final JdbcAuthentication users;
    private final SmsVerificationGateway gateway;
    private final Clock clock;
    private final long intervalSeconds;
    private final long validitySeconds;
    private final int maxAttempts;

    public enum SendStatus { SENT, UNKNOWN, REJECTED }
    public record SendResult(String requestId, SendStatus status) { }

    public JdbcDypnsAuthentication(DataSource source, IdentityDigests digests, JdbcAuthentication users,
                                   SmsVerificationGateway gateway, Clock clock, long intervalSeconds,
                                   long validitySeconds, int maxAttempts) {
        this.source = Objects.requireNonNull(source); this.digests = Objects.requireNonNull(digests);
        this.users = Objects.requireNonNull(users); this.gateway = Objects.requireNonNull(gateway);
        this.clock = Objects.requireNonNull(clock);
        if (intervalSeconds < 1 || intervalSeconds > 3600 || validitySeconds < 1 || validitySeconds > 3600
                || maxAttempts < 1 || maxAttempts > 10) throw new IllegalArgumentException("invalid SMS policy");
        this.intervalSeconds = intervalSeconds; this.validitySeconds = validitySeconds; this.maxAttempts = maxAttempts;
    }

    /** 先登记并执行手机号频控，后发送；超时视为状态未知且不自动重试。 */
    public SendResult send(String phone, SmsPurpose purpose) throws SQLException {
        Objects.requireNonNull(purpose, "purpose");
        String digest = digests.phone(phone);
        String id = AliyunDypnsSmsGateway.newRequestId(purpose);
        long now = clock.instant().getEpochSecond();
        transaction(c -> {
            lockOrCreateGuard(c, digest, now);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_sms_request (request_id,phone_digest,purpose,state,attempts_remaining,expires_seconds,created_seconds) VALUES (?,?,?,?,?,?,?)")) {
                ps.setString(1, id); ps.setString(2, digest); ps.setString(3, purpose.name()); ps.setString(4, "SENDING");
                ps.setInt(5, maxAttempts); ps.setLong(6, Math.addExact(now, validitySeconds)); ps.setLong(7, now); ps.executeUpdate();
            }
            return null;
        });
        SendStatus result;
        try {
            String returnedId = gateway.send(phone, purpose, id);
            result = id.equals(returnedId) ? SendStatus.SENT : SendStatus.UNKNOWN;
        } catch (SmsProviderException e) {
            result = e.getKind() == SmsProviderException.Kind.REJECTED || e.getKind() == SmsProviderException.Kind.DISABLED
                    ? SendStatus.REJECTED : SendStatus.UNKNOWN;
            LOG.warn("SMS provider request failed: outcome={}", result);
        } catch (RuntimeException e) {
            result = SendStatus.UNKNOWN;
            LOG.warn("SMS provider request failed: outcome=UNKNOWN");
        }
        final SendStatus status = result;
        transaction(c -> { setState(c, id, "SENDING", status.name()); return null; });
        return new SendResult(id, status);
    }

    /** 注册前先验证用户名和密码；通过后账号创建和验证码最终消费同事务。 */
    public String register(String username, String phone, String password, String requestId, String code) throws SQLException {
        String usernameKey = JdbcAuthentication.usernameKey(username);
        String encodedPassword = users.encodePassword(password);
        return verifyAndConsume(phone, requestId, code, SmsPurpose.REGISTER,
                (c, digest) -> users.createVerifiedUser(c, usernameKey, digest, encodedPassword));
    }

    /** 短信登录仅匹配已注册用户，不创建账号，也不签发会话。 */
    public String login(String phone, String requestId, String code) throws SQLException {
        return verifyAndConsume(phone, requestId, code, SmsPurpose.LOGIN, users::findActiveUser);
    }

    private String verifyAndConsume(String phone, String requestId, String code, SmsPurpose purpose,
                                    VerifiedAction action) throws SQLException {
        String digest = digests.phone(phone);
        if (requestId == null || code == null || !code.matches("[0-9]{6}")) throw new AuthRejectedException();
        boolean claimed = transaction(c -> claim(c, requestId, digest, purpose));
        if (!claimed) throw new AuthRejectedException();
        final boolean passed;
        try { passed = gateway.verify(phone, code, purpose, requestId); }
        catch (RuntimeException ex) {
            transaction(c -> { setState(c, requestId, "VERIFYING", "VERIFY_UNKNOWN"); return null; });
            LOG.warn("SMS verification outcome unavailable");
            throw new AuthRejectedException();
        }
        if (!passed) {
            transaction(c -> { resetAfterFailure(c, requestId); return null; });
            throw new AuthRejectedException();
        }
        // 验证通过后注册/登录和消费均位于同一事务，失败不误认为已完成。
        String userId = transaction(c -> {
            if (!lockVerifying(c, requestId, digest, purpose)) throw new AuthRejectedException();
            String id = action.run(c, digest);
            setState(c, requestId, "VERIFYING", "CONSUMED");
            return id;
        });
        if (userId == null) throw new AuthRejectedException();
        return userId;
    }

    private void lockOrCreateGuard(Connection c, String digest, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT next_send_seconds FROM auth_sms_guard WHERE phone_digest=? FOR UPDATE")) {
            ps.setString(1, digest);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    if (now < rs.getLong(1)) throw new SmsRateLimitException();
                    try (PreparedStatement u = c.prepareStatement("UPDATE auth_sms_guard SET next_send_seconds=? WHERE phone_digest=?")) {
                        u.setLong(1, Math.addExact(now, intervalSeconds)); u.setString(2, digest); u.executeUpdate();
                    }
                } else {
                    // 首次并发创建冲突时由数据库唯一约束拒绝，调用方不可自动重发短信。
                    try (PreparedStatement i = c.prepareStatement("INSERT INTO auth_sms_guard (phone_digest,next_send_seconds) VALUES (?,?)")) {
                        i.setString(1, digest); i.setLong(2, Math.addExact(now, intervalSeconds)); i.executeUpdate();
                    }
                }
            }
        }
    }

    private boolean claim(Connection c, String id, String digest, SmsPurpose purpose) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT phone_digest,purpose,state,attempts_remaining,expires_seconds FROM auth_sms_request WHERE request_id=? FOR UPDATE")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !digests.matches(rs.getString(1), digest) || !purpose.name().equals(rs.getString(2))
                        || !("SENT".equals(rs.getString(3)) || "UNKNOWN".equals(rs.getString(3)))
                        || rs.getInt(4) <= 0 || clock.instant().getEpochSecond() >= rs.getLong(5)) return false;
                try (PreparedStatement u = c.prepareStatement("UPDATE auth_sms_request SET state='VERIFYING',attempts_remaining=attempts_remaining-1 WHERE request_id=?")) {
                    u.setString(1, id); u.executeUpdate();
                }
                return true;
            }
        }
    }

    private boolean lockVerifying(Connection c, String id, String digest, SmsPurpose purpose) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT phone_digest,purpose,state,expires_seconds FROM auth_sms_request WHERE request_id=? FOR UPDATE")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && digests.matches(rs.getString(1), digest) && purpose.name().equals(rs.getString(2))
                        && "VERIFYING".equals(rs.getString(3)) && clock.instant().getEpochSecond() < rs.getLong(4);
            }
        }
    }

    private void resetAfterFailure(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auth_sms_request SET state=CASE WHEN attempts_remaining>0 THEN 'SENT' ELSE 'FAILED' END WHERE request_id=? AND state='VERIFYING'")) {
            ps.setString(1, id); if (ps.executeUpdate() != 1) throw new IllegalStateException("SMS state conflict");
        }
    }

    private void setState(Connection c, String id, String expected, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auth_sms_request SET state=? WHERE request_id=? AND state=?")) {
            ps.setString(1, value); ps.setString(2, id); ps.setString(3, expected);
            if (ps.executeUpdate() != 1) throw new IllegalStateException("SMS state conflict");
        }
    }

    private <T> T transaction(SqlWork<T> work) throws SQLException {
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            try { T result = work.run(c); c.commit(); return result; }
            catch (SQLException | RuntimeException e) {
                try { c.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
                throw e;
            }
        }
    }
    @FunctionalInterface private interface SqlWork<T> { T run(Connection c) throws SQLException; }
    @FunctionalInterface private interface VerifiedAction { String run(Connection c, String digest) throws SQLException; }
}
