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
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 活动商品筛选（变更 iteration-5 #760）：只给生效活动的范围，文案用活动标签而不是运营活动名，offer 级范围换算成产品。 */
class QualifyingScopeTest {

    static final Instant NOW = Instant.parse("2026-11-12T12:00:00Z");

    private final PromotionCatalog catalog = mock(PromotionCatalog.class);
    private final OfferInternalApi offers = mock(OfferInternalApi.class);
    private final CouponMapper couponRows = mock(CouponMapper.class);
    private final BuyerCouponService service = new BuyerCouponService(
            catalog,
            mock(CouponIssuer.class),
            couponRows,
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

    /** 活动详情（C4-1b，cn-#41）：只给生效活动；阶梯按门槛升序、文案用活动标签；offer 级范围换算成产品；不限商品时 allItems。 */
    @Test
    void promotionDetailGivesSortedTiersLabelAndProductScope() {
        when(catalog.effectiveAnyType(eq(9L), any())).thenReturn(Optional.empty());
        assertThat(service.promotionDetail(9L)).isEmpty();

        ScopeRule scope = new ScopeRule(
                Set.of(),
                Set.of(10L),
                Set.of(),
                Set.of(30L),
                Set.of(501L),
                Set.of(),
                Set.of(502L),
                Set.of(),
                Set.of(),
                false,
                true);
        PromotionRow r = threshold(scope);
        r.rules =
                "{\"tiers\":[{\"threshold\":{\"amount\":300,\"currency\":\"USD\"},\"discount\":{\"amount\":30,\"currency\":\"USD\"}},"
                        + "{\"threshold\":{\"amount\":150,\"currency\":\"USD\"},\"discount\":{\"amount\":10,\"currency\":\"USD\"}}]}";
        r.startAt = java.time.LocalDateTime.of(2026, 11, 1, 0, 0);
        r.termsVersion = "T1";
        when(catalog.effectiveAnyType(eq(42L), any())).thenReturn(Optional.of(r));
        OfferSnapshotView included = offer(301L);
        OfferSnapshotView excluded = offer(302L);
        when(offers.batchGetOfferSnapshot(List.of(501L))).thenReturn(List.of(included));
        when(offers.batchGetOfferSnapshot(List.of(502L))).thenReturn(List.of(excluded));

        var v = service.promotionDetail(42L).orElseThrow();

        assertThat(v.label()).isEqualTo("Save $10 on $150+, Save $30 on $300+").doesNotContain("Internal");
        assertThat(v.tiers()).extracting(t -> t.threshold().toPlainString()).containsExactly("150.00", "300.00");
        assertThat(v.startAt()).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(v.endAt()).isNull();
        assertThat(v.freeShipping()).isNull();
        assertThat(v.gift()).isNull();
        assertThat(v.scope().allItems()).isFalse();
        assertThat(v.scope().categoryIds()).containsExactly(10L);
        assertThat(v.scope().productIds()).containsExactlyInAnyOrder(30L, 301L);
        assertThat(v.scope().excludeProductIds()).containsExactly(302L);
        assertThat(v.termsVersion()).isEqualTo("T1");

        PromotionRow gift = threshold(null);
        gift.scope = null;
        gift.type = "GIFT";
        gift.startAt = r.startAt;
        gift.rules = "{\"trigger\":\"QUANTITY\",\"threshold\":1,\"repeatable\":false,\"perOrderMax\":1,"
                + "\"pool\":[{\"offerId\":801,\"qtyPerSet\":{\"value\":1}}],\"chooseCount\":1}";
        when(catalog.effectiveAnyType(eq(43L), any())).thenReturn(Optional.of(gift));
        var g = service.promotionDetail(43L).orElseThrow();
        assertThat(g.label()).isEqualTo("Free gift with purchase");
        assertThat(g.gift().pool()).extracting(o -> o.offerId()).containsExactly(801L);
        assertThat(g.scope().allItems()).isTrue();
        verify(offers, never()).batchGetOfferSnapshot(List.of());
    }

    // ------------------------------------------------------------ 券适用范围与券详情（cn-#56）

    static CouponTemplateRow template(String status, ScopeRule scope) {
        CouponTemplateRow t = new CouponTemplateRow();
        t.id = 77L;
        t.sellerId = 1L;
        t.name = "New buyer $5 off";
        t.type = "AMOUNT_OFF";
        t.purpose = "MARKETING";
        t.faceValue = new java.math.BigDecimal("5.00");
        t.currency = "USD";
        t.status = status;
        t.scope = scope == null ? null : PromoSupport.write(scope);
        return t;
    }

    static ScopeRule offerScope() {
        return new ScopeRule(
                Set.of("PHYSICAL"),
                Set.of(10L),
                null,
                Set.of(30L),
                Set.of(501L),
                Set.of(31L),
                null,
                null,
                null,
                false,
                true);
    }

    @Test
    void couponScopeIsGivenForIssuedTemplatesButNotForDraftsOrUnknown() {
        when(catalog.templatesById(List.of(77L))).thenReturn(Map.of(77L, template("DRAFT", offerScope())));
        assertThat(service.couponQualifyingScope(77L)).isEmpty();
        when(catalog.templatesById(List.of(78L))).thenReturn(Map.of());
        assertThat(service.couponQualifyingScope(78L)).isEmpty();
        verify(offers, never()).batchGetOfferSnapshot(anyList());

        // 已结束的模板仍给范围：已发出的券在有效期内照常可用
        OfferSnapshotView included = offer(301L);
        when(offers.batchGetOfferSnapshot(List.of(501L))).thenReturn(List.of(included));
        for (String status : List.of("ACTIVE", "PAUSED", "ENDED")) {
            when(catalog.templatesById(List.of(77L))).thenReturn(Map.of(77L, template(status, offerScope())));
            QualifyingScopeView v = service.couponQualifyingScope(77L).orElseThrow();
            assertThat(v.promotionId()).isEqualTo(77L);
            assertThat(v.type()).isNull();
            assertThat(v.label()).isEqualTo("New buyer $5 off");
            assertThat(v.scope()).isEqualTo(offerScope());
            assertThat(v.offerProductIds()).containsExactly(301L);
        }
    }

    @Test
    void couponDetailIsOnlyForTheOwnerAndSummarisesTheScope() {
        CouponRow c = new CouponRow();
        c.id = 3L;
        c.templateId = 77L;
        c.buyerId = 42L;
        c.source = "CLAIM";
        c.status = "AVAILABLE";
        when(couponRows.selectById(3L)).thenReturn(c);
        when(catalog.templatesById(List.of(77L))).thenReturn(Map.of(77L, template("ACTIVE", offerScope())));
        OfferSnapshotView included = offer(301L);
        when(offers.batchGetOfferSnapshot(List.of(501L))).thenReturn(List.of(included));

        assertThat(service.couponDetail(43L, 3L)).isEmpty();
        assertThat(service.couponDetail(42L, 4L)).isEmpty();

        var d = service.couponDetail(42L, 3L).orElseThrow();
        assertThat(d.coupon().couponId()).isEqualTo(3L);
        assertThat(d.coupon().name()).isEqualTo("New buyer $5 off");
        assertThat(d.scope().allItems()).isFalse();
        assertThat(d.scope().categoryIds()).containsExactly(10L);
        assertThat(d.scope().productIds()).containsExactlyInAnyOrder(30L, 301L);
        assertThat(d.scope().excludeProductIds()).containsExactly(31L);
        assertThat(d.scope().fulfillmentTypes()).containsExactly("PHYSICAL");
    }

    @Test
    void sitewideCouponDetailHasAllItemsScope() {
        CouponRow c = new CouponRow();
        c.id = 3L;
        c.templateId = 77L;
        c.buyerId = 42L;
        c.source = "CLAIM";
        c.status = "AVAILABLE";
        when(couponRows.selectById(3L)).thenReturn(c);
        when(catalog.templatesById(List.of(77L))).thenReturn(Map.of(77L, template("ACTIVE", null)));

        assertThat(service.couponDetail(42L, 3L).orElseThrow().scope().allItems())
                .isTrue();
    }

    @Test
    void crossSellerCouponScopeCoversAllSellers() {
        CouponTemplateRow t = template("ACTIVE", null);
        t.crossSeller = true;
        when(catalog.templatesById(List.of(77L))).thenReturn(Map.of(77L, t));
        assertThat(service.couponQualifyingScope(77L).orElseThrow().sellerId())
                .isEqualTo(QualifyingScopeView.ALL_SELLERS);
    }
}
