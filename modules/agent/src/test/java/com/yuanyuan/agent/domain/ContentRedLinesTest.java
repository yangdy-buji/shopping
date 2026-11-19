package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 内容红线（平台 SPI 计划 G1）：每类红线一正一反；大小写与全角变形；边界写法宁严勿松。 */
class ContentRedLinesTest {

    private static List<String> codes(String text) {
        return ContentRedLines.check(text).stream()
                .map(ContentRedLines.Hit::violationCode)
                .toList();
    }

    @ParameterizedTest(name = "{0} 命中 {1}")
    @CsvSource(
            delimiter = '|',
            value = {
                "This serum is 100% effective for every skin type|UNPROVEN_EFFICACY",
                "Scientifically proven to boost energy|UNPROVEN_EFFICACY",
                "Proudly Made in USA|ORIGIN_CLAIM",
                "Manufactured in the United States|ORIGIN_CLAIM",
                "Made in China quality|ORIGIN_CLAIM",
                "FDA approved formula|CERT_CLAIM",
                "UL listed charger|CERT_CLAIM",
                "Recommended by dermatologists|CERT_CLAIM",
                "Today only: grab yours|FAKE_URGENCY",
                "Last chance, only 3 left!|FAKE_URGENCY",
                "I bought this for my kitchen and love it|FAKE_REVIEW",
                "My customers love this lamp|FAKE_REVIEW",
                "As seen on TV|IMPERSONATION",
                "Just like Nike running shoes|IMPERSONATION",
                "Worn by influencers everywhere|IMPERSONATION"
            })
    void positive(String text, String code) {
        assertThat(codes(text)).contains(code);
    }

    @ParameterizedTest(name = "{0} 不命中")
    @CsvSource(
            delimiter = '|',
            value = {
                "Gentle formula for daily use",
                "Ships from our California warehouse",
                "Made with recycled aluminum",
                "Includes a USB-C charging cable",
                "Order today and it ships tomorrow",
                "Customers can return it within 30 days",
                "Great for running and hiking",
                "Seen in our spring catalog",
                "A pinecone-shaped night light",
                "Shop the collection now"
            })
    void negative(String text) {
        assertThat(ContentRedLines.check(text)).isEmpty();
    }

    @Test
    void caseAndFullWidthVariantsStillHit() {
        assertThat(codes("MADE IN usa")).containsExactly(ContentRedLines.ORIGIN_CLAIM);
        assertThat(codes("ＭＡＤＥ ＩＮ ＵＳＡ")).containsExactly(ContentRedLines.ORIGIN_CLAIM);
        assertThat(codes("ｆｄａ　ａｐｐｒｏｖｅｄ")).containsExactly(ContentRedLines.CERT_CLAIM);
        assertThat(codes("Don’t miss out")).containsExactly(ContentRedLines.FAKE_URGENCY);
    }

    /** 边界写法按「宁严勿松」同样命中，固定该行为。 */
    @Test
    void borderlineWordingIsTreatedStrictly() {
        assertThat(codes("Made in USA-style denim")).containsExactly(ContentRedLines.ORIGIN_CLAIM);
        assertThat(codes("American-made look")).containsExactly(ContentRedLines.ORIGIN_CLAIM);
        assertThat(codes("Made in U.S.A.")).containsExactly(ContentRedLines.ORIGIN_CLAIM);
    }

    @Test
    void spansPointIntoTheOriginalText() {
        String text = "Ｂｉｇ sale. ＭＡＤＥ ＩＮ ＵＳＡ!";
        ContentRedLines.Hit hit = ContentRedLines.check(text).getFirst();
        assertThat(text.substring(hit.start(), hit.end())).isEqualTo("ＭＡＤＥ ＩＮ ＵＳＡ");
        assertThat(hit.matched()).isEqualTo("ＭＡＤＥ ＩＮ ＵＳＡ");
        assertThat(ContentRedLines.normalize(text)).hasSameSizeAs(text);
    }

    @Test
    void ruleCodesMapToViolationCodes() {
        assertThat(ContentRedLines.violationOf("redline.cert.mark")).isEqualTo(ContentRedLines.CERT_CLAIM);
        assertThat(ContentRedLines.violationOf("redline.persona")).isEqualTo(ContentRedLines.FAKE_REVIEW);
        assertThat(ContentRedLines.violationOf("redline.custom.x")).isEqualTo(ContentRedLines.CONTENT_REDLINE);
        assertThat(ContentRedLines.violationOf("ops.whatever")).isEqualTo(ContentRedLines.CONTENT_REDLINE);
        assertThat(ContentRedLines.messageKey("CERT_CLAIM")).isEqualTo("AGT_CONTENT.CERT_CLAIM");
        // 内置规则都带已知类别，且不匹配空串（product RuleBook 会拒绝）
        assertThat(ContentRedLines.builtin()).allSatisfy(r -> {
            assertThat(ContentRedLines.violationOf(r.code())).isNotEqualTo(ContentRedLines.CONTENT_REDLINE);
            assertThat(Pattern.compile(r.pattern()).matcher("").matches()).isFalse();
        });
    }

    @Test
    void nullAndEmptyAreClean() {
        assertThat(ContentRedLines.check(null)).isEmpty();
        assertThat(ContentRedLines.check("")).isEmpty();
    }
}
