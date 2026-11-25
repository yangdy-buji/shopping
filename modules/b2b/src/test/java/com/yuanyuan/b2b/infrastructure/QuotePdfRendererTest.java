package com.yuanyuan.b2b.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer.Doc;
import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer.Field;
import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer.Row;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** 报价单 PDF：中文可提取、字体内嵌、缺字形不报错、多页。 */
class QuotePdfRendererTest {

    final QuotePdfRenderer renderer = new QuotePdfRenderer();

    @Test
    void chineseTextCanBeExtractedAndTheFontIsEmbedded() throws Exception {
        byte[] pdf = renderer.render(
                doc(List.of(new Row(List.of("VS-GC-101", "珐琅徽章 Enamel pin", "5,000", "个", "0.085", "425.00"))), null));
        String text = text(pdf);
        assertThat(text)
                .contains("报价单")
                .contains("珐琅徽章 Enamel pin")
                .contains("0.085")
                .contains("合计")
                .contains("USD 425.00")
                .contains("第一行")
                .contains("第二行");
        try (PDDocument d = Loader.loadPDF(pdf)) {
            assertThat(d.getNumberOfPages()).isEqualTo(1);
            assertThat(d.getPage(0).getResources().getFontNames()).isNotEmpty();
            for (var name : d.getPage(0).getResources().getFontNames()) {
                assertThat(d.getPage(0).getResources().getFont(name).isEmbedded())
                        .isTrue();
            }
        }
        // 只嵌用到的字形：整套字体 2 MB 多
        assertThat(pdf.length).isLessThan(300_000);
    }

    @Test
    void missingGlyphsBecomeBoxesAndControlCharactersDoNotFail() throws Exception {
        assertThat(renderer.safe("A😀龘\n\t中é€￥")).isEqualTo("A□□  中é€￥");
        assertThat(renderer.safe("é")).isEqualTo("é");
        assertThat(renderer.safe("ab‍c")).isEqualTo("abc");
        assertThat(renderer.safe(null)).isEmpty();
        byte[] pdf =
                renderer.render(doc(List.of(new Row(List.of("R", "😀 龘\u0000 x", "1", "", "1.00", "1.00"))), "草稿"));
        assertThat(text(pdf)).contains("□").contains("草稿");
    }

    @Test
    void longQuotationsContinueOnNewPagesWithTheHeaderRepeated() throws Exception {
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            rows.add(new Row(List.of("R-" + i, "很长的商品名称".repeat(8) + i, "1", "pcs", "1.00", "1.00")));
        }
        byte[] pdf = renderer.render(doc(rows, null));
        try (PDDocument d = Loader.loadPDF(pdf)) {
            assertThat(d.getNumberOfPages()).isGreaterThan(2);
            PDFTextStripper s = new PDFTextStripper();
            s.setStartPage(2);
            s.setEndPage(2);
            assertThat(s.getText(d)).contains("商品").contains("2 / " + d.getNumberOfPages());
        }
        String text = text(pdf);
        for (int i = 0; i < 100; i++) {
            assertThat(text).contains("R-" + i);
        }
    }

    @Test
    void unbrokenWordsWiderThanTheColumnAreSplit() throws Exception {
        String word = "X".repeat(200);
        byte[] pdf = renderer.render(doc(List.of(new Row(List.of("R", word, "1", "", "1.00", "1.00"))), null));
        assertThat(text(pdf).replaceAll("[^X]", "")).isEqualTo(word);
    }

    static Doc doc(List<Row> rows, String watermark) {
        return new Doc(
                "报价单",
                "VoyageSeek LLC",
                List.of(new Field("报价单号", "QT1"), new Field("客户", "Acme 礼品")),
                List.of("参考编号", "商品", "数量", "单位", "单价", "金额"),
                rows,
                new Field("合计", "USD 425.00"),
                List.of(new Field("贸易术语", "FOB Ningbo"), new Field("备注", "第一行\n第二行"), new Field("交期", null)),
                watermark,
                "{0} / {1}");
    }

    static String text(byte[] pdf) throws IOException {
        try (PDDocument d = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(d);
        }
    }
}
