package com.yuanyuan.selection.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;

/**
 * 到手成本、建议价与毛利（纯函数；选品页「综合分模型 → 利润空间」，平台 SPI 计划 X2 步骤 4；设计变更 platform-spi #620）。利润一律由代码算，AI 不参与。
 *
 * <p>售价 P 下的到手成本 = 货源价 + 运费 + 支付手续费（P × 费率 + 固定费）+ 退货损耗预留（P × 预留率）+ 获客成本假设；毛利 = P − 到手成本，毛利率 = 毛利 ÷ P。
 *
 * <p>建议价底线 = 使毛利率不低于底线的最低价，向上取到 .99：P ≥ (货源价 + 运费 + 固定费 + 获客成本) ÷ (1 − 费率 − 预留率 − 底线)。
 * 建议价不能高于市场上限（同类商品在信号里观察到的价格中位数，与「(货源价 + 运费) × 最大加价倍数」取小）：底线价高于上限时，建议价取上限向下的 .99，
 * 此时毛利率低于底线（硬过滤 MARGIN_BELOW_FLOOR）；分母 ≤ 0（费率与底线之和 ≥ 100%）时不可行，同样按上限定价。
 */
public final class LandedCost {

    private static final BigDecimal CENT99 = new BigDecimal("0.99");
    private static final BigDecimal ONE = BigDecimal.ONE;

    private LandedCost() {}

    /**
     * 成本参数（sys_config）。
     *
     * @param paymentFeeRate 支付手续费率（selection.cost.payment-fee-rate，0.029）
     * @param paymentFeeFixed 每单固定手续费（selection.cost.payment-fee-fixed，0.30）
     * @param returnReserveRate 退货损耗预留率（selection.cost.return-reserve-rate，0.05）
     * @param cac 获客成本假设（selection.cost.cac，3.00）
     * @param marginFloor 毛利率底线（selection.margin.floor，0.30）
     * @param maxMarkup 最大加价倍数（selection.price.max-markup，4.0；建议价不超过 (货源价 + 运费) × 倍数）
     */
    public record Params(
            BigDecimal paymentFeeRate,
            Money paymentFeeFixed,
            BigDecimal returnReserveRate,
            Money cac,
            BigDecimal marginFloor,
            BigDecimal maxMarkup) {
        public Params {
            Objects.requireNonNull(paymentFeeRate, "paymentFeeRate");
            Objects.requireNonNull(paymentFeeFixed, "paymentFeeFixed");
            Objects.requireNonNull(returnReserveRate, "returnReserveRate");
            Objects.requireNonNull(cac, "cac");
            Objects.requireNonNull(marginFloor, "marginFloor");
            Objects.requireNonNull(maxMarkup, "maxMarkup");
        }

        public static Params defaults() {
            return new Params(
                    new BigDecimal("0.029"),
                    Money.of("0.30", SiteContext.currency()),
                    new BigDecimal("0.05"),
                    Money.of("3.00", SiteContext.currency()),
                    new BigDecimal("0.30"),
                    new BigDecimal("4.0"));
        }
    }

    /** 某个售价下的成本拆分与毛利。 */
    public record Breakdown(
            Money price,
            Money sourceCost,
            Money shipping,
            Money paymentFee,
            Money returnReserve,
            Money cac,
            Money landedCost,
            Money marginAmount,
            BigDecimal marginRate) {}

    /**
     * 测算结果。
     *
     * @param floorPrice 达到毛利率底线的最低 .99 价（不可行时为空）
     * @param ceiling 市场上限
     * @param suggested 建议价下的拆分
     * @param meetsFloor 建议价下毛利率不低于底线
     */
    public record Result(Optional<Money> floorPrice, Money ceiling, Breakdown suggested, boolean meetsFloor) {}

    /**
     * @param sourceCost 货源单价
     * @param shipping 一件的运费
     * @param marketPrice 市场观察价（信号里的商品价格中位数；没有为空）
     */
    public static Result evaluate(Money sourceCost, Money shipping, Optional<Money> marketPrice, Params p) {
        Money base = sourceCost.plus(shipping);
        Money ceiling = base.times(p.maxMarkup());
        if (marketPrice.isPresent()
                && marketPrice.get().isPositive()
                && marketPrice.get().lessThan(ceiling)) {
            ceiling = marketPrice.get();
        }
        Money ceilingPrice = roundDown99(ceiling);
        BigDecimal denominator =
                ONE.subtract(p.paymentFeeRate()).subtract(p.returnReserveRate()).subtract(p.marginFloor());
        Optional<Money> floor = Optional.empty();
        if (denominator.signum() > 0) {
            BigDecimal fixed =
                    base.amount().add(p.paymentFeeFixed().amount()).add(p.cac().amount());
            BigDecimal raw = fixed.divide(denominator, 6, RoundingMode.HALF_UP);
            floor = Optional.of(roundUp99(raw));
        }
        Money price = floor.filter(f -> !f.greaterThan(ceilingPrice)).orElse(ceilingPrice);
        Breakdown b = at(sourceCost, shipping, price, p);
        boolean meets = b.marginRate().compareTo(p.marginFloor()) >= 0;
        return new Result(floor, ceiling, b, meets);
    }

    /** 某个售价下的成本拆分（运营改价、AI 给的价格区间都用它重算）。 */
    public static Breakdown at(Money sourceCost, Money shipping, Money price, Params p) {
        Money fee = price.times(p.paymentFeeRate()).plus(p.paymentFeeFixed());
        Money reserve = price.times(p.returnReserveRate());
        Money landed = sourceCost.plus(shipping).plus(fee).plus(reserve).plus(p.cac());
        Money margin = price.minus(landed);
        BigDecimal rate = price.isPositive()
                ? margin.amount().divide(price.amount(), 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(4);
        return new Breakdown(price, sourceCost, shipping, fee, reserve, p.cac(), landed, margin, rate);
    }

    /** 不低于 v 的最小 x.99（v ≤ 0.99 时为 0.99）。 */
    public static Money roundUp99(BigDecimal v) {
        BigDecimal whole = v.subtract(CENT99).setScale(0, RoundingMode.CEILING);
        if (whole.signum() < 0) {
            whole = BigDecimal.ZERO;
        }
        return Money.of(whole.add(CENT99), SiteContext.currency());
    }

    /** 不高于 v 的最大 x.99（v < 0.99 时为 0）。 */
    public static Money roundDown99(Money v) {
        BigDecimal whole = v.amount().subtract(CENT99).setScale(0, RoundingMode.FLOOR);
        if (whole.signum() < 0) {
            return Money.zero(SiteContext.currency());
        }
        return Money.of(whole.add(CENT99), SiteContext.currency());
    }
}
