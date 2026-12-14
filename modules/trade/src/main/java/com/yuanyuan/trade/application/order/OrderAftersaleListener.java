package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderRefundRecorded;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.api.AftersaleSummary;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.OrderTrigger;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 售后联动（交易“售后联动”；专题“价格与金额一致性”§5.6）：
 * <ul>
 *   <li>AftersaleStatusChanged：只更新订单行 aftersale_status（进行中 IN_PROGRESS；终态按已退金额回到 NONE / PARTIAL_REFUNDED / ALL_REFUNDED）与子单汇总；
 *       暂停自动完成以售后同步 pauseAutoComplete 为准，不依赖本事件
 *   <li>AftersaleRefunded：按行与运费拆分写退款账本（校验组件累计不超原值）、累加行已退金额与件数、子单 refunded_amount / refund_status 与账本一致；
 *       子单退完且未出库（交付前）→ CLOSED（ALL_REFUNDED）并发 OrderClosed（wasPaid = true）；交付后只置 refund_status = FULL。
 *       同时解除 PACKAGE_LOST / RETURN_TO_SENDER 暂停（对应售后退款完成）
 *   <li>AftersaleReshipped：补发完成同样解除 PACKAGE_LOST / RETURN_TO_SENDER 暂停
 * </ul>
 * 税务冲回（TaxProvider.reverse）在独立监听器 {@link OrderTaxReverseListener}，失败重试不拖累账本写入。
 */
@Component
class OrderAftersaleListener {

    static final Set<String> TERMINAL = Set.of("REFUNDED", "RESHIPPED", "CLOSED", "REJECTED");

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderProgressMapper progress;
    private final RefundLedger ledger;
    private final OrderCompletionService completion;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final FulfillmentApi fulfillment;

    OrderAftersaleListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderProgressMapper progress,
            RefundLedger ledger,
            OrderCompletionService completion,
            ApplicationEventPublisher events,
            Clock clock,
            FulfillmentApi fulfillment) {
        this.guard = guard;
        this.orders = orders;
        this.progress = progress;
        this.ledger = ledger;
        this.completion = completion;
        this.events = events;
        this.clock = clock;
        this.fulfillment = fulfillment;
    }

    @ApplicationModuleListener
    void on(AftersaleStatusChanged e) {
        if (!guard.firstTime(e.eventId(), "trade.aftersaleStatusChanged")) {
            return;
        }
        // 锁序约定：先锁子单行再写订单行（与 AftersaleRefunded → RefundLedger.record 一致），否则两个监听并发时互相死锁
        if (progress.lockOrder(e.orderNo()) == null) {
            return;
        }
        LocalDateTime now = now();
        if (e.itemIds() != null && !e.itemIds().isEmpty()) {
            if (TERMINAL.contains(e.to())) {
                // 售后终态：行汇总回到按已退金额 / 件数的结果（一次读取全部行，不逐行回查）
                for (OrderItemRow i : orders.itemsOf(e.orderNo())) {
                    if (e.itemIds().contains(i.itemId)) {
                        progress.setItemAftersale(
                                e.orderNo(), List.of(i.itemId), byAmounts(i).name(), now);
                    }
                }
            } else {
                List<Long> active = withoutReleased(e);
                if (!active.isEmpty()) {
                    progress.setItemAftersale(e.orderNo(), active, AftersaleSummary.IN_PROGRESS.name(), now);
                }
            }
        }
        // 拦截失败从售后单移除的行：按已退金额恢复汇总（不再“售后中”，签收后可退货，cn-#69）
        restoreReleasedItems(e, now);
        syncOrderSummary(e.orderNo(), now);
        clearFailedCancel(e, now);
    }

    /**
     * 同一事务里先后发出的两个状态事件（建单 INTERCEPTING 带全部行、拦截后带移除的行）并行投递，先后不定：
     * 移除的行记一条订单日志 {@value #RELEASED_EVENT}（备注为售后单号与行号），晚到的进行中事件据此跳过已移除的行（cn-#69）。
     */
    private List<Long> withoutReleased(AftersaleStatusChanged e) {
        String prefix = e.aftersaleNo() + ":";
        Set<Long> released = new HashSet<>();
        for (var l : orders.logsOf(e.orderNo())) {
            if (RELEASED_EVENT.equals(l.event) && l.remark != null && l.remark.startsWith(prefix)) {
                for (String id : l.remark.substring(prefix.length()).split(",")) {
                    if (!id.isBlank()) {
                        released.add(Long.valueOf(id.trim()));
                    }
                }
            }
        }
        return e.itemIds().stream().filter(id -> !released.contains(id)).toList();
    }

    static final String RELEASED_EVENT = "AFTERSALE_ITEMS_RELEASED";

    private void restoreReleasedItems(AftersaleStatusChanged e, LocalDateTime now) {
        if (e.releasedItemIds().isEmpty()) {
            return;
        }
        TradeOrderRow o = orders.requireOrder(e.orderNo());
        orders.log(
                o.orderNo,
                o.status,
                o.status,
                RELEASED_EVENT,
                OperatorType.SYSTEM.name(),
                null,
                e.aftersaleNo() + ":"
                        + e.releasedItemIds().stream().map(String::valueOf).collect(Collectors.joining(",")),
                now);
        for (OrderItemRow i : orders.itemsOf(e.orderNo())) {
            if (e.releasedItemIds().contains(i.itemId)
                    && (e.itemIds() == null || !e.itemIds().contains(i.itemId))) {
                progress.setItemAftersale(
                        e.orderNo(), List.of(i.itemId), byAmounts(i).name(), now);
            }
        }
    }

    /**
     * 付款后取消的售后单（未发货仅退款）没有退款就关闭（拦截失败）：取消请求结束，清掉请求号并记日志，订单照常履约，
     * 买家可再次取消（仍未出库时）或签收后申请退货（设计 07 售后“全部行拦截失败”；cn-#69）。还有其他售后进行中时不动。
     */
    private void clearFailedCancel(AftersaleStatusChanged e, LocalDateTime now) {
        if (!"CLOSED".equals(e.to()) || !"REFUND_ONLY_UNSHIPPED".equals(e.type())) {
            return;
        }
        TradeOrderRow o = orders.requireOrder(e.orderNo());
        if (o.cancelRequestNo == null || AftersaleSummary.IN_PROGRESS.name().equals(o.aftersaleStatus)) {
            return;
        }
        if (progress.clearCancelRequest(o.orderNo, o.cancelRequestNo, now) == 1) {
            orders.log(
                    o.orderNo,
                    o.status,
                    o.status,
                    OrderTrigger.CANCEL_AFTER_PAY.name(),
                    OperatorType.SYSTEM.name(),
                    null,
                    "CANCEL_FAILED: " + e.aftersaleNo(),
                    now);
        }
    }

    /**
     * 售后退款到账（按事件 id 去重）：锁子单，把各行的退款拆分（件数记在 ITEM_PRICE 行）与运费拆分写入退款账本（重复退款单直接返回），
     * 再累加行已退金额与件数（超过实付或件数即失败回滚）、刷新行与子单的售后汇总。虚拟子单按权益状态结算；全部退完的子单关单并发
     * OrderClosed（实付 0 的按件判断）。最后恢复因丢件、退回发件人暂停的自动完成，并发 OrderRefundRecorded。
     */
    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), "trade.aftersaleRefunded")) {
            return;
        }
        // 先锁子单行（锁序约定见 OrderProgressMapper.lockOrder；RefundLedger.record 内的再次加锁是同一事务的重入）
        if (progress.lockOrder(e.orderNo()) == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        TradeOrderRow o = orders.requireOrder(e.orderNo());
        LocalDateTime now = now();
        List<RefundLedger.Entry> entries = ledgerEntries(e);
        if (!ledger.record(o.orderNo, "AFTERSALE", e.aftersaleNo(), e.refundNo(), entries, now)) {
            return;
        }
        addItemRefunds(e, now);
        refreshRefundedItems(e, o.orderNo, now);
        syncOrderSummary(o.orderNo, now);
        if (o.fulfillmentType != null && o.fulfillmentType != FulfillmentType.PHYSICAL) {
            // 虚拟子单（迭代 5 切片 5A）：交付后、买家获得价值前（券未核销、凭证未查看）全额退款 → CLOSED；否则权益到终态即完成
            settleVirtual(o, e.aftersaleNo(), now);
        }
        closeIfAllRefunded(o, e.aftersaleNo(), now);
        releaseLossHolds(o.orderNo);
        // 行已退与账本已在本事务更新：订阅方（如电子发票红冲）读子单时一定看到本次退款（cn-#53）
        events.publishEvent(new OrderRefundRecorded(
                UUID.randomUUID().toString(),
                o.orderNo,
                clock.instant(),
                o.parentOrderNo,
                o.sellerId,
                e.aftersaleNo(),
                e.refundNo(),
                o.bizCode));
    }

    /** 把各行的退款拆分（件数记在 ITEM_PRICE 行）与运费拆分转成退款账本条目。 */
    private static List<RefundLedger.Entry> ledgerEntries(AftersaleRefunded e) {
        List<RefundLedger.Entry> entries = new ArrayList<>();
        for (RefundedItem item : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            BigDecimal qty =
                    item.quantity() == null ? BigDecimal.ZERO : item.quantity().value();
            boolean qtyPlaced = false;
            for (RefundSplitBrief s : item.splits() == null ? List.<RefundSplitBrief>of() : item.splits()) {
                boolean itemPrice = "ITEM_PRICE".equals(s.component());
                entries.add(new RefundLedger.Entry(
                        item.itemId(),
                        s.component(),
                        s.sourceId(),
                        s.bearer(),
                        s.amount().amount(),
                        itemPrice && !qtyPlaced ? qty : BigDecimal.ZERO));
                qtyPlaced |= itemPrice;
            }
            if (!qtyPlaced && qty.signum() > 0) {
                // 没有 ITEM_PRICE 拆分（如赠品行金额为 0）：件数仍记在 ITEM_PRICE 行
                entries.add(new RefundLedger.Entry(item.itemId(), "ITEM_PRICE", "", null, BigDecimal.ZERO, qty));
            }
        }
        for (RefundSplitBrief s : e.freightSplits() == null ? List.<RefundSplitBrief>of() : e.freightSplits()) {
            entries.add(new RefundLedger.Entry(
                    0, s.component(), s.sourceId(), s.bearer(), s.amount().amount(), null));
        }
        return entries;
    }

    /** 累加各行已退金额与件数，超过实付或件数即失败（整个事务回滚）。 */
    private void addItemRefunds(AftersaleRefunded e, LocalDateTime now) {
        for (RefundedItem item : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            BigDecimal amount =
                    item.amount() == null ? BigDecimal.ZERO : item.amount().amount();
            BigDecimal qty =
                    item.quantity() == null ? BigDecimal.ZERO : item.quantity().value();
            if (progress.addItemRefunded(item.itemId(), amount, qty, now) == 0) {
                throw new IllegalStateException("item refund exceeds pay amount or quantity: item=" + item.itemId());
            }
        }
    }

    /** 按最新的已退金额 / 件数刷新本次退款的行与非进行中的行的售后汇总。 */
    private void refreshRefundedItems(AftersaleRefunded e, String orderNo, LocalDateTime now) {
        // 行已退刚更新：这里一次读取最新行，按已退金额 / 件数刷新汇总（本次退款的行与非进行中的行）
        Set<Long> refundedIds = e.items() == null
                ? Set.of()
                : e.items().stream().map(RefundedItem::itemId).collect(Collectors.toSet());
        for (OrderItemRow i : orders.itemsOf(orderNo)) {
            if (!AftersaleSummary.IN_PROGRESS.name().equals(i.aftersaleStatus) || refundedIds.contains(i.itemId)) {
                progress.setItemAftersale(
                        orderNo, List.of(i.itemId), byAmounts(i).name(), now);
            }
        }
    }

    /** 子单全部退完时关单（ALL_REFUNDED），记日志并发 OrderClosed（wasPaid = true）。 */
    private void closeIfAllRefunded(TradeOrderRow o, String aftersaleNo, LocalDateTime now) {
        // 实付 0 的子单“已退 ≥ 实付”恒成立：按件判断，还有没退完的行就不关单（变更 iteration-5 #845）
        if (!zeroPayStillOpen(o.payAmount, orders.itemsOf(o.orderNo))
                && progress.closeAllRefunded(o.orderNo, now) == 1) {
            orders.log(
                    o.orderNo,
                    OrderStatus.WAIT_SHIP.name(),
                    OrderStatus.CLOSED.name(),
                    OrderTrigger.ALL_REFUNDED.name(),
                    OperatorType.SYSTEM.name(),
                    null,
                    aftersaleNo,
                    now);
            events.publishEvent(new OrderClosed(
                    UUID.randomUUID().toString(),
                    o.orderNo,
                    clock.instant(),
                    o.parentOrderNo,
                    o.userId,
                    o.sellerId,
                    "ALL_REFUNDED",
                    true,
                    OrderEvents.lines(orders.itemsOf(o.orderNo)),
                    o.bizCode));
        }
    }

    /**
     * 实付 0 的子单（整单优惠抵满、零元单、只有赠品的拆单）是否还不能按“全额退款”关单。
     *
     * <p>关单条件 {@code refunded_amount >= pay_amount} 对实付 0 恒成立，0 元退款也会发 AftersaleRefunded，
     * 原来退其中一行就把整个子单关掉、其余行不再发货。实付 0 时改按件数：非赠品行全部按件退完才算全额退款；
     * 只有赠品的子单看赠品行。实付大于 0 的子单不受影响（返回 false，仍由 SQL 按金额判断）。
     */
    static boolean zeroPayStillOpen(BigDecimal payAmount, List<OrderItemRow> items) {
        if (payAmount != null && payAmount.signum() > 0) {
            return false;
        }
        boolean hasNonGift = items.stream().anyMatch(i -> !"GIFT".equals(i.itemType));
        for (OrderItemRow i : items) {
            if (hasNonGift && "GIFT".equals(i.itemType)) {
                continue;
            }
            BigDecimal qty = i.quantity == null ? BigDecimal.ZERO : i.quantity;
            BigDecimal refunded = i.refundedQuantity == null ? BigDecimal.ZERO : i.refundedQuantity;
            if (refunded.compareTo(qty) < 0) {
                return true;
            }
        }
        return false;
    }

    private void settleVirtual(TradeOrderRow o, String aftersaleNo, LocalDateTime now) {
        TradeOrderRow cur = orders.requireOrder(o.orderNo);
        if (!OrderStatus.SHIPPED.name().equals(cur.status)) {
            return;
        }
        FulfillmentApi.VirtualOrderState st = fulfillment.virtualState(o.orderNo);
        if (st != null && !st.valueDelivered() && progress.closeVirtualAllRefunded(o.orderNo, now) == 1) {
            orders.log(
                    o.orderNo,
                    OrderStatus.SHIPPED.name(),
                    OrderStatus.CLOSED.name(),
                    OrderTrigger.ALL_REFUNDED.name(),
                    OperatorType.SYSTEM.name(),
                    null,
                    aftersaleNo,
                    now);
            events.publishEvent(new OrderClosed(
                    UUID.randomUUID().toString(),
                    o.orderNo,
                    clock.instant(),
                    o.parentOrderNo,
                    o.userId,
                    o.sellerId,
                    "ALL_REFUNDED",
                    true,
                    OrderEvents.lines(orders.itemsOf(o.orderNo)),
                    o.bizCode));
            return;
        }
        completion.completeVirtualIfSettled(o.orderNo);
    }

    @ApplicationModuleListener
    void on(AftersaleReshipped e) {
        if (guard.firstTime(e.eventId(), "trade.aftersaleReshipped")) {
            releaseLossHolds(e.orderNo());
        }
    }

    private void releaseLossHolds(String orderNo) {
        completion.resume(orderNo, AutoCompleteHoldReason.PACKAGE_LOST, null, "SYSTEM");
        completion.resume(orderNo, AutoCompleteHoldReason.RETURN_TO_SENDER, null, "SYSTEM");
    }

    /** 按已退金额与件数得出行的售后汇总；调用方传入本事务内刚读取的行（已含本次累加），不再逐行回查。 */
    private static AftersaleSummary byAmounts(OrderItemRow i) {
        return summary(i.refundedAmount, i.payAmount, i.refundedQuantity, i.quantity);
    }

    static AftersaleSummary summary(BigDecimal refunded, BigDecimal pay, BigDecimal refundedQty, BigDecimal qty) {
        boolean anyAmount = refunded != null && refunded.signum() > 0;
        boolean anyQty = refundedQty != null && refundedQty.signum() > 0;
        if (!anyAmount && !anyQty) {
            return AftersaleSummary.NONE;
        }
        boolean fullAmount = anyAmount && pay != null && refunded.compareTo(pay) >= 0;
        boolean fullQty = anyQty && qty != null && refundedQty.compareTo(qty) >= 0;
        return fullAmount || fullQty ? AftersaleSummary.ALL_REFUNDED : AftersaleSummary.PARTIAL_REFUNDED;
    }

    /** 子单汇总：任一行进行中 → IN_PROGRESS；GOODS 行全部退完 → ALL_REFUNDED；有退款 → PARTIAL_REFUNDED；否则 NONE。 */
    private void syncOrderSummary(String orderNo, LocalDateTime now) {
        List<OrderItemRow> items = orders.itemsOf(orderNo);
        progress.setOrderAftersale(orderNo, orderSummary(items).name(), now);
    }

    static AftersaleSummary orderSummary(List<OrderItemRow> items) {
        boolean inProgress =
                items.stream().anyMatch(i -> AftersaleSummary.IN_PROGRESS.name().equals(i.aftersaleStatus));
        if (inProgress) {
            return AftersaleSummary.IN_PROGRESS;
        }
        List<OrderItemRow> goods =
                items.stream().filter(i -> "GOODS".equals(i.itemType)).toList();
        if (!goods.isEmpty()
                && goods.stream()
                        .allMatch(i -> AftersaleSummary.ALL_REFUNDED.name().equals(i.aftersaleStatus))) {
            return AftersaleSummary.ALL_REFUNDED;
        }
        boolean any = items.stream()
                .anyMatch(i -> AftersaleSummary.ALL_REFUNDED.name().equals(i.aftersaleStatus)
                        || AftersaleSummary.PARTIAL_REFUNDED.name().equals(i.aftersaleStatus));
        return any ? AftersaleSummary.PARTIAL_REFUNDED : AftersaleSummary.NONE;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
