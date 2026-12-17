package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 通知变量文字与模板语言按站点（cn-#57）：中国站中文、金额 ¥；美国站不变。 */
class NoticeTextTest {

    @Test
    void moneyUsesTheCurrencyOfTheAmount() {
        assertThat(NoticeText.money(Money.of(new BigDecimal("64.95"), Currency.getInstance("CNY"))))
                .isEqualTo("¥64.95");
        assertThat(NoticeText.money(Money.of(new BigDecimal("5"), Currency.getInstance("USD"))))
                .isEqualTo("$5.00");
        assertThat(NoticeText.money(Money.of(new BigDecimal("3.5"), Currency.getInstance("EUR"))))
                .isEqualTo("EUR 3.50");
        assertThat(NoticeText.money(null)).isEmpty();
        assertThat(InboxListener.money(Money.of(new BigDecimal("64.95"), Currency.getInstance("CNY"))))
                .isEqualTo("¥64.95");
    }

    @Test
    void chineseTextsForTheChinaSite() {
        assertThat(NoticeText.aftersaleStatus(true, "WAIT_BUYER_RETURN")).isEqualTo("已同意，请寄回商品");
        assertThat(NoticeText.aftersaleStatus(true, "INTERCEPTING")).isNull();
        assertThat(NoticeText.closeReason(true, "BUYER_CANCEL", true)).isEqualTo("订单已取消，款项已原路退回。");
        assertThat(NoticeText.closeReason(true, "PAY_TIMEOUT", false)).isEqualTo("订单超时未支付。");
        assertThat(NoticeText.carrierLine(true, "SF")).isEqualTo("（顺丰速运）");
        assertThat(NoticeText.carrierLine(true, "EMS")).isEqualTo("（EMS）");
        assertThat(NoticeText.carrierLine(true, " ")).isEmpty();
        assertThat(NoticeText.remedy(true, "REPLACE")).isEqualTo("免费换新");
        assertThat(NoticeText.date(true, Instant.parse("2026-12-08T12:00:00Z"))).matches("2026年12月\\d{1,2}日");
    }

    @Test
    void englishTextsAreUnchanged() {
        assertThat(NoticeText.aftersaleStatus(false, "WAIT_BUYER_RETURN"))
                .isEqualTo("approved — please send the item back");
        assertThat(NoticeText.carrierLine(false, "UPS")).isEqualTo(" with UPS");
        assertThat(NoticeText.remedy(false, null)).isEqualTo("a refund");
        assertThat(NoticeText.date(false, Instant.parse("2026-12-08T20:00:00Z")))
                .isEqualTo("Dec 8, 2026");
    }

    @Test
    void templateLocaleFallsBackFromRecipientToSiteToEnglish() {
        Set<String> both = Set.of("en-US", "zh-CN");
        // 中国站：只有手机号的买家解析不到收件人 → 站点语言 zh-CN
        assertThat(NotificationSendService.pickLocale(both, null, "zh-CN", () -> null))
                .isEqualTo("zh-CN");
        // 收件人语言优先
        assertThat(NotificationSendService.pickLocale(both, null, "zh-CN", () -> "en-US"))
                .isEqualTo("en-US");
        // 站点语言没有版本 → en-US
        assertThat(NotificationSendService.pickLocale(Set.of("en-US", "fr-FR"), null, "zh-CN", () -> null))
                .isEqualTo("en-US");
        // 只有 en-US：不查收件人
        assertThat(NotificationSendService.pickLocale(Set.of("en-US"), null, "zh-CN", () -> {
                    throw new AssertionError("recipient must not be resolved");
                }))
                .isEqualTo("en-US");
        // 调用方指定语言（B2B）：按指定，没有版本用 en-US，不看站点
        assertThat(NotificationSendService.pickLocale(both, "zh-CN", "en-US", () -> null))
                .isEqualTo("zh-CN");
        assertThat(NotificationSendService.pickLocale(both, "ja-JP", "zh-CN", () -> null))
                .isEqualTo("en-US");
        // 美国站
        assertThat(NotificationSendService.pickLocale(both, null, "en-US", () -> null))
                .isEqualTo("en-US");
    }
}
