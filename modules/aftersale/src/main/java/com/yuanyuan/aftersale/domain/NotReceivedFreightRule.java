package com.yuanyuan.aftersale.domain;

import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.RefundMath.OrderFacts;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * 未收到货 / 丢件退运费（E27，变更 iteration-5 #710，用户 2026-11-11 拍板）：包裹没送到，买家付的运费也没换来服务，
 * 按主流做法（亚马逊 A-to-z、eBay 未收到货）退全款含运费与运费税，运费由卖家承担（记 seller_borne_freight，沿用“追加退运费”机制）。
 *
 * <p>只对原因 NOT_RECEIVED（买家 INR）与 PACKAGE_LOST（系统判丢件）的退款生效；拒收 / 地址原因的退回发件人（RETURN_TO_SENDER）
 * 不退运费（商品确已送过一次）。只退部分行时，本单退完子单剩余全部商品（GOODS 行；赠品、服务行不计）才退运费余额，
 * 即子单“最后一张”未收到货单退运费；运费不按件分摊（与“子单全部商品未发货退款运费全退”同一口径，运费是子单级费用）。
 * 金额 = 子单运费余额（运费 − 已退运费，含运费优惠与运费税，由 RefundMath.splitFreight 拆回各组件），永不超过余额。
 */
public final class NotReceivedFreightRule {

    /** 退运费的原因。 */
    public static final Set<String> REASONS = Set.of("NOT_RECEIVED", "PACKAGE_LOST");

    private NotReceivedFreightRule() {}

    public static boolean applies(String reasonCode) {
        return reasonCode != null && REASONS.contains(reasonCode);
    }

    /**
     * @param lines 子单全部行的可退事实（不含本单自己的退款）
     * @param mine 本单各行退的件数（itemId → 件数）
     * @return 应退运费；不满足条件为 0
     */
    public static Money freight(
            String reasonCode, Collection<LineFacts> lines, Map<Long, BigDecimal> mine, OrderFacts order) {
        if (!applies(reasonCode) || !coversAllGoods(lines, mine)) {
            return Money.zero(SiteContext.currency());
        }
        Money balance = order.freightBalance();
        return balance.isPositive() ? balance : Money.zero(SiteContext.currency());
    }

    /** 本单退完子单剩余全部商品：每个 GOODS 行的剩余件数都不超过本单件数。 */
    static boolean coversAllGoods(Collection<LineFacts> lines, Map<Long, BigDecimal> mine) {
        boolean any = false;
        for (LineFacts l : lines) {
            if (l.itemType() != ItemType.GOODS) {
                continue;
            }
            BigDecimal q = mine.getOrDefault(l.itemId(), BigDecimal.ZERO);
            if (l.remainingQty().value().compareTo(q) > 0) {
                return false;
            }
            any = any || q.signum() > 0;
        }
        return any;
    }
}
