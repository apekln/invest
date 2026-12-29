package com.invest.web;

import com.invest.auth.AuthRejectedException;
import com.invest.auth.IssuedSession;
import com.invest.auth.JdbcSessionManager;
import com.invest.auth.LoginService;
import java.net.URI;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 实验接口：必须显式开启且提供完整服务依赖；尚不得用于生产。 */
@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(name = "invest.auth.experimental-web.enabled", havingValue = "true")
public final class AuthController {
    private static final Logger LOG = LoggerFactory.getLogger(AuthController.class);
    private static final String COOKIE = "__Host-invest_session";
    private final LoginService login;
    private final JdbcSessionManager sessions;
    private final Clock clock;
    private final String allowedOrigin;

    public AuthController(LoginService login, JdbcSessionManager sessions, Clock clock,
                          @Value("${invest.auth.allowed-origin:}") String allowedOrigin) {
        this.login = Objects.requireNonNull(login);
        this.sessions = Objects.requireNonNull(sessions);
        this.clock = Objects.requireNonNull(clock);
        this.allowedOrigin = validateOrigin(allowedOrigin);
    }

    @PostMapping("/password-login")
    public ResponseEntity<Void> passwordLogin(@RequestBody PasswordLoginRequest body, HttpServletRequest request) {
        if (!allowedMutation(request)) return empty(HttpStatus.FORBIDDEN);
        try {
            if (body == null) return empty(HttpStatus.BAD_REQUEST);
            // remoteAddr 由容器提供，不读取客户端 X-Forwarded-For；代理部署须单独配置并验证。
            IssuedSession session = login.passwordLogin(body.username(), body.password(), request.getRemoteAddr(), body.remember());
            Duration remaining = Duration.between(clock.instant(), session.expiresAt());
            if (remaining.isNegative() || remaining.isZero()) return empty(HttpStatus.SERVICE_UNAVAILABLE);
            ResponseCookie.ResponseCookieBuilder cookie = ResponseCookie.from(COOKIE, session.token())
                    .httpOnly(true).secure(true).sameSite("Strict").path("/");
            if (session.remembered()) cookie.maxAge(remaining);
            return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .header(HttpHeaders.SET_COOKIE, cookie.build().toString()).build();
        } catch (AuthRejectedException | IllegalArgumentException e) {
            return empty(HttpStatus.UNAUTHORIZED);
        } catch (SQLException e) {
            LOG.warn("Password login temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @GetMapping("/session")
    public ResponseEntity<Void> session(HttpServletRequest request) {
        if (!request.isSecure()) return empty(HttpStatus.FORBIDDEN);
        try {
            return empty(sessions.authenticate(token(request)).isPresent() ? HttpStatus.NO_CONTENT : HttpStatus.UNAUTHORIZED);
        } catch (SQLException e) {
            LOG.warn("Session lookup temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        if (!allowedMutation(request)) return empty(HttpStatus.FORBIDDEN);
        try {
            sessions.revoke(token(request));
            ResponseCookie expired = ResponseCookie.from(COOKIE, "").httpOnly(true).secure(true)
                    .sameSite("Strict").path("/").maxAge(Duration.ZERO).build();
            return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .header(HttpHeaders.SET_COOKIE, expired.toString()).build();
        } catch (SQLException e) {
            LOG.warn("Logout temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private boolean allowedMutation(HttpServletRequest request) {
        return request.isSecure() && allowedOrigin.equals(request.getHeader(HttpHeaders.ORIGIN));
    }

    private static String token(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        String value = null;
        for (Cookie cookie : cookies) {
            if (COOKIE.equals(cookie.getName())) {
                if (value != null) return null; // 同名 Cookie 模糊时拒绝使用。
                value = cookie.getValue();
            }
        }
        return value;
    }

    private static ResponseEntity<Void> empty(HttpStatus status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    private static String validateOrigin(String origin) {
        try {
            URI uri = URI.create(origin);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty()))
                throw new IllegalArgumentException("invalid origin");
            return uri.toString();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("HTTPS origin must be explicitly configured");
        }
    }
}
