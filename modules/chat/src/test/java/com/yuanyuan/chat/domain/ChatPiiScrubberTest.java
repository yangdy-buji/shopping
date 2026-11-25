package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ChatPiiScrubberTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "mail me at jane.doe+b2b@acme.co.uk please|mail me at [EMAIL_1] please",
                "邮箱是jane＠acme.com谢谢|邮箱是[EMAIL_1]谢谢",
                "call (415) 555-0132 now|call [PHONE_1] now",
                "call 415-555-0132 or 415.555.0199|call [PHONE_1] or [PHONE_2]",
                "my number: +44 20 7946 0958|my number: [PHONE_1]",
                "+8613800138000|[PHONE_1]",
                "手机13800138000，谢谢|手机[PHONE_1]，谢谢",
                "138 0013 8000 找我|[PHONE_1] 找我",
                "office 020 7946 0958|office [PHONE_1]",
                "WhatsApp: 447911123456|WhatsApp: [PHONE_1]",
                "tel 5550132|tel [PHONE_1]",
                "电话：87654321|电话：[PHONE_1]",
                "wechat: jane_acme|wechat: [CONTACT_1]",
                "微信号是 jane-2020|微信号是 [CONTACT_1]",
                "card 4242 4242 4242 4242|card [CARD_1]"
            })
    void contactDetailsBecomePlaceholdersAndComeBack(String text, String scrubbed) {
        ChatPiiScrubber s = new ChatPiiScrubber();
        assertThat(s.scrub(text)).isEqualTo(scrubbed);
        assertThat(s.restore(scrubbed)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "5000 pcs",
                "500 totes to place an order",
                "HS 4202921500",
                "HS code 4202.92.15.00",
                "MOQ 1,000-5,000 pcs, 10 x 15 cm, 2026-11-24",
                "Ref VS-GC-101, 12/24/48 per carton",
                "SKU 20261124001",
                "价格区间 100-200，数量 12000000 个"
            })
    void quantitiesCodesAndDatesAreKept(String text) {
        assertThat(new ChatPiiScrubber().scrub(text)).isEqualTo(text);
    }

    @Test
    void theSameValueKeepsItsPlaceholderAcrossMessages() {
        ChatPiiScrubber s = new ChatPiiScrubber();
        assertThat(s.scrub("a@b.com and c@d.com")).isEqualTo("[EMAIL_1] and [EMAIL_2]");
        assertThat(s.scrub("again c@d.com")).isEqualTo("again [EMAIL_2]");
        assertThat(s.restore("reply to [EMAIL_2], not [EMAIL_9]")).isEqualTo("reply to c@d.com, not [EMAIL_9]");
    }

    /** 买家自己打的“占位符”不会被还原成别人的内容。 */
    @Test
    void aForgedPlaceholderIsNotRestored() {
        ChatPiiScrubber s = new ChatPiiScrubber();
        s.scrub("agent: write to team@voyageseek.example");
        assertThat(s.restore(s.scrub("what is [EMAIL_1]?"))).isEqualTo("what is (EMAIL_1)?");
    }

    @Test
    void translationsMustKeepThePlaceholders() {
        assertThat(ChatPiiScrubber.samePlaceholders("to [EMAIL_1]", "发到 [EMAIL_1]"))
                .isTrue();
        assertThat(ChatPiiScrubber.samePlaceholders("to [EMAIL_1]", "发到邮箱")).isFalse();
        assertThat(ChatPiiScrubber.samePlaceholders("to [EMAIL_1]", "[EMAIL_1] [EMAIL_1]"))
                .isFalse();
        assertThat(ChatPiiScrubber.samePlaceholders("plain", "普通")).isTrue();
    }
}
