package com.invest.auth;

import java.time.Instant;
import java.util.Objects;

/** 原始会话令牌只能交给安全传输层，不得记录日志或落入数据库。 */
public final class IssuedSession {
    private final String token;
    private final Instant expiresAt;
    private final boolean remembered;

    IssuedSession(String token, Instant expiresAt, boolean remembered) {
        this.token = Objects.requireNonNull(token);
        this.expiresAt = Objects.requireNonNull(expiresAt);
        this.remembered = remembered;
    }

    public String token() { return token; }
    public Instant expiresAt() { return expiresAt; }
    public boolean remembered() { return remembered; }

    @Override public String toString() { return "IssuedSession[token=REDACTED, expiresAt=" + expiresAt + "]"; }
}
