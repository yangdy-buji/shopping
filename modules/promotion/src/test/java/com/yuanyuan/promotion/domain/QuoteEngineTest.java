package com.yuanyuan.promotion.domain;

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
import com.yuanyuan.promotion.api.PromotionCalcApi.LineAllocation;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.PromotionCalcApi.Selection;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.UnusableReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** 营销叠加与互斥、分摊尾差用例库（设计“计算顺序与叠加”与专题“价格与金额一致性”§4.4 示例）。 */
class QuoteEngineTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");
    static final ScopeRule ALL = new ScopeRule(null, null, null, null, null, null, null, null, null, false, true);

    static QuoteLine line(String key, long offerId, String amount, int qty) {
        return line(key, 1L, offerId, amount, qty, false);
    }

    static QuoteLine line(String key, long seller, long offerId, String amount, int qty, boolean sale) {
        return new QuoteLine(
                key,
                seller,
                offerId * 10,
                offerId,
                100L,
                null,
                LineType.GOODS,
                null,
                FulfillmentType.PHYSICAL,
                false,
                sale,
                Quantity.of(qty),
                Money.usd(amount),
                Set.of());
    }

    static PromotionRule threshold(long id, String... tiers) {
        return threshold(id, 1L, ALL, true, 0, null, tiers);
    }

    static PromotionRule threshold(
            long id, long seller, ScopeRule scope, boolean sale, int priority, Money budget, String... tiers) {
        List<Tier> list = new ArrayList<>();
        for (int i = 0; i < tiers.length; i += 2) {
            list.add(new Tier(Money.usd(tiers[i]), Money.usd(tiers[i + 1])));
        }
        return new PromotionRule(
                id,
                seller,
                PromotionType.ORDER_THRESHOLD,
                "Promo " + id,
                scope,
                new ThresholdRules(list),
                null,
                sale,
                Bearer.PLATFORM,
                priority,
                3,
                budget);
    }

    static PromotionRule freeShip(long id, String threshold, Set<String> methods) {
        return new PromotionRule(
                id,
                1L,
                PromotionType.FREE_SHIPPING,
                "Free shipping",
                ALL,
                null,
                new FreeShippingRule(Money.usd(threshold), methods),
                true,
                Bearer.PLATFORM,
                0,
                1,
                null);
    }

    static CouponCandidate amountOff(long couponId, String face, String threshold) {
        return coupon(couponId, CouponType.AMOUNT_OFF, face, null, null, threshold, true, CouponStatus.AVAILABLE, null);
    }

    static CouponCandidate coupon(
            long couponId,
            CouponType type,
            String face,
            String percent,
            String max,
            String threshold,
            boolean stack,
            CouponStatus status,
            Instant validTo) {
        return new CouponCandidate(
                couponId,
                500 + couponId,
                null,
                1L,
                "Coupon " + couponId,
                type,
                face == null ? null : Money.usd(face),
                percent == null ? null : new BigDecimal(percent),
                max == null ? null : Money.usd(max),
                Money.usd(threshold),
                ALL,
                stack,
                Bearer.PLATFORM,
                CouponPurpose.MARKETING,
                NOW.minusSeconds(3600),
                validTo == null ? NOW.plusSeconds(86_400 * 10) : validTo,
                status,
                null,
                2,
                null,
                true);
    }

    /** 平台券：所有商家的商品都能用（变更 iteration-5 #1067）。 */
    static CouponCandidate crossSeller(long couponId, String face, String threshold, ScopeRule scope, boolean stack) {
        CouponCandidate c = amountOff(couponId, face, threshold);
        return new CouponCandidate(
                c.couponId(),
                c.templateId(),
                null,
                1L,
                c.name(),
                c.type(),
                c.faceValue(),
                null,
                null,
                c.threshold(),
                scope,
                stack,
                Bearer.PLATFORM,
                c.purpose(),
                c.validFrom(),
                c.validTo(),
                c.status(),
                null,
                2,
                null,
                true,
                true);
    }

    static QuoteEngine.Input input(
            QuoteMode mode,
            List<QuoteLine> lines,
            List<FreightGroup> freights,
            List<PromotionRule> promos,
            List<CouponCandidate> coupons,
            Selection sel) {
        return new QuoteEngine.Input(
                mode, NOW, null, Money.USD, lines, freights, Map.of(), promos, coupons, null, sel, null, "q1");
    }

    static Money sum(QuoteResult r, PromoKind kind, String lineKey) {
        return r.lineAllocations().stream()
                .filter(a -> a.kind() == kind && a.lineKey().equals(lineKey))
                .map(LineAllocation::amount)
                .reduce(Money.zero(), Money::plus);
    }

    static final List<QuoteLine> EXAMPLE = List.of(line("A", 1, "80.00", 1), line("B", 2, "30.00", 2));

    @Test
    void goldenExampleFromPriceConsistencyTopic() {
        // 吸尘器 A $80 × 1、滤网 B $15 × 2；满 $100 减 $10；券减 $5
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CONFIRM,
                EXAMPLE,
                List.of(),
                List.of(threshold(1, "100.00", "10.00")),
                List.of(amountOff(7, "5.00", "0")),
                null));
        assertThat(sum(r, PromoKind.ORDER_PROMO, "A")).isEqualTo(Money.usd("7.27"));
        assertThat(sum(r, PromoKind.ORDER_PROMO, "B")).isEqualTo(Money.usd("2.73"));
        assertThat(sum(r, PromoKind.COUPON, "A")).isEqualTo(Money.usd("3.64"));
        assertThat(sum(r, PromoKind.COUPON, "B")).isEqualTo(Money.usd("1.36"));
        assertThat(r.totalDiscount()).isEqualTo(Money.usd("15.00"));
        assertThat(r.chosen().couponId()).isEqualTo(7L);
        assertThat(r.applied()).extracting(a -> a.kind()).containsExactly(PromoKind.ORDER_PROMO, PromoKind.COUPON);
        assertThat(r.lineAllocations())
                .filteredOn(a -> a.kind() == PromoKind.COUPON)
                .allMatch(a ->
                        a.purpose() == CouponPurpose.MARKETING && a.refType().equals("COUPON"));
        assertThat(r.promotionVersionDigest()).hasSize(16);
        assertThat(r.quoteId()).isEqualTo("q1");
    }

    @Test
    void allocationsAlwaysSumToTotalWithRemainders() {
        List<QuoteLine> lines = List.of(line("A", 1, "33.33", 1), line("B", 2, "33.33", 1), line("C", 3, "33.34", 1));
        QuoteResult r = QuoteEngine.quote(input(
                QuoteMode.CART,
                lines,
                List.of(),
                List.of(threshold(1, "100.00", "10.00")),
                List.of(coupon(1, CouponType.PERCENT_OFF, null, "7", null, "0", true, CouponStatus.AVAILABLE, null)),
                null));
        Money allocated =
                r.lineAllocations().stream().map(LineAllocation::amount).reduce(Money.zero(), Money::plus);
        assertThat(allocated).isEqualTo(r.totalDiscount());
        // 百分比券：满减后 90.00 × 7% = 6.30
        assertThat(r.applied().get(1).amount()).isEqualTo(Money.usd("6.30"));
        assertThat(sum(r, PromoKind.ORDER_PROMO, "A")
                        .plus(sum(r, PromoKind.ORDER_PROMO, "B"))
                        .plus(sum(r, PromoKind.ORDER_PROMO, "C")))
                .isEqualTo(Money.usd("10.00"));
    }

    @Nested
    class Threshold {

        @Test
        void highestTierWins() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, "100.00", "15.00", "50.00", "5.00")),
                    List.of(),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("15.00"));
            assertThat(r.nudges()).isEmpty();
        }

        @Test
        void belowThresholdGivesNudgeOnly() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    List.of(line("A", 1, "43.97", 1)),
                    List.of(),
                    List.of(threshold(1, "50.00", "5.00", "100.00", "15.00")),
                    List.of(),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("0.00"));
            assertThat(r.nudges()).singleElement().satisfies(n -> {
                assertThat(n.shortfall()).isEqualTo(Money.usd("6.03"));
                assertThat(n.reward()).isEqualTo(Money.usd("5.00"));
                assertThat(n.text()).isEqualTo("Add $6.03 of qualifying items to save $5.00");
                // 卖家与文案 key + 参数（iteration-4 #331；“qualifying items” 文案 iteration-5 #731）
                assertThat(n.sellerId()).isEqualTo(1L);
                assertThat(n.messageKey()).isEqualTo("promo.nudge.ORDER_PROMO_QUALIFYING");
                assertThat(n.args()).containsExactly("6.03", "5.00");
                // 活动 id 随提示带到买家端，链接 /search?promotion={id}（“Shop qualifying items”，iteration-5 #760）
                assertThat(n.promotionId()).isEqualTo(1L);
            });
        }

        @Test
        void nudgeTowardsNextTierWhenHit() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    List.of(line("A", 1, "60.00", 1)),
                    List.of(),
                    List.of(threshold(1, "50.00", "5.00", "100.00", "15.00")),
                    List.of(),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("5.00"));
            assertThat(r.nudges())
                    .singleElement()
                    .satisfies(n -> assertThat(n.shortfall()).isEqualTo(Money.usd("40.00")));
        }

        /** UAT E14（iteration-5 #730）：购物车里没有参与该活动的行时不提示凑单。 */
        @Test
        void noNudgeWhenNoLineParticipates() {
            ScopeRule onlyProduct990 =
                    new ScopeRule(null, null, null, Set.of(990L), null, null, null, null, null, false, true);
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    List.of(line("A", 1, "43.97", 1), line("B", 2, "20.00", 1)),
                    List.of(),
                    List.of(threshold(1, 1L, onlyProduct990, true, 0, null, "150.00", "10.00")),
                    List.of(),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("0.00"));
            assertThat(r.nudges()).isEmpty();
        }

        /** 部分行参与：差额只按参与行金额计算（行 B 的 productId 为 20）。 */
        @Test
        void partialParticipationCountsOnlyQualifyingLines() {
            ScopeRule onlyB = new ScopeRule(null, null, null, Set.of(20L), null, null, null, null, null, false, true);
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    List.of(line("A", 1, "100.00", 1), line("B", 2, "30.00", 1)),
                    List.of(),
                    List.of(threshold(1, 1L, onlyB, true, 0, null, "50.00", "5.00")),
                    List.of(),
                    null));
            assertThat(r.nudges()).singleElement().satisfies(n -> {
                assertThat(n.shortfall()).isEqualTo(Money.usd("20.00"));
                assertThat(n.args()).containsExactly("20.00", "5.00");
            });
        }

        /** 已达顶档：不提示。 */
        @Test
        void noNudgeWhenTopTierReached() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    List.of(line("A", 1, "120.00", 1)),
                    List.of(),
                    List.of(threshold(1, "50.00", "5.00", "100.00", "15.00")),
                    List.of(),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("15.00"));
            assertThat(r.nudges()).isEmpty();
        }

        @Test
        void displayHasNoNudges() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.DISPLAY,
                    List.of(line("A", 1, "10.00", 1)),
                    List.of(),
                    List.of(threshold(1, "50.00", "5.00")),
                    List.of(),
                    null));
            assertThat(r.nudges()).isEmpty();
            assertThat(r.promotionVersionDigest()).isEqualTo("none");
        }

        @Test
        void bestPromotionByDiscountThenPriorityThenId() {
            PromotionRule small = threshold(1, 1L, ALL, true, 9, null, "50.00", "5.00");
            PromotionRule big = threshold(2, 1L, ALL, true, 0, null, "50.00", "8.00");
            PromotionRule bigPrio = threshold(3, 1L, ALL, true, 5, null, "50.00", "8.00");
            PromotionRule bigPrioLaterId = threshold(4, 1L, ALL, true, 5, null, "50.00", "8.00");
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART, EXAMPLE, List.of(), List.of(small, big, bigPrioLaterId, bigPrio), List.of(), null));
            assertThat(r.applied())
                    .singleElement()
                    .satisfies(a -> assertThat(a.refId()).isEqualTo(3L));
        }

        @Test
        void scopeExcludesSalePriceAndOtherLines() {
            ScopeRule onlyOffer1 =
                    new ScopeRule(null, null, null, null, Set.of(1L), null, null, null, null, false, true);
            List<QuoteLine> lines = List.of(
                    line("A", 1L, 1, "60.00", 1, false),
                    line("B", 1L, 2, "60.00", 1, false),
                    line("S", 1L, 1, "60.00", 1, true));
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    lines,
                    List.of(),
                    List.of(threshold(1, 1L, onlyOffer1, false, 0, null, "50.00", "6.00")),
                    List.of(),
                    null));
            assertThat(r.lineAllocations()).singleElement().satisfies(a -> {
                assertThat(a.lineKey()).isEqualTo("A");
                assertThat(a.amount()).isEqualTo(Money.usd("6.00"));
            });
        }

        @Test
        void budgetInsufficientSkipsPromotion() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, 1L, ALL, true, 0, Money.usd("9.99"), "100.00", "10.00")),
                    List.of(),
                    null));
            assertThat(r.applied()).isEmpty();
        }

        @Test
        void eachSellerGetsItsOwnPromotion() {
            List<QuoteLine> lines = List.of(line("A", 1L, 1, "60.00", 1, false), line("B", 2L, 2, "60.00", 1, false));
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    lines,
                    List.of(),
                    List.of(
                            threshold(1, 1L, ALL, true, 0, null, "50.00", "5.00"),
                            threshold(2, 2L, ALL, true, 0, null, "50.00", "7.00")),
                    List.of(),
                    null));
            assertThat(sum(r, PromoKind.ORDER_PROMO, "A")).isEqualTo(Money.usd("5.00"));
            assertThat(sum(r, PromoKind.ORDER_PROMO, "B")).isEqualTo(Money.usd("7.00"));
        }

        @Test
        void discountCappedAtEligibleAmount() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    List.of(line("A", 1, "3.00", 1)),
                    List.of(),
                    List.of(threshold(1, "1.00", "5.00")),
                    List.of(amountOff(1, "5.00", "0")),
                    null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("3.00"));
            assertThat(r.couponOptions()).singleElement().satisfies(o -> {
                assertThat(o.usable()).isFalse();
                assertThat(o.reason()).isEqualTo(UnusableReason.OUT_OF_SCOPE);
            });
        }
    }

    @Nested
    class Coupons {

        @Test
        void autoPicksLargestThenEarliestExpiry() {
            CouponCandidate later = coupon(
                    1,
                    CouponType.AMOUNT_OFF,
                    "5.00",
                    null,
                    null,
                    "0",
                    true,
                    CouponStatus.AVAILABLE,
                    NOW.plusSeconds(86_400 * 30));
            CouponCandidate sooner = coupon(
                    2,
                    CouponType.AMOUNT_OFF,
                    "5.00",
                    null,
                    null,
                    "0",
                    true,
                    CouponStatus.AVAILABLE,
                    NOW.plusSeconds(86_400));
            CouponCandidate small = amountOff(3, "2.00", "0");
            QuoteResult r = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, List.of(), List.of(), List.of(later, small, sooner), null));
            assertThat(r.chosen().couponId()).isEqualTo(2L);
            assertThat(r.couponOptions()).extracting(o -> o.couponId()).containsExactly(2L, 1L, 3L);
        }

        @Test
        void percentCouponCappedByMaxDiscount() {
            CouponCandidate pct =
                    coupon(1, CouponType.PERCENT_OFF, null, "20", "12.00", "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult r = QuoteEngine.quote(input(QuoteMode.CART, EXAMPLE, List.of(), List.of(), List.of(pct), null));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("12.00"));
        }

        @Test
        void percentWithoutPercentIsNotUsable() {
            CouponCandidate broken =
                    coupon(1, CouponType.PERCENT_OFF, null, null, null, "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult r =
                    QuoteEngine.quote(input(QuoteMode.CART, EXAMPLE, List.of(), List.of(), List.of(broken), null));
            assertThat(r.couponOptions().getFirst().usable()).isFalse();
        }

        @Test
        void thresholdJudgedAfterOrderPromotion() {
            // 110 − 10 = 100 ≥ 100 可用；门槛 101 不可用，差 1.00
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, "100.00", "10.00")),
                    List.of(amountOff(1, "5.00", "100.00"), amountOff(2, "8.00", "101.00")),
                    null));
            assertThat(r.chosen().couponId()).isEqualTo(1L);
            assertThat(r.couponOptions())
                    .filteredOn(o -> o.couponId() == 2L)
                    .singleElement()
                    .satisfies(o -> {
                        assertThat(o.reason()).isEqualTo(UnusableReason.THRESHOLD_NOT_MET);
                        assertThat(o.shortfall()).isEqualTo(Money.usd("1.00"));
                    });
        }

        @Test
        void stateReasons() {
            CouponCandidate locked =
                    coupon(1, CouponType.AMOUNT_OFF, "5.00", null, null, "0", true, CouponStatus.LOCKED, null);
            CouponCandidate expired =
                    coupon(2, CouponType.AMOUNT_OFF, "5.00", null, null, "0", true, CouponStatus.AVAILABLE, NOW);
            CouponCandidate notStarted = new CouponCandidate(
                    3L,
                    503,
                    null,
                    1L,
                    "Later",
                    CouponType.AMOUNT_OFF,
                    Money.usd("5.00"),
                    null,
                    null,
                    Money.usd("0"),
                    ALL,
                    true,
                    Bearer.PLATFORM,
                    CouponPurpose.MARKETING,
                    NOW.plusSeconds(60),
                    NOW.plusSeconds(600),
                    CouponStatus.AVAILABLE,
                    null,
                    1,
                    null,
                    true);
            CouponCandidate otherSeller = new CouponCandidate(
                    4L,
                    504,
                    null,
                    2L,
                    "Other",
                    CouponType.AMOUNT_OFF,
                    Money.usd("5.00"),
                    null,
                    null,
                    Money.usd("0"),
                    ALL,
                    true,
                    Bearer.PLATFORM,
                    CouponPurpose.MARKETING,
                    NOW.minusSeconds(60),
                    NOW.plusSeconds(600),
                    CouponStatus.AVAILABLE,
                    null,
                    1,
                    null,
                    true);
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CART,
                    EXAMPLE,
                    List.of(),
                    List.of(),
                    List.of(locked, expired, notStarted, otherSeller),
                    null));
            assertThat(r.couponOptions())
                    .extracting(o -> o.reason())
                    .containsExactlyInAnyOrder(
                            UnusableReason.LOCKED_BY_OTHER_ORDER,
                            UnusableReason.EXPIRED,
                            UnusableReason.NOT_STARTED,
                            UnusableReason.OUT_OF_SCOPE);
            assertThat(r.chosen().couponId()).isNull();
        }

        @Test
        void couponLockedByOwnOrderIsUsableOnReplay() {
            CouponCandidate own = new CouponCandidate(
                    1L,
                    501,
                    null,
                    1L,
                    "Own",
                    CouponType.AMOUNT_OFF,
                    Money.usd("5.00"),
                    null,
                    null,
                    Money.usd("0"),
                    ALL,
                    true,
                    Bearer.PLATFORM,
                    CouponPurpose.MARKETING,
                    NOW.minusSeconds(60),
                    NOW.plusSeconds(600),
                    CouponStatus.LOCKED,
                    "P-1",
                    1,
                    null,
                    true);
            QuoteResult r = QuoteEngine.quote(new QuoteEngine.Input(
                    QuoteMode.SUBMIT,
                    NOW,
                    "P-1",
                    Money.USD,
                    EXAMPLE,
                    List.of(),
                    Map.of(),
                    List.of(),
                    List.of(own),
                    null,
                    null,
                    null,
                    "q"));
            assertThat(r.chosen().couponId()).isEqualTo(1L);
        }

        @Test
        void manualSelectionAndNoCoupon() {
            List<CouponCandidate> cs = List.of(amountOff(1, "5.00", "0"), amountOff(2, "8.00", "0"));
            QuoteResult manual = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, List.of(), List.of(), cs, new Selection(1L, null, false, null)));
            assertThat(manual.chosen().couponId()).isEqualTo(1L);
            assertThat(manual.totalDiscount()).isEqualTo(Money.usd("5.00"));
            QuoteResult none = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, List.of(), List.of(), cs, new Selection(null, null, true, null)));
            assertThat(none.chosen().couponId()).isNull();
            assertThat(none.chosen().noCoupon()).isTrue();
            assertThat(none.totalDiscount()).isEqualTo(Money.usd("0.00"));
            QuoteResult unknown = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, List.of(), List.of(), cs, new Selection(99L, null, false, null)));
            assertThat(unknown.chosen().couponId()).isNull();
        }

        @Test
        void nonStackableCouponComparedWithPromotion() {
            CouponCandidate bigSolo =
                    coupon(1, CouponType.AMOUNT_OFF, "30.00", null, null, "0", false, CouponStatus.AVAILABLE, null);
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, "100.00", "10.00")),
                    List.of(bigSolo),
                    null));
            // 只用券 30 > 满减 10：满减让位
            assertThat(r.applied())
                    .singleElement()
                    .satisfies(a -> assertThat(a.kind()).isEqualTo(PromoKind.COUPON));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("30.00"));
            assertThat(r.couponOptions().getFirst().reason()).isEqualTo(UnusableReason.NOT_STACKABLE_WITH_PROMOTION);

            CouponCandidate smallSolo =
                    coupon(2, CouponType.AMOUNT_OFF, "6.00", null, null, "0", false, CouponStatus.AVAILABLE, null);
            QuoteResult r2 = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, "100.00", "10.00")),
                    List.of(smallSolo),
                    null));
            assertThat(r2.applied())
                    .singleElement()
                    .satisfies(a -> assertThat(a.kind()).isEqualTo(PromoKind.ORDER_PROMO));
            assertThat(r2.chosen().couponId()).isNull();

            // 买家手选不同享券：满减让位
            QuoteResult r3 = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    List.of(),
                    List.of(threshold(1, "100.00", "10.00")),
                    List.of(smallSolo),
                    new Selection(2L, null, false, null)));
            assertThat(r3.totalDiscount()).isEqualTo(Money.usd("6.00"));
        }

        @Test
        void budgetExhaustedTemplateIsHidden() {
            CouponCandidate c = new CouponCandidate(
                    1L,
                    501,
                    null,
                    1L,
                    "Budget",
                    CouponType.AMOUNT_OFF,
                    Money.usd("5.00"),
                    null,
                    null,
                    Money.usd("0"),
                    ALL,
                    true,
                    Bearer.PLATFORM,
                    CouponPurpose.MARKETING,
                    NOW.minusSeconds(60),
                    NOW.plusSeconds(600),
                    CouponStatus.AVAILABLE,
                    null,
                    1,
                    Money.usd("4.99"),
                    true);
            QuoteResult r = QuoteEngine.quote(input(QuoteMode.CART, EXAMPLE, List.of(), List.of(), List.of(c), null));
            assertThat(r.couponOptions()).isEmpty();
        }

        @Test
        void displayPrefersClaimedOnTieAndShowsTemplates() {
            CouponCandidate unclaimed = new CouponCandidate(
                    null,
                    9,
                    null,
                    1L,
                    "Claim me",
                    CouponType.AMOUNT_OFF,
                    Money.usd("5.00"),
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
                    false);
            CouponCandidate claimed = amountOff(1, "5.00", "0");
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.DISPLAY,
                    List.of(line("A", 1, "80.00", 1)),
                    List.of(),
                    List.of(),
                    List.of(unclaimed, claimed),
                    null));
            assertThat(r.chosen().couponId()).isEqualTo(1L);
            QuoteResult only = QuoteEngine.quote(input(
                    QuoteMode.DISPLAY,
                    List.of(line("A", 1, "80.00", 1)),
                    List.of(),
                    List.of(),
                    List.of(unclaimed),
                    null));
            assertThat(only.applied()).singleElement().satisfies(a -> {
                assertThat(a.refType()).isEqualTo("COUPON_TEMPLATE");
                assertThat(a.refId()).isEqualTo(9L);
            });
        }

        @Test
        void promoCodeCandidateIsForced() {
            CouponCandidate code = new CouponCandidate(
                    null,
                    9,
                    77L,
                    1L,
                    "CODE",
                    CouponType.AMOUNT_OFF,
                    Money.usd("3.00"),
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
            QuoteResult r = QuoteEngine.quote(new QuoteEngine.Input(
                    QuoteMode.CONFIRM,
                    NOW,
                    null,
                    Money.USD,
                    EXAMPLE,
                    List.of(),
                    Map.of(),
                    List.of(),
                    List.of(amountOff(1, "8.00", "0"), code),
                    code,
                    null,
                    null,
                    "q"));
            assertThat(r.applied()).singleElement().satisfies(a -> {
                assertThat(a.refType()).isEqualTo("PROMO_CODE");
                assertThat(a.refId()).isEqualTo(77L);
            });
            assertThat(r.chosen().couponId()).isNull();
            // 买家最后输入的码覆盖手选与“不用券”
            for (Selection sel : List.of(new Selection(1L, null, false, null), new Selection(null, null, true, null))) {
                QuoteResult over = QuoteEngine.quote(new QuoteEngine.Input(
                        QuoteMode.CONFIRM,
                        NOW,
                        null,
                        Money.USD,
                        EXAMPLE,
                        List.of(),
                        Map.of(),
                        List.of(),
                        List.of(amountOff(1, "8.00", "0"), code),
                        code,
                        sel,
                        null,
                        "q"));
                assertThat(over.applied())
                        .singleElement()
                        .satisfies(a -> assertThat(a.refType()).isEqualTo("PROMO_CODE"));
            }
            // 运费码同样优先于手选
            CouponCandidate shipCode = new CouponCandidate(
                    null,
                    10,
                    78L,
                    1L,
                    "SHIP",
                    CouponType.SHIPPING_OFF,
                    null,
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
            CouponCandidate other =
                    coupon(2, CouponType.SHIPPING_OFF, "1.00", null, null, "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult ship = QuoteEngine.quote(new QuoteEngine.Input(
                    QuoteMode.CONFIRM,
                    NOW,
                    null,
                    Money.USD,
                    EXAMPLE,
                    List.of(new FreightGroup("G1", 1L, "STANDARD", Money.usd("6.99"))),
                    Map.of(),
                    List.of(),
                    List.of(other, shipCode),
                    shipCode,
                    new Selection(null, 2L, false, null),
                    null,
                    "q"));
            assertThat(ship.freightAllocations())
                    .singleElement()
                    .satisfies(f -> assertThat(f.refId()).isEqualTo(78L));
        }
    }

    @Nested
    class Shipping {

        final List<FreightGroup> freights = List.of(
                new FreightGroup("G1", 1L, "STANDARD", Money.usd("6.99")),
                new FreightGroup("G2", 1L, "STANDARD", Money.usd("3.01")));

        @Test
        void freeShippingAllocatedByGroupFreight() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM, EXAMPLE, freights, List.of(freeShip(5, "35.00", Set.of())), List.of(), null));
            assertThat(r.freightAllocations())
                    .extracting(f -> f.amount())
                    .containsExactly(Money.usd("6.99"), Money.usd("3.01"));
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("10.00"));
        }

        @Test
        void freeShippingThresholdUsesDiscountedAmount() {
            // 110 − 10 − 5 = 95 < 100：不包邮，提示差 5.00
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    freights,
                    List.of(threshold(1, "100.00", "10.00"), freeShip(5, "100.00", Set.of())),
                    List.of(amountOff(1, "5.00", "0")),
                    null));
            assertThat(r.freightAllocations()).isEmpty();
            assertThat(r.nudges()).anySatisfy(n -> {
                assertThat(n.kind()).isEqualTo(PromoKind.SHIPPING_PROMO);
                assertThat(n.shortfall()).isEqualTo(Money.usd("5.00"));
                assertThat(n.sellerId()).isEqualTo(1L);
                assertThat(n.messageKey()).isEqualTo("promo.nudge.SHIPPING_PROMO");
                assertThat(n.text()).isEqualTo("Spend $5.00 more for free shipping");
                assertThat(n.promotionId()).isEqualTo(5L);
            });
        }

        /** 包邮活动范围内没有购物车行：不提示包邮差额（与满减同口径，iteration-5 #730）。 */
        @Test
        void noShippingNudgeWithoutQualifyingLines() {
            ScopeRule onlyProduct990 =
                    new ScopeRule(null, null, null, Set.of(990L), null, null, null, null, null, false, true);
            PromotionRule scoped = new PromotionRule(
                    6,
                    1L,
                    PromotionType.FREE_SHIPPING,
                    "Free shipping",
                    onlyProduct990,
                    null,
                    new FreeShippingRule(Money.usd("100.00"), Set.of()),
                    true,
                    Bearer.PLATFORM,
                    0,
                    1,
                    null);
            QuoteResult r =
                    QuoteEngine.quote(input(QuoteMode.CONFIRM, EXAMPLE, freights, List.of(scoped), List.of(), null));
            assertThat(r.freightAllocations()).isEmpty();
            assertThat(r.nudges()).isEmpty();
        }

        @Test
        void shippingMethodFilter() {
            List<FreightGroup> mixed = List.of(
                    new FreightGroup("G1", 1L, "STANDARD", Money.usd("5.00")),
                    new FreightGroup("G2", 1L, "EXPEDITED", Money.usd("20.00")));
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    mixed,
                    List.of(freeShip(5, "10.00", Set.of("STANDARD"))),
                    List.of(),
                    null));
            assertThat(r.freightAllocations()).singleElement().satisfies(f -> {
                assertThat(f.groupKey()).isEqualTo("G1");
                assertThat(f.amount()).isEqualTo(Money.usd("5.00"));
            });
        }

        @Test
        void shippingCouponVersusFreeShippingTakesBetter() {
            CouponCandidate capped =
                    coupon(1, CouponType.SHIPPING_OFF, "4.00", null, null, "0", true, CouponStatus.AVAILABLE, null);
            CouponCandidate unlimited =
                    coupon(2, CouponType.SHIPPING_OFF, null, null, null, "0", true, CouponStatus.AVAILABLE, null);
            // 无包邮活动：免全额的运费券更优
            QuoteResult r = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, freights, List.of(), List.of(capped, unlimited), null));
            assertThat(r.chosen().shippingCouponId()).isEqualTo(2L);
            assertThat(r.totalDiscount()).isEqualTo(Money.usd("10.00"));
            // 有包邮活动：券无增益，不占用券
            QuoteResult r2 = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    freights,
                    List.of(freeShip(5, "0", Set.of())),
                    List.of(capped, unlimited),
                    null));
            assertThat(r2.chosen().shippingCouponId()).isNull();
            assertThat(r2.freightAllocations()).allMatch(f -> f.refType().equals("PROMOTION"));
            // 手选封顶券时包邮更优，仍取包邮
            QuoteResult r3 = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    freights,
                    List.of(freeShip(5, "0", Set.of())),
                    List.of(capped),
                    new Selection(null, 1L, false, null)));
            assertThat(r3.chosen().shippingCouponId()).isNull();
            // 手选：无包邮活动，用封顶券 4.00，分摊 2.80 / 1.20
            QuoteResult r4 = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    freights,
                    List.of(),
                    List.of(capped, unlimited),
                    new Selection(null, 1L, false, null)));
            assertThat(r4.freightAllocations())
                    .extracting(f -> f.amount())
                    .containsExactly(Money.usd("2.80"), Money.usd("1.20"));
        }

        @Test
        void shippingCouponThresholdAndNoFreight() {
            CouponCandidate c =
                    coupon(1, CouponType.SHIPPING_OFF, null, null, null, "200.00", true, CouponStatus.AVAILABLE, null);
            QuoteResult r = QuoteEngine.quote(input(QuoteMode.CONFIRM, EXAMPLE, freights, List.of(), List.of(c), null));
            assertThat(r.shippingCouponOptions()).singleElement().satisfies(o -> {
                assertThat(o.reason()).isEqualTo(UnusableReason.THRESHOLD_NOT_MET);
                assertThat(o.shortfall()).isEqualTo(Money.usd("90.00"));
            });
            List<FreightGroup> free = List.of(new FreightGroup("G1", 1L, "STANDARD", Money.usd("0.00")));
            CouponCandidate c2 =
                    coupon(2, CouponType.SHIPPING_OFF, null, null, null, "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult r2 = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, free, List.of(freeShip(5, "0", Set.of())), List.of(c2), null));
            assertThat(r2.shippingCouponOptions().getFirst().reason()).isEqualTo(UnusableReason.OUT_OF_SCOPE);
            assertThat(r2.freightAllocations()).isEmpty();
        }

        @Test
        void cartModeSkipsShipping() {
            CouponCandidate c =
                    coupon(1, CouponType.SHIPPING_OFF, null, null, null, "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult r = QuoteEngine.quote(
                    input(QuoteMode.CART, EXAMPLE, freights, List.of(freeShip(5, "0", Set.of())), List.of(c), null));
            assertThat(r.freightAllocations()).isEmpty();
            assertThat(r.shippingCouponOptions()).isEmpty();
        }

        @Test
        void noCouponAlsoDropsShippingCoupon() {
            CouponCandidate c =
                    coupon(1, CouponType.SHIPPING_OFF, null, null, null, "0", true, CouponStatus.AVAILABLE, null);
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    EXAMPLE,
                    freights,
                    List.of(),
                    List.of(c),
                    new Selection(null, null, true, null)));
            assertThat(r.freightAllocations()).isEmpty();
        }

        @Test
        void freeShippingBudgetAndPriority() {
            PromotionRule lowBudget = new PromotionRule(
                    5,
                    1L,
                    PromotionType.FREE_SHIPPING,
                    "FS",
                    ALL,
                    null,
                    new FreeShippingRule(Money.usd("0"), Set.of()),
                    true,
                    Bearer.PLATFORM,
                    0,
                    1,
                    Money.usd("1.00"));
            PromotionRule a = new PromotionRule(
                    7,
                    1L,
                    PromotionType.FREE_SHIPPING,
                    "FS7",
                    ALL,
                    null,
                    new FreeShippingRule(Money.usd("0"), null),
                    true,
                    Bearer.SELLER,
                    1,
                    1,
                    null);
            PromotionRule b = new PromotionRule(
                    6,
                    1L,
                    PromotionType.FREE_SHIPPING,
                    "FS6",
                    ALL,
                    null,
                    new FreeShippingRule(Money.usd("0"), null),
                    true,
                    Bearer.SELLER,
                    2,
                    1,
                    null);
            QuoteResult r = QuoteEngine.quote(
                    input(QuoteMode.CONFIRM, EXAMPLE, freights, List.of(lowBudget, a, b), List.of(), null));
            assertThat(r.freightAllocations()).allMatch(f -> f.refId() == 6L && f.bearer() == Bearer.SELLER);
        }
    }

    @Test
    void scopeMatcherRules() {
        QuoteLine goods = line("A", 1, "10.00", 1);
        QuoteLine service = new QuoteLine(
                "S",
                1L,
                20L,
                2L,
                100L,
                9L,
                LineType.SERVICE,
                "A",
                FulfillmentType.PHYSICAL,
                false,
                false,
                Quantity.ONE,
                Money.usd("5.00"),
                Set.of("t1"));
        QuoteLine renewal = new QuoteLine(
                "R",
                1L,
                30L,
                3L,
                100L,
                null,
                LineType.GOODS,
                null,
                FulfillmentType.VOUCHER,
                true,
                false,
                Quantity.ONE,
                Money.usd("5.00"),
                null);
        assertThat(ScopeMatcher.matches(null, goods, null)).isTrue();
        assertThat(ScopeMatcher.matches(null, service, null)).isFalse();
        assertThat(ScopeMatcher.matches(ALL, service, null)).isFalse();
        assertThat(ScopeMatcher.matches(ALL, renewal, null)).isFalse();
        ScopeRule services =
                new ScopeRule(Set.of("PHYSICAL"), null, null, null, null, null, null, null, null, true, false);
        assertThat(ScopeMatcher.matches(services, service, null)).isTrue();
        assertThat(ScopeMatcher.matches(services, renewal, null)).isFalse();
        ScopeRule category = new ScopeRule(null, Set.of(7L), null, null, null, null, null, null, null, false, true);
        assertThat(ScopeMatcher.matches(category, goods, null)).isFalse();
        assertThat(ScopeMatcher.matches(category, goods, new LineFacts(List.of(7L, 100L), null)))
                .isTrue();
        assertThat(ScopeMatcher.needsFacts(category)).isTrue();
        assertThat(ScopeMatcher.needsFacts(ALL)).isFalse();
        assertThat(ScopeMatcher.needsFacts(null)).isFalse();
        ScopeRule leaf = new ScopeRule(null, Set.of(100L), null, null, null, null, null, null, null, false, true);
        assertThat(ScopeMatcher.matches(leaf, goods, null)).isTrue();
        ScopeRule brand = new ScopeRule(null, null, Set.of(9L), null, null, null, null, null, null, true, true);
        assertThat(ScopeMatcher.matches(brand, service, null)).isTrue();
        assertThat(ScopeMatcher.matches(brand, goods, new LineFacts(List.of(), 9L)))
                .isTrue();
        ScopeRule product = new ScopeRule(null, null, null, Set.of(10L), null, null, null, null, null, false, true);
        assertThat(ScopeMatcher.matches(product, goods, null)).isTrue();
        ScopeRule excluded =
                new ScopeRule(null, null, null, Set.of(10L), null, Set.of(10L), null, null, null, false, true);
        assertThat(ScopeMatcher.matches(excluded, goods, null)).isFalse();
        ScopeRule excludedOffer =
                new ScopeRule(null, null, null, null, null, null, Set.of(1L), null, null, false, true);
        assertThat(ScopeMatcher.matches(excludedOffer, goods, null)).isFalse();
        ScopeRule tag = new ScopeRule(null, null, null, null, null, null, null, Set.of("t1"), null, true, true);
        assertThat(ScopeMatcher.matches(tag, service, null)).isTrue();
        assertThat(ScopeMatcher.matches(tag, goods, null)).isFalse();
        ScopeRule exTag = new ScopeRule(null, null, null, null, null, null, null, null, Set.of("t1"), true, true);
        assertThat(ScopeMatcher.matches(exTag, service, null)).isFalse();
        ScopeRule ft = new ScopeRule(Set.of("VOUCHER"), null, null, null, null, null, null, null, null, false, true);
        assertThat(ScopeMatcher.matches(ft, goods, null)).isFalse();
    }

    @Nested
    class CrossSellerCoupon {

        final List<QuoteLine> twoSellers =
                List.of(line("A", 1L, 1, "60.00", 1, false), line("B", 2L, 2, "40.00", 1, false));

        @Test
        void ownSellerCouponStaysOnItsSeller() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    twoSellers,
                    List.of(),
                    List.of(),
                    List.of(amountOff(7, "10.00", "0")),
                    new Selection(7L, null, false, null)));
            assertThat(sum(r, PromoKind.COUPON, "A")).isEqualTo(Money.usd("10.00"));
            assertThat(sum(r, PromoKind.COUPON, "B")).isEqualTo(Money.zero());
        }

        @Test
        void platformCouponSpreadsOverAllSellersAndCountsTheThresholdTogether() {
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    twoSellers,
                    List.of(),
                    List.of(),
                    List.of(crossSeller(7, "10.00", "100.00", ALL, true)),
                    new Selection(7L, null, false, null)));
            assertThat(sum(r, PromoKind.COUPON, "A")).isEqualTo(Money.usd("6.00"));
            assertThat(sum(r, PromoKind.COUPON, "B")).isEqualTo(Money.usd("4.00"));
            assertThat(r.lineAllocations()).allMatch(a -> a.bearer() == Bearer.PLATFORM);
        }

        @Test
        void nonStackableCouponDropsOnlyThePromosOfSellersItCovers() {
            ScopeRule onlyB = new ScopeRule(null, null, null, Set.of(20L), null, null, null, null, null, false, true);
            List<PromotionRule> promos = List.of(
                    threshold(1, 1L, ALL, true, 0, null, "10.00", "3.00"),
                    threshold(2, 2L, ALL, true, 0, null, "10.00", "2.00"));
            QuoteResult r = QuoteEngine.quote(input(
                    QuoteMode.CONFIRM,
                    twoSellers,
                    List.of(),
                    promos,
                    List.of(crossSeller(7, "10.00", "0", onlyB, false)),
                    new Selection(7L, null, false, null)));
            assertThat(sum(r, PromoKind.COUPON, "A")).isEqualTo(Money.zero());
            assertThat(sum(r, PromoKind.COUPON, "B")).isEqualTo(Money.usd("10.00"));
            assertThat(sum(r, PromoKind.ORDER_PROMO, "A")).isEqualTo(Money.usd("3.00"));
            assertThat(sum(r, PromoKind.ORDER_PROMO, "B")).isEqualTo(Money.zero());
        }
    }
}
