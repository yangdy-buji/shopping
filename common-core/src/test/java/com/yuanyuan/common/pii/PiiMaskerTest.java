package com.yuanyuan.common.pii;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 防回退：任何改动都不能让这些明文漏到日志里（“非功能与安全基线”§5）。 */
class PiiMaskerTest {

    @Test
    void masksByType() {
        assertThat(PiiMasker.maskEmail("jane.doe@example.com")).isEqualTo("j***@example.com");
        assertThat(PiiMasker.maskPhone("(415) 555-0123")).isEqualTo("***23");
        assertThat(PiiMasker.maskName("Jane  Doe")).isEqualTo("J*** D***");
        assertThat(PiiMasker.maskCard("4242 4242 4242 4242")).isEqualTo("****4242");
        assertThat(PiiMasker.maskIp("203.0.113.42")).isEqualTo("203.0.*.*");
        assertThat(PiiMasker.mask("1 Infinite Loop, Cupertino", PiiType.ADDRESS))
                .isEqualTo("***");
        assertThat(PiiMasker.mask(null, PiiType.EMAIL)).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "contact jane.doe+promo@example.co.uk now",
                "call +1 415-555-0123 please",
                "call (415) 555-0123",
                "phone 415.555.0123",
                "card 4242424242424242 declined",
                "card 4000-0025-0000-3155 3ds"
            })
    void scrubRemovesPlaintext(String input) {
        String out = PiiMasker.scrub(input);
        assertThat(out).doesNotContain("jane.doe", "555-0123", "555.0123", "4242424242424242", "4000-0025-0000");
        assertThat(out).contains("***");
    }

    @Test
    void scrubKeepsBusinessIdentifiers() {
        // 订单号、金额、时间戳不应被误杀
        String text = "order P2610300012 amount 19.99 at 2026-11-02T15:04:05Z sku 1234567890123";
        assertThat(PiiMasker.scrub(text)).isEqualTo(text);
    }

    @Test
    void luhn() {
        assertThat(PiiMasker.luhn("4242424242424242")).isTrue();
        assertThat(PiiMasker.luhn("4242424242424241")).isFalse();
    }

    @Test
    void chineseMobileKeepsFirstThreeAndLastFourDigits() {
        assertThat(PiiMasker.maskCnMobile("13812341234")).isEqualTo("+86-138****1234");
        assertThat(PiiMasker.maskCnMobile("+86 138-1234-5678")).isEqualTo("+86-138****5678");
        assertThat(PiiMasker.maskCnMobile("(415) 555-0123")).isNull();
        assertThat(PiiMasker.maskCnMobile(null)).isNull();
    }
}
