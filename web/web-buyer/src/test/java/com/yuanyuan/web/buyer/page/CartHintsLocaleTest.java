package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.trade.api.CartApi;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/** 购物车店铺分组的凑单提示按页面 Locale 解析（iteration-4 #331）；只有旧式英文字符串时原样输出。 */
class CartHintsLocaleTest {

    @Test
    void hintsAreResolvedWithThePageLocale() {
        StaticMessageSource source = new StaticMessageSource();
        source.setAlwaysUseMessageFormat(true);
        source.addMessage("promo.nudge.ORDER_PROMO", Locale.FRENCH, "Encore {0} $ pour économiser {1} $");
        ShopMessages i18n = new ShopMessages(source);
        CartApi.PromoHint hint = new CartApi.PromoHint(
                "ORDER_PROMO",
                9L,
                Money.usd("6.03"),
                Money.usd("5.00"),
                "Spend $6.03 more to save $5.00",
                "promo.nudge.ORDER_PROMO",
                List.of("6.03", "5.00"));
        CartApi.CartShopGroup g =
                new CartApi.CartShopGroup(1L, null, List.of(), List.of(hint.message()), List.of(hint));

        List<Map<String, Object>> fr =
                CartPageAssembler.hints(g, new ComponentProvider.PageContext(1L, "fr", Map.of()), i18n);
        assertThat(fr).singleElement().satisfies(d -> {
            assertThat(d.get("text")).isEqualTo("Encore 6.03 $ pour économiser 5.00 $");
            assertThat(d.get("kind")).isEqualTo("ORDER_PROMO");
            // 活动 id 以字符串带给买家端（“Shop qualifying items” 链接，iteration-5 #760）
            assertThat(d.get("promotionId")).isEqualTo("9");
        });

        CartApi.CartShopGroup legacy = new CartApi.CartShopGroup(1L, null, List.of(), List.of("Old hint"));
        assertThat(CartPageAssembler.hints(legacy, new ComponentProvider.PageContext(1L, null, Map.of()), i18n))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.get("text")).isEqualTo("Old hint");
                    // 旧式字符串提示（缓存的旧报价）没有活动 id：不带链接
                    assertThat(d.get("promotionId")).isNull();
                });
    }

    @Test
    void structuredHintWithoutPromotionIdHasNoLink() {
        ShopMessages i18n = new ShopMessages(new StaticMessageSource());
        CartApi.PromoHint hint = new CartApi.PromoHint(
                "SHIPPING_PROMO", null, Money.usd("5.00"), Money.usd("6.99"), "Spend $5.00 more", null, List.of());
        assertThat(CartPageAssembler.hints(List.of(hint), new ComponentProvider.PageContext(1L, null, Map.of()), i18n))
                .singleElement()
                .satisfies(d -> assertThat(d.get("promotionId")).isNull());
    }
}
