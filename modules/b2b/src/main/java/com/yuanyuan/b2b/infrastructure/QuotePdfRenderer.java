package com.yuanyuan.b2b.infrastructure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.stereotype.Component;

/**
 * 报价单 PDF（A4）：内嵌 Noto Sans SC 子集（fonts/NotoSansSC-Regular-subset.ttf，OFL；由 scripts/b2b/make_quote_font.py 生成），
 * 只嵌用到的字形。字体里没有的字符（生僻字、emoji）画成 □，不报错。不依赖图形环境（不用 AWT 绘图）。文字全部由调用方给，这里只排版。
 */
@Component("b2bQuotePdfRenderer")
public class QuotePdfRenderer {

    static final String FONT = "/fonts/NotoSansSC-Regular-subset.ttf";
    private static final int MISSING = 0x25A1;

    private static final float MARGIN = 42;
    private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;
    private static final float BOTTOM = 56;
    private static final float CELL_PAD = 4;
    private static final float TEXT = 9;
    private static final float LEADING = 13;

    /** 列宽（合计 = 版心宽 511pt 左右）：参考编号、商品、数量、单位、单价、金额；右对齐的是数字列。 */
    private static final float[] COLS = {78, 0, 62, 44, 78, 84};

    private static final boolean[] RIGHT = {false, false, true, false, true, true};

    /** 一行：各列文字与是否右对齐固定，见 {@link #COLS}。 */
    public record Row(List<String> cells) {}

    public record Field(String label, String value) {}

    /**
     * @param seller 抬头
     * @param fields 报价号、版本、日期、有效期、客户
     * @param header 表头六列
     * @param terms 贸易术语、交期、付款条款、备注
     * @param watermark 草稿提示，发送后为 null
     * @param page 页码文案，含 {@code {0}} 当前页、{@code {1}} 总页数
     */
    public record Doc(
            String title,
            String seller,
            List<Field> fields,
            List<String> header,
            List<Row> rows,
            Field total,
            List<Field> terms,
            String watermark,
            String page) {

        @Override
        public String toString() {
            return "Doc[rows=" + rows.size() + "]";
        }
    }

    private final byte[] fontBytes;
    private final CmapLookup cmap;

    public QuotePdfRenderer() {
        try (InputStream in = QuotePdfRenderer.class.getResourceAsStream(FONT)) {
            if (in == null) {
                throw new IllegalStateException("font missing: " + FONT);
            }
            fontBytes = in.readAllBytes();
            TrueTypeFont ttf = new TTFParser().parse(new RandomAccessReadBuffer(fontBytes));
            cmap = ttf.getUnicodeCmapLookup();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public byte[] render(Doc doc) {
        try (PDDocument pdf = new PDDocument()) {
            // 字体对象属于文档，不能跨文档复用；子集在保存时只留用到的字形
            PDFont font = PDType0Font.load(pdf, new ByteArrayInputStream(fontBytes), true);
            PDDocumentInformation info = new PDDocumentInformation();
            info.setTitle(safe(doc.title()));
            info.setCreator("VoyageSeek");
            pdf.setDocumentInformation(info);
            new Layout(pdf, font, doc).run();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 字体能画的字符；控制字符（含换行、制表）成空格，画不了的成 □；组合用的零宽字符去掉。 */
    String safe(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        Normalizer.normalize(s, Normalizer.Form.NFC).codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            if (type == Character.CONTROL
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR) {
                sb.append(' ');
            } else if (type == Character.FORMAT || type == Character.NON_SPACING_MARK) {
                // 变体选择符、零宽连接符等：不占位
            } else {
                sb.appendCodePoint(cmap.getGlyphId(cp) == 0 ? MISSING : cp);
            }
        });
        return sb.toString();
    }

    private static float colWidth(int i) {
        if (COLS[i] > 0) {
            return COLS[i];
        }
        float fixed = 0;
        for (float c : COLS) {
            fixed += c;
        }
        return WIDTH - fixed;
    }

    /** 自上而下排版；放不下就换页并重画表头。 */
    private final class Layout {
        private final PDDocument pdf;
        private final PDFont font;
        private final Doc doc;
        private PDPageContentStream cs;
        private float y;

        Layout(PDDocument pdf, PDFont font, Doc doc) {
            this.pdf = pdf;
            this.font = font;
            this.doc = doc;
        }

        void run() throws IOException {
            page();
            head();
            tableRow(doc.header(), true);
            for (Row r : doc.rows()) {
                tableRow(r.cells(), false);
            }
            need(30);
            y -= 8;
            String total = doc.total().label() + "  " + doc.total().value();
            text(right(total, 12), y - 12, 12, safe(total));
            y -= 34;
            for (Field f : doc.terms()) {
                term(f);
            }
            cs.close();
            footers();
        }

        private void page() throws IOException {
            if (cs != null) {
                cs.close();
            }
            PDPage p = new PDPage(PDRectangle.A4);
            pdf.addPage(p);
            cs = new PDPageContentStream(pdf, p);
            y = PDRectangle.A4.getHeight() - MARGIN;
        }

        /** @return 换了页 */
        private boolean need(float height) throws IOException {
            if (y - height >= BOTTOM) {
                return false;
            }
            page();
            return true;
        }

        private void head() throws IOException {
            text(MARGIN, y - 16, 16, safe(doc.seller()));
            text(right(doc.title(), 18), y - 18, 18, safe(doc.title()));
            y -= 34;
            cs.setLineWidth(0.8f);
            line(y);
            y -= 10;
            if (doc.watermark() != null) {
                text(MARGIN, y - TEXT, TEXT, safe(doc.watermark()));
                y -= LEADING + 4;
            }
            for (Field f : doc.fields()) {
                term(f);
            }
            y -= 8;
        }

        /** 一个“标签 值”，值自动换行、保留原文换行。 */
        private void term(Field f) throws IOException {
            if (f.value() == null || f.value().isBlank()) {
                return;
            }
            float indent = 96;
            List<String> lines = wrap(f.value(), TEXT, WIDTH - indent);
            for (int i = 0; i < lines.size(); i++) {
                need(LEADING);
                if (i == 0) {
                    text(MARGIN, y - TEXT, TEXT, safe(f.label()));
                }
                text(MARGIN + indent, y - TEXT, TEXT, lines.get(i));
                y -= LEADING;
            }
        }

        private void tableRow(List<String> cells, boolean header) throws IOException {
            List<List<String>> wrapped = new ArrayList<>();
            int max = 1;
            for (int i = 0; i < COLS.length; i++) {
                List<String> l = wrap(i < cells.size() ? cells.get(i) : "", TEXT, colWidth(i) - 2 * CELL_PAD);
                wrapped.add(l);
                max = Math.max(max, l.size());
            }
            float height = max * LEADING + 2 * CELL_PAD;
            if (need(height) && !header) {
                tableRow(doc.header(), true);
            }
            if (header) {
                cs.setNonStrokingColor(0.93f);
                cs.addRect(MARGIN, y - height, WIDTH, height);
                cs.fill();
                cs.setNonStrokingColor(0f);
            }
            float x = MARGIN;
            for (int i = 0; i < COLS.length; i++) {
                float w = colWidth(i);
                float ty = y - CELL_PAD - TEXT;
                for (String s : wrapped.get(i)) {
                    float tx = RIGHT[i] ? x + w - CELL_PAD - width(s, TEXT) : x + CELL_PAD;
                    text(tx, ty, TEXT, s);
                    ty -= LEADING;
                }
                x += w;
            }
            y -= height;
            cs.setLineWidth(0.4f);
            line(y);
        }

        private void footers() throws IOException {
            int n = pdf.getNumberOfPages();
            for (int i = 0; i < n; i++) {
                String s = safe(doc.page().replace("{0}", String.valueOf(i + 1)).replace("{1}", String.valueOf(n)));
                try (PDPageContentStream f = new PDPageContentStream(
                        pdf, pdf.getPage(i), PDPageContentStream.AppendMode.APPEND, true, true)) {
                    f.beginText();
                    f.setFont(font, 8);
                    f.newLineAtOffset(MARGIN + WIDTH - width(s, 8), 32);
                    f.showText(s);
                    f.endText();
                }
            }
        }

        private void line(float at) throws IOException {
            cs.moveTo(MARGIN, at);
            cs.lineTo(MARGIN + WIDTH, at);
            cs.stroke();
        }

        private void text(float x, float at, float size, String s) throws IOException {
            if (s.isEmpty()) {
                return;
            }
            cs.beginText();
            cs.setFont(font, size);
            cs.newLineAtOffset(x, at);
            cs.showText(s);
            cs.endText();
        }

        private float right(String s, float size) throws IOException {
            return MARGIN + WIDTH - width(safe(s), size);
        }

        private float width(String s, float size) throws IOException {
            return font.getStringWidth(s) / 1000 * size;
        }

        /** 按宽度折行：有空格的按词折，词太长或中文按字折。至少一行。 */
        private List<String> wrap(String raw, float size, float max) throws IOException {
            List<String> out = new ArrayList<>();
            for (String para : (raw == null ? "" : raw).split("\\R", -1)) {
                String s = safe(para).strip();
                StringBuilder cur = new StringBuilder();
                float used = 0;
                int lastSpace = -1;
                for (int i = 0; i < s.length(); ) {
                    int cp = s.codePointAt(i);
                    String ch = new String(Character.toChars(cp));
                    i += ch.length();
                    float w = width(ch, size);
                    if (used + w > max && !cur.isEmpty()) {
                        String rest = "";
                        if (cp != ' ' && lastSpace > 0 && cp < 0x2E80) {
                            rest = cur.substring(lastSpace + 1);
                            cur.setLength(lastSpace);
                        }
                        out.add(cur.toString());
                        cur = new StringBuilder(rest);
                        used = rest.isEmpty() ? 0 : width(rest, size);
                        lastSpace = -1;
                        if (cp == ' ' && cur.isEmpty()) {
                            continue;
                        }
                    }
                    if (cp == ' ') {
                        lastSpace = cur.length();
                    }
                    cur.append(ch);
                    used += w;
                }
                out.add(cur.toString());
            }
            return out;
        }
    }
}
