package com.yuanyuan.supply.domain;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 运费预询价与付款前价格校验（纯函数，平台 SPI 计划 S3c，设计变更 platform-spi #348）。
 *
 * <ul>
 *   <li>选物流方式：最慢天数 ≤ maxDays 里运费最低的（同价按最慢天数、再按代码），没有就取运费最低的——与 CJ 接入包未指定方式时的缺省一致；
 *   <li>运费上限 = 预询运费 + max(预询运费 × overrun, 绝对下限)，两位小数四舍五入（运费小时百分比太敏感，下限兜住几毛钱的波动）；
 *   <li>付款前判定：知道应付里的运费时分开比较——运费 ≤ 运费上限，且（应付 − 运费）≤ 货款上限；不知道时比较应付 ≤ 货款上限 + 运费上限。
 * </ul>
 */
public final class FreightCheck {

    /** 一种物流方式的报价（与契约 {@code ShippingQuote} 对应的最小字段）。 */
    public record Option(String code, Money cost, int maxDays) {}

    /** 付款前判定结果。 */
    public enum Verdict {
        /** 在上限内。 */
        OK,
        /** 货款部分超过货款上限。 */
        GOODS_ABOVE_MAX,
        /** 运费超过预询运费的容差。 */
        FREIGHT_ABOVE_MAX,
        /** 不知道拆分，应付总额超过货款上限 + 运费上限。 */
        PRICE_ABOVE_MAX
    }

    private FreightCheck() {}

    /** 选物流方式；没有报价时为空。 */
    public static Optional<Option> choose(List<Option> options, int maxDays) {
        Comparator<Option> cheapest = Comparator.comparing(
                        (Option o) -> o.cost().amount())
                .thenComparingInt(Option::maxDays)
                .thenComparing(Option::code);
        return options.stream()
                .filter(o -> o.maxDays() <= maxDays)
                .min(cheapest)
                .or(() -> options.stream().min(cheapest));
    }

    /** 运费上限 = 预询 + max(预询 × overrun, minAbsolute)；负数按 0。 */
    public static Money freightLimit(Money quoted, BigDecimal overrun, BigDecimal minAbsolute) {
        BigDecimal r = overrun == null || overrun.signum() < 0 ? BigDecimal.ZERO : overrun;
        BigDecimal floor = minAbsolute == null || minAbsolute.signum() < 0 ? BigDecimal.ZERO : minAbsolute;
        BigDecimal slack = quoted.amount().multiply(r).max(floor);
        return Money.of(quoted.amount().add(slack).setScale(2, RoundingMode.HALF_UP), quoted.currency());
    }

    /**
     * 付款前判定。
     *
     * @param payable 供应商应付
     * @param payableFreight 应付里的运费（接入包给出拆分时）
     * @param goodsMax 货款上限
     * @param freightMax 运费上限
     */
    public static Verdict judge(Money payable, Optional<Money> payableFreight, Money goodsMax, Money freightMax) {
        if (payableFreight.isPresent()) {
            Money freight = payableFreight.get();
            if (freight.greaterThan(freightMax)) {
                return Verdict.FREIGHT_ABOVE_MAX;
            }
            if (payable.minus(freight).greaterThan(goodsMax)) {
                return Verdict.GOODS_ABOVE_MAX;
            }
            return Verdict.OK;
        }
        return payable.greaterThan(goodsMax.plus(freightMax)) ? Verdict.PRICE_ABOVE_MAX : Verdict.OK;
    }
}
