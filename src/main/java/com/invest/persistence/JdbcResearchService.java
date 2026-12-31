package com.invest.persistence;

import com.invest.persistence.MarketFeed.Snapshot;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 行情只读参考与用户上传的财报分开存取。检索路径不调用行情源或模型。 */
public final class JdbcResearchService {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcResearchService.class);
    private final DataSource source;
    private final Clock clock;
    private final MarketFeed feed;

    public JdbcResearchService(DataSource source, Clock clock, MarketFeed feed) {
        this.source=source;
        this.clock=clock;
        this.feed=feed;
    }

    public record Report(String id,String period,long uploaded,String state) {}
    public record Library(boolean enabled,boolean automatic,List<Snapshot> snapshots,List<Report> reports) {}
    public record Citation(String id,String period,String state,int page,String excerpt) {}

    /** 所有 SQL 固定以前两个参数限定本人、本人标的。 */
    private static PreparedStatement scoped(Connection c,String sql,String user,String book) throws SQLException {
        var p = c.prepareStatement(sql);
        p.setString(1,user);
        p.setString(2,book);
        return p;
    }

    private String[] symbol(String user,String book) throws SQLException {
        try (var c=source.getConnection();
             var p=scoped(c,"SELECT market,code FROM invest_book WHERE user_id=? AND id=?",user,book);
             var r=p.executeQuery()) {
            if (!r.next()) throw new IllegalArgumentException();
            return new String[]{r.getString(1),r.getString(2)};
        }
    }

    /** 外部调用前释放连接。相同来源、同一时点只保存一次，失败保留旧快照。 */
    public void refresh(String user,String book) throws SQLException {
        String[] key=symbol(user,book);
        if (feed==null) throw new IllegalStateException();
        var s=feed.fetch(key[0],key[1],clock.instant().getEpochSecond());
        if (s.price().signum()<=0 || !s.currency().equals(key[0].equals("HK")?"HKD":"CNY")
                || (s.rate()==null)!=(s.rateAt()==null) || (s.rate()!=null && s.rate().signum()<=0)
                || !s.url().startsWith("https://")) throw new IllegalArgumentException();
        try (var c=source.getConnection();
             var p=scoped(c,"INSERT INTO invest_snapshot VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",user,book)) {
            p.setString(3,s.source()); p.setLong(4,s.observed()); p.setLong(5,s.fetched());
            p.setString(6,s.currency()); p.setBigDecimal(7,s.price()); p.setBigDecimal(8,s.rate());
            p.setObject(9,s.rateAt()); p.setString(10,s.title()); p.setString(11,s.url());
            p.setLong(12,s.published()); p.executeUpdate();
        } catch (SQLException e) {
            if (!duplicate(e)) throw e;
            LOG.info("Market snapshot already saved");
        }
    }

    /** 列表不读取原件和正文，保留历史快照，仅展示最近十次。 */
    public Library list(String user,String book) throws SQLException {
        symbol(user,book);
        var snapshots=new ArrayList<Snapshot>();
        var reports=new ArrayList<Report>();
        try (var c=source.getConnection();
             var p=scoped(c,"SELECT * FROM invest_snapshot WHERE user_id=? AND book_id=? ORDER BY observed_at DESC LIMIT 10",user,book);
             var r=p.executeQuery()) {
            while (r.next()) snapshots.add(new Snapshot(r.getString(3),r.getLong(4),r.getLong(5),
                    r.getString(6),r.getBigDecimal(7),r.getBigDecimal(8),r.getObject(9,Long.class),
                    r.getString(10),r.getString(11),r.getLong(12)));
        }
        try (var c=source.getConnection();
             var p=scoped(c,"SELECT id,period_name,uploaded_at,parse_state FROM invest_report WHERE user_id=? AND book_id=? ORDER BY uploaded_at DESC,id",user,book);
             var r=p.executeQuery()) {
            while (r.next()) reports.add(new Report(r.getString(1),r.getString(2),r.getLong(3),r.getString(4)));
        }
        return new Library(feed!=null,feed!=null && feed.automatic(),snapshots,reports);
    }

    private static boolean duplicate(SQLException e) {
        return "23505".equals(e.getSQLState()) || e.getErrorCode()==1062;
    }

    /** 原件与页文本同一次提交，不记录客户端路径。相同原件重复提交返回冲突。 */
    public void upload(String user,String book,String period,byte[] bytes) throws SQLException {
        symbol(user,book);
        checkPeriod(period);
        var result=ReportReader.read(bytes);
        try (var c=source.getConnection();
             var p=scoped(c,"INSERT INTO invest_report VALUES (?,?,?,?,?,?,?,?,?)",user,book)) {
            p.setString(3,UUID.randomUUID().toString()); p.setString(4,period);
            p.setLong(5,clock.instant().getEpochSecond());
            p.setString(6,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            p.setBytes(7,bytes); p.setString(8,result.text()); p.setString(9,result.state());
            p.executeUpdate();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } catch (SQLException e) {
            if (duplicate(e)) throw new TradeConflictException();
            throw e;
        }
    }

    private static void checkPeriod(String period) {
        if (!period.matches("(19|20)[0-9]{2}-(Q1|H1|Q3|FY)")) throw new IllegalArgumentException();
    }

    public byte[] original(String user,String book,String id) throws SQLException {
        try (var c=source.getConnection();
             var p=scoped(c,"SELECT original_file FROM invest_report WHERE user_id=? AND book_id=? AND id=?",user,book)) {
            p.setString(3,id);
            try (var r=p.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException();
                return r.getBytes(1);
            }
        }
    }

    /** 重新解析沿用原件，按保存前期间做并发校验。 */
    public void retry(String user,String book,String id,String previous,String period) throws SQLException {
        checkPeriod(period);
        var result=ReportReader.read(original(user,book,id));
        try (var c=source.getConnection();
             var p=c.prepareStatement("UPDATE invest_report SET page_text=?,parse_state=?,period_name=? WHERE id=? AND user_id=? AND book_id=? AND period_name=?")) {
            p.setString(1,result.text()); p.setString(2,result.state()); p.setString(3,period);
            p.setString(4,id); p.setString(5,user); p.setString(6,book); p.setString(7,previous);
            if (p.executeUpdate()!=1) throw new TradeConflictException();
        }
    }

    /** 不持久化分析结果，删除后检索必须重新选择，过期引用不会指向其他报告。 */
    public void delete(String user,String book,String id) throws SQLException {
        try (var c=source.getConnection();
             var p=scoped(c,"DELETE FROM invest_report WHERE user_id=? AND book_id=? AND id=?",user,book)) {
            p.setString(3,id);
            if (p.executeUpdate()!=1) throw new TradeConflictException();
        }
    }

    /** 仅检索显式选择的版本。逐份返回最先命中的三页，零命中也给出资料不足标志。 */
    public List<Citation> search(String user,String book,List<String> ids,String term) throws SQLException {
        if (ids.isEmpty() || ids.size()>5 || new HashSet<>(ids).size()!=ids.size()
                || term.isBlank() || term.length()>60) throw new IllegalArgumentException();
        var hits=new ArrayList<Citation>();
        try (var c=source.getConnection();
             var p=scoped(c,"SELECT period_name,parse_state,page_text FROM invest_report WHERE user_id=? AND book_id=? AND id=?",user,book)) {
            for (String id:ids) {
                p.setString(3,id);
                try (var r=p.executeQuery()) {
                    if (!r.next()) throw new IllegalArgumentException();
                    String period=r.getString(1), state=r.getString(2);
                    String[] pages=r.getString(3).split("\f",-1);
                    int count=0;
                    for (int i=0;i<pages.length && count<3;i++) {
                        String page=pages[i];
                        int start=page.indexOf(term);
                        if (start<0) continue;
                        hits.add(new Citation(id,period,state,i+1,page.substring(Math.max(0,start-80),
                                Math.min(page.length(),start+term.length()+120))));
                        count++;
                    }
                    if (count==0) hits.add(new Citation(id,period,state,0,""));
                }
            }
        }
        return hits;
    }
}
