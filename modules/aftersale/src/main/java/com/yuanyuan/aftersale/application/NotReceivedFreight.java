package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.NotReceivedFreightRule;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 未收到货 / 丢件退运费（E27，变更 iteration-5 #710）：规则在 {@link NotReceivedFreightRule}，这里取本单件数与子单事实、
 * 按“追加退运费”机制持子单运费锁（aftersale_freight_lock）后写 refund_freight_amount 与 seller_borne_freight（运费由卖家承担）。
 * 同意（{@code AftersaleFlow.approve} 未显式给退运费时）、无货转退款（{@code ReshipFlow.reshipToRefund}）与试算（previewRefund）共用。
 */
@Component
class NotReceivedFreight {

    private static final Logger log = LoggerFactory.getLogger(NotReceivedFreight.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;

    NotReceivedFreight(AftersaleSupport s, AftersaleStore store) {
        this.s = s;
        this.store = store;
    }

    /** 规则推导的退运费（只读，试算与执行同一口径）；不适用为 0。ctx 须排除本单自己的退款。 */
    Money resolve(Agg a, OrderContext ctx) {
        if (!NotReceivedFreightRule.applies(a.o.reasonCode)) {
            return Money.zero(SiteContext.currency());
        }
        Map<Long, BigDecimal> mine = new HashMap<>();
        for (ItemRow it : a.items) {
            if (ItemType.GOODS.name().equals(it.itemType) && it.quantity != null) {
                mine.merge(it.itemId, it.quantity, BigDecimal::add);
            }
        }
        return NotReceivedFreightRule.freight(a.o.reasonCode, ctx.lines().values(), mine, ctx.facts());
    }

    /** 试算未显式给退运费时的默认值：待审核的仅退款单按规则，其余取已写入的退运费。 */
    Money previewDefault(Agg a, OrderContext ctx) {
        Money stored = AftersaleSupport.moneyOrZero(a.o.refundFreightAmount);
        if (stored.isPositive()
                || a.status() != AftersaleStatus.WAIT_SELLER_AUDIT
                || !AftersaleType.REFUND_ONLY_SHIPPED.name().equals(a.o.type)) {
            return stored;
        }
        return resolve(a, ctx);
    }

    /**
     * 执行：持子单运费锁后写退运费与卖家承担运费。锁被同一子单的另一张售后单持有（它正在追加退运费）时本单不退运费，
     * 记内部日志留给客服，不让买家的未收到货请求或超时任务失败。
     *
     * @return 实际写入的退运费
     */
    Money apply(Agg a, OrderContext ctx) {
        Money f = resolve(a, ctx);
        if (!f.isPositive()) {
            return Money.zero(SiteContext.currency());
        }
        String no = a.no();
        if (store.lines.lockFreight(a.o.orderNo, no, s.nowUtc()) == 0
                && !no.equals(store.lines.freightLockOwner(a.o.orderNo))) {
            log.warn("aftersale {} shipping refund skipped: freight lock held by another aftersale", no);
            store.log(
                    no,
                    Actor.SYSTEM,
                    AftersaleAction.APPROVE,
                    null,
                    null,
                    "Shipping refund skipped: another request on this order holds the shipping refund lock",
                    f,
                    false);
            return Money.zero(SiteContext.currency());
        }
        a.o.refundFreightAmount = f.amount();
        a.o.sellerBorneFreight =
                AftersaleSupport.moneyOrZero(a.o.sellerBorneFreight).plus(f).amount();
        return f;
    }
}
