package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.PaidAfterClosed;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.trade.api.OrderRefundStatus;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/**
 * 支付结果（交易“支付成功后”；专题“交易状态机与钱货一致性”§6 关单与到账）：
 * <ul>
 *   <li>PaySucceeded（bizType = NORMAL）：校验金额与币种 = 父单应付（不一致不推进，告警转人工）→ 父单条件更新 UNPAID → PAID（与关单互斥）→
 *       逐个子单条件更新 WAIT_PAY → WAIT_SHIP，同一本地事务内调库存 deduct 与履约 fulfill（钱货互锁：先收钱再发货；迭代 3 变更 #10），回减待付款配额，更新买家已付统计，发各子单 OrderPaid。
 *       父单已关闭（超时关单与到账竞态）时不推进、不扣库存，发 PaidAfterClosed 由支付按该笔交易全额退款</li>
 *   <li>RefundSucceeded（PAID_AFTER_CLOSED）：按订单金额明细整单记退款账本，子单 refund_status = FULL（主状态保持 CLOSED）</li>
 * </ul>
 */
@Component
class OrderPaymentListener {

    private static final Logger log = LoggerFactory.getLogger(OrderPaymentListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final StockApi stock;
    private final FulfillmentApi fulfillment;
    private final UnpaidQuota unpaid;
    private final RefundDetailMapper refunds;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderPaymentListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            TradeSqlMapper sql,
            StockApi stock,
            FulfillmentApi fulfillment,
            UnpaidQuota unpaid,
            RefundDetailMapper refunds,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.sql = sql;
        this.stock = stock;
        this.fulfillment = fulfillment;
        this.unpaid = unpaid;
        this.refunds = refunds;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(PaySucceeded e) {
        if (!"NORMAL".equals(e.bizType()) || !guard.firstTime(e.eventId(), "trade.paySucceeded")) {
            return;
        }
        handlePaid(e);
    }

    void handlePaid(PaySucceeded e) {
        ParentOrderRow p = orders.parent(e.parentOrderNo());
        if (p == null) {
            log.error("PaySucceeded for unknown parent order: parent={}, payNo={}", e.parentOrderNo(), e.payNo());
            return;
        }
        Money expected = Money.usd(p.totalPayAmount);
        if (e.amount() == null || !e.amount().equals(expected)) {
            // 金额或币种不一致：不推进，转人工（告警）
            log.error(
                    "PaySucceeded amount mismatch, manual review required: parent={}, payNo={}",
                    p.parentOrderNo,
                    e.payNo());
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Instant paidAt = e.paidAt() == null ? clock.instant() : e.paidAt();
        LocalDateTime paidAtDb = LocalDateTime.ofInstant(paidAt, ZoneOffset.UTC);
        if (sql.markParentPaid(p.parentOrderNo, e.payNo(), brief(e), paidAtDb, now) == 0) {
            ParentOrderRow cur = orders.parent(p.parentOrderNo);
            if ("CLOSED".equals(cur.payStatus)) {
                events.publishEvent(new PaidAfterClosed(
                        UUID.randomUUID().toString(),
                        p.parentOrderNo,
                        clock.instant(),
                        p.userId,
                        e.payNo(),
                        e.txnNo(),
                        e.amount()));
            }
            return;
        }
        List<TradeOrderRow> subs = orders.ordersOf(p.parentOrderNo);
        Map<String, String> identity = TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {});
        Stats stats = stats(p, identity == null ? Map.of() : identity, paidAtDb, now);
        for (TradeOrderRow o : subs) {
            if (!OrderStatus.WAIT_PAY.name().equals(o.status)) {
                continue;
            }
            if (sql.markOrderPaid(o.orderNo, o.version, e.payNo(), paidAtDb, now) == 0) {
                throw new IllegalStateException("order changed concurrently: " + o.orderNo);
            }
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_PAY.name(),
                    OrderStatus.WAIT_SHIP.name(),
                    "PAY",
                    "SYSTEM",
                    null,
                    e.payNo(),
                    now);
            if ("PHYSICAL".equals(o.fulfillmentType)) {
                stock.deduct(new StockApi.DeductCommand(o.orderNo));
                // 钱货互锁“先收钱再发货”：建履约单与支付推进同一事务（变更 iteration-3 #10）；履约按 (orderNo, periodNo, type) 幂等
                fulfillment.fulfill(FulfillCommands.of(p, o, orders.itemsOf(o.orderNo), paidAt));
            }
        }
        unpaid.release(
                p.userId,
                identity == null ? null : identity.get("addressHash"),
                identity == null ? null : identity.get("deviceHash"));
        for (TradeOrderRow o : subs) {
            List<OrderItemRow> items = orders.itemsOf(o.orderNo);
            List<AmountDetailRow> details = orders.detailsOf(o.orderNo);
            events.publishEvent(new OrderPaid(
                    UUID.randomUUID().toString(),
                    o.orderNo,
                    clock.instant(),
                    p.parentOrderNo,
                    subs.size(),
                    p.userId,
                    o.sellerId,
                    o.fulfillmentType,
                    e.payNo(),
                    e.channelChargeId(),
                    Money.usd(o.payAmount),
                    paidAt,
                    OrderEvents.details(details),
                    OrderEvents.lines(items),
                    Money.usd(o.itemAmount),
                    Money.usd(o.discountAmount.add(o.shippingDiscountAmount)),
                    Money.usd(o.freightAmount),
                    Money.usd(o.taxAmount),
                    Money.usd(o.regulatoryFeeAmount),
                    Boolean.TRUE.equals(o.taxEstimated),
                    stats.firstPaid,
                    stats.firstPaidOfAccount,
                    stats.accountCount));
        }
    }

    /** 支付方式摘要（品牌与尾号，不是完整卡信息）。 */
    static String brief(PaySucceeded e) {
        if (e.cardLast4() == null || e.cardLast4().isBlank()) {
            return e.method();
        }
        String brand = e.cardBrand() == null || e.cardBrand().isBlank() ? "Card" : capitalize(e.cardBrand());
        return brand + " •••• " + e.cardLast4();
    }

    private static String capitalize(String s) {
        return s.substring(0, 1).toUpperCase(java.util.Locale.ROOT)
                + s.substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    private record Stats(boolean firstPaid, boolean firstPaidOfAccount, int accountCount) {}

    /** 买家已付订单统计（按主键固定顺序加锁），口径：账号、地址、支付方式身份、设备；续费父单不计入。 */
    private Stats stats(ParentOrderRow p, Map<String, String> identity, LocalDateTime paidAt, LocalDateTime now) {
        TreeMap<String, String> keys = new TreeMap<>();
        keys.put("ACCOUNT", String.valueOf(p.userId));
        if (identity.get("addressHash") != null) {
            keys.put("ADDRESS", identity.get("addressHash"));
        }
        if (identity.get("paymentIdentityHash") != null) {
            keys.put("CARD", identity.get("paymentIdentityHash"));
        }
        if (identity.get("deviceHash") != null) {
            keys.put("DEVICE", identity.get("deviceHash"));
        }
        boolean allFirst = true;
        int accountBefore = 0;
        for (Map.Entry<String, String> k : keys.entrySet()) {
            sql.ensureStats(k.getKey(), k.getValue(), p.parentOrderNo, paidAt, now);
            Integer before = sql.lockStats(k.getKey(), k.getValue());
            int b = before == null ? 0 : before;
            allFirst &= b == 0;
            if ("ACCOUNT".equals(k.getKey())) {
                accountBefore = b;
            }
            sql.incrementStats(k.getKey(), k.getValue(), paidAt, now);
        }
        return new Stats(allFirst, accountBefore == 0, accountBefore + 1);
    }

    @ApplicationModuleListener
    void on(RefundSucceeded e) {
        if (!"PAID_AFTER_CLOSED".equals(e.refundBizType()) || !guard.firstTime(e.eventId(), "trade.refundSucceeded")) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        String bizNo = e.txnNo() == null ? e.bizNo() : e.txnNo();
        for (TradeOrderRow o : orders.ordersOf(e.parentOrderNo())) {
            List<RefundDetailRow> rows = new ArrayList<>();
            for (AmountDetailRow d : orders.detailsOf(o.orderNo)) {
                RefundDetailRow r = new RefundDetailRow();
                r.id = ids.nextId();
                r.orderNo = o.orderNo;
                r.itemId = d.itemId == null ? 0L : d.itemId;
                r.bizType = "PAID_AFTER_CLOSED";
                r.bizNo = bizNo;
                r.refundNo = e.refundNo();
                r.component = d.type;
                r.sourceId = d.sourceId == null ? "" : d.sourceId;
                r.bearer = d.bearer;
                r.amount = d.amount;
                r.quantity = BigDecimal.ZERO;
                r.currency = d.currency;
                r.createdAt = now;
                rows.add(r);
            }
            // 同一明细组件可能有多条（如多张券），按唯一键合并
            Map<String, RefundDetailRow> merged = new java.util.LinkedHashMap<>();
            for (RefundDetailRow r : rows) {
                merged.merge(r.itemId + "|" + r.component + "|" + r.sourceId, r, (a, b) -> {
                    a.amount = a.amount.add(b.amount);
                    return a;
                });
            }
            merged.values().forEach(refunds::insert);
            sql.addRefunded(o.orderNo, o.payAmount, OrderRefundStatus.FULL.name(), now);
        }
    }
}
