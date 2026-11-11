package com.yuanyuan.web.buyer.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.promotion.api.StorePromotionApi;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StoreFreeShippingControllerTest {

    final StorePromotionApi api = mock(StorePromotionApi.class);
    final StoreFreeShippingController controller = new StoreFreeShippingController(api);

    @Test
    void activeStoreWideFreeShippingIsExposedWithPublicCache() {
        when(api.storeFreeShipping(1L))
                .thenReturn(Optional.of(
                        new StorePromotionApi.StoreFreeShippingView(7L, Money.usd("75"), Set.of("STANDARD"), true)));
        var res = controller.freeShipping();
        assertThat(res.getHeaders().getCacheControl()).contains("public").contains("max-age=60");
        assertThat(res.getBody().active()).isTrue();
        assertThat(res.getBody().threshold().amount()).isEqualTo("75.00");
        assertThat(res.getBody().threshold().currency()).isEqualTo("USD");
        assertThat(res.getBody().shippingMethods()).isEqualTo(List.of("STANDARD"));
    }

    @Test
    void inactiveWhenNoPromotion() {
        when(api.storeFreeShipping(1L)).thenReturn(Optional.empty());
        var body = controller.freeShipping().getBody();
        assertThat(body.active()).isFalse();
        assertThat(body.threshold()).isNull();
        assertThat(body.shippingMethods()).isEmpty();
    }
}
