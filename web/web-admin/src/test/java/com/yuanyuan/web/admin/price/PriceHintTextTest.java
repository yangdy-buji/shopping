package com.yuanyuan.web.admin.price;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.PriceHint;
import com.yuanyuan.product.api.PriceSellerApi.PriceItemResult;
import com.yuanyuan.product.api.PriceType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

/** 设价提示按请求语言出文案（变更 iteration-5 #782）：后台中文；审计用英文；不改变状态与护栏命中项。 */
class PriceHintTextTest {

    private static final String EN =
            "Prices under $0.50 can't be paid by card when bought alone. We recommend at least $0.50.";

    private final ShopMessages messages = new ShopMessages(source());

    private static ResourceBundleMessageSource source() {
        ResourceBundleMessageSource s = new ResourceBundleMessageSource();
        s.setBasename("i18n/messages");
        s.setDefaultEncoding(StandardCharsets.UTF_8.name());
        s.setFallbackToSystemLocale(false);
        s.setAlwaysUseMessageFormat(true);
        return s;
    }

    private static List<PriceItemResult> applied() {
        return List.of(new PriceItemResult(
                9L,
                PriceType.REGULAR,
                ChangeRequestStatus.APPLIED,
                List.of(),
                "Price updated.",
                3L,
                List.of(new PriceHint(PriceHint.BELOW_CARD_MINIMUM, EN, "PRICE_HINT.BELOW_CARD_MINIMUM"))));
    }

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void chineseRequestGetsChineseHintAndStatusIsUnchanged() {
        LocaleContextHolder.setLocale(Locale.forLanguageTag("zh-CN"));
        var item = PriceAdminDtos.items(applied(), PriceAdminDtos.hintText(messages))
                .getFirst();
        assertThat(item.status()).isEqualTo("APPLIED");
        assertThat(item.hits()).isEmpty();
        assertThat(item.hints()).singleElement().satisfies(h -> {
            assertThat(h.code()).isEqualTo("BELOW_CARD_MINIMUM");
            assertThat(h.message()).isEqualTo("低于 $0.50 的价格，买家单独购买时无法用银行卡支付，建议不低于 $0.50。");
        });
    }

    @Test
    void englishRequestAndAuditUseEnglish() {
        LocaleContextHolder.setLocale(Locale.US);
        assertThat(PriceAdminDtos.items(applied(), PriceAdminDtos.hintText(messages))
                        .getFirst()
                        .hints()
                        .getFirst()
                        .message())
                .isEqualTo(EN);
        assertThat(PriceAdminDtos.items(applied()).getFirst().hints().getFirst().message())
                .isEqualTo(EN);
    }
}
