package com.invest.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.invest.auth.JdbcSessionManager;
import com.invest.finance.CashDirection;
import com.invest.finance.JdbcCashflowService;
import com.invest.finance.JdbcMonthlyReviewService;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.DateTimeException;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

/** 本人收支管理。拒绝额外字段，避免把客户端身份、金额截断或缺省版本带入写入。 */
@RestController
@RequestMapping("/api/finance/cashflow")
@ConditionalOnProperty(name = "invest.auth.experimental-web.enabled", havingValue = "true")
public final class CashflowController {
    private static final Logger LOG = LoggerFactory.getLogger(CashflowController.class);
    private final JdbcSessionManager sessions;
    private final JdbcCashflowService cash;
    private final JdbcMonthlyReviewService reviews;
    private final String origin;

    public CashflowController(JdbcSessionManager sessions, JdbcCashflowService cash, JdbcMonthlyReviewService reviews,
                              @Value("${invest.auth.allowed-origin:}") String origin) {
        this.sessions = sessions;
        this.cash = cash;
        this.reviews = reviews;
        this.origin = origin;
    }

    /** 收支和余额按截止日计算，复盘按截止日所属月份读取。 */
    @GetMapping("/overview/{asOf}")
    public ResponseEntity<?> overview(@PathVariable String asOf, HttpServletRequest request) {
        return invoke(request, false, user -> {
            if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException();
            return reviews.view(user, LocalDate.parse(asOf));
        });
    }

    /** 复盘内容只接受三个文本字段和当前版本。 */
    @PutMapping("/reviews/{month}")
    public ResponseEntity<?> review(@PathVariable String month, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            if (body.size() != 4) throw new IllegalArgumentException();
            reviews.save(user, YearMonth.parse(month), revision(body), text(body,"facts"), text(body,"judgment"), text(body,"plan"));
            return null;
        });
    }

    @GetMapping
    public ResponseEntity<?> view(HttpServletRequest request) {
        return invoke(request, false, user -> {
            String[] months = request.getParameterValues("month");
            if (months == null || months.length != 1 || request.getParameterMap().size() != 1)
                throw new IllegalArgumentException();
            return cash.view(user, YearMonth.parse(months[0]));
        });
    }

    @PutMapping("/categories/{id}")
    public ResponseEntity<?> category(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            if (body.size() != 4 || !body.path("active").isBoolean()) throw new IllegalArgumentException();
            cash.saveCategory(user, new JdbcCashflowService.Category(id, CashDirection.valueOf(text(body,"direction")),
                    text(body,"name"), body.get("active").booleanValue(), revision(body)));
            return null;
        });
    }

    @PutMapping("/entries/{id}")
    public ResponseEntity<?> entry(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            if (body.size() != (body.has("note") ? 6 : 5)) throw new IllegalArgumentException();
            cash.saveEntry(user, new JdbcCashflowService.Entry(id, text(body,"categoryId"), text(body,"name"),
                    text(body,"amount"), LocalDate.parse(text(body,"occurredOn")),
                    body.has("note") ? text(body,"note") : null, revision(body)));
            return null;
        });
    }

    @PutMapping("/fixed/{id}")
    public ResponseEntity<?> fixed(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            int version = revision(body);
            if (!body.path("expectedDay").isInt() || version < 0) throw new IllegalArgumentException();
            int day = body.get("expectedDay").intValue();
            YearMonth start = YearMonth.parse(text(body, "start"));
            String endText = text(body, "end");
            YearMonth end = endText.isEmpty() ? null : YearMonth.parse(endText);
            var amount = money(body);
            if (version == 0) {
                if (body.size() != 8 || !body.path("investment").isBoolean()) throw new IllegalArgumentException();
                cash.createFixed(user, new JdbcCashflowService.FixedPlan(id, text(body, "categoryId"), text(body, "name"),
                        amount, start, end, day, body.get("investment").booleanValue()));
            } else {
                if (body.size() != 5) throw new IllegalArgumentException();
                cash.reviseFixed(user, id, version, start, end, amount, day);
            }
            return null;
        });
    }

    @PutMapping("/fixed/{id}/overrides/{month}")
    public ResponseEntity<?> override(@PathVariable String id, @PathVariable String month,
                                      @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            var action = JdbcCashflowService.Adjustment.valueOf(text(body, "action"));
            int count = switch (action) { case RESTORE -> 2; case SKIP -> 3; case ADJUST -> 4; };
            if (body.size() != count || revision(body) < 1) throw new IllegalArgumentException();
            cash.adjustFixed(user, id, revision(body), YearMonth.parse(month), action,
                    count == 4 ? money(body) : null, count >= 3 ? text(body, "reason") : null);
            return null;
        });
    }

    private static java.math.BigDecimal money(JsonNode body) {
        String raw = text(body, "amount");
        if (!raw.matches("[0-9]{1,20}(\\.[0-9]{1,8})?")) throw new IllegalArgumentException();
        return new java.math.BigDecimal(raw);
    }

    private static String text(JsonNode body, String field) {
        if (!body.path(field).isTextual()) throw new IllegalArgumentException();
        return body.get(field).textValue();
    }

    private static int revision(JsonNode body) {
        if (!body.path("revision").isInt()) throw new IllegalArgumentException();
        return body.get("revision").intValue();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> invalidJson() { return response(400, null, UUID.randomUUID().toString()); }

    private ResponseEntity<?> invoke(HttpServletRequest request, boolean write, Work work) {
        long started = System.nanoTime();
        String trace = UUID.randomUUID().toString();
        try {
            if (!request.isSecure() || (write && !origin.equals(request.getHeader(HttpHeaders.ORIGIN))))
                return response(403, null, trace);
            var user = sessions.authenticate(SessionCookie.read(request));
            if (user.isEmpty()) return response(401, null, trace);
            if (write && !request.getParameterMap().isEmpty()) return response(400, null, trace);
            return response(write ? 204 : 200, work.run(user.get()), trace);
        } catch (IllegalArgumentException | DateTimeException e) {
            return response(400, null, trace);
        } catch (JdbcCashflowService.Conflict e) {
            return response(409, null, trace);
        } catch (SQLException | RuntimeException e) {
            LOG.error("Cashflow request unavailable requestId={} failure={}", trace, e.getClass().getSimpleName());
            return response(503, null, trace);
        } finally {
            // 只记操作类型和耗时，不打印 URL、个人数据或复盘内容。
            LOG.info("Cashflow requestId={} write={} elapsedMs={}", trace, write, (System.nanoTime()-started)/1_000_000);
        }
    }

    private static ResponseEntity<?> response(int status, Object result, String trace) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Request-Id", trace).body(result);
    }

    @FunctionalInterface private interface Work { Object run(String user) throws SQLException; }
}
