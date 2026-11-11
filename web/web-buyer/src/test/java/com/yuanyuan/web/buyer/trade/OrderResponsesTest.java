package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.AftersaleSummary;
import com.yuanyuan.trade.api.LineView;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrderResponsesTest {

    /** 买家选的属性要到订单详情（变更 iteration-5 #432）：LineView 已按 buyer_visible 过滤，web 层原样输出。 */
    @Test
    void lineCarriesBuyerVisibleAttrs() {
        Money usd = Money.usd(new BigDecimal("20.00"));
        LineView line = new LineView(
                1L,
                ItemType.GOODS,
                null,
                2L,
                3L,
                "Mug",
                null,
                List.of(),
                usd,
                new Quantity(BigDecimal.ONE),
                usd,
                usd,
                usd,
                AftersaleSummary.NONE,
                Map.of("plat.packing_slip", "GIFT"),
                null);

        assertThat(OrderResponses.LineResponse.of(line).extAttrs()).containsEntry("plat.packing_slip", "GIFT");
    }
}
