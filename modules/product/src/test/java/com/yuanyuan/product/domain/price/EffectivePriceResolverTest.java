package com.yuanyuan.product.domain.price;

import static com.yuanyuan.product.domain.price.Lines.T0;
import static com.yuanyuan.product.domain.price.Lines.at;
import static com.yuanyuan.product.domain.price.Lines.canceled;
import static com.yuanyuan.product.domain.price.Lines.msrp;
import static com.yuanyuan.product.domain.price.Lines.regular;
import static com.yuanyuan.product.domain.price.Lines.sale;
import static com.yuanyuan.product.domain.price.Lines.usd;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.PriceType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EffectivePriceResolverTest {

    static final Instant SALE_START = at("2026-11-11T08:00:00Z");
    static final Instant SALE_END = at("2026-11-12T08:00:00Z");

    @Test
    void noPriceMeansNoEffectivePrice() {
        assertThat(EffectivePriceResolver.resolve(1, 2, List.of(), null, 0, T0)).isEmpty();
        assertThat(EffectivePriceResolver.hasEffectivePrice(List.of(), T0)).isFalse();
    }

    @Test
    void regularPriceIsUsedOutsideSaleWindow() {
        var lines = List.of(regular(1, "199.90", null, null), sale(2, "149.90", SALE_START, SALE_END));
        EffectivePrice p =
                EffectivePriceResolver.resolve(7, 8, lines, null, 3, T0).orElseThrow();
        assertThat(p.unitPrice()).isEqualTo(usd("199.90"));
        assertThat(p.regularPrice()).isEqualTo(usd("199.90"));
        assertThat(p.source()).isEqualTo(PriceSource.REGULAR);
        assertThat(p.source().code()).isEqualTo("LIST");
        assertThat(p.offerId()).isEqualTo(7);
        assertThat(p.productId()).isEqualTo(8);
        assertThat(p.priceVersion()).isEqualTo(3);
        assertThat(p.saleEndsAt()).isNull();
        assertThat(p.strikeType()).isEqualTo(StrikeType.NONE);
        assertThat(p.strikeType().code()).isEqualTo("NONE");
        assertThat(p.strikePrice()).isNull();
    }

    @Test
    void saleWindowIsHalfOpenAndIgnoresStatus() {
        var lines = List.of(regular(1, "199.90", null, null), sale(2, "149.90", SALE_START, SALE_END));
        // 窗口开始那一刻已生效（status 仍是 SCHEDULED：定时任务延迟不影响取价）
        EffectivePrice atStart =
                EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_START).orElseThrow();
        assertThat(atStart.unitPrice()).isEqualTo(usd("149.90"));
        assertThat(atStart.source()).isEqualTo(PriceSource.SALE);
        assertThat(atStart.regularPrice()).isEqualTo(usd("199.90"));
        assertThat(atStart.saleEndsAt()).isEqualTo(SALE_END);
        // 前一毫秒、结束那一刻都不在窗口内
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_START.minusMillis(1))
                        .orElseThrow()
                        .source())
                .isEqualTo(PriceSource.REGULAR);
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_END)
                        .orElseThrow()
                        .source())
                .isEqualTo(PriceSource.REGULAR);
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_END.minusMillis(1))
                        .orElseThrow()
                        .source())
                .isEqualTo(PriceSource.SALE);
    }

    @Test
    void canceledLinesAreIgnored() {
        var lines = List.of(regular(1, "199.90", null, null), canceled(sale(2, "149.90", SALE_START, SALE_END)));
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_START)
                        .orElseThrow()
                        .unitPrice())
                .isEqualTo(usd("199.90"));
        assertThat(EffectivePriceResolver.hasEffectivePrice(List.of(canceled(regular(1, "1.00", null, null))), T0))
                .isFalse();
    }

    @Test
    void latestStartWinsWhenSeveralRowsMatch() {
        Instant later = T0.minus(Duration.ofHours(1));
        var lines = List.of(
                regular(1, "100.00", null, null),
                regular(2, "120.00", later, null),
                regular(3, "130.00", T0.minus(Duration.ofDays(2)), null));
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, T0)
                        .orElseThrow()
                        .unitPrice())
                .isEqualTo(usd("120.00"));
        // 同一开始时间取 id 大者
        var tie = List.of(regular(5, "10.00", later, null), regular(4, "11.00", later, null));
        assertThat(EffectivePriceResolver.pick(tie, PriceType.REGULAR, T0)
                        .orElseThrow()
                        .id())
                .isEqualTo(5);
    }

    @Test
    void scheduledRegularTakesEffectAtStartAndTruncatedOldOneStops() {
        Instant change = at("2026-11-20T08:00:00Z");
        var lines = List.of(regular(1, "100.00", null, change), regular(2, "90.00", change, null));
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, change.minusMillis(1))
                        .orElseThrow()
                        .unitPrice())
                .isEqualTo(usd("100.00"));
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, change)
                        .orElseThrow()
                        .unitPrice())
                .isEqualTo(usd("90.00"));
    }

    @Test
    void saleWithoutRegularStillCounts() {
        var lines = List.of(sale(2, "9.90", SALE_START, SALE_END));
        EffectivePrice p =
                EffectivePriceResolver.resolve(1, 1, lines, null, 0, SALE_START).orElseThrow();
        assertThat(p.regularPrice()).isEqualTo(usd("9.90"));
        assertThat(EffectivePriceResolver.hasEffectivePrice(lines, SALE_START)).isTrue();
        assertThat(EffectivePriceResolver.hasEffectivePrice(lines, T0)).isFalse();
    }

    @Test
    void zeroAmountsAreNotEffective() {
        var zeroRegular = List.of(regular(1, "0.00", null, null));
        assertThat(EffectivePriceResolver.hasEffectivePrice(zeroRegular, T0)).isFalse();
        var zeroSale = List.of(regular(1, "10.00", null, null), sale(2, "0.00", SALE_START, SALE_END));
        assertThat(EffectivePriceResolver.resolve(1, 1, zeroSale, null, 0, SALE_START)
                        .orElseThrow()
                        .source())
                .isEqualTo(PriceSource.REGULAR);
    }

    @Test
    void wasPriceStrikeWhenEligibleAndHigher() {
        var lines = List.of(regular(1, "199.90", null, null), sale(2, "149.90", SALE_START, SALE_END));
        ReferencePrice ref = new ReferencePrice(usd("199.90"), 60, 3, true);
        EffectivePrice p =
                EffectivePriceResolver.resolve(1, 1, lines, ref, 0, SALE_START).orElseThrow();
        assertThat(p.strikeType()).isEqualTo(StrikeType.WAS);
        assertThat(p.strikeType().code()).isEqualTo("WAS_PRICE");
        assertThat(p.strikePrice()).isEqualTo(usd("199.90"));
        // 不高于有效价不展示
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, ref, 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
    }

    @Test
    void ineligibleOrMissingWasPriceIsNotShown() {
        var lines = List.of(regular(1, "100.00", null, null));
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, new ReferencePrice(usd("150.00"), 60, 50, false), 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, new ReferencePrice(null, 0, 0, true), 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
    }

    @Test
    void verifiedMsrpWithinValidityIsStrike() {
        Instant verified = T0.minus(Duration.ofDays(10));
        var lines = List.of(
                regular(1, "100.00", null, null),
                msrp(2, "129.99", MsrpVerifyStatus.VERIFIED, verified, verified.plus(Duration.ofDays(90))));
        EffectivePrice p =
                EffectivePriceResolver.resolve(1, 1, lines, null, 0, T0).orElseThrow();
        assertThat(p.strikeType()).isEqualTo(StrikeType.MSRP);
        assertThat(p.strikePrice()).isEqualTo(usd("129.99"));
        // 核验有效期 90 天后失效
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, null, 0, verified.plus(Duration.ofDays(90)))
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
    }

    @Test
    void unverifiedOrLowerMsrpIsNotStrike() {
        var pending =
                List.of(regular(1, "100.00", null, null), msrp(2, "129.99", MsrpVerifyStatus.PENDING, null, null));
        assertThat(EffectivePriceResolver.resolve(1, 1, pending, null, 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
        var rejected =
                List.of(regular(1, "100.00", null, null), msrp(2, "129.99", MsrpVerifyStatus.REJECTED, null, null));
        assertThat(EffectivePriceResolver.resolve(1, 1, rejected, null, 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
        var lower = List.of(regular(1, "100.00", null, null), msrp(2, "100.00", MsrpVerifyStatus.VERIFIED, null, null));
        assertThat(EffectivePriceResolver.resolve(1, 1, lower, null, 0, T0)
                        .orElseThrow()
                        .strikeType())
                .isEqualTo(StrikeType.NONE);
    }

    @Test
    void wasPriceIsPreferredOverMsrpAndMsrpIsFallback() {
        var lines = List.of(regular(1, "100.00", null, null), msrp(2, "140.00", MsrpVerifyStatus.VERIFIED, null, null));
        ReferencePrice ref = new ReferencePrice(usd("120.00"), 40, 0, true);
        assertThat(EffectivePriceResolver.resolve(1, 1, lines, ref, 0, T0)
                        .orElseThrow()
                        .strikePrice())
                .isEqualTo(usd("120.00"));
        ReferencePrice lowWas = new ReferencePrice(usd("90.00"), 40, 0, true);
        EffectivePrice p =
                EffectivePriceResolver.resolve(1, 1, lines, lowWas, 0, T0).orElseThrow();
        assertThat(p.strikeType()).isEqualTo(StrikeType.MSRP);
        assertThat(p.strikePrice()).isEqualTo(usd("140.00"));
    }

    @Test
    void windowOverlapRules() {
        PriceWindow a = new PriceWindow(at("2026-11-10T00:00:00Z"), at("2026-11-11T00:00:00Z"));
        assertThat(a.overlaps(new PriceWindow(at("2026-11-11T00:00:00Z"), at("2026-11-12T00:00:00Z"))))
                .isFalse();
        assertThat(a.overlaps(new PriceWindow(at("2026-11-09T00:00:00Z"), at("2026-11-10T00:00:00Z"))))
                .isFalse();
        assertThat(a.overlaps(new PriceWindow(at("2026-11-10T12:00:00Z"), null)))
                .isTrue();
        assertThat(a.overlaps(new PriceWindow(null, at("2026-11-10T00:00:01Z"))))
                .isTrue();
        assertThat(new PriceWindow(null, null).overlaps(a)).isTrue();
        assertThat(new PriceWindow(at("2026-11-12T00:00:00Z"), null).overlaps(a))
                .isFalse();
    }

    @Test
    void eventTypeCodes() {
        assertThat(PriceCodes.eventType(PriceType.REGULAR)).isEqualTo("LIST");
        assertThat(PriceCodes.eventType(PriceType.SALE)).isEqualTo("SALE");
        assertThat(PriceCodes.eventType(PriceType.MSRP)).isEqualTo("MSRP");
        assertThat(PriceSource.PRICE_LIST.code()).isEqualTo("PRICE_LIST");
        assertThat(StrikeType.MSRP.code()).isEqualTo("MSRP");
    }
}
