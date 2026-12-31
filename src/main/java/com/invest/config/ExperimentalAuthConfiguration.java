package com.invest.config;

import com.invest.auth.IdentityDigests;
import com.invest.auth.JdbcAuthentication;
import com.invest.auth.JdbcDypnsAuthentication;
import com.invest.auth.JdbcLoginThrottle;
import com.invest.auth.JdbcSessionManager;
import com.invest.auth.LoginService;
import com.invest.auth.sms.DypnsSettings;
import com.invest.auth.sms.SmsVerificationGateway;
import com.invest.assistant.JdbcFinanceAssistant;
import com.invest.finance.JdbcCashflowService;
import com.invest.finance.JdbcBalanceService;
import com.invest.finance.JdbcMonthlyReviewService;
import com.invest.finance.JdbcExpenseComparison;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仅装配实验认证服务。数据源与短信网关必须由环境明确提供，不能自动连接 RDS 或发送短信。
 * 默认不开启 HTTP；正式发布前需完成 MySQL、安全、频控和真实短信联调。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "invest.auth.experimental-web.enabled", havingValue = "true")
public class ExperimentalAuthConfiguration {
    @Bean
    Clock authenticationClock() { return Clock.systemUTC(); }

    @Bean
    IdentityDigests identityDigests(@Value("${invest.auth.identity-key-base64:}") String encodedKey) {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey);
            try { return new IdentityDigests(key); }
            finally { java.util.Arrays.fill(key, (byte) 0); }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("authentication identity key is missing or invalid");
        }
    }

    @Bean
    JdbcAuthentication jdbcAuthentication(DataSource source, IdentityDigests digests, Clock clock) {
        return new JdbcAuthentication(source, digests, clock);
    }

    @Bean
    JdbcDypnsAuthentication jdbcDypnsAuthentication(DataSource source, IdentityDigests digests,
                                                      JdbcAuthentication users, SmsVerificationGateway gateway,
                                                      DypnsSettings settings, Clock clock) {
        return new JdbcDypnsAuthentication(source, digests, users, gateway, clock,
                settings.intervalSeconds(), settings.validitySeconds(), 5);
    }

    @Bean
    JdbcSessionManager jdbcSessionManager(DataSource source, Clock clock,
            @Value("${invest.auth.session-seconds:43200}") long sessionSeconds,
            @Value("${invest.auth.remember-seconds:604800}") long rememberSeconds) {
        return new JdbcSessionManager(source, clock, new SecureRandom(), sessionSeconds, rememberSeconds);
    }

    @Bean
    JdbcLoginThrottle jdbcLoginThrottle(DataSource source, IdentityDigests digests, Clock clock,
            @Value("${invest.auth.login-window-seconds:60}") long windowSeconds,
            @Value("${invest.auth.login-account-limit:5}") int accountLimit,
            @Value("${invest.auth.login-ip-limit:30}") int ipLimit) {
        return new JdbcLoginThrottle(source, digests, clock, windowSeconds, accountLimit, ipLimit);
    }

    @Bean
    JdbcCashflowService jdbcCashflowService(DataSource source) { return new JdbcCashflowService(source); }

    /** 复用隔离数据源和服务端时钟，默认关闭的实验开关保持不变。 */
    @Bean
    JdbcBalanceService jdbcBalanceService(DataSource source, Clock clock) {
        return new JdbcBalanceService(source, clock);
    }

    /** 复盘只读本人账本，复用同一数据源与服务端时钟。 */
    @Bean
    JdbcMonthlyReviewService monthlyReviewService(DataSource source, JdbcCashflowService cash,
                                                 JdbcBalanceService balances, Clock clock) {
        return new JdbcMonthlyReviewService(source, cash, balances, clock);
    }

    @Bean
    JdbcExpenseComparison jdbcExpenseComparison(DataSource source, JdbcCashflowService cashflow) {
        return new JdbcExpenseComparison(source, cashflow);
    }

    @Bean
    JdbcFinanceAssistant jdbcFinanceAssistant(DataSource source, JdbcExpenseComparison comparison) {
        return new JdbcFinanceAssistant(source, comparison);
    }

    @Bean
    LoginService loginService(JdbcAuthentication users, JdbcDypnsAuthentication sms,
                              JdbcSessionManager sessions, JdbcLoginThrottle throttle) {
        return new LoginService(users, sms, sessions, throttle);
    }
}
