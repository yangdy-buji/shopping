package com.yuanyuan.web.buyer.page;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.CheckoutApi;
import java.nio.charset.StandardCharsets;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

/** 结算页分组的“发货地”按请求语言取文案（中国站 C5-2 走查，cn-#55）：中国站“浙江省发货”，美国站沿用“Ships from CA”。 */
class CheckoutShipsFromLocaleTest {

    private static final Currency CNY = Currency.getInstance("CNY");

    @Test
    void shipsFromIsLocalizedFromTheWarehouseState() {
        assertThat(shipsFrom("zh-CN", "浙江省")).isEqualTo("浙江省发货");
        assertThat(shipsFrom("en-US", "CA")).isEqualTo("Ships from CA");
    }

    @Test
    void groupsWithoutWarehouseStateKeepTheTradeFallback() {
        assertThat(shipsFrom("zh-CN", null)).isEqualTo("Ships from NJ");
    }

    private static Object shipsFrom(String locale, String state) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("i18n/messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        CheckoutPageAssembler.Groups groups =
                new CheckoutPageAssembler.Groups(mock(MerchantApi.class), new ShopMessages(source));
        CheckoutApi.SplitGroupView g = new CheckoutApi.SplitGroupView(
                "G1",
                1L,
                "VS",
                FulfillmentType.PHYSICAL,
                null,
                "Ships from NJ",
                true,
                List.of(),
                null,
                Money.zero(CNY),
                null,
                List.of(),
                List.of(),
                state);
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
        return groups.provide(r, new ComponentProvider.PageContext(1L, locale, Map.of())).stream()
                .filter(c -> c.type().equals("shopGroup"))
                .findFirst()
                .orElseThrow()
                .data()
                .get("warehouseDisplayName");
    }
}
