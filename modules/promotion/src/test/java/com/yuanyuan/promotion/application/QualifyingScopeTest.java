package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.promotion.api.PromotionQueryApi.QualifyingScopeView;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 活动商品筛选（变更 iteration-5 #760）：只给生效活动的范围，文案用活动标签而不是运营活动名，offer 级范围换算成产品。 */
class QualifyingScopeTest {

    static final Instant NOW = Instant.parse("2026-11-12T12:00:00Z");

    private final PromotionCatalog catalog = mock(PromotionCatalog.class);
    private final OfferInternalApi offers = mock(OfferInternalApi.class);
    private final BuyerCouponService service = new BuyerCouponService(
            catalog,
            mock(CouponIssuer.class),
            mock(CouponMapper.class),
            mock(PromoCodeMapper.class),
            mock(PromoCodeService.class),
            mock(NewBuyers.class),
            offers,
            mock(RiskApi.class),
            Clock.fixed(NOW, ZoneOffset.UTC));

    static PromotionRow threshold(ScopeRule scope) {
        PromotionRow r = new PromotionRow();
        r.id = 42L;
        r.sellerId = 1L;
        r.type = "ORDER_THRESHOLD";
        r.name = "Internal Q4 kitchen push";
        r.includeSalePrice = false;
        r.scope = PromoSupport.write(scope);
        r.rules = "{\"tiers\":[{\"threshold\":{\"amount\":150,\"currency\":\"USD\"},"
                + "\"discount\":{\"amount\":10,\"currency\":\"USD\"}}]}";
        return r;
    }

    static OfferSnapshotView offer(long productId) {
        OfferSnapshotView o = mock(OfferSnapshotView.class);
        when(o.productId()).thenReturn(productId);
        return o;
    }

    @Test
    void notEffectivePromotionHasNoScope() {
        // 未开始、暂停、已结束、不存在：生效判定与计价同一条件（PromotionCatalog.effective），查不到即为空
        when(catalog.activeRow(7L, NOW)).thenReturn(Optional.empty());

        assertThat(service.qualifyingScope(7L)).isEmpty();
        verify(offers, never()).batchGetOfferSnapshot(anyList());
    }

    @Test
    void activePromotionGivesScopeWithBuyerLabelAndOfferProducts() {
        ScopeRule scope = new ScopeRule(
                Set.of("PHYSICAL"),
                Set.of(10L),
                Set.of(20L),
                Set.of(30L),
                Set.of(501L),
                Set.of(31L),
                Set.of(502L),
                Set.of("plat.kitchen"),
                Set.of("plat.final_sale"),
                false,
                true);
        when(catalog.activeRow(eq(42L), any())).thenReturn(Optional.of(threshold(scope)));
        OfferSnapshotView included = offer(301L);
        OfferSnapshotView excluded = offer(302L);
        when(offers.batchGetOfferSnapshot(List.of(501L))).thenReturn(List.of(included));
        when(offers.batchGetOfferSnapshot(List.of(502L))).thenReturn(List.of(excluded));

        QualifyingScopeView v = service.qualifyingScope(42L).orElseThrow();

        assertThat(v.promotionId()).isEqualTo(42L);
        assertThat(v.sellerId()).isEqualTo(1L);
        assertThat(v.type()).isEqualTo(PromotionType.ORDER_THRESHOLD);
        assertThat(v.label()).isEqualTo("Save $10 on $150+").doesNotContain("Internal");
        assertThat(v.includeSalePrice()).isFalse();
        assertThat(v.scope()).isEqualTo(scope);
        assertThat(v.offerProductIds()).containsExactly(301L);
        assertThat(v.excludedOfferProductIds()).containsExactly(302L);
    }

    @Test
    void sitewidePromotionNeedsNoOfferLookup() {
        PromotionRow r = threshold(null);
        r.scope = null;
        when(catalog.activeRow(eq(42L), any())).thenReturn(Optional.of(r));

        QualifyingScopeView v = service.qualifyingScope(42L).orElseThrow();

        assertThat(v.scope()).isEqualTo(PromoSupport.ALL);
        assertThat(v.offerProductIds()).isEmpty();
        verify(offers, never()).batchGetOfferSnapshot(anyList());
    }
}
