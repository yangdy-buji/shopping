package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.domain.DisputeTaxLines;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 拒付败诉的税务冲回（变更 iteration-4 #47 修订）：从 {@link OrderDisputeListener} 拆出。
 *
 * <ul>
 *   <li>金额与税额经 {@link DisputeShares#parts}：台账已结案读台账，否则按同一函数现算（与台账、结算一致）
 *   <li>冲回行按各行、各组件余额分摊（{@link DisputeShares#netDetails}），已退款部分不再冲
 *   <li>子单逐张提交，幂等键 = 拒付号-序号（按子单号排序的序号，与重投无关）；降级估算且补算尚未提交的子单没有税务交易可冲，跳过并告警
 * </ul>
 * 渠道失败只让本监听器重试，台账结案、解除暂停与败诉取消不受影响。
 */
@Component
class DisputeTaxReverseListener {

    private static final Logger log = LoggerFactory.getLogger(DisputeTaxReverseListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final DisputeShares shares;
    private final TaxProvider tax;
    private final TaxRecalcMapper recalc;

    DisputeTaxReverseListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            DisputeShares shares,
            TaxProvider tax,
            TaxRecalcMapper recalc) {
        this.guard = guard;
        this.orders = orders;
        this.shares = shares;
        this.tax = tax;
        this.recalc = recalc;
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!DisputeLossCloser.loss(e.outcome())
                || e.parentOrderNo() == null
                || !guard.firstTime(e.eventId(), "trade.disputeTaxReverse")) {
            return;
        }
        List<TradeOrderRow> subs = orders.ordersOf(e.parentOrderNo()).stream()
                .filter(o -> o.paidAt != null)
                .sorted((a, b) -> a.orderNo.compareTo(b.orderNo))
                .toList();
        Map<String, DisputeSplit.Part> parts = shares.parts(e.disputeNo(), e.amount(), subs);
        for (int i = 0; i < subs.size(); i++) {
            TradeOrderRow o = subs.get(i);
            DisputeSplit.Part p = parts.get(o.orderNo);
            if (p == null || p.tax().isZero()) {
                continue;
            }
            Map<Long, String> keys = orders.itemsOf(o.orderNo).stream()
                    .collect(Collectors.toMap(it -> it.itemId, it -> it.lineKey, (a, b) -> a, HashMap::new));
            List<DisputeTaxLines.Detail> details = DisputeShares.netDetails(shares.refundable(o.orderNo));
            List<TaxProvider.TaxReverseLine> lines = DisputeTaxLines.lines(o.orderNo, keys, details, p).stream()
                    .map(l -> new TaxProvider.TaxReverseLine(l.lineRef(), l.taxable(), l.tax()))
                    .toList();
            if (lines.isEmpty()) {
                continue;
            }
            if (Boolean.TRUE.equals(o.taxEstimated) && !recalcCommitted(o.orderNo)) {
                log.warn(
                        "dispute tax reverse skipped for estimated-tax order, reconcile manually: order={} dispute={}",
                        o.orderNo,
                        e.disputeNo());
                continue;
            }
            tax.reverse(o.orderNo, e.disputeNo() + "-" + (i + 1), lines);
        }
    }

    private boolean recalcCommitted(String orderNo) {
        TaxRecalcRow r = recalc.selectOne(new QueryWrapper<TaxRecalcRow>().eq("order_no", orderNo));
        return r != null && "COMMITTED".equals(r.status);
    }
}
