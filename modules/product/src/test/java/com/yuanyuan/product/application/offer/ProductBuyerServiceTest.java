package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.domain.offer.CapFlags;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProductBuyerServiceTest {

    static ProductRow row(long id, String status) {
        ProductRow r = new ProductRow();
        r.id = id;
        r.status = status;
        return r;
    }

    @Test
    void defaultVariantPrefersOnSaleActiveThenActiveThenRetiredThenBlocked() {
        List<ProductRow> all = List.of(row(1, "BLOCKED"), row(2, "RETIRED"), row(3, "ACTIVE"), row(4, "ACTIVE"));
        assertThat(ProductBuyerService.defaultVariant(all, Set.of(4L)).id).isEqualTo(4L);
        assertThat(ProductBuyerService.defaultVariant(all, Set.of()).id).isEqualTo(3L);
        assertThat(ProductBuyerService.defaultVariant(all.subList(0, 2), Set.of()).id)
                .isEqualTo(2L);
        assertThat(ProductBuyerService.defaultVariant(all.subList(0, 1), Set.of()).id)
                .isEqualTo(1L);
    }

    @Test
    void capFlagsBits() {
        assertThat(CapFlags.priceHidden(0)).isFalse();
        assertThat(CapFlags.priceHidden(CapFlags.HIDE_PRICE)).isTrue();
        assertThat(CapFlags.addToCartDenied(CapFlags.NOT_ADDABLE)).isTrue();
        assertThat(CapFlags.addToCartDenied(CapFlags.NOT_SELLABLE)).isTrue();
        assertThat(CapFlags.addToCartDenied(CapFlags.NOT_SEARCHABLE | CapFlags.HIDE_PRICE))
                .isFalse();
    }
}
