package com.yuanyuan.trade.application.order;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.trade.application.tax.PendingTaxReversals;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 售后退款的税务冲回（专题“价格与金额一致性”§5.6“税务”）：按 AftersaleRefunded 的拆分，每行提交“应税金额（行原价与优惠拆分之和）+ 税额（TAX 拆分）”，
 * 运费行（FREIGHT + SHIPPING_PROMO 与运费税）单独提交，lineRef 与提交税务交易时一致（订单行 line_key、SHIPPING:{子单号}）；幂等键 refundNo。
 * 与账本写入分开：渠道失败由事件发布登记重试，不影响退款账本。降级估算且补算尚未提交的子单没有税务交易可冲：记成待办，补算提交后补发
 * （{@link PendingTaxReversals}，变更 iteration-5 #1028；原先跳过并告警，变更 iteration-3 #105）。
 */
@Component
class OrderTaxReverseListener {

    private final OrderLines orders;
    private final PendingTaxReversals reversals;

    OrderTaxReverseListener(OrderLines orders, PendingTaxReversals reversals) {
        this.orders = orders;
        this.reversals = reversals;
    }

    // 调税务渠道（外部 HTTP）：不包在监听事务里、走慢监听通道；幂等靠渠道层按退款单号（变更 iteration-5 #846），不写消费记录
    @Async(ListenerExecutors.SLOW)
    @TransactionalEventListener
    void on(AftersaleRefunded e) {
        List<TaxProvider.TaxReverseLine> lines = lines(e, orders.itemsOf(e.orderNo()));
        if (lines.isEmpty()) {
            return;
        }
        reversals.reverseOrDefer(orders.requireOrder(e.orderNo()), e.refundNo(), lines);
    }

    /** 按拆分组装冲回行；没有任何税额的退款返回空（不调用渠道）。 */
    static List<TaxProvider.TaxReverseLine> lines(AftersaleRefunded e, List<OrderItemRow> items) {
        Map<Long, OrderItemRow> byId = items.stream().collect(Collectors.toMap(i -> i.itemId, Function.identity()));
        List<TaxProvider.TaxReverseLine> out = new ArrayList<>();
        boolean anyTax = false;
        for (RefundedItem item : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            Money taxable = Money.zero(SiteContext.currency());
            Money taxAmount = Money.zero(SiteContext.currency());
            for (RefundSplitBrief s : item.splits() == null ? List.<RefundSplitBrief>of() : item.splits()) {
                if ("TAX".equals(s.component())) {
                    taxAmount = taxAmount.plus(s.amount());
                } else if (!"REGULATORY_FEE".equals(s.component())) {
                    taxable = taxable.plus(s.amount());
                }
            }
            OrderItemRow row = byId.get(item.itemId());
            if (row == null || taxable.isNegative() || taxAmount.isNegative()) {
                continue;
            }
            anyTax |= taxAmount.amount().signum() > 0;
            out.add(new TaxProvider.TaxReverseLine(row.lineKey, taxable, taxAmount));
        }
        Money freight = Money.zero(SiteContext.currency());
        Money freightTax = Money.zero(SiteContext.currency());
        for (RefundSplitBrief s : e.freightSplits() == null ? List.<RefundSplitBrief>of() : e.freightSplits()) {
            if ("TAX".equals(s.component())) {
                freightTax = freightTax.plus(s.amount());
            } else if ("FREIGHT".equals(s.component()) || "SHIPPING_PROMO".equals(s.component())) {
                freight = freight.plus(s.amount());
            }
        }
        if (!freight.isZero() || !freightTax.isZero()) {
            anyTax |= freightTax.amount().signum() > 0;
            if (!freight.isNegative() && !freightTax.isNegative()) {
                out.add(new TaxProvider.TaxReverseLine("SHIPPING:" + e.orderNo(), freight, freightTax));
            }
        }
        return anyTax ? out : List.of();
    }
}
