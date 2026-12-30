package com.invest.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.invest.assistant.JdbcFinanceAssistant;
import com.invest.auth.JdbcSessionManager;
import com.invest.finance.JdbcExpenseComparison;
import java.sql.SQLException;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

/** 仅支持本人授权的同期支出工具，不接受模型或客户端指定数据所有者。 */
@RestController
@RequestMapping("/api/assistant/finance")
@ConditionalOnProperty(name="invest.auth.experimental-web.enabled", havingValue="true")
public final class FinanceAssistantController {
    private static final Logger LOG=LoggerFactory.getLogger(FinanceAssistantController.class);
    private final JdbcSessionManager sessions;
    private final JdbcFinanceAssistant assistant;
    private final ExpenseComparisonController validation;
    private final String origin;
    public FinanceAssistantController(JdbcSessionManager sessions, JdbcFinanceAssistant assistant,
                                      ExpenseComparisonController validation,
                                      @Value("${invest.auth.allowed-origin:}") String origin) {
        this.sessions=sessions; this.assistant=assistant; this.validation=validation; this.origin=origin;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Void> invalidJson() {
        return ResponseEntity.badRequest().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Request-Id", UUID.randomUUID().toString()).build();
    }

    @GetMapping("/permission")
    public ResponseEntity<?> permission(HttpServletRequest request) {
        return invoke(request, false, user -> {
            if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException();
            return assistant.permission(user);
        });
    }
    @PutMapping("/permission")
    public ResponseEntity<?> setPermission(@RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request, true, user -> {
            if (!request.getParameterMap().isEmpty() || body == null || !body.isObject() || body.size()!=3
                    || !body.path("assistantEnabled").isBoolean() || !body.path("toolEnabled").isBoolean() || !body.path("scopeEnabled").isBoolean())
                throw new IllegalArgumentException();
            assistant.setPermission(user,new JdbcFinanceAssistant.Permission(body.get("assistantEnabled").asBoolean(),body.get("toolEnabled").asBoolean(),body.get("scopeEnabled").asBoolean()));
            return null;
        });
    }
    @GetMapping("/expense-comparison")
    public ResponseEntity<?> compare(@RequestParam MultiValueMap<String,String> parameters, HttpServletRequest request) {
        return invoke(request, false, user -> {
            var date=validation.parseDate(parameters);
            String category=ExpenseComparisonController.one(parameters,"categoryId",false);
            return assistant.compare(user,date,category);
        });
    }
    private ResponseEntity<?> invoke(HttpServletRequest request, boolean mutation, Work work) {
        String id=UUID.randomUUID().toString(); long start=System.nanoTime();
        HttpStatus status=HttpStatus.SERVICE_UNAVAILABLE; Object result=null; String failure="none";
        try {
            if (!request.isSecure() || (mutation && !origin.equals(request.getHeader(HttpHeaders.ORIGIN)))) status=HttpStatus.FORBIDDEN;
            else {
                var user=sessions.authenticate(SessionCookie.read(request));
                if(user.isEmpty()) status=HttpStatus.UNAUTHORIZED;
                else { result=work.run(user.get()); status=result==null?HttpStatus.NO_CONTENT:HttpStatus.OK; }
            }
        } catch (JdbcFinanceAssistant.DeniedException e) { status=HttpStatus.FORBIDDEN;
        } catch (JdbcExpenseComparison.CategoryUnavailableException e) { status=HttpStatus.NOT_FOUND;
        } catch (IllegalArgumentException e) { status=HttpStatus.BAD_REQUEST;
        } catch (SQLException | RuntimeException e) { failure=e.getClass().getSimpleName(); }
        LOG.info("finance assistant requestId={} status={} elapsedMs={} failure={}",id,status.value(),(System.nanoTime()-start)/1_000_000,failure);
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Request-Id",id).body(result);
    }
    @FunctionalInterface private interface Work { Object run(String user) throws SQLException; }
}
