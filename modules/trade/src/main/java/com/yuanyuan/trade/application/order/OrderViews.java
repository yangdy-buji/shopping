package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.AftersaleSummary;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OrderActionCalculator;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.api.SellerOrderRowView;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.domain.BuiltinFlow;
import com.yuanyuan.trade.domain.DefaultOrderActionPolicy;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/** 订单视图组装（买家、卖家与运营共用）；可执行操作由 {@link OrderActionCalculator}（OrderActionPolicy）计算，接口层原样透传。 */
@Component
public class OrderViews {

    /** 英文副标题里的日期：与站内邮件同一写法（变更 iteration-5 #1020）。 */
    private static final DateTimeFormatter EN_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);

    private static final DateTimeFormatter EN_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US);

    private final OrderLines orders;
    private final OrderActionCalculator actions;
    private final Clock clock;
    private final SysConfig config;
    private final com.yuanyuan.trade.infrastructure.OrderDisputeMapper disputes;
    private final ServiceAppointmentApi appointments;
    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final com.yuanyuan.trade.infrastructure.OrderProgressMapper progress;
    private final PickupApi pickups;

    OrderViews(
            OrderLines orders,
            OrderActionCalculator actions,
            Clock clock,
            SysConfig config,
            com.yuanyuan.trade.infrastructure.OrderDisputeMapper disputes,
            ServiceAppointmentApi appointments,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            com.yuanyuan.trade.infrastructure.OrderProgressMapper progress,
            PickupApi pickups) {
        this.pickups = pickups;
        this.extDefinitions = extDefinitions;
        this.progress = progress;
        this.appointments = appointments;
        this.disputes = disputes;
        this.orders = orders;
        this.actions = actions;
        this.clock = clock;
        this.config = config;
    }

    /**
     * 订单事实的读取（变更 iteration-5 #847）：同一父单的子单、拒付中的子单、服务工单。按需查询并在本对象内记住，
     * 一次组装里同一事实只查一次；列表页用 {@link #prefetch} 一次批量查好兄弟子单与拒付，每张卡不再逐个查库。
     */
    public final class Facts {
        private final Map<String, List<TradeOrderRow>> siblings = new java.util.HashMap<>();
        private final Map<String, Boolean> disputed = new java.util.HashMap<>();
        private final Map<String, List<ServiceAppointmentApi.WorkOrderView>> workOrders = new java.util.HashMap<>();
        private final Map<String, java.util.Optional<PickupApi.OrderPickup>> pickupFacts = new java.util.HashMap<>();

        /** 自提单在履约的情况；不是自提、还没付款或自提单还没建好为 null。 */
        PickupApi.OrderPickup pickupOf(TradeOrderRow o) {
            if (!pickup(o) || o.paidAt == null) {
                return null;
            }
            return pickupFacts
                    .computeIfAbsent(
                            o.orderNo,
                            no -> java.util.Optional.ofNullable(
                                    pickups.orders(List.of(no)).get(no)))
                    .orElse(null);
        }

        List<TradeOrderRow> siblings(String parentOrderNo) {
            return siblings.computeIfAbsent(parentOrderNo, orders::ordersOf);
        }

        boolean disputed(String orderNo) {
            return disputed.computeIfAbsent(orderNo, no -> disputes.countOpen(no) > 0);
        }

        List<ServiceAppointmentApi.WorkOrderView> workOrders(String orderNo) {
            return workOrders.computeIfAbsent(orderNo, appointments::listByOrder);
        }
    }

    /** 单张订单用：按需查询。 */
    public Facts facts() {
        return new Facts();
    }

    /** 列表用：一次查好这些子单所在父单的全部子单与拒付中的子单（各一条 SQL）。 */
    public Facts prefetch(List<TradeOrderRow> rows) {
        Facts f = new Facts();
        if (rows.isEmpty()) {
            return f;
        }
        List<String> parents =
                rows.stream().map(o -> o.parentOrderNo).distinct().toList();
        Map<String, List<TradeOrderRow>> byParent = orders.ordersOfParents(parents);
        parents.forEach(no -> f.siblings.put(no, byParent.getOrDefault(no, List.of())));
        List<String> nos = rows.stream().map(o -> o.orderNo).toList();
        java.util.Set<String> open = new java.util.HashSet<>(disputes.openAmong(nos));
        nos.forEach(no -> f.disputed.put(no, open.contains(no)));
        List<String> pickupNos = rows.stream()
                .filter(o -> pickup(o) && o.paidAt != null)
                .map(o -> o.orderNo)
                .toList();
        if (!pickupNos.isEmpty()) {
            Map<String, PickupApi.OrderPickup> found = pickups.orders(pickupNos);
            pickupNos.forEach(no -> f.pickupFacts.put(no, java.util.Optional.ofNullable(found.get(no))));
        }
        return f;
    }

    public List<ActionView> actions(TradeOrderRow o, ParentOrderRow p, Viewer viewer) {
        return actions(o, p, viewer, facts());
    }

    public List<ActionView> actions(TradeOrderRow o, ParentOrderRow p, Viewer viewer, Facts f) {
        List<ActionView> out = new ArrayList<>(actions.compute(context(o, p, false, f), viewer, clock.instant()));
        // 改地址是父单维度：按“父单下任一实物子单已出库”重新判定
        for (int i = 0; i < out.size(); i++) {
            if (OrderActionCodes.MODIFY_ADDRESS.equals(out.get(i).code())) {
                out.set(
                        i,
                        actions.compute(context(o, p, true, f), viewer, clock.instant()).stream()
                                .filter(a -> OrderActionCodes.MODIFY_ADDRESS.equals(a.code()))
                                .findFirst()
                                .orElse(out.get(i)));
            } else if (OrderActionCodes.CANCEL_AFTER_PAY.equals(out.get(i).code())
                    && out.get(i).enabled()
                    && o.paidAt != null) {
                // 付款后取消：截止 = 冷静期末（之前为一键取消、之后为申请取消，原因由 OrderCancelService 按同一冷静期判定）
                ActionView a = out.get(i);
                Instant until = instant(o.paidAt).plus(OrderCancelService.coolingPeriod(config));
                PickupApi.OrderPickup po = f.pickupOf(o);
                if (po != null && po.cancelUntil() != null && po.cancelUntil().isBefore(until)) {
                    until = po.cancelUntil(); // 自提截单早于冷静期末
                }
                out.set(i, new ActionView(a.code(), true, a.reason(), until));
            }
        }
        return out;
    }

    /**
     * 订单事实（OrderActionPolicy 的输入，展示与执行共用）。
     *
     * @param parentScope true = 改地址口径（父单下任一实物子单已出库即视为已出库）
     */
    public OrderActionPolicy.OrderActionContext context(TradeOrderRow o, ParentOrderRow p, boolean parentScope) {
        return context(o, p, parentScope, facts());
    }

    OrderActionPolicy.OrderActionContext context(TradeOrderRow o, ParentOrderRow p, boolean parentScope, Facts f) {
        boolean outbound = o.outboundAt != null;
        if (parentScope && !outbound) {
            outbound = f.siblings(o.parentOrderNo).stream()
                    .anyMatch(s -> s.fulfillmentType == FulfillmentType.PHYSICAL && s.outboundAt != null);
        }
        // 取消请求只在待发货时算进行中：取消退款完成后子单已关闭，请求号仍保留在行上，不能因此挡住删除订单
        boolean openAftersale = cancelRequested(o) || "IN_PROGRESS".equals(o.aftersaleStatus);
        if (parentScope && !openAftersale) {
            openAftersale = f.siblings(o.parentOrderNo).stream()
                    .anyMatch(s -> s.cancelRequestNo != null || "IN_PROGRESS".equals(s.aftersaleStatus));
        }
        return DefaultOrderActionPolicy.context(
                new DefaultOrderActionPolicy.OrderFacts(
                        o.fulfillmentType,
                        OrderStatus.valueOf(o.status),
                        instant(p.payDeadline),
                        p.addressChangeCount == null ? 0 : p.addressChangeCount,
                        o.addressVersion == null ? 1 : o.addressVersion,
                        outbound,
                        instant(o.autoCompleteAt),
                        Boolean.TRUE.equals(o.autoCompleteHeld),
                        openAftersale,
                        f.disputed(o.orderNo),
                        o.paidAt != null),
                serviceHints(o, f),
                pickup(o),
                pickupLock(o, f),
                "INSTANT".equals(o.shipMode));
    }

    private static String pickupLock(TradeOrderRow o, Facts f) {
        PickupApi.OrderPickup po = OrderStatus.WAIT_SHIP.name().equals(o.status) ? f.pickupOf(o) : null;
        return po == null ? null : po.cancelLock();
    }

    /** 已按逾期未取结案：货没有交给买家（cn-#149）。 */
    static boolean uncollected(TradeOrderRow o, Facts f) {
        PickupApi.OrderPickup po = o.shippedAt == null ? null : f.pickupOf(o);
        return po != null && po.uncollected();
    }

    /** 服务行的工单状态与可否预约 / 改约（履约判定，这里只转述）。返工单优先：同一服务行取最新一张。 */
    private List<OrderActionPolicy.ServiceActionHint> serviceHints(TradeOrderRow o, Facts f) {
        if (!"PHYSICAL_WITH_INSTALL".equals(o.orderFlowType) || o.paidAt == null) {
            return List.of();
        }
        Map<Long, ServiceAppointmentApi.WorkOrderView> byItem = new java.util.LinkedHashMap<>();
        f.workOrders(o.orderNo).forEach(w -> byItem.put(w.itemId(), w));
        return byItem.values().stream()
                .map(w -> new OrderActionPolicy.ServiceActionHint(
                        w.itemId(), w.status(), w.bookable(), w.reschedulable()))
                .toList();
    }

    /** 子单拒付中（拒付台账有 OPEN 记录；迭代 4，变更 iteration-4 #46）。 */
    public boolean disputeHold(String orderNo) {
        return disputes.countOpen(orderNo) > 0;
    }

    public OrderDetailView detail(TradeOrderRow o, ParentOrderRow p, Viewer viewer) {
        OrderStatus status = OrderStatus.valueOf(o.status);
        List<OrderItemRow> items = orders.itemsOf(o.orderNo);
        Facts f = facts();
        List<OrderDetailView.TimelineEntry> timeline = new ArrayList<>();
        timeline.add(new OrderDetailView.TimelineEntry("Ordered", instant(o.createdAt)));
        // 零元单没有付款，买家时间线不显示 “Paid”（主流做法：只显示下单时间；后台照常显示；变更 iteration-5 #783）
        if (o.paidAt != null && !(viewer == Viewer.BUYER && zeroPay(p))) {
            timeline.add(new OrderDetailView.TimelineEntry("Paid", instant(o.paidAt)));
        }
        if (o.shippedAt != null && pickup(o)) {
            timeline.add(new OrderDetailView.TimelineEntry(
                    uncollected(o, f) ? "Not picked up" : "Picked up", instant(o.shippedAt)));
        } else if (o.shippedAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Shipped", instant(o.shippedAt)));
        }
        if (o.deliveredAt != null && !pickup(o)) {
            timeline.add(new OrderDetailView.TimelineEntry("Delivered", instant(o.deliveredAt)));
        }
        if (o.completedAt != null && viewer != Viewer.BUYER) {
            timeline.add(new OrderDetailView.TimelineEntry("Completed", instant(o.completedAt)));
        }
        if (o.cancelRequestedAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Cancellation requested", instant(o.cancelRequestedAt)));
        }
        if (o.closedAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Canceled", instant(o.closedAt)));
        }
        String statusText = viewer == Viewer.BUYER ? buyerStatusText(o, f) : BuiltinFlow.opsStatusText(status);
        Map<String, String> ext = TradeJson.readStringMap(o.extAttrs);
        return new OrderDetailView(
                o.orderNo,
                o.parentOrderNo,
                o.sellerId,
                status,
                statusText,
                subText(o, p),
                timeline,
                TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class),
                lines(items, f),
                breakdown(o),
                List.of(),
                p.paymentBrief,
                instant(p.payDeadline),
                instant(o.createdAt),
                instant(o.paidAt),
                o.closeReason == null ? null : CloseReason.valueOf(o.closeReason),
                actions(o, p, viewer, f),
                ext,
                Money.of(
                        o.refundedAmount == null ? java.math.BigDecimal.ZERO : o.refundedAmount,
                        SiteContext.currency()),
                cancelRequested(o),
                returningToSender(o),
                o.bizCode,
                f.siblings(o.parentOrderNo).size(),
                parentPayAmount(p),
                pickup(o) ? o.pickupStoreId : null,
                "INSTANT".equals(o.shipMode));
    }

    /** 门店自提的子单（cn-#144）。 */
    static boolean pickup(TradeOrderRow o) {
        return "PICKUP".equals(o.shipMode);
    }

    /** 付款后取消已发起、子单仍待发货（取消处理中）；与 {@link #subText} 的 “Cancellation requested” 同一判定。 */
    static boolean cancelRequested(TradeOrderRow o) {
        return o.cancelRequestNo != null && OrderStatus.WAIT_SHIP.name().equals(o.status);
    }

    /**
     * 承运商正在把包裹退回发件人（变更 iteration-5 #746）：已发货未签收且自动完成暂停原因 RETURN_TO_SENDER 未解除
     * （PackageReturnedToSender 写入，售后退款或重发完成后解除）。
     */
    boolean returningToSender(TradeOrderRow o) {
        if (!OrderStatus.SHIPPED.name().equals(o.status)
                || o.deliveredAt != null
                || !Boolean.TRUE.equals(o.autoCompleteHeld)) {
            return false;
        }
        return progress.countHoldsByReason(
                        o.orderNo, com.yuanyuan.trade.api.AutoCompleteHoldReason.RETURN_TO_SENDER.name())
                > 0;
    }

    /** 买家文案：已发货且全部签收显示 Delivered（买家端全局规范）。 */
    static String buyerStatusText(TradeOrderRow o, Facts f) {
        OrderStatus status = OrderStatus.valueOf(o.status);
        if (pickup(o)) {
            if ((status == OrderStatus.SHIPPED || status == OrderStatus.COMPLETED) && uncollected(o, f)) {
                return BuiltinFlow.pickupUncollectedText();
            }
            return BuiltinFlow.pickupStatusText(status);
        }
        if (status == OrderStatus.SHIPPED && o.deliveredAt != null) {
            return BuiltinFlow.buyerDeliveredText();
        }
        return BuiltinFlow.buyerStatusText(status, o.fulfillmentType);
    }

    /**
     * 零元单（父单应付为 0，没有经过支付渠道收款；变更 iteration-5 #781、#783）。按父单判定：付了钱的父单里赠品单独成组的 0 元子单（#287）不算。
     */
    static boolean zeroPay(ParentOrderRow p) {
        return p != null && p.totalPayAmount != null && p.totalPayAmount.signum() == 0;
    }

    /** 父单应付合计：付款与未付款取消都按父单生效。 */
    static Money parentPayAmount(ParentOrderRow p) {
        return p == null || p.totalPayAmount == null ? null : Money.of(p.totalPayAmount, SiteContext.currency());
    }

    static String subText(TradeOrderRow o, ParentOrderRow p) {
        return subText(o, p, SiteContext.chinaSite());
    }

    /** @param zh 中国站：买家副标题出中文（cn-#71，与 BuiltinFlow.buyerStatusText 同一做法） */
    static String subText(TradeOrderRow o, ParentOrderRow p, boolean zh) {
        if (OrderStatus.WAIT_PAY.name().equals(o.status)) {
            return zh ? "请在付款期限内完成付款，逾期订单将自动取消。" : "Complete payment by the deadline or the order will be canceled.";
        }
        if (CloseReason.DISPUTE_LOST.name().equals(o.closeReason)) {
            // 拒付败诉 / 接受：钱已由发卡行退回买家，不再发货（变更 iteration-4 #130）
            return zh ? "已取消，款项已由发卡行退回。" : "Canceled. The payment was returned through your card issuer.";
        }
        // 零元单取消 / 退货没有退回的钱，不显示 “Refunded”（变更 iteration-5 #783）
        if ("FULL".equals(o.refundStatus) && !zeroPay(p)) {
            return zh ? "已退款" : "Refunded";
        }
        if ("PARTIAL".equals(o.refundStatus) && !zeroPay(p)) {
            return zh ? "部分退款" : "Partially refunded";
        }
        if (o.cancelRequestNo != null && OrderStatus.WAIT_SHIP.name().equals(o.status)) {
            return zh ? "取消处理中" : "Cancellation requested";
        }
        if (pickup(o) || "INSTANT".equals(o.shipMode)) {
            return null; // 备货与取货、配送进度由履约给出（订单详情的 pickup、instant）
        }
        if (OrderStatus.WAIT_SHIP.name().equals(o.status) && o.promisedDeliveryTo != null) {
            // 有区间时给区间，与结算页承诺的预计送达一致（买家验收：结算 Dec 24–31，确认页只剩 “by Dec 31”）
            if (o.promisedDeliveryFrom != null && o.promisedDeliveryFrom.isBefore(o.promisedDeliveryTo)) {
                return zh
                        ? "预计 " + o.promisedDeliveryFrom + " 至 " + o.promisedDeliveryTo + " 送达"
                        : "Arrives " + EN_DAY.format(o.promisedDeliveryFrom) + " – "
                                + EN_DATE.format(o.promisedDeliveryTo);
            }
            return zh ? "预计 " + o.promisedDeliveryTo + " 前送达" : "Arrives by " + EN_DATE.format(o.promisedDeliveryTo);
        }
        return null;
    }

    public List<LineView> lines(List<OrderItemRow> items) {
        return lines(items, facts());
    }

    public List<LineView> lines(List<OrderItemRow> items, Facts f) {
        List<LineView> out = new ArrayList<>();
        Map<Long, ServiceAppointmentApi.WorkOrderView> workOrders = new java.util.HashMap<>();
        items.stream()
                .filter(i -> ItemType.SERVICE.name().equals(i.itemType))
                .map(i -> i.orderNo)
                .distinct()
                .forEach(no -> f.workOrders(no).forEach(w -> workOrders.put(w.itemId(), w)));
        for (OrderItemRow i : items) {
            List<SaleAttr> attrs = TradeJson.read(i.saleAttrs, new TypeReference<List<SaleAttr>>() {});
            out.add(new LineView(
                    i.itemId,
                    ItemType.valueOf(i.itemType),
                    i.parentItemId,
                    i.offerId,
                    i.productId,
                    i.title,
                    i.image,
                    attrs == null ? List.of() : attrs,
                    Money.of(i.unitPrice, SiteContext.currency()),
                    new Quantity(i.quantity),
                    i.itemAmount == null ? null : Money.of(i.itemAmount, SiteContext.currency()),
                    Money.of(i.discountAmount, SiteContext.currency()),
                    Money.of(i.payAmount, SiteContext.currency()),
                    AftersaleSummary.valueOf(i.aftersaleStatus),
                    com.yuanyuan.trade.domain.LineAttrs.buyerVisible(
                            extDefinitions.all(), TradeJson.readStringMap(i.extAttrs)),
                    serviceStatus(workOrders.get(i.itemId)),
                    i.refundedQuantity == null ? Quantity.ZERO : new Quantity(i.refundedQuantity)));
        }
        return out;
    }

    private static LineView.ServiceStatusView serviceStatus(ServiceAppointmentApi.WorkOrderView w) {
        if (w == null) {
            return null;
        }
        String text = w.scheduledDate() == null
                ? null
                : w.scheduledDate() + (w.windowStart() == null ? "" : " " + w.windowStart() + "–" + w.windowEnd());
        return new LineView.ServiceStatusView(w.workOrderNo(), w.status(), text);
    }

    public PriceBreakdownView breakdown(TradeOrderRow o) {
        Money orderPromo = Money.zero(SiteContext.currency());
        Money coupon = Money.zero(SiteContext.currency());
        for (AmountDetailRow d : orders.detailsOf(o.orderNo)) {
            if ("COUPON".equals(d.type)) {
                coupon = coupon.minus(Money.of(d.amount, SiteContext.currency()));
            } else if ("ORDER_PROMO".equals(d.type) || "GIFT_PROMO".equals(d.type) || "ITEM_PROMO".equals(d.type)) {
                orderPromo = orderPromo.minus(Money.of(d.amount, SiteContext.currency()));
            }
        }
        return new PriceBreakdownView(
                Money.of(o.itemAmount, SiteContext.currency()),
                orderPromo,
                coupon,
                Money.of(o.freightAmount, SiteContext.currency()),
                Money.of(o.shippingDiscountAmount, SiteContext.currency()),
                Money.of(o.taxAmount, SiteContext.currency()),
                Money.of(o.regulatoryFeeAmount, SiteContext.currency()),
                Money.of(o.payAmount, SiteContext.currency()),
                Money.of(o.discountAmount.add(o.shippingDiscountAmount), SiteContext.currency()));
    }

    public SellerOrderRowView row(TradeOrderRow o, int itemCount) {
        return row(o, itemCount, null);
    }

    /** @param itemSummary 商品摘要（第一个商品行标题），可空 */
    public SellerOrderRowView row(TradeOrderRow o, int itemCount, String itemSummary) {
        ReceiverSnapshot r = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
        String masked = r == null || r.email() == null ? "user#" + o.userId : PiiMasker.maskEmail(r.email());
        return new SellerOrderRowView(
                o.orderNo,
                o.parentOrderNo,
                OrderStatus.valueOf(o.status),
                masked,
                itemCount,
                Money.of(o.payAmount, SiteContext.currency()),
                instant(o.createdAt),
                instant(o.paidAt),
                null,
                o.bizCode,
                itemSummary,
                List.copyOf(TradeJson.readStringMap(o.tags).keySet()),
                o.sellerId == null ? 0 : o.sellerId,
                o.userId == null ? 0 : o.userId);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
