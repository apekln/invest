package com.invest.web;

import com.invest.auth.JdbcSessionManager;
import com.invest.finance.JdbcExpenseComparison;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 实验性只读接口，身份仅取自服务端有效会话。 */
@RestController
@ConditionalOnProperty(name = "invest.auth.experimental-web.enabled", havingValue = "true")
public final class ExpenseComparisonController {
    private static final Logger LOG = LoggerFactory.getLogger(ExpenseComparisonController.class);
    private final JdbcSessionManager sessions;
    private final JdbcExpenseComparison comparison;
    private final Clock clock;

    public ExpenseComparisonController(JdbcSessionManager sessions, JdbcExpenseComparison comparison, Clock clock) {
        this.sessions = sessions; this.comparison = comparison; this.clock = clock;
    }

    @GetMapping("/api/finance/expense-comparison")
    public ResponseEntity<?> compare(@RequestParam MultiValueMap<String, String> params, HttpServletRequest request) {
        long start = System.nanoTime();
        String requestId = UUID.randomUUID().toString();
        HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
        String failure = "none";
        Object result = null;
        try {
            if (!request.isSecure()) status = HttpStatus.FORBIDDEN;
            else {
                var user = sessions.authenticate(SessionCookie.read(request));
                if (user.isEmpty()) status = HttpStatus.UNAUTHORIZED;
                else {
                    LocalDate asOf = parseDate(params);
                    String category = one(params, "categoryId", false);
                    if (category != null && !UUID.fromString(category).toString().equals(category)) throw new IllegalArgumentException();
                    result = comparison.compare(user.get(), asOf, category);
                    status = HttpStatus.OK;
                }
            }
        } catch (JdbcExpenseComparison.CategoryUnavailableException e) {
            status = HttpStatus.NOT_FOUND;
        } catch (IllegalArgumentException e) {
            status = HttpStatus.BAD_REQUEST;
        } catch (SQLException | RuntimeException e) {
            failure = e.getClass().getSimpleName();
        }
        LOG.info("expense comparison requestId={} status={} elapsedMs={} failure={}", requestId,
                status.value(), (System.nanoTime() - start) / 1_000_000, failure);
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Request-Id", requestId).body(result);
    }

    LocalDate parseDate(MultiValueMap<String, String> params) {
        if (params.keySet().stream().anyMatch(k -> !k.equals("asOf") && !k.equals("categoryId"))) throw new IllegalArgumentException();
        String text = one(params, "asOf", true);
        if (!text.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException();
        try {
            LocalDate date = LocalDate.parse(text);
            if (date.minusMonths(1).getYear() < 1000 || date.isAfter(LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")))))
                throw new IllegalArgumentException();
            return date;
        } catch (DateTimeParseException e) { throw new IllegalArgumentException(); }
    }

    static String one(MultiValueMap<String, String> params, String key, boolean required) {
        List<String> values = params.get(key);
        if (values == null && !required) return null;
        if (values == null || values.size() != 1 || values.get(0).isBlank()) throw new IllegalArgumentException();
        return values.get(0);
    }
}
