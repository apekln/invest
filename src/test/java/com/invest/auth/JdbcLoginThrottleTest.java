package com.invest.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcLoginThrottleTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
    private JdbcDataSource source;
    private IdentityDigests digests;

    @BeforeEach void setup() throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
        try (Connection c = source.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
        }
        digests = new IdentityDigests(new byte[32]);
    }

    private JdbcLoginThrottle throttle(Clock clock, int accountLimit, int ipLimit) {
        return new JdbcLoginThrottle(source, digests, clock, 60, accountLimit, ipLimit);
    }

    @Test void accountAndIpLimitsApplyWithoutStoringRawValues() throws Exception {
        var t = throttle(CLOCK, 2, 3);
        t.reserve("Investor", "127.0.0.1");
        t.reserve("investor", "127.0.0.2");
        assertThrows(AuthRejectedException.class, () -> t.reserve("INVESTOR", "127.0.0.3"));
        t.reserve("other", "127.0.0.1");
        t.reserve("another", "127.0.0.1");
        assertThrows(AuthRejectedException.class, () -> t.reserve("fourth", "127.0.0.1"));
        assertThrows(IllegalArgumentException.class, () -> t.reserve("abcde", "example.com"));
        try (Connection c = source.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT subject_digest FROM auth_login_throttle")) {
            while (rs.next()) { assertEquals(64, rs.getString(1).length()); assertNotEquals("Investor", rs.getString(1)); }
        }
        throttle(Clock.offset(CLOCK, Duration.ofSeconds(60)), 2, 3).reserve("Investor", "127.0.0.1");
    }

    @Test void parallelAttemptsCannotExceedExistingAccountWindow() throws Exception {
        var t = throttle(CLOCK, 3, 100);
        t.reserve("investor", "127.0.0.1");
        var pool = Executors.newFixedThreadPool(6);
        var start = new CountDownLatch(1);
        try {
            java.util.List<java.util.concurrent.Future<Boolean>> futures = new java.util.ArrayList<>();
            for (int i=0;i<6;i++) futures.add(pool.submit(() -> {
                start.await();
                try { t.reserve("investor", "127.0.0.1"); return true; }
                catch (AuthRejectedException rejected) { return false; }
            }));
            start.countDown(); int allowed = 0;
            for (var future : futures) if (future.get(6, TimeUnit.SECONDS)) allowed++;
            assertEquals(2, allowed);
        } finally { pool.shutdownNow(); }
    }
}
