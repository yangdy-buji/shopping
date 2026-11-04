package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.domain.ShipRules.Quote;
import com.yuanyuan.fulfillment.domain.ShipRules.Rule;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 发货规则、包裹估算、轨迹状态机、FTC 延迟判定与打单失败分类。 */
class ShippingDomainTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Rule rule(
            int prio,
            String dir,
            String min,
            String max,
            List<String> hazmat,
            List<String> addr,
            List<String> svc,
            String strategy,
            Integer days) {
        return new Rule(prio, dir, d(min), d(max), addr, hazmat, null, null, svc, strategy, days, true);
    }

    static final List<Rule> RULES = List.of(
            rule(10, "OUTBOUND", "0", "16", null, null, List.of("USPS_GROUND_ADVANTAGE"), "FIXED", null),
            rule(
                    20,
                    "OUTBOUND",
                    "16",
                    "160",
                    null,
                    null,
                    List.of("USPS_GROUND_ADVANTAGE", "UPS_GROUND"),
                    "CHEAPEST",
                    3),
            rule(
                    50,
                    "OUTBOUND",
                    "0",
                    "1120",
                    List.of("LITHIUM_ION_CONTAINED"),
                    List.of("RESIDENTIAL"),
                    List.of("UPS_GROUND", "USPS_GROUND_ADVANTAGE"),
                    "CHEAPEST",
                    null),
            rule(10, "RETURN", "0", "1120", null, null, List.of("USPS_GROUND_ADVANTAGE"), "FIXED", null),
            new Rule(
                    5,
                    "OUTBOUND",
                    d("0"),
                    d("2400"),
                    null,
                    null,
                    d("10"),
                    d("30"),
                    List.of("UPS_GROUND"),
                    "FIXED",
                    null,
                    false));

    @Test
    void ruleMatchingByWeightDirectionHazmatAndAddress() {
        assertThat(ShipRules.match(RULES, "OUTBOUND", d("16"), null, null, null, "RESIDENTIAL", null))
                .hasValueSatisfying(r -> assertThat(r.priority()).isEqualTo(10));
        assertThat(ShipRules.match(RULES, "OUTBOUND", d("16.1"), null, null, null, "RESIDENTIAL", null))
                .hasValueSatisfying(r -> assertThat(r.priority()).isEqualTo(20));
        assertThat(ShipRules.match(
                        RULES, "OUTBOUND", d("10"), null, null, null, "RESIDENTIAL", "LITHIUM_ION_CONTAINED"))
                .hasValueSatisfying(r -> assertThat(r.priority()).isEqualTo(50));
        assertThat(ShipRules.match(RULES, "OUTBOUND", d("10"), null, null, null, "COMMERCIAL", "LITHIUM_ION_CONTAINED"))
                .isEmpty();
        assertThat(ShipRules.match(
                        RULES, "OUTBOUND", d("10"), null, null, null, "RESIDENTIAL", "LITHIUM_METAL_CONTAINED"))
                .isEmpty();
        assertThat(ShipRules.match(RULES, "OUTBOUND", d("3000"), null, null, null, null, null))
                .isEmpty();
        assertThat(ShipRules.match(RULES, "RETURN", d("40"), null, null, null, null, null))
                .hasValueSatisfying(r -> assertThat(r.direction()).isEqualTo("RETURN"));
    }

    @Test
    void sizeLimitsUseLongestSideAndGirth() {
        List<Rule> sized = List.of(new Rule(
                1,
                "OUTBOUND",
                d("0"),
                d("100"),
                null,
                null,
                d("20"),
                d("60"),
                List.of("USPS_GROUND_ADVANTAGE"),
                "FIXED",
                null,
                true));
        assertThat(ShipRules.match(sized, "OUTBOUND", d("5"), d("12"), d("10"), d("6"), null, null))
                .isPresent();
        assertThat(ShipRules.match(sized, "OUTBOUND", d("5"), d("10"), d("22"), d("6"), null, null))
                .isEmpty();
        // 18 + 2 × (14 + 12) = 70 > 60
        assertThat(ShipRules.match(sized, "OUTBOUND", d("5"), d("18"), d("14"), d("12"), null, null))
                .isEmpty();
        assertThat(ShipRules.girth(d("18"), d("14"), d("12"))).isEqualByComparingTo("70");
    }

    @Test
    void chooseFixedAndCheapestWithTransitLimitAndPoBox() {
        Rule cheapest = RULES.get(1);
        List<Quote> quotes = List.of(
                new Quote("r1", "USPS", "USPS_GROUND_ADVANTAGE", d("5.70"), 5),
                new Quote("r2", "UPS", "UPS_GROUND", d("11.70"), 3),
                new Quote("r3", "USPS", "USPS_PRIORITY", d("3.00"), 2));
        assertThat(ShipRules.choose(cheapest, ShipRules.candidates(cheapest, false), quotes))
                .hasValueSatisfying(q -> assertThat(q.rateId()).isEqualTo("r2"));
        List<Quote> slow = List.of(new Quote("r1", "USPS", "USPS_GROUND_ADVANTAGE", d("5.70"), 5));
        assertThat(ShipRules.choose(cheapest, ShipRules.candidates(cheapest, false), slow))
                .hasValueSatisfying(q -> assertThat(q.rateId()).isEqualTo("r1"));
        assertThat(ShipRules.candidates(cheapest, true)).containsExactly("USPS_GROUND_ADVANTAGE");
        Rule fixed = RULES.get(0);
        assertThat(ShipRules.choose(fixed, ShipRules.candidates(fixed, false), quotes))
                .hasValueSatisfying(q -> assertThat(q.rateId()).isEqualTo("r1"));
        assertThat(ShipRules.choose(fixed, List.of("UPS_GROUND"), List.of(quotes.get(0))))
                .isEmpty();
        Rule fixedTwo = RULES.get(2);
        assertThat(ShipRules.choose(fixedTwo, List.of("FEDEX_GROUND"), quotes)).isEmpty();
        Rule fixedOrder = new Rule(
                1,
                "OUTBOUND",
                d("0"),
                d("1"),
                null,
                null,
                null,
                null,
                List.of("UPS_GROUND", "USPS_GROUND_ADVANTAGE"),
                "FIXED",
                null,
                true);
        assertThat(ShipRules.choose(fixedOrder, fixedOrder.candidateServices(), quotes))
                .hasValueSatisfying(q -> assertThat(q.rateId()).isEqualTo("r2"));
    }

    static final List<ParcelEstimator.Preset> PRESETS = List.of(
            new ParcelEstimator.Preset("BOX_S", d("9"), d("6"), d("3"), d("3"), d("160"), true),
            new ParcelEstimator.Preset("BOX_M", d("12"), d("10"), d("6"), d("8"), d("640"), true),
            new ParcelEstimator.Preset("BOX_OFF", d("1"), d("1"), d("1"), d("0"), null, false));

    @Test
    void parcelEstimateAddsTareAndPicksSmallestFittingBox() {
        var r = ParcelEstimator.estimate(
                List.of(new ParcelEstimator.Line(1, d("2"), d("0.5")), new ParcelEstimator.Line(2, d("1"), d("0.25"))),
                PRESETS,
                null,
                null);
        // 2 × 8 + 4 = 20 oz + 3 tare
        assertThat(r.ok()).isTrue();
        assertThat(r.parcel().weightOz()).isEqualByComparingTo("23");
        assertThat(r.parcel().packagingCode()).isEqualTo("BOX_S");
        var heavy =
                ParcelEstimator.estimate(List.of(new ParcelEstimator.Line(1, d("1"), d("12"))), PRESETS, null, null);
        assertThat(heavy.parcel().packagingCode()).isEqualTo("BOX_M");
        assertThat(ParcelEstimator.estimate(List.of(new ParcelEstimator.Line(1, d("1"), d("50"))), PRESETS, null, null)
                        .failure())
                .isEqualTo(LabelFailReason.NO_PACKAGING);
        assertThat(ParcelEstimator.estimate(List.of(new ParcelEstimator.Line(1, d("1"), null)), PRESETS, null, null)
                        .failure())
                .isEqualTo(LabelFailReason.MISSING_WEIGHT);
        var weighed = ParcelEstimator.estimate(
                List.of(new ParcelEstimator.Line(1, d("1"), null)), PRESETS, "BOX_M", d("30.04"));
        assertThat(weighed.parcel().weightOz()).isEqualByComparingTo("30.1");
        assertThat(weighed.parcel().packagingCode()).isEqualTo("BOX_M");
        assertThat(ParcelEstimator.estimate(List.of(new ParcelEstimator.Line(1, d("1"), d("1"))), PRESETS, "NOPE", null)
                        .failure())
                .isEqualTo(LabelFailReason.NO_PACKAGING);
        assertThat(ParcelEstimator.estimate(List.of(new ParcelEstimator.Line(1, d("1"), null)), PRESETS, null, d("0"))
                        .failure())
                .isEqualTo(LabelFailReason.MISSING_WEIGHT);
    }

    @Test
    void trackStatusOnlyMovesForwardAndRecoversFromException() {
        assertThat(TrackProgress.normalize(TrackStatus.IN_TRANSIT, false)).isEqualTo(TrackStatus.PICKED_UP);
        assertThat(TrackProgress.normalize(TrackStatus.IN_TRANSIT, true)).isEqualTo(TrackStatus.IN_TRANSIT);
        assertThat(TrackProgress.advances(TrackStatus.PRE_TRANSIT, TrackStatus.PICKED_UP))
                .isTrue();
        assertThat(TrackProgress.advances(TrackStatus.OUT_FOR_DELIVERY, TrackStatus.IN_TRANSIT))
                .isFalse();
        assertThat(TrackProgress.advances(TrackStatus.IN_TRANSIT, TrackStatus.IN_TRANSIT))
                .isFalse();
        assertThat(TrackProgress.advances(TrackStatus.IN_TRANSIT, TrackStatus.EXCEPTION))
                .isTrue();
        assertThat(TrackProgress.advances(TrackStatus.EXCEPTION, TrackStatus.IN_TRANSIT))
                .isTrue();
        assertThat(TrackProgress.advances(TrackStatus.EXCEPTION, TrackStatus.PRE_TRANSIT))
                .isFalse();
        assertThat(TrackProgress.advances(TrackStatus.DELIVERED, TrackStatus.EXCEPTION))
                .isFalse();
        assertThat(TrackProgress.advances(TrackStatus.IN_TRANSIT, TrackStatus.RETURN_TO_SENDER))
                .isTrue();
        assertThat(TrackProgress.terminal(TrackStatus.RETURN_TO_SENDER)).isTrue();
        assertThat(TrackProgress.scanned(TrackStatus.PRE_TRANSIT)).isFalse();
        assertThat(TrackProgress.scanned(TrackStatus.EXCEPTION)).isFalse();
        assertThat(TrackProgress.scanned(TrackStatus.DELIVERED)).isTrue();
    }

    @Test
    void ftcDelayRules() {
        LocalDate today = LocalDate.of(2026, 12, 10);
        Instant promised = DelayPolicy.endOfDay(LocalDate.of(2026, 12, 9));
        assertThat(DelayPolicy.newShipBy(null, promised, 7, today)).isEqualTo(LocalDate.of(2026, 12, 17));
        assertThat(DelayPolicy.newShipBy(LocalDate.of(2026, 12, 20), promised, 7, today))
                .isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(DelayPolicy.newShipBy(
                        LocalDate.of(2026, 12, 1), DelayPolicy.endOfDay(LocalDate.of(2026, 12, 12)), 5, today))
                .isEqualTo(LocalDate.of(2026, 12, 17));
        assertThat(DelayPolicy.consentRequired(1, LocalDate.of(2027, 1, 8), promised))
                .isFalse();
        assertThat(DelayPolicy.consentRequired(1, LocalDate.of(2027, 1, 9), promised))
                .isTrue();
        assertThat(DelayPolicy.consentRequired(2, LocalDate.of(2026, 12, 12), promised))
                .isTrue();
        assertThat(DelayPolicy.consentRequired(1, null, promised)).isTrue();
        Instant sent = Instant.parse("2026-12-10T18:00:00Z");
        // 视为同意型：不晚于发出到新发货日当天结束的中点（变更 iteration-5 #191）；日期够远时仍是回复窗口
        Instant nearEnd = DelayPolicy.endOfDay(LocalDate.of(2026, 12, 11));
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), false, LocalDate.of(2026, 12, 11)))
                .isEqualTo(sent.plus(Duration.between(sent, nearEnd).dividedBy(2)));
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), false, LocalDate.of(2026, 12, 30)))
                .isEqualTo(sent.plus(Duration.ofDays(3)));
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), true, LocalDate.of(2026, 12, 11)))
                .isEqualTo(DelayPolicy.endOfDay(LocalDate.of(2026, 12, 11)));
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), true, null))
                .isEqualTo(sent.plus(Duration.ofDays(3)));
        assertThat(DelayPolicy.endOfDay(LocalDate.of(2026, 12, 9)))
                .isEqualTo(Instant.parse("2026-12-10T07:59:59.999Z"));
        // 二次延迟：截止 = 旧期限，不按回复窗口顺延（16 CFR 435.2(b)(2)）
        Instant old = sent.plus(Duration.ofDays(2));
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), true, LocalDate.of(2026, 12, 30), 2, old))
                .isEqualTo(old);
        // 首次不受影响；二次通知迟发（不足 24 小时）按窗口兜底
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), false, LocalDate.of(2026, 12, 30), 1, old))
                .isEqualTo(sent.plus(Duration.ofDays(3)));
        Instant soon = sent.plus(Duration.ofHours(2));
        assertThat(DelayPolicy.renewedNoticeLate(sent, soon)).isTrue();
        assertThat(DelayPolicy.consentDeadline(sent, Duration.ofDays(3), true, LocalDate.of(2026, 12, 30), 2, soon))
                .isEqualTo(sent.plus(Duration.ofDays(3)));
        // 最晚的情形：当天深夜发出、新发货日次日。首次结算（中点）+ 任务间隔后发二次通知，仍不算迟发
        Instant lateNight = Instant.parse("2026-12-11T07:50:00Z"); // 洛杉矶 12-10 23:50
        Instant nextDayEnd = DelayPolicy.endOfDay(LocalDate.of(2026, 12, 11));
        Instant settled = DelayPolicy.consentDeadline(lateNight, Duration.ofDays(3), false, LocalDate.of(2026, 12, 11));
        assertThat(settled)
                .isBeforeOrEqualTo(
                        nextDayEnd.minus(DelayPolicy.renewedLead(Duration.ofDays(3), lateNight, nextDayEnd)));
        assertThat(DelayPolicy.renewedNoticeLate(settled.plus(Duration.ofMinutes(75)), nextDayEnd))
                .isFalse();
        // 提前量：配置值，但不超过上次通知到期限的一半
        assertThat(DelayPolicy.renewedLead(Duration.ofDays(3), sent, sent.plus(Duration.ofDays(10))))
                .isEqualTo(Duration.ofDays(3));
        assertThat(DelayPolicy.renewedLead(Duration.ofDays(3), sent, sent.plus(Duration.ofDays(2))))
                .isEqualTo(Duration.ofDays(1));
    }

    @Test
    void labelFailureClassification() {
        assertThat(LabelFailures.fromChannelReason("INSUFFICIENT_BALANCE"))
                .isEqualTo(LabelFailReason.INSUFFICIENT_BALANCE);
        assertThat(LabelFailures.fromChannelReason("ADDRESS_INVALID")).isEqualTo(LabelFailReason.ADDRESS_INVALID);
        assertThat(LabelFailures.fromChannelReason("NO_RATE")).isEqualTo(LabelFailReason.NO_RATE);
        assertThat(LabelFailures.fromChannelReason("WHATEVER")).isEqualTo(LabelFailReason.CARRIER_REJECTED);
        assertThat(LabelFailures.fromChannelReason(null)).isEqualTo(LabelFailReason.CARRIER_REJECTED);
        assertThat(LabelFailures.retryable(LabelFailReason.PROVIDER_ERROR)).isTrue();
        assertThat(LabelFailures.retryable(LabelFailReason.ADDRESS_INVALID)).isFalse();
        assertThat(LabelFailures.backoff(1)).isEqualTo(Duration.ofMinutes(5));
        assertThat(LabelFailures.backoff(2)).isEqualTo(Duration.ofMinutes(15));
        assertThat(LabelFailures.backoff(3)).isNull();
    }
}
