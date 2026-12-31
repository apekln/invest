package com.invest.persistence;

import java.io.IOException;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 仅供隔离实验的文字版 PDF 读取器。保留空页，引用以 PDF 物理页序为准。 */
final class ReportReader extends PDFTextStripper {
    private static final Logger LOG = LoggerFactory.getLogger(ReportReader.class);
    private static final Semaphore SLOT = new Semaphore(1);
    private final StringWriter buffer = new StringWriter();
    private final String[] pages;
    private int size;

    record Result(String state, String text) {}

    private ReportReader(int count) throws IOException {
        pages = new String[count];
        Arrays.fill(pages,"");
    }

    /** 单进程只解析一份，不排队、不占用数据库连接。拒绝加密、损坏或超限文件。 */
    static Result read(byte[] bytes) {
        if (bytes.length < 5 || bytes.length > 5*1024*1024 ||
                !new String(bytes,0,5,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))
            throw new IllegalArgumentException();
        if (!SLOT.tryAcquire()) throw new TradeConflictException();
        try (var pdf = Loader.loadPDF(bytes)) {
            int count = pdf.getNumberOfPages();
            if (pdf.isEncrypted() || count < 1 || count > 400) throw new IllegalArgumentException();
            var reader = new ReportReader(count);
            reader.writeText(pdf,reader.buffer);
            long missing = Arrays.stream(reader.pages).filter(String::isBlank).count();
            String state = missing==count ? "EMPTY" : missing>0 ? "PARTIAL" : "READY";
            LOG.info("Report extraction state={}",state);
            return new Result(state,String.join("\f",reader.pages));
        } catch (IOException | RuntimeException e) {
            LOG.warn("Report rejected type={}",e.getClass().getSimpleName());
            throw new IllegalArgumentException();
        } finally {
            SLOT.release();
        }
    }

    /** 过滤页内分页符，禁止原文伪造分页。无内容页不会触发此回调。 */
    @Override protected void endPage(PDPage page) throws IOException {
        super.endPage(page);
        size += buffer.getBuffer().length();
        if (size > 1500000) throw new IOException();
        pages[getCurrentPageNo()-1] = buffer.toString().replace('\f',' ').strip();
        buffer.getBuffer().setLength(0);
    }
}
