package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.PaymentLabels;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.PaidAfterClosed;
import com.yuanyuan.events.trade.PayAmountMismatch;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.domain.BizCodes;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import io.micrometer.core.instrument.Metrics;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
 *       逐个子单条件更新 WAIT_PAY → WAIT_SHIP，同一本地事务内调库存 deduct（建履约单由 OrderFulfillmentStarter 在提交后完成，迭代 3 变更 #10、#113），回减待付款配额，更新买家已付统计，发各子单 OrderPaid。
 *       父单已关闭（超时关单与到账竞态）时不推进、不扣库存，发 PaidAfterClosed 由支付按该笔交易全额退款</li>
 *   <li>RefundSucceeded（PAID_AFTER_CLOSED）：按订单金额明细整单经 {@link RefundLedger} 记退款账本（幂等），子单 refund_status = FULL（主状态保持 CLOSED）</li>
 * </ul>
 */
@Component
class OrderPaymentListener {

    private static final Logger log = LoggerFactory.getLogger(OrderPaymentListener.class);
    private static final String PAID_AFTER_CLOSED = "PAID_AFTER_CLOSED";

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final StockApi stock;
    private final UnpaidQuota unpaid;
    private final RefundLedger ledger;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderPaymentListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            TradeSqlMapper sql,
            StockApi stock,
            UnpaidQuota unpaid,
            RefundLedger ledger,
            ApplicationEventPublisher events,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.sql = sql;
        this.stock = stock;
        this.unpaid = unpaid;
        this.ledger = ledger;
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

    /**
     * 处理支付成功：金额或币种与父单应付不一致时不推进、不退款，发 PayAmountMismatch 转人工。否则父单按条件更新记已付（与关单互斥）：
     * 更新 0 行且父单已关闭时发 PaidAfterClosed（由支付模块整笔退款），已付则忽略。推进成功后推进各子单、记支付统计、释放待付款配额，
     * 并发布已付事件。
     */
    void handlePaid(PaySucceeded e) {
        ParentOrderRow p = orders.parent(e.parentOrderNo());
        if (p == null) {
            log.error("PaySucceeded for unknown parent order: parent={}, payNo={}", e.parentOrderNo(), e.payNo());
            return;
        }
        Money expected = Money.of(p.totalPayAmount, SiteContext.currency());
        if (e.amount() == null || !e.amount().equals(expected)) {
            // 金额或币种不一致：不推进（不发货）、不自动退款，转人工（变更 iteration-5 #821）。
            // 日志与指标给告警用；事件让客服开 P1 系统工单进待办，人工核对后补差或退款。
            log.error(
                    "PaySucceeded amount mismatch, manual review required: parent={}, payNo={}",
                    p.parentOrderNo,
                    e.payNo());
            Metrics.counter("shop.trade.pay.amount_mismatch").increment();
            List<TradeOrderRow> mismatched = orders.ordersOf(p.parentOrderNo);
            events.publishEvent(new PayAmountMismatch(
                    UUID.randomUUID().toString(),
                    p.parentOrderNo,
                    clock.instant(),
                    p.userId,
                    mismatched.isEmpty() ? 0L : mismatched.getFirst().sellerId,
                    mismatched.isEmpty() ? null : mismatched.getFirst().orderNo,
                    e.payNo(),
                    expected,
                    e.amount(),
                    BizCodes.commonAncestor(
                            mismatched.stream().map(o -> o.bizCode).toList())));
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Instant paidAt = e.paidAt() == null ? clock.instant() : e.paidAt();
        LocalDateTime paidAtDb = LocalDateTime.ofInstant(paidAt, ZoneOffset.UTC);
        // 父单 UNPAID → PAID 与关单 UNPAID → CLOSED 互斥（条件更新，先到者生效）。0 行：已关单 → PaidAfterClosed 由支付整笔退款；
        // 已是 PAID（同一父单的另一笔支付先到）→ 不重复推进，重复扣款由支付模块的重复支付退款处理
        if (sql.markParentPaid(p.parentOrderNo, e.payNo(), brief(e), paidAtDb, now) == 0) {
            ParentOrderRow cur = orders.parent(p.parentOrderNo);
            if (PayStatus.CLOSED.is(cur.payStatus)) {
                events.publishEvent(new PaidAfterClosed(
                        UUID.randomUUID().toString(),
                        p.parentOrderNo,
                        clock.instant(),
                        p.userId,
                        e.payNo(),
                        e.txnNo(),
                        e.amount(),
                        // 父单级事件：父单身份取各子单身份的最近公共祖先（同 OrderCreated，platform-spi #11、A9 #71）
                        BizCodes.commonAncestor(orders.ordersOf(p.parentOrderNo).stream()
                                .map(o -> o.bizCode)
                                .toList())));
            }
            return;
        }
        List<TradeOrderRow> subs = orders.ordersOf(p.parentOrderNo);
        Map<String, String> identity = TradeJson.read(p.riskIdentity, new TypeReference<Map<String, String>>() {});
        Stats stats = stats(p, identity == null ? Map.of() : identity, paidAtDb, now);
        advanceOrders(subs, e.payNo(), paidAtDb, now);
        unpaid.release(
                p.userId,
                identity == null ? null : identity.get("addressHash"),
                identity == null ? null : identity.get("deviceHash"));
        // 重新读父单：运营可能在付款途中打了测试标，markParentPaid 已锁住这一行，此时读到的就是最终值
        publishPaid(orders.parent(p.parentOrderNo), subs, e, paidAt, stats);
    }

    /** 子单 WAIT_PAY → WAIT_SHIP（条件更新 + version，0 行抛异常整体回滚由事件重投）；实物子单同一事务内扣减库存（先收钱再发货）。 */
    private void advanceOrders(List<TradeOrderRow> subs, String payNo, LocalDateTime paidAtDb, LocalDateTime now) {
        for (TradeOrderRow o : subs) {
            if (!OrderStatus.WAIT_PAY.name().equals(o.status)) {
                continue;
            }
            if (sql.markOrderPaid(o.orderNo, o.version, payNo, paidAtDb, now) == 0) {
                throw new IllegalStateException("order changed concurrently: " + o.orderNo);
            }
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_PAY.name(),
                    OrderStatus.WAIT_SHIP.name(),
                    OrderTrigger.PAY.name(),
                    OperatorType.SYSTEM.name(),
                    null,
                    payNo,
                    now);
            if (o.fulfillmentType == FulfillmentType.PHYSICAL) {
                stock.deduct(new StockApi.DeductCommand(o.orderNo));
                // 建履约单不在本事务：由 OrderFulfillmentStarter 监听 OrderPaid 在提交后调用（失败重试，不回滚支付推进；变更 iteration-3 #10、#113）
            }
        }
    }

    /** 每张子单一条 OrderPaid（含金额明细与行，供结算记账、通知邮件、履约建单与营销核销）。 */
    private void publishPaid(ParentOrderRow p, List<TradeOrderRow> subs, PaySucceeded e, Instant paidAt, Stats stats) {
        boolean testOrder = ExtAudience.isTest(TradeJson.readStringMap(p.tags));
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
                    Money.of(o.payAmount, SiteContext.currency()),
                    paidAt,
                    OrderEvents.details(details),
                    OrderEvents.lines(items),
                    Money.of(o.itemAmount, SiteContext.currency()),
                    Money.of(o.discountAmount.add(o.shippingDiscountAmount), SiteContext.currency()),
                    Money.of(o.freightAmount, SiteContext.currency()),
                    Money.of(o.taxAmount, SiteContext.currency()),
                    Money.of(o.regulatoryFeeAmount, SiteContext.currency()),
                    Boolean.TRUE.equals(o.taxEstimated),
                    stats.firstPaid,
                    stats.firstPaidOfAccount,
                    stats.accountCount,
                    testOrder,
                    o.cooperationMode,
                    o.bizCode));
        }
    }

    /** 支付方式摘要（品牌与尾号，不是完整卡信息）。显示名统一用 {@link PaymentLabels}（UAT E8，变更 iteration-5 #752）。 */
    static String brief(PaySucceeded e) {
        if (PaymentLabels.isPayPal(e.method(), e.cardBrand())) {
            return "PayPal"; // 迭代 5 切片 5E：PayPal 不展示账户信息（邮箱属于个人信息）
        }
        if (e.cardLast4() == null || e.cardLast4().isBlank()) {
            return PaymentLabels.method(e.method());
        }
        return PaymentLabels.brand(e.cardBrand()) + " •••• " + e.cardLast4();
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
        if (!PAID_AFTER_CLOSED.equals(e.refundBizType()) || !guard.firstTime(e.eventId(), "trade.refundSucceeded")) {
            return;
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        String bizNo = e.txnNo() == null ? e.bizNo() : e.txnNo();
        // 关单后到账的退款 = 该父单的整笔应付：按订单金额明细整单记账。经退款账本写入——按 (bizNo, 子单) 幂等（同一退款再投递直接跳过，
        // 不再撞唯一键让监听永远失败）、组件累计 ≤ 原值校验、子单行锁串行化，refunded_amount 与 refund_status（FULL）以账本合计为准
        for (TradeOrderRow o : orders.ordersOf(e.parentOrderNo())) {
            List<RefundLedger.Entry> entries = orders.detailsOf(o.orderNo).stream()
                    .map(d -> new RefundLedger.Entry(
                            d.itemId == null ? 0L : d.itemId, d.type, d.sourceId, d.bearer, d.amount, BigDecimal.ZERO))
                    .toList();
            ledger.record(o.orderNo, PAID_AFTER_CLOSED, bizNo, e.refundNo(), entries, now);
        }
    }
}
