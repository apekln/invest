package com.invest.auth;

import static org.junit.jupiter.api.Assertions.*;
import com.invest.auth.sms.SmsProviderException;
import com.invest.auth.sms.SmsPurpose;
import com.invest.auth.sms.SmsVerificationGateway;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcDypnsAuthenticationTest {
    private static final String PHONE = "13800000000";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
    private JdbcDataSource dataSource;
    private JdbcAuthentication users;
    private JdbcDypnsAuthentication sms;
    private FakeGateway gateway;

    @BeforeEach void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
        try (Connection c = dataSource.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
        }
        IdentityDigests digests = new IdentityDigests(new byte[32]);
        users = new JdbcAuthentication(dataSource, digests, CLOCK);
        gateway = new FakeGateway();
        sms = new JdbcDypnsAuthentication(dataSource, digests, users, gateway, CLOCK, 60, 300, 2);
    }

    @Test void registrationBindsPhonePurposeAndRequiresPassword() throws Exception {
        var request = sms.send(PHONE, SmsPurpose.REGISTER);
        assertEquals(JdbcDypnsAuthentication.SendStatus.SENT, request.status());
        assertThrows(IllegalArgumentException.class, () -> sms.register("investor", PHONE, "", request.requestId(), "123456"));
        assertThrows(AuthRejectedException.class, () -> sms.login(PHONE, request.requestId(), "123456"));
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", "13900000000", "password123", request.requestId(), "123456"));
        String user = sms.register("investor", PHONE, "password123", request.requestId(), "123456");
        assertEquals(user, users.passwordLogin("investor", "password123"));
        assertThrows(AuthRejectedException.class, () -> sms.register("someone", PHONE, "password123", request.requestId(), "123456"));
        assertEquals(1, gateway.verifications.get());
    }

    @Test void wrongCodeIsLimitedAndPhoneSendIsRateLimited() throws Exception {
        var request = sms.send(PHONE, SmsPurpose.REGISTER);
        assertThrows(SmsRateLimitException.class, () -> sms.send(PHONE, SmsPurpose.LOGIN));
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", PHONE, "password123", request.requestId(), "000000"));
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", PHONE, "password123", request.requestId(), "000000"));
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", PHONE, "password123", request.requestId(), "123456"));
        assertEquals(2, gateway.verifications.get());
    }

    @Test void unknownSendCanBeVerifiedButUnknownVerificationCannotBeRetried() throws Exception {
        gateway.sendUnknown = true;
        var request = sms.send(PHONE, SmsPurpose.REGISTER);
        assertEquals(JdbcDypnsAuthentication.SendStatus.UNKNOWN, request.status());
        gateway.verifyUnknown = true;
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", PHONE, "password123", request.requestId(), "123456"));
        gateway.verifyUnknown = false;
        assertThrows(AuthRejectedException.class, () -> sms.register("investor", PHONE, "password123", request.requestId(), "123456"));
        assertEquals(1, gateway.verifications.get());
    }

    @Test void providerSuccessFollowedByDatabaseFailureDoesNotAllowReuse() throws Exception {
        var first = sms.send(PHONE, SmsPurpose.REGISTER);
        sms.register("investor", PHONE, "password123", first.requestId(), "123456");
        var second = sms.send("13900000000", SmsPurpose.REGISTER);
        assertThrows(java.sql.SQLException.class, () -> sms.register("investor", "13900000000", "password123", second.requestId(), "123456"));
        assertThrows(AuthRejectedException.class, () -> sms.register("different", "13900000000", "password123", second.requestId(), "123456"));
        assertEquals(2, gateway.verifications.get());
    }

    @Test void expiredRequestDoesNotCallProvider() throws Exception {
        var request = sms.send(PHONE, SmsPurpose.REGISTER);
        var later = Clock.offset(CLOCK, java.time.Duration.ofSeconds(300));
        IdentityDigests digests = new IdentityDigests(new byte[32]);
        var service = new JdbcDypnsAuthentication(dataSource, digests, users, gateway, later, 60, 300, 2);
        assertThrows(AuthRejectedException.class, () -> service.register("investor", PHONE, "password123", request.requestId(), "123456"));
        assertEquals(0, gateway.verifications.get());
    }

    @Test void concurrentVerificationCreatesOnlyOneUser() throws Exception {
        var request = sms.send(PHONE, SmsPurpose.REGISTER);
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<Boolean> task = () -> {
                start.await();
                try { sms.register("investor", PHONE, "password123", request.requestId(), "123456"); return true; }
                catch (AuthRejectedException expected) { return false; }
            };
            var a = pool.submit(task); var b = pool.submit(task); start.countDown();
            assertEquals(1, (a.get(5, TimeUnit.SECONDS) ? 1 : 0) + (b.get(5, TimeUnit.SECONDS) ? 1 : 0));
            try (Connection c = dataSource.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM auth_user")) {
                rs.next(); assertEquals(1, rs.getInt(1));
            }
        } finally { pool.shutdownNow(); }
    }

    @Test void passwordLoginThrottleBlocksBeforeSessionIssuance() throws Exception {
        var registration = sms.send(PHONE, SmsPurpose.REGISTER);
        String user = sms.register("investor", PHONE, "password123", registration.requestId(), "123456");
        IdentityDigests digests = new IdentityDigests(new byte[32]);
        var sessions = new JdbcSessionManager(dataSource, CLOCK, new java.security.SecureRandom(), 3600);
        var logins = new LoginService(users, sms, sessions, new JdbcLoginThrottle(dataSource, digests, CLOCK, 60, 2, 20));
        assertThrows(AuthRejectedException.class, () -> logins.passwordLogin("investor", "wrongpass", "127.0.0.1", false));
        assertThrows(AuthRejectedException.class, () -> logins.passwordLogin("investor", "wrongpass", "127.0.0.1", false));
        assertThrows(AuthRejectedException.class, () -> logins.passwordLogin("investor", "password123", "127.0.0.1", false));
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM auth_session")) {
            rs.next(); assertEquals(0, rs.getInt(1));
        }
        var later = Clock.offset(CLOCK, java.time.Duration.ofSeconds(60));
        var retry = new LoginService(users, sms, sessions, new JdbcLoginThrottle(dataSource, digests, later, 60, 2, 20));
        assertEquals(user, sessions.authenticate(retry.passwordLogin("investor", "password123", "127.0.0.1", false).token()).orElseThrow());
    }

    @Test void bothLoginMethodsIssueSessionsForSameUser() throws Exception {
        var registration = sms.send(PHONE, SmsPurpose.REGISTER);
        String user = sms.register("investor", PHONE, "password123", registration.requestId(), "123456");
        var later = Clock.offset(CLOCK, java.time.Duration.ofSeconds(61));
        IdentityDigests digests = new IdentityDigests(new byte[32]);
        var service = new JdbcDypnsAuthentication(dataSource, digests, users, gateway, later, 60, 300, 2);
        var sessions = new JdbcSessionManager(dataSource, later, new java.security.SecureRandom(), 3600);
        var throttle = new JdbcLoginThrottle(dataSource, digests, later, 60, 5, 20);
        var logins = new LoginService(users, service, sessions, throttle);
        var passwordSession = logins.passwordLogin("investor", "password123", "127.0.0.1", false);
        var request = service.send(PHONE, SmsPurpose.LOGIN);
        var smsSession = logins.smsLogin(PHONE, request.requestId(), "123456", true);
        assertFalse(passwordSession.remembered());
        assertTrue(smsSession.remembered());
        assertEquals(later.instant().plusSeconds(7 * 24 * 3600), smsSession.expiresAt());
        assertEquals(user, sessions.authenticate(passwordSession.token()).orElseThrow());
        assertEquals(user, sessions.authenticate(smsSession.token()).orElseThrow());
        sessions.revoke(passwordSession.token());
        assertTrue(sessions.authenticate(passwordSession.token()).isEmpty());
        assertEquals(user, sessions.authenticate(smsSession.token()).orElseThrow());
    }

    @Test void successfulSmsLoginDoesNotAutoRegisterAndCannotBeReused() throws Exception {
        var registration = sms.send(PHONE, SmsPurpose.REGISTER);
        String user = sms.register("investor", PHONE, "password123", registration.requestId(), "123456");
        var later = Clock.offset(CLOCK, java.time.Duration.ofSeconds(61));
        IdentityDigests digests = new IdentityDigests(new byte[32]);
        var service = new JdbcDypnsAuthentication(dataSource, digests, users, gateway, later, 60, 300, 2);
        var login = service.send(PHONE, SmsPurpose.LOGIN);
        assertEquals(user, service.login(PHONE, login.requestId(), "123456"));
        assertThrows(AuthRejectedException.class, () -> service.login(PHONE, login.requestId(), "123456"));
        var missing = service.send("13900000000", SmsPurpose.LOGIN);
        assertThrows(AuthRejectedException.class, () -> service.login("13900000000", missing.requestId(), "123456"));
    }

    private static final class FakeGateway implements SmsVerificationGateway {
        boolean sendUnknown; boolean verifyUnknown; final AtomicInteger verifications = new AtomicInteger();
        public String send(String phone, SmsPurpose purpose, String id) {
            if (sendUnknown) throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
            return id;
        }
        public boolean verify(String phone, String code, SmsPurpose purpose, String id) {
            verifications.incrementAndGet();
            if (verifyUnknown) throw new SmsProviderException(SmsProviderException.Kind.UNKNOWN_OUTCOME);
            return "123456".equals(code);
        }
    }
}
