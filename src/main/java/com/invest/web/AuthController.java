package com.invest.web;

import com.invest.auth.AuthRejectedException;
import com.invest.auth.IssuedSession;
import com.invest.auth.JdbcDypnsAuthentication;
import com.invest.auth.SmsRateLimitException;
import com.invest.auth.JdbcSessionManager;
import com.invest.auth.LoginService;
import java.net.URI;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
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
    private static final String COOKIE = SessionCookie.NAME;
    private final LoginService login;
    private final JdbcSessionManager sessions;
    private final JdbcDypnsAuthentication sms;
    private final Clock clock;
    private final String allowedOrigin;

    public AuthController(LoginService login, JdbcSessionManager sessions, JdbcDypnsAuthentication sms, Clock clock,
                          @Value("${invest.auth.allowed-origin:}") String allowedOrigin) {
        this.login = Objects.requireNonNull(login);
        this.sessions = Objects.requireNonNull(sessions);
        this.sms = Objects.requireNonNull(sms);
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
            return withSession(session);
        } catch (AuthRejectedException | IllegalArgumentException e) {
            return empty(HttpStatus.UNAUTHORIZED);
        } catch (SQLException e) {
            LOG.warn("Password login temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @PostMapping("/sms-code")
    public ResponseEntity<SmsCodeResponse> sendCode(@RequestBody SmsCodeRequest body, HttpServletRequest request) {
        if (!allowedMutation(request)) return ResponseEntity.status(HttpStatus.FORBIDDEN).header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        try {
            if (body == null || body.purpose() == null) return ResponseEntity.badRequest().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
            var result = sms.send(body.phone(), body.purpose());
            if (result.status() == JdbcDypnsAuthentication.SendStatus.REJECTED)
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.CACHE_CONTROL, "no-store").build();
            return ResponseEntity.status(HttpStatus.ACCEPTED).header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(new SmsCodeResponse(result.requestId(), result.status().name()));
        } catch (SmsRateLimitException e) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        } catch (SQLException e) {
            LOG.warn("SMS request temporarily unavailable");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        }
    }

    @PostMapping("/register")
    public ResponseEntity<Void> register(@RequestBody RegistrationRequest body, HttpServletRequest request) {
        if (!allowedMutation(request)) return empty(HttpStatus.FORBIDDEN);
        try {
            if (body == null) return empty(HttpStatus.BAD_REQUEST);
            sms.register(body.username(), body.phone(), body.password(), body.requestId(), body.code());
            return empty(HttpStatus.NO_CONTENT);
        } catch (AuthRejectedException e) {
            return empty(HttpStatus.UNAUTHORIZED);
        } catch (IllegalArgumentException e) {
            return empty(HttpStatus.BAD_REQUEST);
        } catch (SQLException e) {
            LOG.warn("Registration temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @PostMapping("/sms-login")
    public ResponseEntity<Void> smsLogin(@RequestBody SmsLoginRequest body, HttpServletRequest request) {
        if (!allowedMutation(request)) return empty(HttpStatus.FORBIDDEN);
        try {
            if (body == null) return empty(HttpStatus.BAD_REQUEST);
            return withSession(login.smsLogin(body.phone(), body.requestId(), body.code(), body.remember()));
        } catch (AuthRejectedException | IllegalArgumentException e) {
            return empty(HttpStatus.UNAUTHORIZED);
        } catch (SQLException e) {
            LOG.warn("SMS login temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private ResponseEntity<Void> withSession(IssuedSession session) {
        Duration remaining = Duration.between(clock.instant(), session.expiresAt());
        if (remaining.isNegative() || remaining.isZero()) return empty(HttpStatus.SERVICE_UNAVAILABLE);
        ResponseCookie.ResponseCookieBuilder cookie = ResponseCookie.from(COOKIE, session.token())
                .httpOnly(true).secure(true).sameSite("Strict").path("/");
        if (session.remembered()) cookie.maxAge(remaining);
        return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookie.build().toString()).build();
    }

    @GetMapping("/session")
    public ResponseEntity<Void> session(HttpServletRequest request) {
        if (!request.isSecure()) return empty(HttpStatus.FORBIDDEN);
        try {
            return empty(sessions.authenticate(SessionCookie.read(request)).isPresent() ? HttpStatus.NO_CONTENT : HttpStatus.UNAUTHORIZED);
        } catch (SQLException e) {
            LOG.warn("Session lookup temporarily unavailable");
            return empty(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        if (!allowedMutation(request)) return empty(HttpStatus.FORBIDDEN);
        try {
            sessions.revoke(SessionCookie.read(request));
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
