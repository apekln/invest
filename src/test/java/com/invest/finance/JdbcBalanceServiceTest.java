package com.invest.finance;

import static org.junit.jupiter.api.Assertions.*;
import com.invest.finance.JdbcBalanceService.*;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 独立 H2 库和固定时钟，仅验证业务不变量，不连接真实账户。 */
class JdbcBalanceServiceTest {
    private final String alice = UUID.randomUUID().toString(), bob = UUID.randomUUID().toString();
    private final YearMonth dec = YearMonth.of(2024, 12), jan = dec.plusMonths(1);
    private final JdbcDataSource data = new JdbcDataSource();
    private JdbcBalanceService service;

    @BeforeEach void setup() throws Exception {
        data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (var c = data.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            for (String id : new String[]{alice,bob}) {
                try (var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                    p.setString(1,id);
                    p.setString(2,id.replace("-",""));
                    p.setString(3,id.replace("-","") + "a".repeat(32));
                    p.setString(4,"test");
                    p.setString(5,"ACTIVE");
                    p.setLong(6,0);
                    p.executeUpdate();
                }
            }
        }
        service = new JdbcBalanceService(data, Clock.fixed(Instant.parse("2025-03-01T02:00:00Z"), ZoneOffset.UTC));
    }

    /** 每个账户从 12 月起生效，便于检查跨年边界。 */
    private String create(Kind kind) throws Exception {
        String id = UUID.randomUUID().toString();
        service.saveAccount(alice, new Account(id, kind, "合成账户", kind == Kind.BANK ? "测试银行" : null, dec, null, 0));
        return id;
    }

    private Confirmation input(Mode mode, Map<String,String> values, YearMonth month, int revision, int previous) {
        return new Confirmation(1, revision, previous, mode, values, month.atEndOfMonth(), "模拟对账");
    }

    /** 只带相邻月份，确认前不汇总；上月修改使带出表单过期。 */
    @Test void carryForwardIsNotAConfirmation() throws Exception {
        String id = create(Kind.BANK);
        assertTrue(service.view(alice, dec.minusMonths(1)).rows().isEmpty());
        assertEquals(1, service.view(alice, dec).missing());
        service.confirm(alice, id, dec, input(Mode.TOTAL, Map.of("amount","10"), dec,0,0));
        var pending = service.view(alice, jan);
        assertEquals(1, pending.pending());
        assertNull(pending.assets());
        assertNull(pending.net());
        assertEquals("10", pending.rows().get(0).previous().total());
        assertEquals(1, service.view(alice, jan.plusMonths(1)).missing());
        service.confirm(alice, id, dec, input(Mode.TOTAL, Map.of("amount","12"),dec,1,0));
        assertThrows(Conflict.class, () -> service.confirm(alice,id,jan,input(Mode.TOTAL,Map.of("amount","10"),jan,0,1)));
        service.confirm(alice,id,jan,input(Mode.TOTAL,Map.of("amount","0"),jan,0,2));
        assertEquals("0", service.view(alice,jan).net());
        assertEquals("12", service.view(alice,dec).assets());
        assertThrows(Conflict.class, () -> service.saveAccount(alice, new Account(id,Kind.BANK,"合成账户","测试银行",dec,dec,1)));
    }

    /** 总额、证券明细、平台基金和负债组成必须互斥；小数以十进制精确加总。 */
    @Test void componentSetsAndRevisionHistory() throws Exception {
        String broker = create(Kind.SECURITIES), wallet = create(Kind.ALIPAY), loan = create(Kind.LOAN);
        var detail = Map.of("cash","20000","holding","80000","fund","10000");
        service.confirm(alice,broker,dec,input(Mode.DETAIL,detail,dec,0,0));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,broker,dec,input(Mode.TOTAL,detail,dec,1,0)));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,wallet,dec,input(Mode.DETAIL,detail,dec,0,0)));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,loan,dec,input(Mode.DEBT,Map.of("principal","50"),dec,0,0)));
        service.confirm(alice,wallet,dec,input(Mode.DETAIL,Map.of("cash","23.10","fund","0.20"),dec,0,0));
        assertNull(service.view(alice,dec).net());
        service.confirm(alice,loan,dec,input(Mode.DEBT,Map.of("principal","50","interest","1.2"),dec,0,0));
        assertEquals("109972.1", service.view(alice,dec).net());
        service.confirm(alice,broker,dec,input(Mode.TOTAL,Map.of("amount","120000"),dec,1,0));
        assertEquals("119972.1", service.view(alice,dec).net());
        try (var c = data.getConnection(); var p = c.prepareStatement(
                "SELECT balance_mode FROM balance_snapshot WHERE user_id=? AND account_id=? ORDER BY revision")) {
            p.setString(1,alice);
            p.setString(2,broker);
            try (var rows = p.executeQuery()) {
                assertTrue(rows.next()); assertEquals("DETAIL", rows.getString(1));
                assertTrue(rows.next()); assertEquals("TOTAL", rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }

    /** 越权、日期越界、负数、重复提交及修改旧版本均不得写入。 */
    @Test void ownershipDatesAndPrecision() throws Exception {
        String id = create(Kind.CASH);
        var first = input(Mode.TOTAL,Map.of("amount","100"),dec,0,0);
        assertThrows(Conflict.class, () -> service.confirm(bob,id,dec,first));
        assertTrue(service.view(bob,dec).rows().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,id,jan,first));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,id,jan.plusMonths(2),
                input(Mode.TOTAL,Map.of("amount","0"),jan.plusMonths(2),0,0)));
        for (String raw : new String[]{"-1","0.000000001","1e8",""}) {
            assertThrows(IllegalArgumentException.class, () -> service.confirm(alice,id,dec,input(Mode.TOTAL,Map.of("amount",raw),dec,0,0)));
        }
        service.confirm(alice,id,dec,first);
        assertThrows(Conflict.class, () -> service.confirm(alice,id,dec,first));
        String fund = create(Kind.FUND);
        service.confirm(alice,fund,dec,new Confirmation(1,0,0,Mode.TOTAL,Map.of("amount","9"),dec.atDay(1),"核对"));
        assertTrue(service.view(alice,dec).mixedDates());
        assertNull(service.view(alice,dec).net());
        assertEquals("109", service.view(alice,dec).assets());
    }

    /** 两个窗口同时首次确认同一账户，只有一次可以成功。 */
    @Test void parallelConfirmationsAreSerialized() throws Exception {
        String id = create(Kind.WECHAT);
        var pool = Executors.newFixedThreadPool(2);
        var barrier = new CyclicBarrier(2);
        java.util.concurrent.Callable<Boolean> save = () -> {
            barrier.await(5,TimeUnit.SECONDS);
            try {
                service.confirm(alice,id,dec,input(Mode.TOTAL,Map.of("amount","123"),dec,0,0));
                return true;
            } catch (Conflict expected) { return false; }
        };
        try {
            var left = pool.submit(save);
            var right = pool.submit(save);
            assertNotEquals(left.get(8,TimeUnit.SECONDS),right.get(8,TimeUnit.SECONDS));
            assertEquals(1,service.view(alice,dec).rows().get(0).current().revision());
        } finally { pool.shutdownNow(); }
    }

    /** 概览使用与余额相同的数据源，以固定时钟验证截止日及缺项。 */
    private JdbcMonthlyReviewService reviews(JdbcCashflowService cash) {
        var clock = Clock.fixed(Instant.parse("2025-03-01T02:00:00Z"), ZoneOffset.UTC);
        return new JdbcMonthlyReviewService(data, cash, service, clock);
    }

    @Test void overviewSeparatesMissingSkippedAndLaterBalances() throws Exception {
        var cash = new JdbcCashflowService(data);
        var reviews = reviews(cash);
        String account = create(Kind.CASH);
        service.confirm(alice,account,dec,input(Mode.TOTAL,Map.of("amount","500"),dec,0,0));
        var empty = reviews.view(alice,dec.atDay(1));
        assertNull(empty.income());
        assertNull(empty.expense());
        assertNull(empty.surplus());
        assertNull(empty.assets());
        assertEquals(1,empty.missing());
        String pay = cash.addCategory(alice,CashDirection.INCOME,"薪资");
        String food = cash.addCategory(alice,CashDirection.EXPENSE,"餐饮");
        String rent = cash.addCategory(alice,CashDirection.EXPENSE,"房租");
        String rule = cash.addFixed(alice,pay,"月薪",new java.math.BigDecimal("3000"),dec,25);
        cash.adjustFixed(alice,rule,1,dec,JdbcCashflowService.Adjustment.SKIP,null,"未到账");
        cash.addSingle(alice,food,"午餐",new java.math.BigDecimal("10.25"),dec.atDay(3));
        cash.addSingle(alice,rent,"租金",new java.math.BigDecimal("30.75"),dec.atDay(15));
        var early = reviews.view(alice,dec.atDay(4));
        assertEquals("0",early.income());
        assertEquals("-10.25",early.surplus());
        assertEquals("100.00",early.categories().get(0).percent());
        var end = reviews.view(alice,dec.atEndOfMonth());
        assertEquals("41",end.expense());
        assertEquals("500",end.net());
        assertEquals(java.util.Set.of("25.00","75.00"),end.categories().stream()
                .map(JdbcMonthlyReviewService.Category::percent).collect(java.util.stream.Collectors.toSet()));
        assertTrue(reviews.view(bob,dec.atEndOfMonth()).categories().isEmpty());
    }

    /** 复盘只读本人月份，空内容和旧版本不能覆盖原文。 */
    @Test void monthlyReviewIsVersionedAndScoped() throws Exception {
        var reviews = reviews(new JdbcCashflowService(data));
        assertThrows(IllegalArgumentException.class, () -> reviews.save(alice,dec,0," ","",""));
        assertThrows(IllegalArgumentException.class, () -> reviews.save(alice,dec,0,"x".repeat(2001),"",""));
        assertThrows(IllegalArgumentException.class, () -> reviews.save(alice,jan.plusMonths(3),0,"test","",""));
        reviews.save(alice,dec,0,"SyntheticPrivateReview","","");
        assertNull(reviews.view(bob,dec.atDay(1)).review());
        assertNull(reviews.view(alice,jan.atDay(1)).review());
        assertThrows(JdbcCashflowService.Conflict.class, () -> reviews.save(alice,dec,0,"overwrite","",""));
        reviews.save(alice,dec,1,"修订","判断","计划");
        var current = reviews.view(alice,dec.atDay(1)).review();
        assertEquals(2,current.revision());
        assertEquals("计划",current.plan());
        try (var c = data.getConnection(); var p = c.prepareStatement(
                "SELECT facts FROM finance_month_review WHERE user_id=? AND revision=1")) {
            p.setString(1,alice);
            try (var r = p.executeQuery()) {
                assertTrue(r.next());
                assertEquals("SyntheticPrivateReview",r.getString(1));
            }
        }
    }
}
