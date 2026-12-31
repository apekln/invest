package com.invest.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.invest.persistence.MarketFeed;
import com.invest.InvestApplication;
import com.invest.auth.sms.DypnsSettings;
import com.invest.auth.sms.SmsPurpose;
import com.invest.auth.sms.SmsVerificationGateway;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.UUID;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = InvestApplication.class, properties = {
        "spring.main.web-application-type=servlet", "invest.auth.experimental-web.enabled=true",
        "invest.auth.allowed-origin=https://invest.example.test",
        "invest.auth.identity-key-base64=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@Import(AuthApplicationContextTest.LocalDependencies.class)
class AuthApplicationContextTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired DataSource source;
    @Autowired com.invest.auth.IdentityDigests digests;
    @Autowired com.invest.auth.JdbcSessionManager sessions;
    @Autowired com.invest.finance.JdbcCashflowService cash;
    @Autowired com.invest.assistant.JdbcFinanceAssistant financeAssistant;


    @Test void registrationAndPasswordLoginRunThroughApplicationContext() throws Exception {
        String origin = "https://invest.example.test";
        var response = mvc.perform(post("/api/auth/sms-code").secure(true).header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13900000000\",\"purpose\":\"REGISTER\"}"))
                .andExpect(status().isAccepted()).andReturn();
        String id = mapper.readTree(response.getResponse().getContentAsString()).get("requestId").asText();
        String registration = "{\"username\":\"newuser\",\"phone\":\"13900000000\",\"password\":\"password123\",\"requestId\":\"" + id + "\",\"code\":\"123456\"}";
        mvc.perform(post("/api/auth/register").secure(true).header("Origin", origin).contentType(MediaType.APPLICATION_JSON).content(registration))
                .andExpect(status().isNoContent());
        var login = mvc.perform(post("/api/auth/password-login").secure(true).header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"newuser\",\"password\":\"password123\",\"remember\":true}"))
                .andExpect(status().isNoContent()).andReturn();
        var cookie = login.getResponse().getCookie("__Host-invest_session");
        assertNotNull(cookie);
        mvc.perform(get("/api/auth/session").secure(true).cookie(cookie)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout").secure(true).header("Origin", origin).cookie(cookie)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/session").secure(true).cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test void smsLoginRunsThroughApplicationContext() throws Exception {
        try (Connection c = source.getConnection(); var ps = c.prepareStatement("INSERT INTO auth_user (id,username_key,phone_digest,password_hash,status,created_seconds) VALUES (?,?,?,?,?,?)")) {
            ps.setString(1, UUID.randomUUID().toString()); ps.setString(2, "smsuser"); ps.setString(3, digests.phone("13800000000"));
            ps.setString(4, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("password123"));
            ps.setString(5, "ACTIVE"); ps.setLong(6, 0); ps.executeUpdate();
        }
        String origin = "https://invest.example.test";
        var response = mvc.perform(post("/api/auth/sms-code").secure(true).header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"13800000000\",\"purpose\":\"LOGIN\"}"))
                .andExpect(status().isAccepted()).andReturn();
        String id = mapper.readTree(response.getResponse().getContentAsString()).get("requestId").asText();
        String loginBody = "{\"phone\":\"13800000000\",\"requestId\":\"" + id + "\",\"code\":\"123456\"}";
        var login = mvc.perform(post("/api/auth/sms-login").secure(true).header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON).content(loginBody)).andExpect(status().isNoContent()).andReturn();
        var cookie = login.getResponse().getCookie("__Host-invest_session");
        assertNotNull(cookie);
        mvc.perform(get("/api/auth/session").secure(true).cookie(cookie)).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/sms-login").secure(true).header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON).content(loginBody)).andExpect(status().isUnauthorized());
    }

    @Test void expenseComparisonRequiresSessionAndScopesCategories() throws Exception {
        String user = UUID.randomUUID().toString(), other = UUID.randomUUID().toString();
        try (Connection c = source.getConnection()) {
            for (String id : new String[]{user, other}) try (var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                p.setString(1,id); p.setString(2,id.replace("-", "")); p.setString(3,id.replace("-", "") + "a".repeat(32));
                p.setString(4,"hash"); p.setString(5,"ACTIVE"); p.setLong(6,0); p.executeUpdate();
            }
        }
        String own = cash.addCategory(user, com.invest.finance.CashDirection.EXPENSE, "餐饮");
        String foreign = cash.addCategory(other, com.invest.finance.CashDirection.EXPENSE, "其他");
        cash.addSingle(user,own,"午餐",new java.math.BigDecimal("25"),java.time.LocalDate.of(2024,3,15));
        String token = sessions.issue(user).token();
        var cookie = new javax.servlet.http.Cookie("__Host-invest_session", token);
        String url = "/api/finance/expense-comparison";
        mvc.perform(get("/prototype/dashboard-live.js")).andExpect(status().isOk());
        mvc.perform(get(url).param("asOf","2024-03-15")).andExpect(status().isForbidden());
        mvc.perform(get(url).secure(true).param("asOf","2024-03-15")).andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.current.status").value("RECORDED"))
                .andExpect(jsonPath("$.previous.status").value("NO_RECORDS"))
                .andExpect(jsonPath("$.percentStatus").value("MISSING_PERIOD"))
                .andExpect(jsonPath("$.categories.length()").value(1)).andExpect(header().exists("X-Request-Id"));
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15").param("categoryId",foreign)).andExpect(status().isNotFound());
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15").param("userId",other)).andExpect(status().isBadRequest());
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-02-30")).andExpect(status().isBadRequest());
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","9999-01-01")).andExpect(status().isBadRequest());
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15","2024-03-16")).andExpect(status().isBadRequest());
        mvc.perform(get(url).secure(true).cookie(cookie,new javax.servlet.http.Cookie("__Host-invest_session",token)).param("asOf","2024-03-15")).andExpect(status().isUnauthorized());
        try (Connection c = source.getConnection(); var p = c.prepareStatement("UPDATE auth_session SET expires_seconds=0 WHERE user_id=?")) { p.setString(1,user); p.executeUpdate(); }
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isUnauthorized());
        token = sessions.issue(user).token();
        cookie = new javax.servlet.http.Cookie("__Host-invest_session", token);
        sessions.revoke(token);
        mvc.perform(get(url).secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isUnauthorized());
        String disabledToken = sessions.issue(user).token();
        try (Connection c = source.getConnection(); var p = c.prepareStatement("UPDATE auth_user SET status='DISABLED' WHERE id=?")) { p.setString(1,user); p.executeUpdate(); }
        mvc.perform(get(url).secure(true).cookie(new javax.servlet.http.Cookie("__Host-invest_session", disabledToken)).param("asOf","2024-03-15")).andExpect(status().isUnauthorized());
    }

    @Test void financeAssistantPermissionDefaultsToDenyAndManualQueryIsUnaffected() throws Exception {
        String user=UUID.randomUUID().toString(), other=UUID.randomUUID().toString();
        try (Connection c=source.getConnection()) {
            for (String id:new String[]{user,other}) try (var p=c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                p.setString(1,id); p.setString(2,id.replace("-", "")); p.setString(3,id.replace("-", "")+"a".repeat(32));
                p.setString(4,"hash"); p.setString(5,"ACTIVE"); p.setLong(6,0); p.executeUpdate();
            }
        }
        String category=cash.addCategory(user,com.invest.finance.CashDirection.EXPENSE,"餐饮");
        cash.addSingle(user,category,"午餐",new java.math.BigDecimal("30"),java.time.LocalDate.of(2024,3,15));
        var cookie=new javax.servlet.http.Cookie("__Host-invest_session",sessions.issue(user).token());
        var otherCookie=new javax.servlet.http.Cookie("__Host-invest_session",sessions.issue(other).token());
        String base="/api/assistant/finance", origin="https://invest.example.test";
        String on="{\"assistantEnabled\":true,\"toolEnabled\":true,\"scopeEnabled\":true}";
        String noTool="{\"assistantEnabled\":true,\"toolEnabled\":false,\"scopeEnabled\":true}";
        mvc.perform(get(base+"/permission").secure(true).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.assistantEnabled").value(false));
        mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isForbidden());
        mvc.perform(put(base+"/permission").secure(true).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(on)).andExpect(status().isForbidden());
        mvc.perform(put(base+"/permission").secure(true).header("Origin",origin).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(on.substring(0,on.length()-1)+",\"userId\":\""+other+"\"}")).andExpect(status().isBadRequest());
        mvc.perform(put(base+"/permission").secure(true).header("Origin",origin).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(on)).andExpect(status().isNoContent());
        var assistantResponse=mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isOk()).andReturn();
        var manualResponse=mvc.perform(get("/api/finance/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isOk()).andReturn();
        assertEquals(mapper.readTree(manualResponse.getResponse().getContentAsString()),mapper.readTree(assistantResponse.getResponse().getContentAsString()));
        mvc.perform(get(base+"/expense-comparison").secure(true).cookie(otherCookie).param("asOf","2024-03-15")).andExpect(status().isForbidden());
        mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15").param("userId",other)).andExpect(status().isBadRequest());
        mvc.perform(put(base+"/permission").secure(true).header("Origin",origin).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(noTool)).andExpect(status().isNoContent());
        mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isForbidden());
        mvc.perform(get("/api/finance/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isOk());
        for(String blocked:new String[]{"{\"assistantEnabled\":false,\"toolEnabled\":true,\"scopeEnabled\":true}","{\"assistantEnabled\":true,\"toolEnabled\":true,\"scopeEnabled\":false}"}) {
            mvc.perform(put(base+"/permission").secure(true).header("Origin",origin).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(blocked)).andExpect(status().isNoContent());
            mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15")).andExpect(status().isForbidden());
        }
        // 恢复授权后的新汇总重新读取服务端当前数据，不接受客户端传入旧结果。
        mvc.perform(put(base+"/permission").secure(true).header("Origin",origin).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(on)).andExpect(status().isNoContent());
        var refreshed=mvc.perform(get(base+"/expense-comparison").secure(true).cookie(cookie).param("asOf","2024-03-15"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn();
        assertEquals(mapper.readTree(manualResponse.getResponse().getContentAsString()),mapper.readTree(refreshed.getResponse().getContentAsString()));
        mvc.perform(get("/prototype/finance-assistant-panel.js")).andExpect(status().isOk());
        mvc.perform(get("/prototype/finance-assistant-panel.css")).andExpect(status().isOk());
    }

    @Test void revocationWaitsForAnInProgressPermissionRead() throws Exception {
        String user=UUID.randomUUID().toString();
        try (Connection c=source.getConnection(); var p=c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
            p.setString(1,user); p.setString(2,user.replace("-", "")); p.setString(3,user.replace("-", "")+"a".repeat(32));
            p.setString(4,"hash"); p.setString(5,"ACTIVE"); p.setLong(6,0); p.executeUpdate();
        }
        var allowed=new com.invest.assistant.JdbcFinanceAssistant.Permission(true,true,true);
        financeAssistant.setPermission(user,allowed);
        var started=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try (Connection c=source.getConnection()) {
            c.setAutoCommit(false);
            try (var p=c.prepareStatement("SELECT user_id FROM assistant_finance_permission WHERE user_id=? FOR UPDATE")) {
                p.setString(1,user); try (var r=p.executeQuery()) { assertTrue(r.next()); }
            }
            var revoke=pool.submit(()->{ started.countDown(); financeAssistant.setPermission(user,new com.invest.assistant.JdbcFinanceAssistant.Permission(false,true,true)); return null; });
            assertTrue(started.await(2,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,()->revoke.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            c.commit();
            revoke.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertThrows(com.invest.assistant.JdbcFinanceAssistant.DeniedException.class,()->financeAssistant.compare(user,java.time.LocalDate.of(2024,3,15),null));
        } finally { pool.shutdownNow(); }
    }

    /** 合成数据和固定密钥仅用于测试，禁止应用于生产。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class LocalDependencies {
        /** 隔离数据只存在于测试类路径，按分钟生成可重放、无费用的合成快照。 */
        @Bean MarketFeed syntheticFeed() {
            return new MarketFeed() {
                @Override public boolean automatic() { return true; }
                @Override public Snapshot fetch(String market,String code,long now) {
                    boolean hk=market.equals("HK");
                    long minute=now-now%60;
                    return new Snapshot("隔离模拟源",minute,now,hk?"HKD":"CNY",
                            java.math.BigDecimal.valueOf(1000+minute/60%100,2),
                            hk?new java.math.BigDecimal("0.91"):java.math.BigDecimal.ONE,minute,
                            "模拟公告 · 业绩发布安排","https://example.invalid/"+market+"/"+code,minute);
                }
            };
        }

        @Bean DataSource dataSource() throws Exception {
            JdbcDataSource data = new JdbcDataSource();
            data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            try (Connection c = data.getConnection()) {
                RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            }
            return data;
        }
        @Bean DypnsSettings dypnsSettings() { return new DypnsSettings(true, "test", "test", "test", "test", 300, 60, 1000); }
        @Bean SmsVerificationGateway smsGateway() {
            return new SmsVerificationGateway() {
                public String send(String phone, SmsPurpose purpose, String id) { return id; }
                public boolean verify(String phone, String code, SmsPurpose purpose, String id) { return "123456".equals(code); }
            };
        }
    }

    @Test void cashflowChecksOriginSessionAndSubmissionVersion() throws Exception {
        String user = UUID.randomUUID().toString();
        try (var c = source.getConnection(); var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
            p.setString(1, user);
            p.setString(2, user.replace("-", ""));
            p.setString(3, user.replace("-", "") + "a".repeat(32));
            p.setString(4, "hash");
            p.setString(5, "ACTIVE");
            p.setLong(6, 0);
            p.executeUpdate();
        }
        var cookie = new javax.servlet.http.Cookie("__Host-invest_session", sessions.issue(user).token());
        String url = "/api/finance/cashflow";
        String origin = "https://invest.example.test";
        String id = UUID.randomUUID().toString();
        String path = url + "/categories/" + id;
        String body = """
                {"name":"工资","direction":"INCOME","revision":0,"active":true}
                """;
        mvc.perform(get(url).secure(true).param("month","2026-01")).andExpect(status().isUnauthorized());
        mvc.perform(put(path).secure(true).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(path).secure(true).cookie(cookie).header("Origin",origin)
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("{","{\"userId\":\"other\",")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path).secure(true).cookie(cookie).header("Origin",origin)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNoContent());
        String entryPath = url + "/entries/" + UUID.randomUUID();
        String entry = """
                {"name":"月薪","categoryId":"%s","amount":"99.12","occurredOn":"2026-01-31","revision":0}
                """.formatted(id);
        for (int expected : new int[]{204,409}) {
            mvc.perform(put(entryPath).secure(true).cookie(cookie).header("Origin",origin)
                    .contentType(MediaType.APPLICATION_JSON).content(entry)).andExpect(status().is(expected));
        }
        mvc.perform(get(url).secure(true).cookie(cookie).param("month","2026-01"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.income").value("99.12")).andExpect(jsonPath("$.entries.length()").value(1));
        mvc.perform(get(url).secure(true).cookie(cookie).param("month","2026-01").param("userId",user))
                .andExpect(status().isBadRequest());
    }

    /** 认证和请求白名单必须先于余额读写，错误响应不回显敏感参数。 */
    @Test void balanceRequestScopeAndCurrency() throws Exception {
        String user = UUID.randomUUID().toString();
        try (var c = source.getConnection(); var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
            p.setString(1,user);
            p.setString(2,user.replace("-",""));
            p.setString(3,user.replace("-","") + "a".repeat(32));
            p.setString(4,"hash");
            p.setString(5,"ACTIVE");
            p.setLong(6,0);
            p.executeUpdate();
        }
        var cookie = new javax.servlet.http.Cookie("__Host-invest_session",sessions.issue(user).token());
        String url = "/api/finance/balances";
        String path = url + "/accounts/" + UUID.randomUUID();
        String origin = "https://invest.example.test";
        String account = """
                {"kind":"CASH","name":"SyntheticBalancePrivate","currency":"CNY","start":"2024-02","end":"","bank":"","revision":0}
                """;
        mvc.perform(get(url).secure(true).param("month","2024-02")).andExpect(status().isUnauthorized());
        mvc.perform(get(url).secure(true).cookie(cookie).param("month","2024-02").param("userId",user))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path).secure(true).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(account))
                .andExpect(status().isForbidden());
        for (String invalid : new String[]{account.replace("CNY","HKD"),account.replace("{","{\"userId\":\"other\",")}) {
            mvc.perform(put(path).secure(true).cookie(cookie).header("Origin",origin)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(content().string(""));
        }
        mvc.perform(put(path).secure(true).cookie(cookie).header("Origin",origin)
                .contentType(MediaType.APPLICATION_JSON).content(account)).andExpect(status().isNoContent());
        String snapshot = """
                {"accountRevision":1,"previousRevision":0,"revision":0,"mode":"TOTAL","values":{"amount":"1234567.9123"},
                 "date":"2024-02-29","source":"SyntheticBalanceSource"}
                """;
        for (int expected : new int[]{204,409}) {
            mvc.perform(put(path + "/2024-02").secure(true).cookie(cookie).header("Origin",origin)
                    .contentType(MediaType.APPLICATION_JSON).content(snapshot))
                    .andExpect(status().is(expected)).andExpect(header().exists("X-Request-Id"));
        }
        mvc.perform(get(url).secure(true).cookie(cookie).param("month","2024-03"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.rows[0].status").value("PENDING"))
                .andExpect(jsonPath("$.rows[0].previous.total").value("1234567.9123"));

        // 复盘沿用本人会话，禁止外部身份与跨站写入。
        String review = "/api/finance/cashflow/reviews/2024-02";
        String overview = "/api/finance/cashflow/overview/2024-02-29";
        String body = """
                {"revision":0,"facts":"ReviewScopeTestPrivate","judgment":"","plan":""}
                """;
        mvc.perform(get(overview).secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(get(overview).secure(true).cookie(cookie).param("userId",user)).andExpect(status().isBadRequest());
        mvc.perform(put(review).secure(true).cookie(cookie).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(review).secure(true).cookie(cookie).header("Origin",origin)
                .contentType(MediaType.APPLICATION_JSON).content(body.replace("{","{\"userId\":\"other\",")))
                .andExpect(status().isBadRequest());
        for (int expected : new int[]{204,409}) {
            mvc.perform(put(review).secure(true).cookie(cookie).header("Origin",origin)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is(expected));
        }
        mvc.perform(get(overview).secure(true).cookie(cookie)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.review.facts").value("ReviewScopeTestPrivate"))
                .andExpect(jsonPath("$.assets").value("1234567.9123"));
    }
}
