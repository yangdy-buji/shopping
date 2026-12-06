package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.trade.api.CartApi;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 购物车行小计由后端给出（现价 × 数量），前端不做金额运算（变更 iteration-5 #810）。 */
class CartLineAmountTest {

    static CartApi.CartLineView line(Money price, Quantity quantity) {
        return new CartApi.CartLineView(
                "k",
                1,
                1,
                1,
                1,
                "sku",
                "NEW",
                "Mug",
                null,
                List.of(),
                quantity,
                price,
                price,
                false,
                true,
                null,
                Quantity.of(9),
                Map.of(),
                List.of(),
                List.of());
    }

    @Test
    void lineAmountIsCurrentPriceTimesQuantity() {
        assertThat(CartPageAssembler.line(line(Money.usd("12.49"), Quantity.of(3)))
                        .get("lineAmount"))
                .isEqualTo(Map.of("amount", "37.47", "currency", "USD"));
    }

    @Test
    void lineWithoutPriceHasNoLineAmount() {
        assertThat(CartPageAssembler.line(line(null, Quantity.ONE)).get("lineAmount"))
                .isNull();
    }
}
