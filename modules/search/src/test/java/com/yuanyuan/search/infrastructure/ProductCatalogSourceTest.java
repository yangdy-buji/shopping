package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferInternalApi.ProductIndexView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.FrontendCategoryNode;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ProductCatalogSourceTest {

    final OfferInternalApi offers = mock(OfferInternalApi.class);
    final ProductBuyerApi buyer = mock(ProductBuyerApi.class);
    final ProductCatalogSource source = new ProductCatalogSource(offers, buyer);

    static final Instant FIRST = Instant.parse("2026-11-01T10:00:00Z");

    @Test
    void mapsProductAndOffersFromProductApi() {
        when(offers.getProductsForIndex(List.of(7L, 8L)))
                .thenReturn(List.of(product(
                        7L,
                        List.of(
                                offer(70L, OfferStatus.ON_SHELF, 0L, false, List.of()),
                                // 第 0 位置位：不可搜索；第 3 位置位：隐藏价格
                                offer(71L, OfferStatus.ON_SHELF, 1L | 8L, true, List.of(service(ServiceType.INSTALL))),
                                offer(72L, OfferStatus.OFF_SHELF, 0L, false, List.of())))));

        List<ProductForIndex> out = source.getProductsForIndex(List.of(7L, 8L, 7L));

        assertThat(out).hasSize(1);
        ProductForIndex p = out.getFirst();
        assertThat(p.productId()).isEqualTo(7L);
        assertThat(p.status()).isEqualTo("ACTIVE");
        assertThat(p.productType()).isEqualTo("GOODS");
        // 款式 slug（详情页 /p/{familySlug}-{familyId}），不是产品 slug
        assertThat(p.slug()).isEqualTo("chain-breeze");
        assertThat(p.categoryPath()).containsExactly(1L, 2L);
        assertThat(p.searchableAttrs())
                .extracting(a -> a.attrName() + "=" + a.value() + "#" + a.valueId())
                .containsExactly("Color=White#501", "Cooling capacity=null#null");
        assertThat(p.searchableAttrs().get(1).numValue()).isEqualByComparingTo("6000");
        assertThat(p.offers()).extracting(OfferForIndex::offerId).containsExactly(70L, 71L);
        OfferForIndex visible = p.offers().get(0);
        assertThat(visible.searchable()).isTrue();
        assertThat(visible.priceHidden()).isFalse();
        assertThat(visible.hasInstallService()).isFalse();
        assertThat(visible.deliveryModes()).containsExactly(DeliveryBy.PLATFORM);
        assertThat(visible.firstOnShelfAt()).isEqualTo(FIRST);
        assertThat(visible.fulfillmentType()).isEqualTo(FulfillmentType.PHYSICAL);
        OfferForIndex flagged = p.offers().get(1);
        assertThat(flagged.searchable()).isFalse();
        assertThat(flagged.priceHidden()).isTrue();
        assertThat(flagged.giftOnly()).isTrue();
        assertThat(flagged.hasInstallService()).isTrue();
    }

    @Test
    void emptyInputSkipsTheCallAndOversizedBatchIsRejected() {
        assertThat(source.getProductsForIndex(List.of())).isEmpty();
        assertThat(source.getProductsForIndex(null)).isEmpty();
        verifyNoInteractions(offers);
        List<Long> tooMany = LongStream.rangeClosed(1, 201).boxed().toList();
        assertThatThrownBy(() -> source.getProductsForIndex(tooMany)).isInstanceOf(BizException.class);
    }

    @Test
    void cursorIsDecimalProductId() {
        when(offers.listIndexableProductIds(null, 200)).thenReturn(new CursorPage<>(List.of(1L, 2L), "2"));
        when(offers.listIndexableProductIds(2L, 500)).thenReturn(new CursorPage<>(List.of(3L), null));

        assertThat(source.listIndexableProductIds(null, 200).nextCursor()).isEqualTo("2");
        assertThat(source.listIndexableProductIds("2", 5000).items()).containsExactly(3L);
        verify(offers).listIndexableProductIds(2L, 500);
        assertThatThrownBy(() -> source.listIndexableProductIds("abc", 10)).isInstanceOf(BizException.class);
    }

    @Test
    void frontendTreeIsFlattenedWithParents() {
        when(buyer.getFrontendCategoryTree())
                .thenReturn(List.of(
                        new FrontendCategoryNode(
                                1L,
                                "Appliances",
                                "https://img/a.png",
                                1,
                                List.of(),
                                List.of(new FrontendCategoryNode(
                                        11L, "Air Conditioners", null, 2, List.of(2L), List.of(), "air-conditioners")),
                                "appliances"),
                        new FrontendCategoryNode(2L, "Kitchen", null, 3, null, null, "kitchen")));

        List<FrontendCategory> flat = source.frontendCategories();

        assertThat(flat).extracting(FrontendCategory::id).containsExactly(1L, 11L, 2L);
        assertThat(flat.get(0).parentId()).isNull();
        assertThat(flat.get(0).image()).isEqualTo("https://img/a.png");
        assertThat(flat.get(1).parentId()).isEqualTo(1L);
        assertThat(flat.get(1).slug()).isEqualTo("air-conditioners");
        assertThat(flat.get(1).backendCategoryIds()).containsExactly(2L);
        assertThat(flat.get(2).backendCategoryIds()).isEmpty();
    }

    static ProductIndexView product(long id, List<OfferSnapshotView> offers) {
        return new ProductIndexView(
                id,
                100L,
                "Chain Breeze",
                "chain-breeze",
                2L,
                List.of(1L, 2L),
                List.of("Appliances", "Window AC"),
                List.of(11L),
                5L,
                "Chainco",
                ProductType.GOODS,
                "Chainco Chain Breeze 6000 BTU",
                "00012345678905",
                "CHN-6000",
                "https://img/p.jpg",
                "chainco-chain-breeze-6000-btu",
                "/p/chain-breeze-100?v=" + id,
                List.of(),
                List.of(),
                List.of("Quiet"),
                ProductStatus.ACTIVE,
                1,
                FIRST,
                FIRST,
                offers,
                List.of(
                        new IndexAttrValue(30L, "Color", 501L, "White", null),
                        new IndexAttrValue(31L, "Cooling capacity", null, null, new BigDecimal("6000"))));
    }

    static OfferSnapshotView offer(
            long id, OfferStatus status, long capFlags, boolean giftOnly, List<OfferServiceView> services) {
        return new OfferSnapshotView(
                id,
                7L,
                100L,
                2L,
                1L,
                1L,
                "SKU-" + id,
                "t",
                null,
                null,
                List.of(),
                ProductType.GOODS,
                null,
                null,
                null,
                null,
                FulfillmentType.PHYSICAL,
                null,
                List.of(DeliveryBy.PLATFORM),
                null,
                null,
                null,
                null,
                null,
                null,
                giftOnly,
                null,
                services,
                null,
                null,
                null,
                null,
                capFlags,
                null,
                status,
                ProductStatus.ACTIVE,
                0,
                0,
                FIRST,
                false);
    }

    static OfferServiceView service(ServiceType kind) {
        return new OfferServiceView(9L, 9L, kind, "OPTIONAL", false, "Install");
    }
}
