package com.invest.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.invest.auth.JdbcSessionManager;
import com.invest.finance.JdbcBalanceService;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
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

/** 本人账户和月度余额。接口不接受外部用户标识或客户端计算的合计。 */
@RestController
@RequestMapping("/api/finance/balances")
@ConditionalOnProperty(name = "invest.auth.experimental-web.enabled", havingValue = "true")
public final class BalanceController {
    private static final Logger LOG = LoggerFactory.getLogger(BalanceController.class);
    private final JdbcSessionManager sessions;
    private final JdbcBalanceService service;
    private final String origin;

    public BalanceController(JdbcSessionManager sessions, JdbcBalanceService service,
                             @Value("${invest.auth.allowed-origin:}") String origin) {
        this.sessions = sessions;
        this.service = service;
        this.origin = origin;
    }

    /** 只允许单个月份，不支持指定其他用户或跨用户聚合。 */
    @GetMapping
    public ResponseEntity<?> view(HttpServletRequest request) {
        return invoke(request, "view", false, user -> {
            String[] months = request.getParameterValues("month");
            if (months == null || months.length != 1 || request.getParameterMap().size() != 1)
                throw new IllegalArgumentException();
            return service.view(user, YearMonth.parse(months[0]));
        });
    }

    /** 新增传版本 0，修改账户必须携带当前版本。只支持人民币。 */
    @PutMapping("/accounts/{id}")
    public ResponseEntity<?> account(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, "account", true, user -> {
            if (body.size() != 7 || !"CNY".equals(text(body, "currency"))) throw new IllegalArgumentException();
            String end = text(body, "end");
            String bank = text(body, "bank");
            service.saveAccount(user, new JdbcBalanceService.Account(id, JdbcBalanceService.Kind.valueOf(text(body,"kind")),
                    text(body, "name"), bank.isEmpty() ? null : bank, YearMonth.parse(text(body, "start")),
                    end.isEmpty() ? null : YearMonth.parse(end), version(body, "revision")));
            return null;
        });
    }

    /** 显式提交一个账户。金额按原始文本校验，禁止浮点数隐式转换。 */
    @PutMapping("/accounts/{id}/{month}")
    public ResponseEntity<?> confirm(@PathVariable String id, @PathVariable String month,
                                     @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, "confirm", true, user -> {
            if (body.size() != 7 || !body.path("values").isObject()) throw new IllegalArgumentException();
            JsonNode values = body.get("values");
            var amounts = new LinkedHashMap<String,String>();
            values.fieldNames().forEachRemaining(field -> amounts.put(field, text(values, field)));
            service.confirm(user, id, YearMonth.parse(month), new JdbcBalanceService.Confirmation(
                    version(body,"accountRevision"), version(body,"revision"), version(body,"previousRevision"),
                    JdbcBalanceService.Mode.valueOf(text(body,"mode")), amounts, LocalDate.parse(text(body,"date")),
                    text(body,"source")));
            return null;
        });
    }

    /** 参数不做类型猜测，避免把空值、缺失字段或小数版本转成合法请求。 */
    private static String text(JsonNode body, String field) {
        if (!body.path(field).isTextual()) throw new IllegalArgumentException();
        return body.get(field).textValue();
    }

    private static int version(JsonNode body, String field) {
        if (!body.path(field).isInt() || body.get(field).intValue() < 0) throw new IllegalArgumentException();
        return body.get(field).intValue();
    }

    /** 解析失败只记请求编号，不输出 Jackson 异常中的请求片段。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> invalidJson() {
        return response("parse", 400, null, UUID.randomUUID().toString(), System.nanoTime());
    }

    /** HTTPS 与写入来源校验在访问业务库之前完成。 */
    private ResponseEntity<?> invoke(HttpServletRequest request, String operation, boolean write, Work work) {
        long started = System.nanoTime();
        String trace = UUID.randomUUID().toString();
        int status;
        Object result = null;
        try {
            if (!request.isSecure() || (write && !origin.equals(request.getHeader(HttpHeaders.ORIGIN)))) {
                status = 403;
            } else {
                var user = sessions.authenticate(SessionCookie.read(request));
                if (user.isEmpty()) status = 401;
                else if (write && !request.getParameterMap().isEmpty()) status = 400;
                else {
                    result = work.run(user.get());
                    status = write ? 204 : 200;
                }
            }
        } catch (IllegalArgumentException | DateTimeException e) {
            status = 400;
        } catch (JdbcBalanceService.Conflict e) {
            status = 409;
        } catch (SQLException | RuntimeException e) {
            LOG.error("Balance operation failed requestId={} operation={} type={} sqlState={}",
                    trace, operation, e.getClass().getSimpleName(), e instanceof SQLException sql ? sql.getSQLState() : null);
            status = 503;
        }
        return response(operation, status, result, trace, started);
    }

    /** 只记录固定操作名、耗时和状态，避免输出 URL、用户、余额或会话。 */
    private static ResponseEntity<?> response(String operation, int status, Object result, String trace, long started) {
        LOG.info("Balance requestId={} operation={} status={} elapsedMs={}",
                trace, operation, status, (System.nanoTime() - started) / 1_000_000);
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL,"no-store")
                .header("X-Request-Id",trace).body(result);
    }

    @FunctionalInterface private interface Work { Object run(String user) throws SQLException; }
}
