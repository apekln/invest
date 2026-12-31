package com.invest.persistence;

import static org.junit.jupiter.api.Assertions.*;
import com.invest.finance.*;
import com.invest.ledger.Trade.Side;
import com.invest.persistence.JdbcInvestmentService.*;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.RunScript;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 合成用户、独立数据库。验证写入失败时成交、费用、审计和关联统一回滚。 */
class JdbcInvestmentServiceTest {
    private final String user = uuid(), other = uuid(), account = uuid(), book = uuid();
    private final JdbcDataSource data = new JdbcDataSource();
    private final Clock clock = Clock.fixed(Instant.parse("2026-05-01T00:00:00Z"),ZoneOffset.UTC);
    private JdbcInvestmentService service;
    private JdbcBalanceService balances;
    private JdbcCashflowService cash;

    private static String uuid() { return UUID.randomUUID().toString(); }

    @BeforeEach void setup() throws Exception {
        data.setURL("jdbc:h2:mem:" + uuid() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        try (var c = data.getConnection()) {
            RunScript.execute(c,new StringReader(Files.readString(Path.of("docs/sql/init-experimental.sql"))));
            for (String id : new String[]{user,other}) {
                try (var p = c.prepareStatement("INSERT INTO auth_user VALUES (?,?,?,?,?,?)")) {
                    p.setString(1,id); p.setString(2,id.replace("-",""));
                    p.setString(3,id.replace("-","")+"a".repeat(32));
                    p.setString(4,"test"); p.setString(5,"ACTIVE"); p.setLong(6,0); p.executeUpdate();
                }
            }
        }
        balances = new JdbcBalanceService(data,clock);
        balances.saveAccount(user,new JdbcBalanceService.Account(account,JdbcBalanceService.Kind.SECURITIES,
                "合成证券",null,YearMonth.of(2026,1),null,0));
        cash = new JdbcCashflowService(data);
        service = new JdbcInvestmentService(data,clock);
    }

    private Book sample() {
        return new Book(book,account,"SH","600001","测试","100","1000","2026-01-01T10:00",0);
    }
    private Fill fill(String key, int day, Side side, String qty, String price, String fee) {
        return new Fill(key,-1,"2026-02-0"+day+"T10:00",0,side,qty,price,fee,"0","","","","");
    }
    private Note group(String key,int revision,Map<String,String> legs) {
        return new Note(key,revision,Kind.T,"2026-02-08","理由","判断","计划","",legs);
    }

    /** 成交顺序先卖后买。分笔及单边未完成支持补齐，不重复记持仓收益。 */
    @Test void multiDayPartialPairingUsesFifoAndNeverBooksAnotherProfit() throws Exception {
        service.create(user,sample());
        String sell = uuid(), buy = uuid(), buy2 = uuid(), group = uuid();
        service.saveTrade(user,book,1,fill(sell,1,Side.SELL,"60","12","6"),"");
        service.saveNote(user,book,2,group(group,0,Map.of(sell,"50")));
        assertNull(service.detail(user,book).records().get(0).pairing().difference());
        service.saveTrade(user,book,3,fill(buy2,3,Side.BUY,"40","11","4"),"");
        service.saveTrade(user,book,4,fill(buy,2,Side.BUY,"20","10","2"),"");
        service.saveNote(user,book,5,group(group,1,Map.of(sell,"50",buy,"20",buy2,"40")));
        var detail = service.detail(user,book);
        var t = detail.records().get(0).pairing();
        assertEquals("50",t.matched());
        assertEquals("10",t.unmatched());
        assertEquals("10",t.fees());
        assertEquals("60",t.difference());
        assertEquals(buy,t.matches().get(0).buyId());
        assertEquals("114",detail.realized());
        assertEquals("100",detail.quantity());
        assertThrows(TradeConflictException.class, () -> service.saveNote(user,book,6,group(uuid(),0,Map.of(sell,"11"))));
        var reduced = new Fill(sell,0,"2026-02-01T10:00",0,Side.SELL,"49","12","6","0","","","","");
        assertThrows(TradeConflictException.class, () -> service.saveTrade(user,book,6,reduced,"数量更正"));
        assertEquals("114",service.detail(user,book).realized());
        service.saveNote(user,book,6,group(group,2,Map.of()));
        assertTrue(service.detail(user,book).used().isEmpty());
        service.saveTrade(user,book,7,reduced,"数量更正");
        assertEquals("92",service.detail(user,book).realized());
        try (var c=data.getConnection(); var s=c.createStatement(); var r=s.executeQuery("SELECT COUNT(*) FROM ledger_trade_audit")) {
            r.next(); assertEquals(4,r.getInt(1));
        }
    }

    /** 港股通使用实际含费人民币净额，跨月定投只有最新成交版本计入财务。 */
    @Test void paidPlanCountsNetOnceAndMovesWithRevision() throws Exception {
        String category = cash.addCategory(user,CashDirection.EXPENSE,"定投");
        String plan = uuid(), trade = uuid();
        var jan = YearMonth.of(2026,1);
        cash.createFixed(user,new JdbcCashflowService.FixedPlan(plan,category,"指数",new BigDecimal("100"),jan,null,10,true));
        service.create(user,new Book(book,account,"HK","00123","合成港股","0","0","",0));
        var buy = new Fill(trade,-1,"2026-02-02T09:31",0,Side.BUY,"10","12","1","2","111",plan,"2026-01","");
        service.saveTrade(user,book,1,buy,"");
        assertEquals("111",service.detail(user,book).cost());
        assertEquals("0",cash.view(user,jan).expense());
        assertEquals("LINKED",cash.view(user,jan).fixed().get(0).status());
        assertEquals("111",cash.view(user,jan.plusMonths(1)).expense());
        var revised = new Fill(trade,0,"2026-03-02T09:31",0,Side.BUY,"10","12","1","2","112",plan,"2026-01","");
        service.saveTrade(user,book,2,revised,"交割单更正");
        assertEquals("0",cash.view(user,jan.plusMonths(1)).expense());
        assertEquals("112",cash.view(user,jan.plusMonths(2)).expense());
        var comparison = new JdbcExpenseComparison(data,cash).compare(user,LocalDate.of(2026,3,2),category);
        assertEquals(0,new BigDecimal(comparison.current().amount()).compareTo(new BigDecimal("112")));
        assertNull(comparison.previous().amount());
        assertThrows(JdbcBalanceService.Conflict.class, () -> balances.saveAccount(user,new JdbcBalanceService.Account(
                account,JdbcBalanceService.Kind.SECURITIES,"合成证券",null,jan,jan,1)));
    }

    /** 隔离所有者，拒绝非证券账户、期初交叠、超卖、缺费及陈旧提交。 */
    @Test void rejectsInvalidScopeAndStaleUpdates() throws Exception {
        assertThrows(TradeConflictException.class, () -> service.create(other,sample()));
        String wallet = uuid();
        balances.saveAccount(user,new JdbcBalanceService.Account(wallet,JdbcBalanceService.Kind.CASH,
                "备用",null,YearMonth.of(2026,1),null,0));
        assertThrows(TradeConflictException.class, () -> service.create(user,
                new Book(uuid(),wallet,"SH","600001","测试","0","0","",0)));
        service.create(user,sample());
        assertTrue(service.catalog(other).books().isEmpty());
        assertThrows(TradeConflictException.class, () -> service.detail(other,book));
        assertThrows(TradeConflictException.class, () -> service.saveTrade(other,book,1,fill(uuid(),2,Side.BUY,"5","10","0"),""));
        assertThrows(IllegalArgumentException.class, () -> service.saveTrade(user,book,1,fill(uuid(),1,Side.SELL,"101","10","0"),""));
        assertThrows(IllegalArgumentException.class, () -> service.saveTrade(user,book,1,fill(uuid(),1,Side.BUY,"1","10",""),""));
        var early = new Fill(uuid(),-1,"2026-01-01T10:00",0,Side.BUY,"1","10","0","0","","","","");
        assertThrows(IllegalArgumentException.class, () -> service.saveTrade(user,book,1,early,""));
        assertTrue(service.detail(user,book).trades().isEmpty());
        var buy = fill(uuid(),1,Side.BUY,"5","10","1");
        service.saveTrade(user,book,1,buy,"");
        assertThrows(TradeConflictException.class, () -> service.saveTrade(user,book,1,buy,""));
        assertThrows(TradeConflictException.class, () -> service.saveNote(user,book,2,group(uuid(),0,Map.of(uuid(),"1"))));
        assertEquals(1,service.detail(user,book).trades().size());
    }

    /** 两个窗口并发占用同一成交时只允许一个档案版本提交。 */
    @Test void concurrentGroupsDoNotOverAllocate() throws Exception {
        service.create(user,sample());
        String buy = uuid();
        service.saveTrade(user,book,1,fill(buy,2,Side.BUY,"10","1","0"),"");
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Boolean> create = () -> {
            start.await(5,java.util.concurrent.TimeUnit.SECONDS);
            try {
                service.saveNote(user,book,2,group(uuid(),0,Map.of(buy,"8")));
                return true;
            } catch (TradeConflictException expected) { return false; }
        };
        try {
            var a = executor.submit(create);
            var b = executor.submit(create);
            assertNotEquals(a.get(8,java.util.concurrent.TimeUnit.SECONDS),b.get(8,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("8",service.detail(user,book).used().get(buy));
        } finally { executor.shutdownNow(); }
    }

    /** 市值过早时不显示完整总收益，清仓后不沿用历史市值。 */
    @Test void valuationMustCoverCurrentPositionAndDividendsAreSeparate() throws Exception {
        service.create(user,sample());
        var quote = new Note(uuid(),0,Kind.VALUE,"2026-01-31","手工核对","","","1200",Map.of());
        service.saveNote(user,book,1,quote);
        service.saveNote(user,book,2,new Note(uuid(),0,Kind.DIVIDEND,"2026-02-01","税后到账","","","10",Map.of()));
        assertEquals("210",service.detail(user,book).totalProfit());
        service.saveTrade(user,book,3,fill(uuid(),2,Side.SELL,"50","12","1"),"");
        assertNull(service.detail(user,book).totalProfit());
        service.saveTrade(user,book,4,fill(uuid(),3,Side.SELL,"50","12","1"),"");
        var result = service.detail(user,book);
        assertEquals("0",result.cost());
        assertEquals("198",result.realized());
        assertEquals("208",result.totalProfit());
    }

    /** 合成空白首页，确保解析不会跳过空页而引用错误的页码。 */
    private byte[] report(String text) throws Exception {
        try (var pdf=new org.apache.pdfbox.pdmodel.PDDocument();
             var bytes=new java.io.ByteArrayOutputStream()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var page=new org.apache.pdfbox.pdmodel.PDPage();
            pdf.addPage(page);
            try (var stream=new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf,page)) {
                stream.beginText();
                stream.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA),12);
                stream.newLineAtOffset(30,100);
                stream.showText(text);
                stream.endText();
            }
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }

    @Test void reportsOnlyUseSelectedVersionsAndKeepPageNumbers() throws Exception {
        service.create(user,sample());
        var lib=new JdbcResearchService(data,clock,null);
        byte[] bytes=report("Revenue 120");
        lib.upload(user,book,"2025-FY",bytes);
        String first=lib.list(user,book).reports().get(0).id();
        assertThrows(TradeConflictException.class,()->lib.upload(user,book,"2025-FY",bytes));
        lib.upload(user,book,"2026-H1",report("Net profit 300"));
        var ids=lib.list(user,book).reports().stream().map(JdbcResearchService.Report::id).toList();
        var hits=lib.search(user,book,ids,"Revenue");
        assertEquals(2,hits.size());
        var match=hits.stream().filter(h->h.id().equals(first)).findFirst().orElseThrow();
        assertEquals(2,match.page());
        assertEquals("PARTIAL",match.state());
        assertEquals("Revenue 120",match.excerpt());
        assertTrue(hits.stream().anyMatch(h->h.page()==0 && h.excerpt().isEmpty()));
        assertArrayEquals(bytes,lib.original(user,book,first));
        lib.retry(user,book,first,"2025-FY","2024-FY");
        assertThrows(TradeConflictException.class,()->lib.retry(user,book,first,"2025-FY","2023-FY"));
        assertEquals("2024-FY",lib.search(user,book,java.util.List.of(first),"Revenue").get(0).period());
        lib.delete(user,book,first);
        assertThrows(IllegalArgumentException.class,()->lib.search(user,book,ids,"Revenue"));
    }

    @Test void invalidAndForeignDocumentsRejected() throws Exception {
        service.create(user,sample());
        var lib=new JdbcResearchService(data,clock,null);
        assertThrows(IllegalArgumentException.class,()->lib.upload(user,book,"2026-Q1",new byte[10]));
        assertThrows(IllegalArgumentException.class,()->lib.upload(user,book,"2026-Q1",new byte[5242881]));
        assertThrows(IllegalArgumentException.class,()->lib.upload(user,book,"2026-Q2",report("x")));
        assertThrows(IllegalArgumentException.class,()->lib.upload(user,book,"2026-Q1","%PDF-broken".getBytes()));
        lib.upload(user,book,"2026-Q1",report("Test"));
        String id=lib.list(user,book).reports().get(0).id();
        assertThrows(IllegalArgumentException.class,()->lib.original(other,book,id));
        assertThrows(IllegalArgumentException.class,()->lib.search(user,uuid(),java.util.List.of(id),"Test"));
        assertThrows(IllegalArgumentException.class,()->lib.search(user,book,java.util.List.of(),"Test"));
        assertThrows(TradeConflictException.class,()->lib.delete(other,book,id));
        assertEquals(1,lib.list(user,book).reports().size());
    }

    @Test void snapshotsAreIdempotentWithoutValuationWrites() throws Exception {
        service.create(user,sample());
        var before=service.detail(user,book);
        var lib=new JdbcResearchService(data,clock,(market,code,t)->new MarketFeed.Snapshot(
                "test",t,t,"CNY",BigDecimal.TEN,BigDecimal.ONE,t,"notice","https://example.invalid",t));
        lib.refresh(user,book);
        lib.refresh(user,book);
        assertEquals(1,lib.list(user,book).snapshots().size());
        assertThrows(IllegalArgumentException.class,()->lib.refresh(other,book));
        assertThrows(IllegalStateException.class,()->new JdbcResearchService(data,clock,null).refresh(user,book));
        assertEquals(before,service.detail(user,book));
    }
}
