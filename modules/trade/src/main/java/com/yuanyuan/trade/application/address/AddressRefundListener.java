package com.yuanyuan.trade.application.address;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAddressChanged;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.application.order.RefundLedger;
import com.yuanyuan.trade.application.tax.TaxRecalcService;
import com.yuanyuan.trade.infrastructure.AddressChangeMapper;
import com.yuanyuan.trade.infrastructure.AddressChangeRow;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 改地址的后续处理（专题“交易状态机与钱货一致性”§8.5 时序图；“价格与金额一致性”§5.1）：
 * <ul>
 *   <li>OrderAddressChanged：有差额且尚未拿到退款单号时（同步发起失败）再发起退款（支付按 ADDRESS_CHANGE + 变更单号幂等）；
 *       另一个监听按新地址调整已提交的税务交易（TaxProvider.adjust，渠道失败由事件发布登记重试）
 *   <li>RefundSucceeded(ADDRESS_CHANGE)：按各子单的 FREIGHT / SHIPPING_PROMO / TAX / REGULATORY_FEE 写退款账本（同一组件多条来源按金额明细顺序、
 *       在余额内分配；税先占子单级运费税、再按行占行税，行税部分同步累加订单行已退），子单已退与资金状态随账本，发 OrderAdjustmentRefunded（结算记账）
 *   <li>RefundFailed(ADDRESS_CHANGE)：变更记录置 FAILED 并告警（运营待办），改地址本身不回滚
 * </ul>
 */
@Component
class AddressRefundListener {

    private static final Logger log = LoggerFactory.getLogger(AddressRefundListener.class);

    private final ConsumedEventGuard guard;
    private final AddressChangeService service;
    private final AddressChangeMapper changes;
    private final OrderLines orders;
    private final RefundLedger ledger;
    private final RefundDetailMapper refundRows;
    private final OrderProgressMapper progress;
    private final TaxProvider tax;
    private final TaxRecalcService taxRequests;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Clock clock;

    AddressRefundListener(
            ConsumedEventGuard guard,
            AddressChangeService service,
            AddressChangeMapper changes,
            OrderLines orders,
            RefundLedger ledger,
            RefundDetailMapper refundRows,
            OrderProgressMapper progress,
            TaxProvider tax,
            TaxRecalcService taxRequests,
            org.springframework.context.ApplicationEventPublisher events,
            Clock clock) {
        this.guard = guard;
        this.service = service;
        this.changes = changes;
        this.orders = orders;
        this.ledger = ledger;
        this.refundRows = refundRows;
        this.progress = progress;
        this.tax = tax;
        this.taxRequests = taxRequests;
        this.events = events;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void ensureRefund(OrderAddressChanged e) {
        if (e.refundAmount() == null || !e.refundAmount().isPositive()) {
            return;
        }
        AddressChangeRow row = service.find(e.changeNo());
        if (row == null || row.refundNo != null) {
            return;
        }
        TradeOrderRow first = orders.requireOrder(e.orderNos().getFirst());
        if (service.requestRefund(row, first.payNo) == null) {
            throw new IllegalStateException("address change refund not accepted yet: change=" + e.changeNo());
        }
    }

    @ApplicationModuleListener
    void adjustTax(OrderAddressChanged e) {
        if (!guard.firstTime(e.eventId(), "trade.addressTaxAdjust")) {
            return;
        }
        for (String orderNo : e.orderNos()) {
            TradeOrderRow o = orders.requireOrder(orderNo);
            TaxProvider.TaxRequest request = taxRequests.request(
                    o.parentOrderNo, null, freightBase(e.changeNo(), orderNo), "SUBMIT", Set.of(orderNo));
            tax.adjust(orderNo, e.changeNo(), request);
        }
    }

    /** 改后的计税运费（运费 − 运费优惠），取变更记录的有效金额。 */
    private Map<String, Money> freightBase(String changeNo, String orderNo) {
        AddressChangeRow row = service.find(changeNo);
        if (row == null) {
            return Map.of();
        }
        for (AddressChangeService.FeeEntry f : AddressChangeService.feeEntries(row.feeDiffs)) {
            if (orderNo.equals(f.orderNo())) {
                return Map.of(
                        orderNo,
                        Money.of(
                                f.afterFreight().add(f.afterShippingPromo()).max(BigDecimal.ZERO),
                                SiteContext.currency()));
            }
        }
        return Map.of();
    }

    @ApplicationModuleListener
    void on(RefundSucceeded e) {
        if (!"ADDRESS_CHANGE".equals(e.refundBizType()) || !guard.firstTime(e.eventId(), "trade.addressRefunded")) {
            return;
        }
        AddressChangeRow row = service.find(e.bizNo());
        if (row == null) {
            log.error(
                    "address change refund succeeded for unknown change: change={}, refund={}",
                    e.bizNo(),
                    e.refundNo());
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        changes.markRefund(row.changeNo, e.refundNo(), "SUCCEEDED", now);
        for (AddressChangeService.FeeEntry f : AddressChangeService.feeEntries(row.feeDiffs)) {
            if (f.refund() == null || f.refund().signum() <= 0) {
                continue;
            }
            TradeOrderRow o = orders.requireOrder(f.orderNo());
            List<RefundLedger.Entry> entries = entries(o.orderNo, f);
            if (!ledger.record(o.orderNo, "ADDRESS_CHANGE", row.changeNo, e.refundNo(), entries, now)) {
                continue;
            }
            for (RefundLedger.Entry en : entries) {
                if (en.itemId() > 0 && progress.addItemRefunded(en.itemId(), en.amount(), BigDecimal.ZERO, now) == 0) {
                    throw new IllegalStateException("line tax refund exceeds pay amount: item=" + en.itemId());
                }
            }
            Map<String, AdjustmentSplit> splits = new LinkedHashMap<>();
            for (RefundLedger.Entry en : entries) {
                splits.merge(
                        en.component() + "|" + en.sourceId(),
                        new AdjustmentSplit(
                                en.component(),
                                en.sourceId(),
                                en.bearer(),
                                Money.of(en.amount(), SiteContext.currency())),
                        (a, b) -> new AdjustmentSplit(
                                a.component(),
                                a.sourceId(),
                                a.bearer(),
                                a.amount().plus(b.amount())));
            }
            events.publishEvent(new OrderAdjustmentRefunded(
                    UUID.randomUUID().toString(),
                    o.orderNo,
                    clock.instant(),
                    o.parentOrderNo,
                    o.sellerId,
                    "ADDRESS_CHANGE",
                    row.changeNo,
                    e.refundNo(),
                    new ArrayList<>(splits.values()),
                    o.bizCode));
        }
    }

    @ApplicationModuleListener
    void on(RefundFailed e) {
        if (!"ADDRESS_CHANGE".equals(e.refundBizType())) {
            return;
        }
        log.error(
                "address change refund failed, manual handling required: change={}, refund={}, code={}",
                e.bizNo(),
                e.refundNo(),
                e.failCode());
        changes.markRefund(e.bizNo(), e.refundNo(), "FAILED", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    /** 把一个子单的组件退款额分配到金额明细的各条来源（在剩余余额内）。 */
    List<RefundLedger.Entry> entries(String orderNo, AddressChangeService.FeeEntry f) {
        List<AmountDetailRow> details = orders.detailsOf(orderNo);
        List<RefundDetailRow> refunded =
                refundRows.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<RefundDetailRow>()
                        .eq("order_no", orderNo));
        List<RefundLedger.Entry> out = new ArrayList<>();
        allocate(out, details, refunded, "FREIGHT", f.freightRefund(), true);
        allocate(out, details, refunded, "SHIPPING_PROMO", f.promoRefund(), true);
        BigDecimal left = allocate(out, details, refunded, "TAX", f.taxRefund(), true);
        allocate(out, details, refunded, "TAX", left, false);
        allocate(out, details, refunded, "REGULATORY_FEE", f.feeRefund(), true);
        return out;
    }

    /** @return 未能分配的余额 */
    static BigDecimal allocate(
            List<RefundLedger.Entry> out,
            List<AmountDetailRow> details,
            List<RefundDetailRow> refunded,
            String component,
            BigDecimal amount,
            boolean orderLevel) {
        if (amount == null || amount.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal left = amount;
        Map<String, BigDecimal> taken = new LinkedHashMap<>();
        for (AmountDetailRow d : details) {
            if (!component.equals(d.type) || (d.itemId == null) != orderLevel || left.signum() == 0) {
                continue;
            }
            long itemId = d.itemId == null ? 0L : d.itemId;
            String source = d.sourceId == null ? "" : d.sourceId;
            String key = itemId + "|" + source;
            BigDecimal already = taken.getOrDefault(key, BigDecimal.ZERO);
            for (RefundDetailRow r : refunded) {
                if (r.itemId == itemId && component.equals(r.component) && source.equals(r.sourceId)) {
                    already = already.add(r.amount);
                }
            }
            BigDecimal balance = d.amount.subtract(already);
            // 同号（优惠为负）：取 |balance| 与 |left| 的较小者
            if (balance.signum() == 0 || balance.signum() != left.signum()) {
                continue;
            }
            BigDecimal part = left.abs().min(balance.abs());
            if (left.signum() < 0) {
                part = part.negate();
            }
            out.add(new RefundLedger.Entry(itemId, component, source, d.bearer, part, null));
            taken.merge(key, part, BigDecimal::add);
            left = left.subtract(part);
        }
        return left;
    }
}
