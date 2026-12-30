package com.invest.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.invest.auth.*;
import com.invest.auth.sms.SmsPurpose;
import com.invest.auth.sms.SmsVerificationGateway;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.servlet.http.Cookie;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AuthControllerTest {
    private static final String ORIGIN = "https://invest.example.test";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
    private MockMvc mvc;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        var digests = new IdentityDigests(new byte[32]);
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                ps.setString(1, UUID.randomUUID().toString()); ps.setString(2, "investor");
                ps.setString(3, digests.phone("13800000000")); ps.setString(4, new BCryptPasswordEncoder(10).encode("password123"));
                ps.setString(5, "ACTIVE"); ps.setLong(6, 0); ps.executeUpdate();
            }
        }
        var users = new JdbcAuthentication(source, digests, CLOCK);
        SmsVerificationGateway neverSend = new SmsVerificationGateway() {
            public String send(String phone, SmsPurpose purpose, String requestId) { return requestId; }
            public boolean verify(String phone, String code, SmsPurpose purpose, String requestId) { return "123456".equals(code); }
        };
        var sms = new JdbcDypnsAuthentication(source, digests, users, neverSend, CLOCK, 60, 300, 2);
        var sessions = new JdbcSessionManager(source, CLOCK, new SecureRandom(), 60, 3600);
        var throttle = new JdbcLoginThrottle(source, digests, CLOCK, 60, 2, 20);
        var login = new LoginService(users, sms, sessions, throttle);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(login, sessions, sms, CLOCK, ORIGIN)).build();
    }

    @Test void remembersSessionAndLogoutRevokesIt() throws Exception {
        var result = mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"investor\",\"password\":\"password123\",\"remember\":true}"))
                .andExpect(status().isNoContent()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        String header = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(header); assertTrue(header.contains("HttpOnly")); assertTrue(header.contains("Secure"));
        assertTrue(header.contains("SameSite=Strict")); assertTrue(header.contains("Max-Age=3600"));
        Cookie cookie = result.getResponse().getCookie("__Host-invest_session");
        assertNotNull(cookie);
        mvc.perform(get("/api/auth/session").secure(true).cookie(cookie)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout").secure(true).header("Origin", "https://evil.example").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").secure(true).header("Origin", ORIGIN).cookie(cookie)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/session").secure(true).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test void requiresSecureOriginAndBlocksExcessAttempts() throws Exception {
        String correct = "{\"username\":\"investor\",\"password\":\"password123\"}";
        mvc.perform(post("/api/auth/password-login").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(correct)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/password-login").secure(true).contentType(MediaType.APPLICATION_JSON).content(correct)).andExpect(status().isForbidden());
        String wrong = "{\"username\":\"investor\",\"password\":\"wrongpass\"}";
        for (int i=0;i<2;i++) mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(wrong)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(correct)).andExpect(status().isUnauthorized());
    }

    @Test void smsRegistrationRequiresPasswordAndPurposeIsBound() throws Exception {
        var response = mvc.perform(post("/api/auth/sms-code").secure(true).header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13900000000\",\"purpose\":\"REGISTER\"}"))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("requestId").asText();
        String empty = "{\"username\":\"newuser\",\"phone\":\"13900000000\",\"password\":\"\",\"requestId\":\"" + id + "\",\"code\":\"123456\"}";
        mvc.perform(post("/api/auth/register").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(empty)).andExpect(status().isBadRequest());
        String wrongPurpose = "{\"phone\":\"13900000000\",\"requestId\":\"" + id + "\",\"code\":\"123456\"}";
        mvc.perform(post("/api/auth/sms-login").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(wrongPurpose)).andExpect(status().isUnauthorized());
        String valid = empty.replace("\"password\":\"\"", "\"password\":\"password123\"");
        mvc.perform(post("/api/auth/register").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(valid)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/register").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(valid)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"newuser\",\"password\":\"password123\"}")).andExpect(status().isNoContent());
    }

    @Test void smsLoginRequiresOriginAndIssuesRememberedSession() throws Exception {
        String body = "{\"phone\":\"13800000000\",\"purpose\":\"LOGIN\"}";
        mvc.perform(post("/api/auth/sms-code").secure(true).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        var response = mvc.perform(post("/api/auth/sms-code").secure(true).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isAccepted()).andReturn();
        String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getResponse().getContentAsString()).get("requestId").asText();
        mvc.perform(post("/api/auth/sms-code").secure(true).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isTooManyRequests());
        String login = "{\"phone\":\"13800000000\",\"requestId\":\"" + id + "\",\"code\":\"123456\",\"remember\":true}";
        var result = mvc.perform(post("/api/auth/sms-login").secure(true).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content(login)).andExpect(status().isNoContent()).andReturn();
        assertTrue(result.getResponse().getHeader("Set-Cookie").contains("Max-Age=3600"));
        mvc.perform(post("/api/auth/sms-login").secure(true).header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content(login)).andExpect(status().isUnauthorized());
    }

    @Test void normalLoginUsesSessionCookieAndRedactsCredentials() throws Exception {
        assertFalse(new PasswordLoginRequest("investor", "password123", false).toString().contains("password123"));
        assertFalse(new RegistrationRequest("user", "13800000000", "password123", "request", "123456").toString().contains("123456"));
        assertFalse(new SmsLoginRequest("13800000000", "request", "123456", false).toString().contains("13800000000"));
        assertFalse(new SmsCodeRequest("13800000000", SmsPurpose.LOGIN).toString().contains("13800000000"));
        var result = mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"investor\",\"password\":\"password123\"}"))
                .andExpect(status().isNoContent()).andReturn();
        String header = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(header); assertFalse(header.contains("Max-Age="));
    }
}
