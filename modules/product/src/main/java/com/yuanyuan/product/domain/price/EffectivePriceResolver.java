package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceType;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 有效价计算（价格模型“有效价格的计算”“取价规则与唯一性”“划线价规则”），纯函数：
 * <ol>
 *   <li>价格表（二期，不实现）
 *   <li>计价时刻在限时价窗口内用限时价；窗口按 at 判断，不依赖 status，定时任务延迟不影响取价
 *   <li>否则用标准售价
 *   <li>阶梯价（二期，不实现）
 * </ol>
 * 同一类型多行命中时取 start_at 最新的一条（空 start_at 视为最早；再相同取 id 大者）。
 *
 * <p>划线价：只来自已核验且在有效期内的 MSRP，或每晚算好的前期价（was_eligible）；必须高于有效单价才展示。
 * 两者都满足时优先前期价（平台实际成交过的价格，FTC 前期价比较的首选依据），其次 MSRP。
 */
public final class EffectivePriceResolver {

    private static final Comparator<PriceLine> LATEST_START = Comparator.comparing(
                    (PriceLine l) -> l.startAt() == null ? Instant.MIN : l.startAt())
            .thenComparingLong(PriceLine::id);

    private EffectivePriceResolver() {}

    /** 计价时刻 at 的有效价；没有可用的标准价或限时价（或金额不大于 0）时为空。 */
    public static Optional<EffectivePrice> resolve(
            long offerId,
            long productId,
            List<PriceLine> lines,
            ReferencePrice reference,
            long priceVersion,
            Instant at) {
        Optional<PriceLine> regular = pick(lines, PriceType.REGULAR, at);
        Optional<PriceLine> sale =
                pick(lines, PriceType.SALE, at).filter(l -> l.amount().isPositive());
        Money regularPrice = regular.map(PriceLine::amount).orElse(null);
        Money unit;
        PriceSource source;
        Instant saleEndsAt = null;
        if (sale.isPresent()) {
            unit = sale.get().amount();
            source = PriceSource.SALE;
            saleEndsAt = sale.get().endAt();
            if (regularPrice == null) {
                regularPrice = unit;
            }
        } else if (regularPrice != null && regularPrice.isPositive()) {
            unit = regularPrice;
            source = PriceSource.REGULAR;
        } else {
            return Optional.empty();
        }
        Strike strike = strike(unit, lines, reference, at);
        return Optional.of(new EffectivePrice(
                offerId, productId, unit, regularPrice, source, priceVersion, strike.price, strike.type, saleEndsAt));
    }

    /** 计价时刻是否有有效价格（商品上架前置条件、购物车与结算共用）。 */
    public static boolean hasEffectivePrice(List<PriceLine> lines, Instant at) {
        return resolve(0, 0, lines, null, 0, at).isPresent();
    }

    /** 某类型在 at 时刻命中的行（未取消、窗口包含 at，取 start_at 最新）。 */
    public static Optional<PriceLine> pick(List<PriceLine> lines, PriceType type, Instant at) {
        return lines.stream().filter(l -> l.type() == type && l.usableAt(at)).max(LATEST_START);
    }

    /** at 时刻有效的已核验 MSRP。 */
    public static Optional<PriceLine> verifiedMsrp(List<PriceLine> lines, Instant at) {
        return lines.stream()
                .filter(l -> l.type() == PriceType.MSRP
                        && l.msrpVerifyStatus() == MsrpVerifyStatus.VERIFIED
                        && l.usableAt(at))
                .max(LATEST_START);
    }

    private static Strike strike(Money unit, List<PriceLine> lines, ReferencePrice reference, Instant at) {
        if (reference != null
                && reference.wasEligible()
                && reference.wasPrice() != null
                && reference.wasPrice().greaterThan(unit)) {
            return new Strike(reference.wasPrice(), StrikeType.WAS);
        }
        Optional<Money> msrp = verifiedMsrp(lines, at).map(PriceLine::amount).filter(m -> m.greaterThan(unit));
        return msrp.map(m -> new Strike(m, StrikeType.MSRP)).orElse(new Strike(null, StrikeType.NONE));
    }

    private record Strike(Money price, StrikeType type) {}
}
