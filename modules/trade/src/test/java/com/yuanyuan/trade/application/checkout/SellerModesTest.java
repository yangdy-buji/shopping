package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 平台自己卖的与入驻商家的商品在中国站分开下单（iteration-5 #1071）。 */
class SellerModesTest {

    final MerchantApi merchants = mock(MerchantApi.class);
    final SellerModes modes = new SellerModes(merchants);

    @BeforeEach
    void setUp() {
        seller(1, CooperationMode.SELF);
        seller(2, CooperationMode.CONSIGNMENT);
        seller(3, CooperationMode.MARKETPLACE);
        seller(4, CooperationMode.MARKETPLACE);
    }

    private void seller(long id, CooperationMode mode) {
        when(merchants.getSeller(id)).thenReturn(new MerchantApi.SellerView(id, "s" + id, "X", "ACTIVE", mode));
    }

    private static TradePriceContext goodsOf(long... sellers) {
        List<PriceLine> lines = java.util.Arrays.stream(sellers)
                .mapToObj(id -> {
                    PriceLine l = mock(PriceLine.class);
                    when(l.itemType()).thenReturn(ItemType.GOODS);
                    when(l.sellerId()).thenReturn(id);
                    return l;
                })
                .toList();
        TradePriceContext ctx = mock(TradePriceContext.class);
        when(ctx.lines()).thenReturn(lines);
        return ctx;
    }

    @Test
    void chinaSiteKeepsOurGoodsAndMarketplaceGoodsApart() {
        try (var site = mockStatic(SiteContext.class)) {
            site.when(SiteContext::chinaSite).thenReturn(true);
            assertThatThrownBy(() -> modes.requireNotMixed(goodsOf(1, 3)))
                    .isInstanceOfSatisfying(
                            BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_SELLERS_MIXED"));
            assertThatCode(() -> modes.requireNotMixed(goodsOf(1, 2))).doesNotThrowAnyException();
            assertThatCode(() -> modes.requireNotMixed(goodsOf(3, 4))).doesNotThrowAnyException();

            site.when(SiteContext::chinaSite).thenReturn(false);
            assertThatCode(() -> modes.requireNotMixed(goodsOf(1, 3))).doesNotThrowAnyException();
        }
    }
}
