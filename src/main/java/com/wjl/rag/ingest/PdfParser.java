package com.wjl.rag.ingest;

import com.wjl.rag.infra.RagException;
import com.wjl.rag.infra.TextNormalizer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F1 文档导入的第一步：PDF → 带位置的行。
 *
 * <p>为什么不用 {@code PDFTextStripper.getText()} 一把梭：那样只能拿到整页字符串，
 * 后面「表格插到正文哪个位置」就没法判断了。这里用子类覆写
 * {@link PDFTextStripper#writeString}，把每一行的 y 坐标一起带出来。
 *
 * <p><b>关键一步：统一 y 的方向。</b>{@code TextPosition.getYDirAdj()} 在不同 PDF 上
 * 语义不一致——多数从页底起算，但也有从页顶起算的。如果不统一，同一页里的条文会整体倒序，
 * 而且不报错：切分「成功」，只是每条内容挂到了上一条头上。这里的做法是
 * <b>用行流的实际阅读顺序反推方向</b>（{@code setSortByPosition(true)} 之后
 * 行流本身就是从上到下的），再把 y 一律换算成「距页面顶部距离」。
 */
@Component
public class PdfParser {

    private static final Logger log = LoggerFactory.getLogger(PdfParser.class);

    /** 发文号，如「银监发〔2017〕16号」 */
    private static final Pattern DOC_NO = Pattern.compile(
            "([\\u4e00-\\u9fa5]{1,12})\\s*〔\\s*(\\d{4})\\s*〕\\s*(\\d{1,4})\\s*号");

    private final TextSanitizer textSanitizer;

    public PdfParser(TextSanitizer textSanitizer) {
        this.textSanitizer = textSanitizer;
    }

    public ParsedDoc parse(Path pdf) {
        List<RawLine> rawLines = new ArrayList<>();
        int pageCount;

        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            pageCount = document.getNumberOfPages();
            for (int i = 1; i <= pageCount; i++) {
                PDPage page = document.getPage(i - 1);
                LineCollector collector = new LineCollector(i);
                collector.setStartPage(i);
                collector.setEndPage(i);
                collector.setSortByPosition(true);
                collector.getText(document);

                List<RawLine> pageLines = collector.lines;
                int direction = detectDirection(pageLines);
                float pageHeight = page.getMediaBox().getHeight();
                for (RawLine line : pageLines) {
                    // direction > 0：yDirAdj 随阅读顺序增大（距页顶距离），直接用
                    // direction < 0：yDirAdj 从页底起算，换算成距页顶距离
                    float y = direction > 0 ? line.y() : pageHeight - line.y();
                    rawLines.add(new RawLine(line.page(), y, line.text(), false));
                }
            }
        } catch (IOException e) {
            throw new RagException("PDF_PARSE_FAILED",
                    "PDF 解析失败：" + pdf.getFileName() + "：" + e.getMessage(), e);
        }

        if (rawLines.isEmpty()) {
            throw new RagException("PDF_NO_TEXT",
                    "PDF 没有可抽取的文本层（可能是扫描件）：" + pdf.getFileName()
                            + "。本期只支持文字版 PDF（PRD F1 输入约束）。");
        }

        TextSanitizer.Result sanitized = textSanitizer.sanitize(rawLines, pageCount);
        String docNo = findDocNo(rawLines);
        String title = stripExtension(pdf.getFileName().toString());

        log.info("PDF 解析完成：{} 页={} 行={} 清洗丢弃={} 表格行={}",
                pdf.getFileName(), pageCount, sanitized.lines().size(),
                sanitized.dropped(), sanitized.tableLines());

        return new ParsedDoc(title, docNo, sanitized.lines(), pageCount, sanitized.dropped());
    }

    /**
     * 用相邻行的 y 差判断方向：阅读顺序是从上到下，y 若随之增大，说明 y 是距页顶距离。
     * 全部相等（单行页或同一基线上多段文字）时按「距页顶」处理，因为多数现代 PDF 如此。
     */
    private static int detectDirection(List<RawLine> pageLines) {
        int increasing = 0;
        int decreasing = 0;
        for (int i = 1; i < pageLines.size(); i++) {
            float delta = pageLines.get(i).y() - pageLines.get(i - 1).y();
            if (delta > 0.5f) {
                increasing++;
            } else if (delta < -0.5f) {
                decreasing++;
            }
        }
        return increasing >= decreasing ? 1 : -1;
    }

    private String findDocNo(List<RawLine> lines) {
        for (RawLine line : lines) {
            Matcher m = DOC_NO.matcher(line.text());
            if (m.find()) {
                return m.group(1) + "〔" + m.group(2) + "〕" + m.group(3) + "号";
            }
        }
        return null;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** 按行收集文本 + y 坐标。 */
    private static final class LineCollector extends PDFTextStripper {

        private final int page;
        private final List<RawLine> lines = new ArrayList<>();

        private LineCollector(int page) throws IOException {
            this.page = page;
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            String cleaned = TextNormalizer.cleanLine(text);
            if (cleaned.isEmpty() || textPositions == null || textPositions.isEmpty()) {
                return;
            }
            float y = textPositions.get(0).getYDirAdj();
            lines.add(RawLine.of(page, y, cleaned));
        }
    }
}
