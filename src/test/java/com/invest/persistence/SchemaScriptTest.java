package com.invest.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.Test;

/** H2 验证脚本组合的基本一致性；不能替代 MySQL 实测。 */
class SchemaScriptTest {
    @Test
    void experimentalInitAndIncrementalScriptsHaveSameColumns() throws Exception {
        try (Connection fresh = open(); Connection upgrade = open()) {
            run(fresh, "init-experimental.sql");
            run(upgrade, "001-trade-ledger.sql");
            run(upgrade, "003-trade-audit-experimental.sql");
            run(upgrade, "004-trade-version-audit-experimental.sql");
            run(upgrade, "005-auth-experimental.sql");
            run(upgrade, "006-dypns-requests-experimental.sql");
            run(upgrade, "007-session-experimental.sql");
            run(upgrade, "008-password-throttle-experimental.sql");
            run(upgrade, "009-cashflow-experimental.sql");
            run(upgrade, "010-assistant-permission-experimental.sql");
            run(upgrade, "011-cash-revision-experimental.sql");
            run(upgrade, "012-fixed-history-experimental.sql");
            // 账户及余额历史也需覆盖新建和逐版升级路径。
            run(upgrade, "013-monthly-balance-experimental.sql");
            run(upgrade, "014-monthly-review-experimental.sql");
            run(upgrade, "015-investment-experimental.sql");
            run(upgrade, "016-research-experimental.sql");
            for (String table : List.of("INVEST_SNAPSHOT", "INVEST_REPORT", "INVEST_BOOK", "INVEST_FILL", "INVEST_RECORD", "INVEST_T_LEG", "FINANCE_MONTH_REVIEW", "BALANCE_ACCOUNT", "BALANCE_SNAPSHOT", "CASH_FIXED_HISTORY", "CASH_REVISION", "LEDGER_SCOPE", "LEDGER_TRADE", "LEDGER_TRADE_AUDIT", "AUTH_USER", "AUTH_CHALLENGE", "AUTH_SMS_GUARD", "AUTH_SMS_REQUEST", "AUTH_SESSION", "AUTH_LOGIN_THROTTLE", "CASH_CATEGORY", "CASH_FIXED_RULE", "CASH_FIXED_VERSION", "CASH_FIXED_OVERRIDE", "CASH_SINGLE_ENTRY", "ASSISTANT_FINANCE_PERMISSION")) {
                assertEquals(columns(fresh, table), columns(upgrade, table), table);
            }
        }
    }

    private Connection open() throws Exception {
        return DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
    }

    private void run(Connection connection, String name) throws Exception {
        String sql = Files.readString(Path.of("docs", "sql", name));
        RunScript.execute(connection, new StringReader(sql));
    }

    private List<String> columns(Connection connection, String table) throws Exception {
        List<String> result = new ArrayList<>();
        try (ResultSet rs = connection.getMetaData().getColumns(null, "PUBLIC", table, null)) {
            while (rs.next()) {
                result.add(rs.getString("COLUMN_NAME") + ":" + rs.getInt("DATA_TYPE") + ":"
                        + rs.getInt("COLUMN_SIZE") + ":" + rs.getInt("DECIMAL_DIGITS") + ":"
                        + rs.getInt("NULLABLE") + ":" + rs.getString("COLUMN_DEF"));
            }
        }
        return result;
    }
}
