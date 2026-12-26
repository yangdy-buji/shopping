package com.yuanyuan.trade.application.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 规格选择器可售标记与加购同一判定（变更 iteration-5 #738，UAT E26）。 */
class CartSellableProductsTest {

    final OfferInternalApi offers = mock(OfferInternalApi.class);
    final CartCatalog catalog = mock(CartCatalog.class);
    final CartService cart = new CartService(
            null,
            catalog,
            null,
            offers,
            null,
            null,
            null,
            null,
            null,
            new CartAddPolicy(mock(ExtensionExecutor.class)),
            null,
            null,
            null);

    static OfferSnapshotView offer(long id, boolean giftOnly) {
        OfferSnapshotView o = mock(OfferSnapshotView.class);
        when(o.offerId()).thenReturn(id);
        when(o.giftOnly()).thenReturn(giftOnly);
        when(o.offerStatus()).thenReturn(OfferStatus.ON_SHELF);
        when(o.productStatus()).thenReturn(ProductStatus.ACTIVE);
        when(o.saleMode()).thenReturn(SaleMode.IN_STOCK);
        when(o.fulfillmentType()).thenReturn(FulfillmentType.PHYSICAL);
        return o;
    }

    @Test
    void sellableWhenAnyOfferPassesAddVerdict() {
        OfferSnapshotView inStock = offer(11, false);
        OfferSnapshotView soldOut = offer(21, false);
        OfferSnapshotView gift = offer(22, true);
        OfferSnapshotView noPrice = offer(31, false);
        when(offers.listOnShelfOffersByProduct(1L)).thenReturn(List.of(inStock));
        when(offers.listOnShelfOffersByProduct(2L)).thenReturn(List.of(soldOut, gift));
        when(offers.listOnShelfOffersByProduct(3L)).thenReturn(List.of(noPrice));
        when(offers.listOnShelfOffersByProduct(4L)).thenReturn(List.of());
        EffectivePriceView price = mock(EffectivePriceView.class);
        when(catalog.load(anyCollection(), any()))
                .thenReturn(new CartCatalog.Facts(
                        Instant.parse("2026-11-12T00:00:00Z"),
                        Map.of(11L, inStock, 21L, soldOut, 22L, gift, 31L, noPrice),
                        Map.of(11L, price, 21L, price, 22L, price),
                        Map.of(11L, new BigDecimal("3"), 21L, BigDecimal.ZERO, 22L, new BigDecimal("9"))));

        Map<Long, Boolean> out = cart.sellableProducts(List.of(1L, 2L, 3L, 4L, 1L), null);

        // 1 有货；2 只剩缺货 offer（赠品 offer 不算）；3 无有效价；4 无在售 offer
        assertThat(out)
                .containsExactly(Map.entry(1L, true), Map.entry(2L, false), Map.entry(3L, false), Map.entry(4L, false));
    }

    @Test
    void noOffersSkipsCatalogLoad() {
        when(offers.listOnShelfOffersByProduct(5L)).thenReturn(List.of());
        assertThat(cart.sellableProducts(List.of(5L), null)).containsExactly(Map.entry(5L, false));
        verify(catalog, never()).load(anyCollection(), any());
    }
}
