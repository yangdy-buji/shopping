package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.CheckoutApi;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

/** 结算行带商品退货政策的无理由标记（C4-2c，cn-#45）：中国站结算页据此标“不支持七天无理由”；快照没有政策时不输出。 */
class CheckoutLineReturnableTest {

    private static final Currency CNY = Currency.getInstance("CNY");

    @Test
    void lineDataCarriesReturnableOnlyWhenTheOfferHasAReturnPolicy() {
        CheckoutPageAssembler.Groups groups =
                new CheckoutPageAssembler.Groups(mock(MerchantApi.class), new ShopMessages(new StaticMessageSource()));
        CheckoutApi.SplitGroupView g = new CheckoutApi.SplitGroupView(
                "G1",
                1L,
                "VS",
                FulfillmentType.PHYSICAL,
                null,
                null,
                false,
                List.of(),
                null,
                Money.zero(CNY),
                null,
                List.of(line("L1", false), line("L2", true), line("L3", null)));
        CheckoutApi.CheckoutResult r = new CheckoutApi.CheckoutResult(
                "S1",
                null,
                1,
                null,
                "T",
                null,
                null,
                List.of(g),
                null,
                List.of(),
                List.of(),
                List.of(),
                null,
                0,
                List.of(),
                List.of());

        Map<String, Map<String, Object>> lines = new java.util.HashMap<>();
        groups.provide(r, new ComponentProvider.PageContext(1L, "zh-CN", Map.of())).stream()
                .filter(c -> c.type().equals("line"))
                .forEach(c -> lines.put((String) c.data().get("lineKey"), c.data()));

        assertThat(lines.get("L1")).containsEntry("returnable", false);
        assertThat(lines.get("L2")).containsEntry("returnable", true);
        assertThat(lines.get("L3")).doesNotContainKey("returnable");
    }

    private static CheckoutApi.CheckoutLineView line(String key, Boolean returnable) {
        Money price = Money.of("10.00", CNY);
        return new CheckoutApi.CheckoutLineView(
                key,
                ItemType.GOODS,
                null,
                11L,
                22L,
                "Mug",
                null,
                List.of(),
                price,
                price,
                Quantity.ONE,
                price,
                Money.zero(CNY),
                Money.zero(CNY),
                price,
                Quantity.of(5),
                Map.of(),
                List.of(),
                List.of(),
                returnable);
    }
}
