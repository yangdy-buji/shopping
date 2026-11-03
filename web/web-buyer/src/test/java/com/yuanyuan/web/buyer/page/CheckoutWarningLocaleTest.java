package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.trade.api.CheckoutApi;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/** 结算页计价警告按页面 Locale 解析（提示文案 I18N #233）：有译文用译文，缺 key 用警告自带的英文。 */
class CheckoutWarningLocaleTest {

    @Test
    void warningsAreResolvedWithThePageLocaleAndFallBackToTheirEnglishText() {
        StaticMessageSource source = new StaticMessageSource();
        source.setAlwaysUseMessageFormat(true);
        source.addMessage("price.warning.OUT_OF_STOCK.limited", Locale.FRENCH, "Plus que {0} en stock.");
        CheckoutPageAssembler assembler = new CheckoutPageAssembler(List.of(), new ShopMessages(source));

        PriceWarning keyed = PriceWarning.keyed(
                "OUT_OF_STOCK", "L1", false, MessageText.of("price.warning.OUT_OF_STOCK.limited", 3));
        PriceWarning literal = new PriceWarning("UNDELIVERABLE", "seller:1", "Carrier text.", true);
        CheckoutApi.CheckoutResult r = result(List.of(keyed, literal));

        PageView fr = assembler.assemble(r, new ComponentProvider.PageContext(1L, "fr", Map.of()));
        assertThat(fr.messages())
                .extracting(PageView.PageMessage::text)
                .containsExactly("Plus que 3 en stock.", "Carrier text.");

        PageView en = assembler.assemble(r, new ComponentProvider.PageContext(1L, "en-US", Map.of()));
        assertThat(en.messages())
                .extracting(PageView.PageMessage::text)
                .containsExactly("Only 3 left in stock.", "Carrier text.");
        assertThat(en.messages()).extracting(PageView.PageMessage::level).containsExactly("WARN", "BLOCK");
    }

    private static CheckoutApi.CheckoutResult result(List<PriceWarning> warnings) {
        return new CheckoutApi.CheckoutResult(
                "S1", null, 1, null, "T", null, null, List.of(), null, List.of(), List.of(), warnings, null, 0,
                List.of(), List.of());
    }
}
