package com.invest.auth;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 认证核心，无 HTTP 入口、不负责验证码发送、频控和会话签发。 */
public final class JdbcAuthentication {
    private final DataSource source;
    private final IdentityDigests digests;
    private final Clock clock;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);
    private final String dummyHash = encoder.encode(UUID.randomUUID().toString());

    public JdbcAuthentication(DataSource source, IdentityDigests digests, Clock clock) {
        this.source = Objects.requireNonNull(source, "source");
        this.digests = Objects.requireNonNull(digests, "digests");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** 注册仅接受未消费且用途为 REGISTER 的验证码；验证码消费和用户创建在同一事务。 */
    public String register(String username, String phone, String password, String challengeId, String code) throws SQLException {
        String key = usernameKey(username);
        validatePassword(password);
        String phoneDigest = digests.phone(phone);
        String suppliedDigest = digests.code(challengeId, "REGISTER", phoneDigest, code);
        String encoded = encoder.encode(password);
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            boolean committed = false;
            try {
                if (!consumeChallenge(c, challengeId, phoneDigest, "REGISTER", suppliedDigest)) {
                    c.commit();
                    committed = true;
                    throw new AuthRejectedException();
                }
                String id = UUID.randomUUID().toString();
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_user (id,username_key,phone_digest,password_hash,status,created_seconds) VALUES (?,?,?,?,?,?)")) {
                    ps.setString(1, id); ps.setString(2, key); ps.setString(3, phoneDigest);
                    ps.setString(4, encoded); ps.setString(5, "ACTIVE"); ps.setLong(6, clock.instant().getEpochSecond());
                    ps.executeUpdate();
                }
                c.commit();
                committed = true;
                return id;
            } catch (SQLException | RuntimeException ex) {
                if (!committed) {
                    try { c.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                }
                throw ex;
            }
        }
    }

    /** 返回内部用户 ID；不签发会话。公开接口接入前必须实现多维限流和会话安全。 */
    String passwordLogin(String username, String password) throws SQLException {
        String key = usernameKey(username);
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > 72) throw new AuthRejectedException();
        String id = null, hash = dummyHash, status = "";
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT id,password_hash,status FROM auth_user WHERE username_key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) { id = rs.getString(1); hash = rs.getString(2); status = rs.getString(3); }
            }
        }
        boolean ok = encoder.matches(password, hash);
        if (!ok || id == null || !"ACTIVE".equals(status)) throw new AuthRejectedException();
        return id;
    }

    /** 仅供同一认证模块在可信验证码请求已锁定的数据库事务中调用。 */
    String createVerifiedUser(Connection c, String usernameKey, String phoneDigest, String encodedPassword) throws SQLException {
        String id = UUID.randomUUID().toString();
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_user (id,username_key,phone_digest,password_hash,status,created_seconds) VALUES (?,?,?,?,?,?)")) {
            ps.setString(1, id); ps.setString(2, usernameKey); ps.setString(3, phoneDigest);
            ps.setString(4, encodedPassword); ps.setString(5, "ACTIVE"); ps.setLong(6, clock.instant().getEpochSecond());
            ps.executeUpdate();
        }
        return id;
    }

    String encodePassword(String password) {
        validatePassword(password);
        return encoder.encode(password);
    }

    String findActiveUser(Connection c, String phoneDigest) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM auth_user WHERE phone_digest=? AND status='ACTIVE'")) {
            ps.setString(1, phoneDigest);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    /** 手机短信登录仅消费用途为 LOGIN 的一次性验证码；不自动注册用户。 */
    public String smsLogin(String phone, String challengeId, String code) throws SQLException {
        String phoneDigest = digests.phone(phone);
        String suppliedDigest = digests.code(challengeId, "LOGIN", phoneDigest, code);
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            boolean committed = false;
            try {
                boolean verified = consumeChallenge(c, challengeId, phoneDigest, "LOGIN", suppliedDigest);
                String id = null;
                if (verified) {
                    try (PreparedStatement ps = c.prepareStatement("SELECT id FROM auth_user WHERE phone_digest=? AND status='ACTIVE'")) {
                        ps.setString(1, phoneDigest);
                        try (ResultSet rs = ps.executeQuery()) { if (rs.next()) id = rs.getString(1); }
                    }
                }
                c.commit();
                committed = true;
                if (id == null) throw new AuthRejectedException();
                return id;
            } catch (SQLException | RuntimeException ex) {
                if (!committed) {
                    try { c.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                }
                throw ex;
            }
        }
    }

    /** 错误验证码减少剩余次数；调用者须提交失败计数，正确验证码仅可消费一次。 */
    private boolean consumeChallenge(Connection c, String id, String phoneDigest, String purpose, String supplied) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT phone_digest,purpose,code_digest,expires_seconds,attempts_remaining,consumed FROM auth_challenge WHERE id=? FOR UPDATE")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                String phone = rs.getString(1), storedPurpose = rs.getString(2), code = rs.getString(3);
                long expiry = rs.getLong(4); int attempts = rs.getInt(5); boolean consumed = rs.getInt(6) != 0;
                if (consumed || attempts <= 0 || clock.instant().getEpochSecond() >= expiry
                        || !digests.matches(phone, phoneDigest) || !purpose.equals(storedPurpose)) return false;
                boolean correct = digests.matches(code, supplied);
                try (PreparedStatement update = c.prepareStatement("UPDATE auth_challenge SET attempts_remaining=?,consumed=? WHERE id=?")) {
                    update.setInt(1, correct ? attempts : attempts - 1); update.setInt(2, correct ? 1 : 0); update.setString(3, id);
                    update.executeUpdate();
                }
                return correct;
            }
        }
    }

    static String usernameKey(String username) {
        if (username == null || !username.matches("[A-Za-z0-9_]{4,32}")) throw new IllegalArgumentException("invalid username");
        return username.toLowerCase(Locale.ROOT);
    }

    static void validatePassword(String password) {
        if (password == null || password.length() < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalArgumentException("password must be 8 characters or more and at most 72 UTF-8 bytes");
    }
}
