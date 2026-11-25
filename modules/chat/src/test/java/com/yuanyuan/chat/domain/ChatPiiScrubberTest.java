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
                "邮箱是jane@acme.com谢谢|邮箱是[EMAIL_1]谢谢",
                "call (415) 555-0132 now|call [PHONE_1] now",
                "call 415-555-0132 or 415.555.0199|call [PHONE_1] or [PHONE_2]",
                "my number: +44 20 7946 0958|my number: [PHONE_1]",
                "+8613800138000|[PHONE_1]",
                "手机13800138000，谢谢|手机[PHONE_1]，谢谢",
                "138 0013 8000 找我|[PHONE_1] 找我",
                "office 020 7946 0958|office [PHONE_1]",
                "WhatsApp: 447911123456|WhatsApp: [PHONE_1]",
                "tel 5550132|tel [PHONE_1]",
                "电话:87654321|电话:[PHONE_1]",
                "wechat: jane_acme|wechat: [CONTACT_1]",
                "微信号是 jane-2020|微信号是 [CONTACT_1]",
                "8613800138000|[PHONE_1]",
                "86-138-0013-8000|[PHONE_1]",
                "138.0013.8000|[PHONE_1]",
                "07911 123456|[PHONE_1]",
                "44 7911 123456|[PHONE_1]",
                "微信abc12345|微信[CONTACT_1]",
                "加我微信 abc12345|加我微信 [CONTACT_1]",
                "my whatsapp 447911123456|my whatsapp [PHONE_1]",
                "name at gmail dot com|[EMAIL_1]",
                "name (at) gmail (dot) com|[EMAIL_1]",
                "josé@x.com|[EMAIL_1]",
                "张@例子.中国|[EMAIL_1]",
                "card 4111.1111.1111.1111|card [CARD_1]",
                "card 4242 4242 4242 4242|card [CARD_1]",
                "foo(at)bar.com|[EMAIL_1]",
                "telegram @seller_abc|telegram [CONTACT_1]",
                "vx: abc12345|vx: [CONTACT_1]",
                "v信 abc12345|v信 [CONTACT_1]",
                "66 9 1234 5678|[PHONE_1]",
                "008613800138000|[PHONE_1]"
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

    /** 全角写法先归一再认。 */
    @ParameterizedTest
    @CsvSource({"１３８００１３８０００,[PHONE_1]", "ａｂｃ＠ｘ．ｃｏｍ,[EMAIL_1]", "abc＠gmail。com,[EMAIL_1]", "４１１１１１１１１１１１１１１１,[CARD_1]"})
    void fullWidthFormsAreRecognised(String text, String scrubbed) {
        assertThat(new ChatPiiScrubber().scrub(text)).isEqualTo(scrubbed);
    }

    /** 给买家看的不还原任何占位：邮箱、社交账号一栏都可以夹带文字。 */
    @Test
    void nothingComesBackInAnAnswerToTheBuyer() {
        ChatPiiScrubber s = new ChatPiiScrubber();
        s.scrub("样品免费@现货.已认证, wechat: USD2.5each, +1 415 555 0132");
        assertThat(ChatPiiScrubber.generic("[EMAIL_1] / [CONTACT_1] / [PHONE_1] / [EMAIL_9]", false))
                .isEqualTo("the email you provided / the contact details you provided / the phone number you provided"
                        + " / the email you provided");
        assertThat(ChatPiiScrubber.generic("您的邮箱 [EMAIL_1]、[PHONE_1]、[CARD_1]", true))
                .isEqualTo("您的邮箱 您留的邮箱、您留的电话、您留的联系方式");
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
