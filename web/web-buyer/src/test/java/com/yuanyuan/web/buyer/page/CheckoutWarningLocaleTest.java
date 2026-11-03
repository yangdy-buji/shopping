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

    /** 结算变化提示与优惠码结果同样按页面 Locale 解析（第二阶段 · 交易 #291、#292）；旧式无 key 的原样展示；没有警告时也会解析。 */
    @Test
    void changesAndPromoCodesAreResolvedWithThePageLocale() {
        StaticMessageSource source = new StaticMessageSource();
        source.setAlwaysUseMessageFormat(true);
        source.addMessage("price.change.FREIGHT_CHANGED.increase", Locale.FRENCH, "Livraison +{0} $");
        source.addMessage("promo.code.APPLIED", Locale.FRENCH, "Code appliqué : {0}");
        CheckoutPageAssembler assembler = new CheckoutPageAssembler(List.of(), new ShopMessages(source));
        CheckoutApi.PriceChange keyed = CheckoutApi.PriceChange.keyed(
                "FREIGHT_CHANGED", null, MessageText.of("price.change.FREIGHT_CHANGED.increase", "2.00"), null);
        CheckoutApi.PriceChange legacy = new CheckoutApi.PriceChange("TAX_CHANGED", null, "Sales tax updated.", null);
        CheckoutApi.PromoCodeView promo =
                CheckoutApi.PromoCodeView.keyed("SAVE", true, MessageText.of("promo.code.APPLIED", "Spring"));
        CheckoutApi.CheckoutResult r = new CheckoutApi.CheckoutResult(
                "S1",
                null,
                1,
                null,
                "T",
                null,
                null,
                List.of(),
                null,
                List.of(),
                List.of(promo),
                List.of(),
                null,
                0,
                List.of(keyed, legacy),
                List.of());

        CheckoutApi.CheckoutResult fr = assembler.localized(r, "fr");
        assertThat(fr.changes())
                .extracting(CheckoutApi.PriceChange::message)
                .containsExactly("Livraison +2.00 $", "Sales tax updated.");
        assertThat(fr.promoCodes().getFirst().message()).isEqualTo("Code appliqué : Spring");
        CheckoutApi.CheckoutResult en = assembler.localized(r, "en-US");
        assertThat(en.changes())
                .extracting(CheckoutApi.PriceChange::message)
                .containsExactly("Shipping +$2.00", "Sales tax updated.");
        assertThat(en.promoCodes().getFirst().message()).isEqualTo("Code applied: Spring");
        assertThat(assembler
                        .assemble(r, new ComponentProvider.PageContext(1L, "fr", Map.of()))
                        .messages())
                .extracting(PageView.PageMessage::text)
                .containsExactly("Livraison +2.00 $", "Sales tax updated.");
    }

    private static CheckoutApi.CheckoutResult result(List<PriceWarning> warnings) {
        return new CheckoutApi.CheckoutResult(
                "S1", null, 1, null, "T", null, null, List.of(), null, List.of(), List.of(), warnings, null, 0,
                List.of(), List.of());
    }
}
