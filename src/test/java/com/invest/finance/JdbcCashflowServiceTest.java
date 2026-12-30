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

    @BeforeEach void setup() throws Exception {
        var data=new JdbcDataSource();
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
        service.changeFixedFrom(alice,rule,YearMonth.of(2026,7),d("3200"),10);
        service.setMonthlyOverride(alice,rule,YearMonth.of(2026,8),false,d("2900"),"减免");
        service.setMonthlyOverride(alice,rule,YearMonth.of(2026,9),true,null,"本月未发生");
        eq("3000",service.summarize(alice,LocalDate.of(2026,6,1)).expense());
        eq("3200",service.summarize(alice,LocalDate.of(2026,7,1)).expense());
        eq("2900",service.summarize(alice,LocalDate.of(2026,8,1)).expense());
        eq("0",service.summarize(alice,LocalDate.of(2026,9,1)).expense());
        eq("3200",service.summarize(alice,LocalDate.of(2026,10,1)).expense());
        assertThrows(IllegalArgumentException.class,()->service.changeFixedFrom(alice,rule,YearMonth.of(2026,7),d("3300"),10));
    }

    @Test void validatesUserScopeRequiredFieldsAndPrecision() throws Exception {
        String category=service.addCategory(alice,CashDirection.EXPENSE,"其他");
        assertThrows(IllegalArgumentException.class,()->service.addSingle(bob,category,"物品",d("1"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addSingle(alice,category,"  ",d("1"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addSingle(alice,category,"物品",d("0.000000001"),LocalDate.of(2026,1,1)));
        assertThrows(IllegalArgumentException.class,()->service.addFixed(alice,category,"房租",d("1"),YearMonth.of(2026,1),32));
    }
}
