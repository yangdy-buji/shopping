package com.yuanyuan.selection.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 复盘的确定性判定（纯函数；选品页「上架后复盘」，平台 SPI 计划 X4 步骤 2；设计变更 platform-spi #663）。
 *
 * <ul>
 *   <li>销量对比预期：预期是 30 天的销量区间，按窗口天数折算；低于下沿 BELOW、高于上沿 ABOVE，其余 WITHIN；没有预期 NO_EXPECTATION。
 *   <li>AI 建议 DELIST 必须满足下架条件之一，否则降为 WATCH：连续两个周期低于下沿且热度下行（BELOW_TWICE_TREND_DOWN）、订单数达到下限时
 *       退货率或纠纷率超阈值（RETURN_RATE / DISPUTE_RATE）、货源连续缺货超过阈值（LONG_OOS）。
 *   <li>曝光为 0（NO_EXPOSURE）或数据不足（INSUFFICIENT_DATA：按商品的曝光拿不到、商品短链没有点击、也没有订单）强制 WATCH；
 *       例外：货源长期缺货与流量无关，DELIST 照常保留。
 *   <li>AI 不可用时没有建议（只出指标卡片），下架条件仍算出来给人看。
 * </ul>
 */
public final class ReviewRules {

    public static final String BOOST = "BOOST";
    public static final String KEEP = "KEEP";
    public static final String ADJUST = "ADJUST";
    public static final String WATCH = "WATCH";
    public static final String DELIST = "DELIST";
    public static final Set<String> RECOMMENDATIONS = Set.of(BOOST, KEEP, ADJUST, WATCH, DELIST);

    public static final String BELOW_TWICE_TREND_DOWN = "BELOW_TWICE_TREND_DOWN";
    public static final String RETURN_RATE = "RETURN_RATE";
    public static final String DISPUTE_RATE = "DISPUTE_RATE";
    public static final String LONG_OOS = "LONG_OOS";

    public static final String GUARD_DELIST_UNMET = "DELIST_CONDITION_UNMET";
    public static final String GUARD_NO_EXPOSURE = "NO_EXPOSURE";
    public static final String GUARD_INSUFFICIENT = "INSUFFICIENT_DATA";

    /** 热度走势：近 7 天日均对比之前 21 天日均，低于 0.8 倍为下行、高于 1.2 倍为上行。 */
    public enum Trend {
        UP,
        FLAT,
        DOWN;

        public static Trend of(BigDecimal recentDaily, BigDecimal baseDaily) {
            double r = (recentDaily.doubleValue() + 0.05) / (baseDaily.doubleValue() + 0.05);
            return r < 0.8 ? DOWN : r > 1.2 ? UP : FLAT;
        }
    }

    public enum Verdict {
        ABOVE,
        WITHIN,
        BELOW,
        NO_EXPECTATION
    }

    /** 上架时的预期（报告的 expectation：30 天销量区间与转化率区间）。 */
    public record Expectation(
            BigDecimal unitsLow, BigDecimal unitsHigh, BigDecimal conversionLow, BigDecimal conversionHigh) {

        /** 窗口内的销量下沿（按天数折算，两位小数）。 */
        public BigDecimal lowFor(int windowDays) {
            return prorate(unitsLow, windowDays);
        }

        public BigDecimal highFor(int windowDays) {
            return prorate(unitsHigh, windowDays);
        }

        private static BigDecimal prorate(BigDecimal v, int days) {
            return v.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(30), 2, RoundingMode.HALF_UP);
        }
    }

    public record Limits(BigDecimal returnRateMax, BigDecimal disputeRateMax, long rateMinOrders, int oosDaysMax) {}

    /**
     * 判定输入（都由代码算出）。
     *
     * @param aiRecommendation AI 原始建议（AI 不可用为空）
     * @param previous 上一个周期的对比结果（没有为空）
     * @param exposure 按商品的曝光或详情页访问（拿不到为空）
     * @param clicks 商品短链点击
     * @param disputes 纠纷（升级平台介入或客服的售后 + 拒付）
     * @param oosDays 货源连续缺货天数（有货为 0）
     */
    public record Inputs(
            String aiRecommendation,
            Verdict verdict,
            Verdict previous,
            Trend trend,
            Long exposure,
            long clicks,
            long orders,
            long returns,
            long disputes,
            int oosDays) {}

    /**
     * @param recommendation 护栏后的建议（AI 不可用为空）
     * @param guardCode 护栏改写原因（没改为空）
     * @param delistConditions 满足的下架条件
     */
    public record Result(String recommendation, String guardCode, List<String> delistConditions) {
        public Result {
            delistConditions = List.copyOf(delistConditions);
        }
    }

    private ReviewRules() {}

    public static Verdict verdict(Expectation e, int windowDays, long units) {
        if (e == null) {
            return Verdict.NO_EXPECTATION;
        }
        BigDecimal u = BigDecimal.valueOf(units);
        if (u.compareTo(e.lowFor(windowDays)) < 0) {
            return Verdict.BELOW;
        }
        return u.compareTo(e.highFor(windowDays)) > 0 ? Verdict.ABOVE : Verdict.WITHIN;
    }

    public static List<String> delistConditions(Inputs in, Limits limits) {
        List<String> out = new ArrayList<>();
        if (in.verdict() == Verdict.BELOW && in.previous() == Verdict.BELOW && in.trend() == Trend.DOWN) {
            out.add(BELOW_TWICE_TREND_DOWN);
        }
        if (in.orders() > 0 && in.orders() >= limits.rateMinOrders()) {
            if (rate(in.returns(), in.orders()).compareTo(limits.returnRateMax()) > 0) {
                out.add(RETURN_RATE);
            }
            if (rate(in.disputes(), in.orders()).compareTo(limits.disputeRateMax()) > 0) {
                out.add(DISPUTE_RATE);
            }
        }
        if (in.oosDays() > limits.oosDaysMax()) {
            out.add(LONG_OOS);
        }
        return out;
    }

    public static Result apply(Inputs in, Limits limits) {
        List<String> conditions = delistConditions(in, limits);
        String rec = in.aiRecommendation();
        if (rec == null || !RECOMMENDATIONS.contains(rec)) {
            return new Result(null, null, conditions);
        }
        if (DELIST.equals(rec) && conditions.contains(LONG_OOS)) {
            return new Result(DELIST, null, conditions);
        }
        if (in.exposure() != null && in.exposure() == 0) {
            return new Result(WATCH, WATCH.equals(rec) ? null : GUARD_NO_EXPOSURE, conditions);
        }
        if (in.exposure() == null && in.clicks() == 0 && in.orders() == 0) {
            return new Result(WATCH, WATCH.equals(rec) ? null : GUARD_INSUFFICIENT, conditions);
        }
        if (DELIST.equals(rec) && conditions.isEmpty()) {
            return new Result(WATCH, GUARD_DELIST_UNMET, conditions);
        }
        return new Result(rec, null, conditions);
    }

    /** 比率（四位小数）；分母为 0 时 0。 */
    public static BigDecimal rate(long n, long d) {
        return d <= 0 ? BigDecimal.ZERO : BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d), 4, RoundingMode.HALF_UP);
    }
}
