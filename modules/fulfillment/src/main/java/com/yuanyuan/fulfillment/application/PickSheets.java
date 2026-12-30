package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.site.SiteContext;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * 拣货单页（4×6 英寸；中国站 76×130 毫米，与顺丰面单同一种纸，顶部留出纸上预印的顺丰标志，cn-#158），内嵌 Noto Sans SC 子集（common 的 {@code /fonts/}，GB2312 与拉丁字符），中文商品名与备注可以直接看（cn-#93）。
 * 一行放不下折行，每条最多 {@value #MAX_WRAP} 行；一页放不下续页。字体对象属于文档，一份合并 PDF 用一个实例；保存时只留用到的字形。
 */
final class PickSheets {

    private static final String FONT = "/fonts/NotoSansSC-Regular-subset.ttf";
    private static final float MM = 72 / 25.4f;
    private static final PDRectangle PAGE = new PDRectangle(288, 432);
    private static final PDRectangle CHINA_PAGE = new PDRectangle(76 * MM, 130 * MM);
    private static final float MARGIN = 14;
    private static final float TOP_GAP = 22;
    private static final float CHINA_TOP_GAP = 16 * MM;
    private static final float SIZE = 9;
    private static final float LEADING = 13;
    private static final int MAX_WRAP = 3;
    /** 字体里没有的字。 */
    private static final int MISSING = 0x25A1;

    /** 字体文件与字符表：不依赖文档，进程内只读一次。 */
    private static final class FontFile {
        static final byte[] BYTES;
        static final CmapLookup CMAP;

        static {
            try (InputStream in = PickSheets.class.getResourceAsStream(FONT)) {
                if (in == null) {
                    throw new IllegalStateException("font missing: " + FONT);
                }
                BYTES = in.readAllBytes();
                CMAP = new TTFParser().parse(new RandomAccessReadBuffer(BYTES)).getUnicodeCmapLookup();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private final PDDocument doc;
    private final PDFont font;
    private final PDRectangle size;
    private final float top;

    PickSheets(PDDocument doc) throws IOException {
        this(doc, SiteContext.chinaSite());
    }

    PickSheets(PDDocument doc, boolean chinaSite) throws IOException {
        this.doc = doc;
        this.size = chinaSite ? CHINA_PAGE : PAGE;
        this.top = size.getHeight() - (chinaSite ? CHINA_TOP_GAP : TOP_GAP);
        this.font = PDType0Font.load(doc, new ByteArrayInputStream(FontFile.BYTES), true);
    }

    /** 加一个包裹的拣货单（一页，放不下续页）。 */
    void add(List<String> lines) throws IOException {
        List<String> out = new ArrayList<>();
        for (String l : lines) {
            out.addAll(wrap(printable(l)));
        }
        int perPage = (int) ((top - MARGIN) / LEADING) + 1;
        for (int from = 0; from < out.size(); from += perPage) {
            PDPage page = new PDPage(size);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(font, SIZE);
                cs.newLineAtOffset(MARGIN, top);
                for (String l : out.subList(from, Math.min(from + perPage, out.size()))) {
                    cs.showText(l);
                    cs.newLineAtOffset(0, -LEADING);
                }
                cs.endText();
            }
        }
    }

    private List<String> wrap(String s) throws IOException {
        float max = size.getWidth() - 2 * MARGIN;
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (int cp : s.codePoints().toArray()) {
            String c = Character.toString(cp);
            if (width(line + c) > max) {
                if (out.size() == MAX_WRAP - 1) {
                    while (width(line + "…") > max) {
                        line.setLength(line.offsetByCodePoints(line.length(), -1));
                    }
                    out.add(line + "…");
                    return out;
                }
                out.add(line.toString());
                line.setLength(0);
            }
            line.append(c);
        }
        out.add(line.toString());
        return out;
    }

    private float width(String s) throws IOException {
        return font.getStringWidth(s) / 1000 * SIZE;
    }

    /** 控制字符成空格，组合用的零宽字符去掉，字体里没有的字成 □。 */
    static String printable(String s) {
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
            } else if (type != Character.FORMAT && type != Character.NON_SPACING_MARK) {
                sb.appendCodePoint(FontFile.CMAP.getGlyphId(cp) == 0 ? MISSING : cp);
            }
        });
        return sb.toString();
    }
}
