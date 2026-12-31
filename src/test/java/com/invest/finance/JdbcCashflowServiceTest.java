package com.invest.finance;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcCashflowServiceTest {
    private final String alice=UUID.randomUUID().toString(), bob=UUID.randomUUID().toString();
    private JdbcCashflowService service;
    private JdbcDataSource data;

    @BeforeEach void setup() throws Exception {
        data=new JdbcDataSource();
        data.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try(Connection c=data.getConnection()) {
            RunScript.execute(c,new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            for(String user:new String[]{alice,bob}) try(PreparedStatement p=c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                p.setString(1,user);p.setString(2,user.replace("-", ""));p.setString(3,user.replace("-","")+"a".repeat(32));p.setString(4,"test-hash");p.setString(5,"ACTIVE");p.setLong(6,0);p.executeUpdate();
            }
        }
        service=new JdbcCashflowService(data);
    }
    private static BigDecimal d(String value){return new BigDecimal(value);}
    private static void eq(String expected,BigDecimal actual){assertEquals(0,d(expected).compareTo(actual));}

    @Test void fixedAndSingleEntriesSupportAsOfAndCategoryBreakdown() throws Exception {
        String salary=service.addCategory(alice,CashDirection.INCOME,"工资");
        String housing=service.addCategory(alice,CashDirection.EXPENSE,"居住");
        String food=service.addCategory(alice,CashDirection.EXPENSE,"餐饮");
        service.addFixed(alice,salary,"月工资",d("8000"),YearMonth.of(2026,1),25);
        service.addFixed(alice,housing,"房租",d("3000"),YearMonth.of(2026,1),10);
        service.addSingle(alice,food,"午餐",d("120"),LocalDate.of(2026,3,12));
        service.addSingle(alice,food,"晚餐",d("200"),LocalDate.of(2026,3,20));
        CashSummary summary=service.summarize(alice,LocalDate.of(2026,3,15));
        eq("8000",summary.income()); eq("3120",summary.expense()); eq("4880",summary.balance());
        eq("3000",summary.expenseByCategory().get(housing));eq("120",summary.expenseByCategory().get(food));
        assertTrue(service.summarize(bob,LocalDate.of(2026,3,15)).expenseByCategory().isEmpty());
    }

    @Test void versionsAndMonthlyOverridePreserveOtherMonths() throws Exception {
        String category=service.addCategory(alice,CashDirection.EXPENSE,"居住");
        String rule=service.addFixed(alice,category,"房租",d("3000"),YearMonth.of(2026,1),10);
        service.reviseFixed(alice,rule,1,YearMonth.of(2026,7),null,d("3200"),10);
        service.adjustFixed(alice,rule,2,YearMonth.of(2026,8),JdbcCashflowService.Adjustment.ADJUST,d("2900"),"减免");
        service.adjustFixed(alice,rule,3,YearMonth.of(2026,9),JdbcCashflowService.Adjustment.SKIP,null,"本月未发生");
        eq("3000",service.summarize(alice,LocalDate.of(2026,6,1)).expense());
        eq("3200",service.summarize(alice,LocalDate.of(2026,7,1)).expense());
        eq("2900",service.summarize(alice,LocalDate.of(2026,8,1)).expense());
        eq("0",service.summarize(alice,LocalDate.of(2026,9,1)).expense());
        eq("3200",service.summarize(alice,LocalDate.of(2026,10,1)).expense());
        assertThrows(IllegalArgumentException.class,()->service.reviseFixed(alice,rule,4,YearMonth.of(2026,7),null,d("3300"),10));
    }

    @Test void validatesUserScopeRequiredFieldsAndPrecision() throws Exception {
        String category=service.addCategory(alice,CashDirection.EXPENSE,"其他");
        assertThrows(IllegalArgumentException.class,()->service.addSingle(bob,category,"物品",d("1"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addSingle(alice,category,"  ",d("1"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addSingle(alice,category,"物品",d("0.000000001"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addFixed(alice,category,"房租",d("1"),YearMonth.of(2026,1),32));
    }

    @Test void revisionsPreserveHistoryAndProtectOwnership() throws Exception {
        var march = YearMonth.of(2026, 3);
        String id = UUID.randomUUID().toString();
        String category = service.addCategory(alice, CashDirection.EXPENSE, "餐饮");
        var first = new JdbcCashflowService.Entry(id, category, "午餐", "12.34567891", march.atDay(1), "备注", 0);
        service.saveEntry(alice, first);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.saveEntry(alice, first));
        assertThrows(IllegalArgumentException.class, () -> service.saveEntry(bob, first));
        assertTrue(service.view(bob, march).entries().isEmpty());
        var disabled = new JdbcCashflowService.Category(category, CashDirection.EXPENSE, "饮食", false, 1);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.saveCategory(bob, disabled));
        service.saveCategory(alice, disabled);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.saveCategory(alice, disabled));
        assertThrows(IllegalArgumentException.class, () -> service.addSingle(alice, category, "晚餐", d("1"), march.atDay(2)));
        assertEquals("12.34567891", service.view(alice, march).expense());
        var revised = new JdbcCashflowService.Entry(id, category, "晚餐", "20", march.plusMonths(1).atDay(1), null, 1);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.saveEntry(bob, revised));
        service.saveEntry(alice, revised);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.saveEntry(alice, revised));
        assertTrue(service.view(alice, march).entries().isEmpty());
        assertEquals("20", service.view(alice, march.plusMonths(1)).expense());
        try (var c = data.getConnection(); var p = c.prepareStatement(
                "SELECT name,note,amount FROM cash_revision WHERE user_id=? ORDER BY entity_kind")) {
            p.setString(1, alice);
            try (var r = p.executeQuery()) {
                assertTrue(r.next());
                assertEquals("餐饮", r.getString(1));
                assertTrue(r.next());
                assertEquals("午餐", r.getString(1));
                assertEquals("备注", r.getString(2));
                eq("12.34567891", r.getBigDecimal(3));
                assertFalse(r.next());
            }
        }
    }

    @Test void concurrentEditsOnlyCommitOneRevision() throws Exception {
        String cat = service.addCategory(alice, CashDirection.INCOME, "工资");
        var day = LocalDate.of(2026, 3, 10);
        String id = service.addSingle(alice, cat, "月薪", d("100"), day);
        String foreign = service.addCategory(bob, CashDirection.INCOME, "其他");
        // 插入快照之后目标分类校验失败，后续同版本修订仍应成功。
        assertThrows(IllegalArgumentException.class, () -> service.saveEntry(alice,
                new JdbcCashflowService.Entry(id, foreign, "月薪", "101", day, null, 1)));
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Boolean> edit = () -> {
            barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
            try {
                service.saveEntry(alice, new JdbcCashflowService.Entry(id, cat, "月薪", "105", day, null, 1));
                return true;
            } catch (JdbcCashflowService.Conflict e) { return false; }
        };
        try {
            var a = pool.submit(edit);
            var b = pool.submit(edit);
            assertNotEquals(a.get(8, java.util.concurrent.TimeUnit.SECONDS), b.get(8, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, service.view(alice, YearMonth.from(day)).entries().get(0).revision());
        } finally { pool.shutdownNow(); }
    }

    @Test void fixedDayClampsAndChangesAfterShanghaiMidnight() throws Exception {
        var feb = YearMonth.of(2024, 2);
        var category = service.addCategory(alice, CashDirection.INCOME, "工资");
        service.addFixed(alice, category, "月薪", d("500"), feb, 31);
        var instant = java.time.Instant.parse("2024-02-29T15:59:59Z");
        var clock = java.time.Clock.fixed(instant, java.time.ZoneOffset.UTC);
        var before = new JdbcCashflowService(data, clock).view(alice, feb).fixed().get(0);
        assertEquals(feb.atEndOfMonth(), before.due());
        assertEquals("EXPECTED", before.status());
        var after = new JdbcCashflowService(data, java.time.Clock.offset(clock, java.time.Duration.ofSeconds(1)));
        assertEquals("AUTO", after.view(alice, feb).fixed().get(0).status());
        assertEquals(LocalDate.of(2025,2,28), after.view(alice, feb.plusYears(1)).fixed().get(0).due());
        eq("500", after.summarize(alice, feb.atDay(1)).income());
        eq("500", after.summarize(alice, feb.atEndOfMonth()).income());
    }

    @Test void pendingInvestmentsNeverCountAsExpenseOrEvidence() throws Exception {
        var month = YearMonth.of(2025, 2);
        String category = service.addCategory(alice, CashDirection.EXPENSE, "定投");
        String id = UUID.randomUUID().toString();
        var plan = new JdbcCashflowService.FixedPlan(id, category, "基金", d("300"), month, month, 30, true);
        service.createFixed(alice, plan);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.createFixed(alice, plan));
        assertThrows(IllegalArgumentException.class, () -> service.createFixed(bob, plan));
        var view = service.view(alice, month);
        assertEquals("PENDING", view.fixed().get(0).status());
        assertNull(view.fixed().get(0).effective());
        assertEquals("0", view.expense());
        assertTrue(service.view(alice, month.plusMonths(1)).fixed().isEmpty());
        assertEquals("NO_RECORDS", new JdbcExpenseComparison(data, service)
                .compare(alice, month.atEndOfMonth(), category).current().status());
        assertThrows(IllegalArgumentException.class, () -> service.adjustFixed(alice, id, 1, month,
                JdbcCashflowService.Adjustment.ADJUST, d("10"), "错误调整"));
    }

    @Test void exceptionsRetainAuditAndCannotBeTruncatedByNewVersion() throws Exception {
        var jan = YearMonth.of(2025, 1);
        var mar = jan.plusMonths(2);
        String category = service.addCategory(alice, CashDirection.EXPENSE, "居住");
        String id = service.addFixed(alice, category, "房租", d("100"), jan, 15);
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.reviseFixed(bob, id, 1, mar, null, d("80"), 10));
        assertThrows(IllegalArgumentException.class, () -> service.adjustFixed(alice, id, 1, jan.minusMonths(1),
                JdbcCashflowService.Adjustment.SKIP, null, "尚未生效"));
        service.adjustFixed(alice, id, 1, mar, JdbcCashflowService.Adjustment.SKIP, null, "免租");
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.reviseFixed(alice, id, 2, jan, jan, d("100"), 15));
        assertThrows(JdbcCashflowService.Conflict.class, () -> service.adjustFixed(alice, id, 1, mar,
                JdbcCashflowService.Adjustment.RESTORE, null, null));
        service.reviseFixed(alice, id, 2, mar, mar, d("150"), 11);
        assertFalse(service.view(alice, jan).fixed().get(0).latest());
        assertEquals("SKIPPED", service.view(alice, mar).fixed().get(0).status());
        service.adjustFixed(alice, id, 3, mar, JdbcCashflowService.Adjustment.ADJUST, d("50"), "部分免租");
        assertEquals("50", service.view(alice, mar).expense());
        service.adjustFixed(alice, id, 4, mar, JdbcCashflowService.Adjustment.RESTORE, null, null);
        assertEquals("150", service.view(alice, mar).expense());
        assertEquals("100", service.view(alice, jan).expense());
        assertTrue(service.view(alice, mar.plusMonths(1)).fixed().isEmpty());
        try (var c = data.getConnection(); var p = c.prepareStatement(
                "SELECT operation,reason,override_amount FROM cash_fixed_history WHERE user_id=? ORDER BY revision")) {
            p.setString(1, alice);
            try (var r = p.executeQuery()) {
                assertTrue(r.next()); assertEquals("SKIP", r.getString(1));
                assertTrue(r.next()); assertEquals("VERSION", r.getString(1));
                assertTrue(r.next()); assertEquals("免租", r.getString(2));
                assertTrue(r.next()); assertEquals("部分免租", r.getString(2)); eq("50", r.getBigDecimal(3));
                assertFalse(r.next());
            }
        }
    }

    @Test void concurrentVersionAndOverrideShareOneRevision() throws Exception {
        var jan = YearMonth.of(2026, 1);
        String category = service.addCategory(alice, CashDirection.INCOME, "工资");
        String id = service.addFixed(alice, category, "月薪", d("200"), jan, 15);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        try {
            var version = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    service.reviseFixed(alice, id, 1, jan.plusMonths(1), null, d("300"), 16);
                    return true;
                } catch (JdbcCashflowService.Conflict e) { return false; }
            });
            var change = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    service.adjustFixed(alice, id, 1, jan, JdbcCashflowService.Adjustment.SKIP, null, "延迟");
                    return true;
                } catch (JdbcCashflowService.Conflict e) { return false; }
            });
            assertNotEquals(version.get(8, java.util.concurrent.TimeUnit.SECONDS), change.get(8, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, service.view(alice, jan).fixed().get(0).revision());
        } finally { pool.shutdownNow(); }
    }
}
