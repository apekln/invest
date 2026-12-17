package com.invest.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcAuthenticationTest {
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final String PHONE = "13800000000";
    private JdbcDataSource dataSource;
    private IdentityDigests digests;
    private JdbcAuthentication auth;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE auth_user(id CHAR(36) PRIMARY KEY,username_key VARCHAR(32) UNIQUE,phone_digest CHAR(64) UNIQUE,password_hash VARCHAR(100) NOT NULL,status VARCHAR(16),created_seconds BIGINT)");
            s.execute("CREATE TABLE auth_challenge(id CHAR(36) PRIMARY KEY,phone_digest CHAR(64),purpose VARCHAR(16),code_digest CHAR(64),expires_seconds BIGINT,attempts_remaining INT,consumed SMALLINT)");
        }
        digests = new IdentityDigests(new byte[32]);
        auth = new JdbcAuthentication(dataSource, digests, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private String challenge(String phone, String purpose, String code, long expiry, int attempts) throws Exception {
        String id = UUID.randomUUID().toString();
        String phoneHash = digests.phone(phone);
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("INSERT INTO auth_challenge VALUES (?,?,?,?,?,?,0)")) {
            ps.setString(1, id); ps.setString(2, phoneHash); ps.setString(3, purpose);
            ps.setString(4, digests.code(id, purpose, phoneHash, code)); ps.setLong(5, expiry); ps.setInt(6, attempts); ps.executeUpdate();
        }
        return id;
    }

    @Test
    void registrationRequiresPasswordAndBothLoginMethodsUseSameUser() throws Exception {
        String id = challenge(PHONE, "REGISTER", "123456", NOW.getEpochSecond() + 60, 3);
        assertThrows(IllegalArgumentException.class, () -> auth.register("Investor", PHONE, "", id, "123456"));
        String user = auth.register("Investor", PHONE, "passWord123", id, "123456");
        assertEquals(user, auth.passwordLogin("investor", "passWord123"));
        assertThrows(AuthRejectedException.class, () -> auth.passwordLogin("investor", "incorrect"));
        String login = challenge(PHONE, "LOGIN", "654321", NOW.getEpochSecond() + 60, 3);
        assertEquals(user, auth.smsLogin(PHONE, login, "654321"));
        assertThrows(AuthRejectedException.class, () -> auth.smsLogin(PHONE, login, "654321"));
        assertThrows(AuthRejectedException.class, () -> auth.register("another", PHONE, "passWord123", id, "123456"));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT password_hash FROM auth_user")) {
            assertTrue(rs.next()); assertNotEquals("passWord123", rs.getString(1)); assertTrue(rs.getString(1).startsWith("$2"));
        }
    }

    @Test
    void wrongCodesConsumeAttemptsAndExpiredOrWrongPurposeFail() throws Exception {
        String id = challenge(PHONE, "REGISTER", "123456", NOW.getEpochSecond() + 60, 2);
        assertThrows(AuthRejectedException.class, () -> auth.register("investor", PHONE, "passWord123", id, "000000"));
        assertThrows(AuthRejectedException.class, () -> auth.register("investor", PHONE, "passWord123", id, "000000"));
        assertThrows(AuthRejectedException.class, () -> auth.register("investor", PHONE, "passWord123", id, "123456"));
        String expired = challenge(PHONE, "REGISTER", "123456", NOW.getEpochSecond(), 3);
        assertThrows(AuthRejectedException.class, () -> auth.register("investor", PHONE, "passWord123", expired, "123456"));
        String wrongPurpose = challenge(PHONE, "LOGIN", "123456", NOW.getEpochSecond() + 60, 3);
        assertThrows(AuthRejectedException.class, () -> auth.register("investor", PHONE, "passWord123", wrongPurpose, "123456"));
    }

    @Test
    void concurrentSmsLoginConsumesCodeOnlyOnce() throws Exception {
        String registration = challenge(PHONE, "REGISTER", "123456", NOW.getEpochSecond() + 60, 3);
        auth.register("investor", PHONE, "passWord123", registration, "123456");
        String login = challenge(PHONE, "LOGIN", "654321", NOW.getEpochSecond() + 60, 3);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Boolean> attempt = () -> {
                start.await();
                try { auth.smsLogin(PHONE, login, "654321"); return true; }
                catch (AuthRejectedException expected) { return false; }
            };
            var a = pool.submit(attempt); var b = pool.submit(attempt); start.countDown();
            int successes = (a.get(5, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0)
                    + (b.get(5, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, successes);
        } finally { pool.shutdownNow(); }
    }

    @Test
    void duplicateUsernameRollsBackCodeConsumption() throws Exception {
        String first = challenge(PHONE, "REGISTER", "123456", NOW.getEpochSecond() + 60, 3);
        auth.register("Investor", PHONE, "passWord123", first, "123456");
        String secondPhone = "13900000000";
        String second = challenge(secondPhone, "REGISTER", "123456", NOW.getEpochSecond() + 60, 3);
        assertThrows(java.sql.SQLException.class, () -> auth.register("INVESTOR", secondPhone, "passWord123", second, "123456"));
        assertNotNull(auth.register("another", secondPhone, "passWord123", second, "123456"));
    }
}
