package com.invest.auth;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcSessionManagerTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
    private final String user = UUID.randomUUID().toString();
    private JdbcDataSource source;
    private JdbcSessionManager sessions;

    @BeforeEach void setUp() throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, user); ps.setString(2, "sample"); ps.setString(3, "a".repeat(64));
                ps.setString(4, "test-hash"); ps.setString(5, "ACTIVE"); ps.setLong(6, 0); ps.executeUpdate();
            }
        }
        sessions = new JdbcSessionManager(source, CLOCK, new SecureRandom(), 60);
    }

    @Test void sessionIsHashedRevocableAndIndependent() throws Exception {
        IssuedSession first = sessions.issue(user);
        IssuedSession second = sessions.issue(user);
        assertNotEquals(first.token(), second.token());
        assertFalse(first.toString().contains(first.token()));
        assertEquals(user, sessions.authenticate(first.token()).orElseThrow());
        try (Connection c = source.getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT token_digest FROM auth_session")) {
            while (rs.next()) assertNotEquals(first.token(), rs.getString(1));
        }
        sessions.revoke(first.token()); sessions.revoke(first.token());
        assertTrue(sessions.authenticate(first.token()).isEmpty());
        assertEquals(user, sessions.authenticate(second.token()).orElseThrow());
        assertTrue(sessions.authenticate("invalid").isEmpty());
    }

    @Test void rememberUsesConfiguredLifetimeAndStillAllowsLogout() throws Exception {
        var manager = new JdbcSessionManager(source, CLOCK, new SecureRandom(), 60, 3600);
        IssuedSession normal = manager.issue(user);
        IssuedSession remembered = manager.issue(user, true);
        assertFalse(normal.remembered());
        assertTrue(remembered.remembered());
        assertEquals(CLOCK.instant().plusSeconds(60), normal.expiresAt());
        assertEquals(CLOCK.instant().plusSeconds(3600), remembered.expiresAt());
        var later = new JdbcSessionManager(source, Clock.offset(CLOCK, Duration.ofSeconds(60)), new SecureRandom(), 60, 3600);
        assertTrue(later.authenticate(normal.token()).isEmpty());
        assertEquals(user, later.authenticate(remembered.token()).orElseThrow());
        later.revoke(remembered.token());
        assertTrue(later.authenticate(remembered.token()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new JdbcSessionManager(source, CLOCK, new SecureRandom(), 60, 59));
    }

    @Test void revokeAllOnlyAffectsSelectedUsersSessions() throws Exception {
        String other = UUID.randomUUID().toString();
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
            ps.setString(1, other); ps.setString(2, "other"); ps.setString(3, "b".repeat(64));
            ps.setString(4, "test-hash"); ps.setString(5, "ACTIVE"); ps.setLong(6, 0); ps.executeUpdate();
        }
        IssuedSession a = sessions.issue(user);
        IssuedSession b = sessions.issue(user, true);
        IssuedSession c = sessions.issue(other);
        sessions.revokeAll(user);
        assertTrue(sessions.authenticate(a.token()).isEmpty());
        assertTrue(sessions.authenticate(b.token()).isEmpty());
        assertEquals(other, sessions.authenticate(c.token()).orElseThrow());
    }

    @Test void expiryAndDisabledUserPreventAuthenticationAndIssuance() throws Exception {
        IssuedSession session = sessions.issue(user);
        var atExpiry = new JdbcSessionManager(source, Clock.offset(CLOCK, Duration.ofSeconds(60)), new SecureRandom(), 60);
        assertTrue(atExpiry.authenticate(session.token()).isEmpty());
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement("UPDATE auth_user SET status='DISABLED' WHERE id=?")) {
            ps.setString(1, user); ps.executeUpdate();
        }
        assertTrue(sessions.authenticate(session.token()).isEmpty());
        assertThrows(AuthRejectedException.class, () -> sessions.issue(user));
        assertThrows(AuthRejectedException.class, () -> sessions.issue(UUID.randomUUID().toString()));
    }
}
