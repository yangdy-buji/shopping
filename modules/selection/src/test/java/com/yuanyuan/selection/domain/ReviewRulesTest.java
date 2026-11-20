package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.selection.domain.ReviewRules.Expectation;
import com.yuanyuan.selection.domain.ReviewRules.Inputs;
import com.yuanyuan.selection.domain.ReviewRules.Limits;
import com.yuanyuan.selection.domain.ReviewRules.Result;
import com.yuanyuan.selection.domain.ReviewRules.Trend;
import com.yuanyuan.selection.domain.ReviewRules.Verdict;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 复盘护栏（平台 SPI X4 验收：DELIST 三个条件各一例、不满足时降为 WATCH、数据不足强制 WATCH；设计变更 platform-spi #663）。 */
class ReviewRulesTest {

    static final Limits LIMITS = new Limits(new BigDecimal("0.15"), new BigDecimal("0.05"), 5, 14);

    /** 有流量、有订单、没有下架条件的基线输入。 */
    static Inputs base(String rec) {
        return new Inputs(rec, Verdict.WITHIN, Verdict.WITHIN, Trend.FLAT, null, 40, 10, 0, 0, 0);
    }

    static Inputs with(
            String rec,
            Verdict v,
            Verdict prev,
            Trend t,
            long clicks,
            long orders,
            long returns,
            long disputes,
            int oos) {
        return new Inputs(rec, v, prev, t, null, clicks, orders, returns, disputes, oos);
    }

    @Test
    void delistKeptWhenBelowTwiceAndTrendDown() {
        Result r = ReviewRules.apply(with("DELIST", Verdict.BELOW, Verdict.BELOW, Trend.DOWN, 30, 2, 0, 0, 0), LIMITS);
        assertThat(r.recommendation()).isEqualTo("DELIST");
        assertThat(r.guardCode()).isNull();
        assertThat(r.delistConditions()).containsExactly(ReviewRules.BELOW_TWICE_TREND_DOWN);
    }

    @Test
    void delistKeptWhenReturnOrDisputeRateTooHigh() {
        Result returns = ReviewRules.apply(with("DELIST", Verdict.WITHIN, null, Trend.FLAT, 30, 10, 2, 0, 0), LIMITS);
        assertThat(returns.recommendation()).isEqualTo("DELIST");
        assertThat(returns.delistConditions()).containsExactly(ReviewRules.RETURN_RATE);
        Result disputes = ReviewRules.apply(with("DELIST", Verdict.WITHIN, null, Trend.FLAT, 30, 10, 0, 1, 0), LIMITS);
        assertThat(disputes.recommendation()).isEqualTo("DELIST");
        assertThat(disputes.delistConditions()).containsExactly(ReviewRules.DISPUTE_RATE);
        // 订单数没到下限时不按比率判
        Result few = ReviewRules.apply(with("DELIST", Verdict.WITHIN, null, Trend.FLAT, 30, 4, 3, 2, 0), LIMITS);
        assertThat(few.delistConditions()).isEmpty();
        assertThat(few.recommendation()).isEqualTo("WATCH");
    }

    @Test
    void delistKeptWhenLongOutOfStockEvenWithoutTraffic() {
        Result r = ReviewRules.apply(with("DELIST", Verdict.BELOW, null, Trend.FLAT, 0, 0, 0, 0, 15), LIMITS);
        assertThat(r.recommendation()).isEqualTo("DELIST");
        assertThat(r.delistConditions()).containsExactly(ReviewRules.LONG_OOS);
        // 正好 14 天不算超过
        assertThat(ReviewRules.delistConditions(
                        with("DELIST", Verdict.WITHIN, null, Trend.FLAT, 9, 9, 0, 0, 14), LIMITS))
                .isEmpty();
    }

    @Test
    void delistWithoutConditionIsDowngradedToWatch() {
        // 只低于一次、或连续两次但热度没下行，都不够
        Result once =
                ReviewRules.apply(with("DELIST", Verdict.BELOW, Verdict.WITHIN, Trend.DOWN, 30, 3, 0, 0, 0), LIMITS);
        assertThat(once.recommendation()).isEqualTo("WATCH");
        assertThat(once.guardCode()).isEqualTo(ReviewRules.GUARD_DELIST_UNMET);
        Result flat =
                ReviewRules.apply(with("DELIST", Verdict.BELOW, Verdict.BELOW, Trend.FLAT, 30, 3, 0, 0, 0), LIMITS);
        assertThat(flat.recommendation()).isEqualTo("WATCH");
        assertThat(flat.guardCode()).isEqualTo(ReviewRules.GUARD_DELIST_UNMET);
    }

    @Test
    void insufficientDataForcesWatch() {
        Result r = ReviewRules.apply(with("BOOST", Verdict.BELOW, null, Trend.UP, 0, 0, 0, 0, 0), LIMITS);
        assertThat(r.recommendation()).isEqualTo("WATCH");
        assertThat(r.guardCode()).isEqualTo(ReviewRules.GUARD_INSUFFICIENT);
        Result delist =
                ReviewRules.apply(with("DELIST", Verdict.BELOW, Verdict.BELOW, Trend.DOWN, 0, 0, 0, 0, 0), LIMITS);
        assertThat(delist.recommendation()).isEqualTo("WATCH");
        assertThat(delist.guardCode()).isEqualTo(ReviewRules.GUARD_INSUFFICIENT);
        // AI 本来就说观察：不算改写
        Result watch = ReviewRules.apply(with("WATCH", Verdict.BELOW, null, Trend.UP, 0, 0, 0, 0, 0), LIMITS);
        assertThat(watch.recommendation()).isEqualTo("WATCH");
        assertThat(watch.guardCode()).isNull();
    }

    @Test
    void zeroExposureForcesWatch() {
        Inputs in = new Inputs("ADJUST", Verdict.BELOW, null, Trend.FLAT, 0L, 12, 1, 0, 0, 0);
        Result r = ReviewRules.apply(in, LIMITS);
        assertThat(r.recommendation()).isEqualTo("WATCH");
        assertThat(r.guardCode()).isEqualTo(ReviewRules.GUARD_NO_EXPOSURE);
    }

    @Test
    void otherRecommendationsPassThroughAndAiDownGivesNoRecommendation() {
        for (String rec : new String[] {"BOOST", "KEEP", "ADJUST", "WATCH"}) {
            assertThat(ReviewRules.apply(base(rec), LIMITS).recommendation()).isEqualTo(rec);
        }
        Result none = ReviewRules.apply(with(null, Verdict.BELOW, Verdict.BELOW, Trend.DOWN, 5, 5, 0, 0, 0), LIMITS);
        assertThat(none.recommendation()).isNull();
        assertThat(none.delistConditions()).containsExactly(ReviewRules.BELOW_TWICE_TREND_DOWN);
        assertThat(ReviewRules.apply(base("SELL_MORE"), LIMITS).recommendation())
                .isNull();
    }

    @Test
    void verdictProratesTheThirtyDayExpectation() {
        Expectation e = new Expectation(
                new BigDecimal("30"), new BigDecimal("60"), new BigDecimal("0.01"), new BigDecimal("0.03"));
        // 7 天：下沿 7、上沿 14
        assertThat(e.lowFor(7)).isEqualByComparingTo("7.00");
        assertThat(ReviewRules.verdict(e, 7, 6)).isEqualTo(Verdict.BELOW);
        assertThat(ReviewRules.verdict(e, 7, 7)).isEqualTo(Verdict.WITHIN);
        assertThat(ReviewRules.verdict(e, 7, 15)).isEqualTo(Verdict.ABOVE);
        assertThat(ReviewRules.verdict(e, 30, 60)).isEqualTo(Verdict.WITHIN);
        assertThat(ReviewRules.verdict(null, 30, 60)).isEqualTo(Verdict.NO_EXPECTATION);
    }

    @Test
    void trendDirectionUsesRecentVersusBase() {
        assertThat(Trend.of(new BigDecimal("0.10"), new BigDecimal("0.50"))).isEqualTo(Trend.DOWN);
        assertThat(Trend.of(new BigDecimal("0.50"), new BigDecimal("0.50"))).isEqualTo(Trend.FLAT);
        assertThat(Trend.of(new BigDecimal("1.00"), new BigDecimal("0.40"))).isEqualTo(Trend.UP);
        assertThat(Trend.of(BigDecimal.ZERO, BigDecimal.ZERO)).isEqualTo(Trend.FLAT);
    }

    @Test
    void rateIsZeroWithoutOrders() {
        assertThat(ReviewRules.rate(3, 0)).isEqualByComparingTo("0");
        assertThat(ReviewRules.rate(1, 3)).isEqualByComparingTo("0.3333");
    }
}
