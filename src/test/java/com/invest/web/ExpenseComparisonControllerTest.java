package com.invest.web;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.invest.auth.JdbcSessionManager;
import com.invest.finance.JdbcExpenseComparison;
import com.invest.finance.JdbcCashflowService;
import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ExpenseComparisonControllerTest {
    @Test void databaseFailureDoesNotLeakDetails() throws Exception {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenThrow(new SQLException("private database information"));
        JdbcSessionManager sessions = new JdbcSessionManager(source, Clock.systemUTC(), new SecureRandom(), 60);
        JdbcExpenseComparison comparison = new JdbcExpenseComparison(source, new JdbcCashflowService(source));
        var mvc = MockMvcBuilders.standaloneSetup(new ExpenseComparisonController(sessions, comparison,
                Clock.fixed(Instant.parse("2024-03-16T00:00:00Z"), ZoneOffset.UTC))).build();
        mvc.perform(get("/api/finance/expense-comparison").secure(true)
                .cookie(new Cookie("__Host-invest_session", "A".repeat(43))).param("asOf", "2024-03-15"))
                .andExpect(status().isServiceUnavailable()).andExpect(content().string(""))
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(source, times(1)).getConnection();
    }
}
