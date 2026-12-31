package com.invest.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.invest.auth.JdbcSessionManager;
import com.invest.ledger.Trade;
import com.invest.persistence.JdbcInvestmentService;
import com.invest.persistence.JdbcInvestmentService.*;
import com.invest.persistence.TradeConflictException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.UUID;
import javax.servlet.http.HttpServletRequest;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

/** 手工记录本人已成交数据。无下单能力，拒绝客户端所有者、额外参数以及跨站写入。 */
@RestController
@RequestMapping("/api/investment")
@ConditionalOnProperty(name="invest.auth.experimental-web.enabled", havingValue="true")
public final class InvestmentController {
    private static final Logger LOG = LoggerFactory.getLogger(InvestmentController.class);
    private final JdbcSessionManager sessions;
    private final JdbcInvestmentService service;
    private final String origin;

    public InvestmentController(JdbcSessionManager sessions, DataSource source, Clock clock,
                                @Value("${invest.auth.allowed-origin:}") String origin) {
        this.sessions = sessions;
        this.service = new JdbcInvestmentService(source,clock);
        this.origin = origin;
    }

    /** 仅返回本人可选择的证券账户、标的和定投计划。 */
    @GetMapping
    public ResponseEntity<?> catalog(HttpServletRequest request) {
        return invoke(request,"catalog",false,service::catalog);
    }

    @GetMapping("/{book}")
    public ResponseEntity<?> detail(@PathVariable String book, HttpServletRequest request) {
        return invoke(request,"detail",false,user -> service.detail(user,book));
    }

    /** 建档时明确市场及期初，代码保留前导零。 */
    @PutMapping("/{book}")
    public ResponseEntity<?> create(@PathVariable String book, @RequestBody JsonNode body, HttpServletRequest request) {
        return invoke(request,"create",true,user -> {
            fields(body,7);
            service.create(user,new Book(book,text(body,"accountId"),text(body,"market"),text(body,"code"),
                    text(body,"name"),text(body,"quantity"),text(body,"cost"),text(body,"cutoff"),0));
            return null;
        });
    }

    /** 费用必须明确填写；修改理由与成交版本绑定。 */
    @PutMapping("/{book}/trades/{id}")
    public ResponseEntity<?> trade(@PathVariable String book, @PathVariable String id, @RequestBody JsonNode body,
                                   HttpServletRequest request) {
        return invoke(request,"trade",true,user -> {
            fields(body,14);
            var fill = new Fill(id,integer(body,"version"),text(body,"time"),integer(body,"order"),
                    Trade.Side.valueOf(text(body,"side")),text(body,"quantity"),text(body,"price"),
                    text(body,"commission"),text(body,"otherFee"),text(body,"net"),text(body,"ruleId"),
                    text(body,"planMonth"),text(body,"memo"));
            service.saveTrade(user,book,integer(body,"bookRevision"),fill,text(body,"reason"));
            return null;
        });
    }

    /** T 关联按原成交编号提交数量，不接受页面自行计算的收益。 */
    @PutMapping("/{book}/records/{id}")
    public ResponseEntity<?> record(@PathVariable String book, @PathVariable String id, @RequestBody JsonNode body,
                                    HttpServletRequest request) {
        return invoke(request,"record",true,user -> {
            fields(body,9);
            JsonNode legs = body.path("legs");
            if (!legs.isObject()) throw new IllegalArgumentException();
            var selected = new LinkedHashMap<String,String>();
            legs.fieldNames().forEachRemaining(key -> selected.put(key,text(legs,key)));
            var note = new Note(id,integer(body,"revision"),Kind.valueOf(text(body,"kind")),text(body,"date"),
                    text(body,"facts"),text(body,"judgment"),text(body,"plan"),text(body,"amount"),selected);
            service.saveNote(user,book,integer(body,"bookRevision"),note);
            return null;
        });
    }

    // 严格检查请求字段，禁止缺省金额、浮点版本和未知身份字段。
    private static void fields(JsonNode body,int count) {
        if (!body.isObject() || body.size()!=count) throw new IllegalArgumentException();
    }
    private static String text(JsonNode body,String field) {
        if (!body.path(field).isTextual()) throw new IllegalArgumentException();
        return body.get(field).textValue();
    }
    private static int integer(JsonNode body,String field) {
        if (!body.path(field).isInt()) throw new IllegalArgumentException();
        return body.get(field).intValue();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> malformed() {
        return response("parse",400,null,UUID.randomUUID().toString(),System.nanoTime());
    }

    /** 认证在业务访问前完成；日志不含用户、证券、金额、个人复盘和原始异常消息。 */
    private ResponseEntity<?> invoke(HttpServletRequest request,String op,boolean write,Work work) {
        String trace = UUID.randomUUID().toString();
        long start = System.nanoTime();
        Object result = null;
        int status;
        try {
            if (!request.isSecure() || (write && !origin.equals(request.getHeader(HttpHeaders.ORIGIN)))) status=403;
            else {
                var user = sessions.authenticate(SessionCookie.read(request));
                if (user.isEmpty()) status=401;
                else if (!request.getParameterMap().isEmpty()) status=400;
                else {
                    result = work.run(user.get());
                    status = write ? 204 : 200;
                }
            }
        } catch (IllegalArgumentException | DateTimeException e) {
            status=400;
        } catch (TradeConflictException e) {
            status=409;
        } catch (SQLException | RuntimeException e) {
            LOG.error("Investment failure requestId={} type={} sqlState={}",trace,e.getClass().getSimpleName(),
                    e instanceof SQLException sql ? sql.getSQLState() : null);
            status=503;
        }
        return response(op,status,result,trace,start);
    }

    private static ResponseEntity<?> response(String op,int status,Object data,String trace,long start) {
        LOG.info("Investment requestId={} operation={} status={} elapsedMs={}",trace,op,status,(System.nanoTime()-start)/1_000_000);
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL,"no-store").header("X-Request-Id",trace).body(data);
    }
    @FunctionalInterface private interface Work { Object run(String user) throws SQLException; }
}
