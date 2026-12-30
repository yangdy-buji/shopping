package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** 拣货单（cn-#93）：中文可读、长行折行、放不下续页。 */
class PickSheetsTest {

    record Rendered(int pages, String text) {}

    static Rendered render(List<String> lines) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            new PickSheets(doc).add(lines);
            doc.save(buf);
        }
        try (PDDocument doc = Loader.loadPDF(buf.toByteArray())) {
            return new Rendered(doc.getNumberOfPages(), new PDFTextStripper().getText(doc));
        }
    }

    @Test
    void chineseTitlesAreReadable() throws Exception {
        Rendered r = render(List.of("拣货单  PK1", "", "2 x 陶瓷马克杯（蓝色）", "备注：放门卫"));
        assertThat(r.pages()).isEqualTo(1);
        assertThat(r.text()).contains("拣货单", "2 x 陶瓷马克杯（蓝色）", "备注：放门卫").doesNotContain("?");
    }

    @Test
    void longLinesWrapAndAreCutAfterThreeLines() throws Exception {
        Rendered r = render(List.of("1 x " + "超长商品名".repeat(40), "END"));
        assertThat(r.text().strip().lines()).hasSize(4);
        assertThat(r.text()).contains("…").contains("END");
    }

    @Test
    void manyLinesContinueOnTheNextPage() throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            lines.add(i + " x 商品");
        }
        Rendered r = render(lines);
        assertThat(r.pages()).isEqualTo(2);
        assertThat(r.text()).contains("1 x 商品", "40 x 商品");
    }

    @Test
    void chinaSiteUsesTheSmallSfLabelSize() throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            lines.add(i + " x 陶瓷马克杯（蓝色）");
        }
        try (PDDocument doc = new PDDocument()) {
            new PickSheets(doc, true).add(lines);
            assertThat(doc.getNumberOfPages()).isEqualTo(2);
            PDRectangle box = doc.getPage(0).getMediaBox();
            assertThat(box.getWidth() / 72 * 25.4).isCloseTo(76, within(0.1));
            assertThat(box.getHeight() / 72 * 25.4).isCloseTo(130, within(0.1));
        }
    }

    @Test
    void charactersOutsideTheFontBecomeABox() {
        assertThat(PickSheets.printable("a\tb\u200d😀")).isEqualTo("a b□");
        assertThat(PickSheets.printable(null)).isEmpty();
    }
}
