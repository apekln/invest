package com.invest.auth;

import java.sql.SQLException;
import java.util.Objects;

/** 将已验证的用户名或手机号登录结果转换为会话；无 HTTP 入口。 */
public final class LoginService {
    private final JdbcAuthentication passwordAuth;
    private final JdbcDypnsAuthentication smsAuth;
    private final JdbcSessionManager sessions;
    private final JdbcLoginThrottle throttle;

    public LoginService(JdbcAuthentication passwordAuth, JdbcDypnsAuthentication smsAuth,
                        JdbcSessionManager sessions, JdbcLoginThrottle throttle) {
        this.passwordAuth = Objects.requireNonNull(passwordAuth);
        this.smsAuth = Objects.requireNonNull(smsAuth);
        this.sessions = Objects.requireNonNull(sessions);
        this.throttle = Objects.requireNonNull(throttle);
    }

    /** 客户端地址须由可信的服务端入口解析。 */
    public IssuedSession passwordLogin(String username, String password, String trustedClientIp, boolean remember) throws SQLException {
        throttle.reserve(username, trustedClientIp);
        try {
            return sessions.issue(passwordAuth.passwordLogin(username, password), remember);
        } catch (IllegalArgumentException e) {
            // 用户名格式错误与其他认证失败对外保持一致。
            throw new AuthRejectedException();
        }
    }

    /** 如果短信验证成功后创建会话失败，验证码已消费，必须重新获取。 */
    public IssuedSession smsLogin(String phone, String requestId, String code) throws SQLException {
        return smsLogin(phone, requestId, code, false);
    }
    public IssuedSession smsLogin(String phone, String requestId, String code, boolean remember) throws SQLException {
        return sessions.issue(smsAuth.login(phone, requestId, code), remember);
    }
}

