package com.yuanyuan.promotion.domain;

import static com.yuanyuan.promotion.domain.QuoteEngineTest.ALL;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.EXAMPLE;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.NOW;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.amountOff;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.coupon;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.freeShip;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.input;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.line;
import static com.yuanyuan.promotion.domain.QuoteEngineTest.threshold;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightGroup;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.PromotionCalcApi.Selection;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.UnusableReason;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 引擎的边界与平局分支（金额与选优分支覆盖 ≥ 90%）。 */
class QuoteEngineBranchTest {

    static CouponCandidate custom(
            Long couponId,
            long seller,
            CouponType type,
            Money face,
            Money threshold,
            CouponPurpose purpose,
            CouponStatus status,
            Instant validTo,
            Money budget,
            boolean claimed) {
        return new CouponCandidate(
                couponId,
                600 + (couponId == null ? 0 : couponId),
                null,
                seller,
                "X",
                type,
                face,
                null,
                null,
                threshold,
                ALL,
                true,
                Bearer.PLATFORM,
                purpose,
                null,
                validTo,
                status,
                null,
                1,
                budget,
                claimed);
    }

    static PromotionRule fsRule(
            long id, long seller, Money threshold, Set<String> methods, boolean sale, int priority, Money budget) {
        return new PromotionRule(
                id,
                seller,
                PromotionType.FREE_SHIPPING,
                "FS" + id,
                ALL,
                null,
                new FreeShippingRule(threshold, methods),
                sale,
                Bearer.PLATFORM,
                priority,
                1,
                budget);
    }

    @Test
    void nullCollectionsAndEmptyLines() {
        QuoteResult r = QuoteEngine.quote(new QuoteEngine.Input(
                QuoteMode.CONFIRM, NOW, null, Money.USD, null, null, null, List.of(), null, null, null, null, "q"));
        assertThat(r.totalDiscount()).isEqualTo(Money.usd("0.00"));
        assertThat(r.chosen().giftPicks()).isEmpty();
        QuoteResult picks = QuoteEngine.quote(input(
                QuoteMode.CONFIRM,
                EXAMPLE,
                List.of(),
                List.of(),
                List.of(),
                new Selection(null, null, false, Map.of(1L, List.of(2L)))));
        assertThat(picks.chosen().giftPicks()).containsKey(1L);
    }

    @Test
    void thresholdTiesAndSkips() {
        PromotionRule noRules = new PromotionRule(
                1, 1L, PromotionType.ORDER_THRESHOLD, "N", ALL, null, null, true, Bearer.PLATFORM, 0, 1, null);
        PromotionRule nullTiers = new PromotionRule(
                2,
                1L,
                PromotionType.ORDER_THRESHOLD,
                "T",
                ALL,
                new ThresholdRules(null),
                null,
                true,
                Bearer.PLATFORM,
                0,
                1,
                null);
        PromotionRule otherSeller = threshold(3, 2L, ALL, true, 0, null, "10.00", "1.00");
        PromotionRule fsType = freeShip(4, "10.00", Set.of());
        PromotionRule zeroDiscount = new PromotionRule(
                5,
                1L,
                PromotionType.ORDER_THRESHOLD,
                "Z",
                ALL,
                new ThresholdRules(List.of(new Tier(Money.usd("10.00"), Money.usd("0.00")))),
                null,
                true,
                Bearer.PLATFORM,
                0,
                1,
                null);
        PromotionRule a = threshold(7, 1L, ALL, true, 1, null, "50.00", "5.00");
        PromotionRule b = threshold(6, 1L, ALL, true, 1, null, "50.00", "5.00");
        PromotionRule lowPrio = threshold(8, 1L, ALL, true, 0, null, "50.00", "5.00");
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CART,
                EXAMPLE,
                List.of(),
                List.of(noRules, nullTiers, otherSeller, fsType, zeroDiscount, lowPrio, a, b),
                List.of(),
                null));
        assertThat(r.applied())
                .singleElement()
                .satisfies(x -> assertThat(x.refId()).isEqualTo(6L));
        // 只有 0 元行：不参与
        QuoteResult zero = QuoteEngine.quote(input(
                QuoteMode.CART,
                List.of(line("A", 1, "0.00", 1)),
                List.of(),
                List.of(threshold(1, "0.01", "0.01")),
                List.of(),
                null));
        assertThat(zero.applied()).isEmpty();
        // 两个活动都没到门槛：提示差额更小的那个
        QuoteResult nudge = QuoteEngine.quote(input(
                QuoteMode.CART,
                List.of(line("A", 1, "40.00", 1)),
                List.of(),
                List.of(threshold(1, "60.00", "5.00"), threshold(2, "50.00", "4.00"), threshold(3, "70.00", "6.00")),
                List.of(),
                null));
        assertThat(nudge.nudges())
                .singleElement()
                .satisfies(n -> assertThat(n.promotionId()).isEqualTo(2L));
    }

    @Test
    void tinyDiscountLeavesZeroPartsOut() {
        QuoteLine big = line("A", 1, "100.00", 1);
        QuoteLine tiny = line("B", 2, "0.01", 1);
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CART, List.of(big, tiny), List.of(), List.of(), List.of(amountOff(1, "0.01", "0")), null));
        assertThat(r.lineAllocations())
                .singleElement()
                .satisfies(a -> assertThat(a.lineKey()).isEqualTo("A"));
        List<FreightGroup> freights = List.of(
                new FreightGroup("G1", 1L, "STANDARD", Money.usd("100.00")),
                new FreightGroup("G2", 1L, "STANDARD", Money.usd("0.01")));
        CouponCandidate capped = custom(
                3L,
                1L,
                CouponType.SHIPPING_OFF,
                Money.usd("0.01"),
                Money.zero(),
                CouponPurpose.MARKETING,
                CouponStatus.AVAILABLE,
                NOW.plusSeconds(3600),
                null,
                true);
        QuoteResult s =
                QuoteEngine.quote(input(QuoteMode.CONFIRM, EXAMPLE, freights, List.of(), List.of(capped), null));
        assertThat(s.freightAllocations())
                .singleElement()
                .satisfies(f -> assertThat(f.groupKey()).isEqualTo("G1"));
    }

    @Test
    void couponEdgeCases() {
        CouponCandidate nullPurpose = custom(
                1L, 1L, CouponType.AMOUNT_OFF, Money.usd("5.00"), null, null, CouponStatus.AVAILABLE, null, null, true);
        CouponCandidate expiredStatus = custom(
                2L,
                1L,
                CouponType.AMOUNT_OFF,
                Money.usd("5.00"),
                null,
                null,
                CouponStatus.EXPIRED,
                NOW.plusSeconds(60),
                null,
                true);
        CouponCandidate noFace =
                custom(3L, 1L, CouponType.AMOUNT_OFF, null, null, null, CouponStatus.AVAILABLE, null, null, true);
        CouponCandidate unclaimedSame = custom(
                null,
                1L,
                CouponType.AMOUNT_OFF,
                Money.usd("5.00"),
                null,
                null,
                CouponStatus.AVAILABLE,
                null,
                null,
                false);
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.DISPLAY,
                EXAMPLE,
                List.of(),
                List.of(),
                List.of(unclaimedSame, nullPurpose, expiredStatus, noFace),
                null));
        assertThat(r.chosen().couponId()).isEqualTo(1L);
        assertThat(r.lineAllocations()).allMatch(a -> a.purpose() == CouponPurpose.MARKETING);
        assertThat(r.couponOptions())
                .filteredOn(o -> !o.usable())
                .extracting(o -> o.reason())
                .contains(UnusableReason.EXPIRED, UnusableReason.THRESHOLD_NOT_MET);
        // 手选不可用的券：不用券
        QuoteResult manual = QuoteEngine.quote(input(
                QuoteMode.CONFIRM,
                EXAMPLE,
                List.of(),
                List.of(),
                List.of(expiredStatus),
                new Selection(2L, null, false, null)));
        assertThat(manual.chosen().couponId()).isNull();
        // 券只对本卖家的行生效
        List<QuoteLine> mixed = List.of(line("A", 1L, 1, "60.00", 1, false), line("B", 2L, 2, "60.00", 1, false));
        QuoteResult seller = QuoteEngine.quote(
                input(QuoteMode.CART, mixed, List.of(), List.of(), List.of(amountOff(1, "5.00", "0")), null));
        assertThat(seller.lineAllocations())
                .singleElement()
                .satisfies(a -> assertThat(a.lineKey()).isEqualTo("A"));
    }

    @Test
    void freeShippingEdgeCases() {
        List<QuoteLine> lines = List.of(
                line("A", 1L, 1, "60.00", 1, false),
                line("S", 1L, 3, "60.00", 1, true),
                line("O", 2L, 2, "5.00", 1, false));
        List<FreightGroup> freights = List.of(
                new FreightGroup("G1", 1L, "STANDARD", Money.usd("6.00")),
                new FreightGroup("G0", 1L, "STANDARD", null),
                new FreightGroup("G2", 2L, "STANDARD", Money.usd("4.00")));
        PromotionRule nullRule = new PromotionRule(
                9, 1L, PromotionType.FREE_SHIPPING, "N", ALL, null, null, true, Bearer.PLATFORM, 0, 1, null);
        PromotionRule threshold = threshold(10, "1000.00", "1.00");
        PromotionRule noSale = fsRule(11, 1L, Money.usd("100.00"), Set.of(), false, 0, null);
        PromotionRule nullThreshold = fsRule(12, 1L, null, null, true, 0, null);
        PromotionRule sameA = fsRule(14, 1L, Money.usd("10.00"), null, true, 3, null);
        PromotionRule sameB = fsRule(13, 1L, Money.usd("10.00"), null, true, 3, null);
        PromotionRule seller2 = fsRule(15, 2L, Money.usd("50.00"), null, true, 0, null);
        PromotionRule seller2b = fsRule(16, 2L, Money.usd("40.00"), null, true, 0, null);
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CONFIRM,
                lines,
                freights,
                List.of(nullRule, threshold, noSale, nullThreshold, sameA, sameB, seller2, seller2b),
                List.of(),
                null));
        assertThat(r.freightAllocations()).singleElement().satisfies(f -> {
            assertThat(f.groupKey()).isEqualTo("G1");
            assertThat(f.refId()).isEqualTo(13L); // 优惠相同取 priority 高、再取 id 小
        });
        // 卖家 2 两个包邮活动都没到门槛：提示差额更小的
        assertThat(r.nudges()).anyMatch(n -> n.kind() == PromoKind.SHIPPING_PROMO && n.promotionId() == 16L);
        QuoteResult prio =
                QuoteEngine.quote(input(QuoteMode.CONFIRM, lines, freights, List.of(sameA, sameB), List.of(), null));
        assertThat(prio.freightAllocations())
                .singleElement()
                .satisfies(f -> assertThat(f.refId()).isEqualTo(13L));
        PromotionRule cheap = fsRule(17, 1L, Money.usd("1.00"), Set.of("EXPEDITED"), true, 9, null);
        QuoteResult none =
                QuoteEngine.quote(input(QuoteMode.CONFIRM, lines, freights, List.of(cheap), List.of(), null));
        assertThat(none.freightAllocations()).isEmpty();
    }

    @Test
    void shippingCouponEdgeCases() {
        List<QuoteLine> lines = List.of(line("A", 1L, 1, "60.00", 1, false), line("B", 2L, 2, "30.00", 1, false));
        List<FreightGroup> freights = List.of(
                new FreightGroup("G1", 1L, "STANDARD", Money.usd("6.00")),
                new FreightGroup("G0", 1L, "STANDARD", null),
                new FreightGroup("G2", 2L, "STANDARD", Money.usd("4.00")));
        CouponCandidate expired =
                custom(1L, 1L, CouponType.SHIPPING_OFF, null, null, null, CouponStatus.AVAILABLE, NOW, null, true);
        CouponCandidate seller2 = custom(
                2L,
                2L,
                CouponType.SHIPPING_OFF,
                null,
                null,
                CouponPurpose.MARKETING,
                CouponStatus.AVAILABLE,
                NOW.plusSeconds(3600),
                null,
                true);
        CouponCandidate zeroCap = custom(
                3L,
                1L,
                CouponType.SHIPPING_OFF,
                Money.usd("0.00"),
                Money.zero(),
                null,
                CouponStatus.AVAILABLE,
                NOW.plusSeconds(3600),
                null,
                true);
        CouponCandidate budget = custom(
                4L,
                1L,
                CouponType.SHIPPING_OFF,
                null,
                Money.zero(),
                null,
                CouponStatus.AVAILABLE,
                NOW.plusSeconds(3600),
                Money.usd("1.00"),
                true);
        QuoteResult r = QuoteEngine.quote(
                input(QuoteMode.CONFIRM, lines, freights, List.of(), List.of(expired, seller2, zeroCap, budget), null));
        assertThat(r.chosen().shippingCouponId()).isEqualTo(2L);
        assertThat(r.freightAllocations())
                .singleElement()
                .satisfies(f -> assertThat(f.groupKey()).isEqualTo("G2"));
        assertThat(r.shippingCouponOptions()).extracting(o -> o.couponId()).doesNotContain(4L);
        assertThat(r.shippingCouponOptions())
                .filteredOn(o -> o.couponId() == 3L)
                .singleElement()
                .satisfies(o -> assertThat(o.reason()).isEqualTo(UnusableReason.THRESHOLD_NOT_MET));
        // 手选不可用或无增益的运费券：不用
        QuoteResult manual = QuoteEngine.quote(input(
                QuoteMode.CONFIRM, lines, freights, List.of(), List.of(expired), new Selection(null, 1L, false, null)));
        assertThat(manual.chosen().shippingCouponId()).isNull();
        // 运费码：无增益时不强制，按自动选优
        CouponCandidate shipCode = new CouponCandidate(
                null,
                10,
                78L,
                1L,
                "SHIP",
                CouponType.SHIPPING_OFF,
                Money.usd("1.00"),
                null,
                null,
                Money.usd("0"),
                ALL,
                true,
                Bearer.PLATFORM,
                CouponPurpose.MARKETING,
                null,
                null,
                CouponStatus.AVAILABLE,
                null,
                1,
                null,
                true);
        QuoteResult code = QuoteEngine.quote(new QuoteEngine.Input(
                QuoteMode.CONFIRM,
                NOW,
                null,
                Money.USD,
                lines,
                freights,
                Map.of(),
                List.of(fsRule(20, 1L, Money.usd("0"), null, true, 0, null)),
                List.of(shipCode),
                shipCode,
                null,
                null,
                "q"));
        assertThat(code.freightAllocations()).allMatch(f -> f.refType().equals("PROMOTION"));
        // 商品券码与运费码互不影响对方槽位
        CouponCandidate goodsCode = new CouponCandidate(
                null,
                11,
                79L,
                1L,
                "G",
                CouponType.AMOUNT_OFF,
                Money.usd("2.00"),
                null,
                null,
                Money.usd("0"),
                ALL,
                true,
                Bearer.PLATFORM,
                CouponPurpose.MARKETING,
                null,
                null,
                CouponStatus.AVAILABLE,
                null,
                1,
                null,
                true);
        QuoteResult g = QuoteEngine.quote(new QuoteEngine.Input(
                QuoteMode.CONFIRM,
                NOW,
                null,
                Money.USD,
                lines,
                freights,
                Map.of(),
                List.of(),
                List.of(goodsCode, seller2),
                goodsCode,
                null,
                null,
                "q"));
        assertThat(g.chosen().shippingCouponId()).isEqualTo(2L);
        QuoteResult unusableCode = QuoteEngine.quote(new QuoteEngine.Input(
                QuoteMode.CONFIRM,
                NOW,
                null,
                Money.USD,
                List.of(line("Z", 9L, 9, "10.00", 1, false)),
                List.of(),
                Map.of(),
                List.of(),
                List.of(goodsCode),
                goodsCode,
                null,
                null,
                "q"));
        assertThat(unusableCode.applied()).isEmpty();
    }

    @Test
    void scopeAndServiceLinesInEngine() {
        ScopeRule services = new ScopeRule(null, null, null, null, null, null, null, null, null, true, true);
        QuoteLine service = new QuoteLine(
                "S",
                1L,
                2L,
                2L,
                7L,
                null,
                LineType.SERVICE,
                "A",
                FulfillmentType.PHYSICAL,
                false,
                false,
                Quantity.ONE,
                Money.usd("50.00"),
                Set.of());
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CART,
                List.of(line("A", 1, "60.00", 1), service),
                List.of(),
                List.of(threshold(1, 1L, services, true, 0, null, "100.00", "10.00")),
                List.of(),
                null));
        assertThat(r.totalDiscount()).isEqualTo(Money.usd("10.00"));
        assertThat(QuoteEngine.hitTier(threshold(1, "100.00", "10.00"), Money.usd("99.99")))
                .isNull();
        assertThat(QuoteEngine.goodsDiscount(
                        custom(
                                1L,
                                1L,
                                CouponType.AMOUNT_OFF,
                                null,
                                null,
                                null,
                                CouponStatus.AVAILABLE,
                                null,
                                null,
                                true),
                        Money.usd("10"),
                        Money.zero()))
                .isEqualTo(Money.zero());
        assertThat(coupon(1, CouponType.AMOUNT_OFF, "1", null, null, "0", true, CouponStatus.AVAILABLE, null)
                        .refType())
                .isEqualTo("COUPON");
    }
}
