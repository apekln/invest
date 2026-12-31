package com.invest.finance;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JdbcExpenseComparisonTest {
    private JdbcDataSource source;
    private JdbcCashflowService cash;
    private JdbcExpenseComparison comparison;
    private final String alice = UUID.randomUUID().toString(), bob = UUID.randomUUID().toString();
    private String food, housing, income, foreign;

    @BeforeEach void setup() throws Exception {
        source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (Connection c = source.getConnection()) {
            RunScript.execute(c, new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            for (String user : new String[]{alice, bob}) try (var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                p.setString(1,user); p.setString(2,user.replace("-", "")); p.setString(3,user.replace("-", "")+"a".repeat(32));
                p.setString(4,"hash"); p.setString(5,"ACTIVE"); p.setLong(6,0); p.executeUpdate();
            }
        }
        cash = new JdbcCashflowService(source); comparison = new JdbcExpenseComparison(source,cash);
        food=cash.addCategory(alice,CashDirection.EXPENSE,"餐饮");
        housing=cash.addCategory(alice,CashDirection.EXPENSE,"居住");
        income=cash.addCategory(alice,CashDirection.INCOME,"工资");
        foreign=cash.addCategory(bob,CashDirection.EXPENSE,"餐饮");
    }
    private static BigDecimal d(String v) { return new BigDecimal(v); }
    private static void amount(String expected, String actual) { assertEquals(0,d(expected).compareTo(d(actual))); }

    @Test void comparesFixedAndSingleWithLeapMonthAndCategory() throws Exception {
        cash.addFixed(alice,housing,"房租",d("3000"),YearMonth.of(2024,1),10);
        cash.addSingle(alice,food,"餐饮",d("120"),LocalDate.of(2024,3,15));
        cash.addSingle(alice,food,"次月外",d("20"),LocalDate.of(2024,4,1));
        cash.addSingle(bob,foreign,"餐饮",d("9999"),LocalDate.of(2024,3,2));
        var r=comparison.compare(alice,LocalDate.of(2024,3,31),null);
        assertEquals("2024-02-29",r.previous().end()); amount("3120",r.current().amount()); amount("3000",r.previous().amount());
        amount("120",r.deltaAmount()); assertEquals("4.00",r.deltaPercent()); assertEquals(2,r.categories().size());
        var filtered=comparison.compare(alice,LocalDate.of(2024,3,31),food);
        amount("120",filtered.current().amount()); assertNull(filtered.previous().amount());
        assertEquals("MISSING_PERIOD",filtered.percentStatus()); assertNull(filtered.deltaAmount());
        assertEquals("2023-02-28",comparison.compare(alice,LocalDate.of(2023,3,31),null).previous().end());
    }

    @Test void skippedRuleIsExplicitZeroAndInactiveCategoryRemainsQueryable() throws Exception {
        String rule=cash.addFixed(alice,housing,"房租",d("3000"),YearMonth.of(2024,1),10);
        cash.adjustFixed(alice,rule,1,YearMonth.of(2024,2),JdbcCashflowService.Adjustment.SKIP,null,"未发生");
        try(Connection c=source.getConnection(); var p=c.prepareStatement("UPDATE cash_category SET active=0 WHERE id=?")) {p.setString(1,housing);p.executeUpdate();}
        var r=comparison.compare(alice,LocalDate.of(2024,3,15),housing);
        assertEquals("RECORDED",r.previous().status()); amount("0",r.previous().amount()); amount("3000",r.deltaAmount());
        assertEquals("ZERO_BASE",r.percentStatus()); assertNull(r.deltaPercent());
        assertFalse(r.categories().stream().filter(i->i.id().equals(housing)).findFirst().orElseThrow().active());
        cash.adjustFixed(alice,rule,2,YearMonth.of(2024,3),JdbcCashflowService.Adjustment.ADJUST,d("2900"),"调整");
        amount("2900",comparison.compare(alice,LocalDate.of(2024,3,15),housing).current().amount());
    }

    @Test void rejectsForeignIncomeAndUnknownCategories() {
        for(String category:new String[]{foreign,income,UUID.randomUUID().toString()})
            assertThrows(JdbcExpenseComparison.CategoryUnavailableException.class,()->comparison.compare(alice,LocalDate.of(2024,3,15),category));
        assertThrows(IllegalArgumentException.class,()->comparison.compare(alice,LocalDate.of(2024,3,15),"bad"));
    }
    @Test void sameTransactionDoesNotSeeInterveningWrite() throws Exception {
        cash.addSingle(alice,food,"上期",d("50"),LocalDate.of(2024,2,10));
        try (Connection c=source.getConnection()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            cash.summarizeOnConnection(c,alice,LocalDate.of(2024,3,15));
            cash.addSingle(alice,food,"并发新增",d("100"),LocalDate.of(2024,2,11));
            amount("50",cash.summarizeOnConnection(c,alice,LocalDate.of(2024,2,15)).summary().expense().toPlainString());
            c.commit();
        }
        amount("150",comparison.compare(alice,LocalDate.of(2024,3,15),null).previous().amount());
    }
}
