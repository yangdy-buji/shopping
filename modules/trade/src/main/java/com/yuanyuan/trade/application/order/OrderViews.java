package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.AftersaleSummary;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.LineView;
import com.yuanyuan.trade.api.OrderActionCalculator;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/** 订单视图组装（买家、卖家与运营共用）；可执行操作由 {@link OrderActionCalculator}（OrderActionPolicy）计算，接口层原样透传。 */
@Component
public class OrderViews {

    private final OrderLines orders;
    private final OrderActionCalculator actions;
    private final Clock clock;
    private final PaidOrderCancelService paidCancel;

    OrderViews(OrderLines orders, OrderActionCalculator actions, Clock clock, PaidOrderCancelService paidCancel) {
        this.orders = orders;
        this.actions = actions;
        this.clock = clock;
        this.paidCancel = paidCancel;
    }

    public List<ActionView> actions(TradeOrderRow o, ParentOrderRow p, Viewer viewer) {
        return actions.compute(context(o, p), viewer, clock.instant());
    }

    /** 可执行操作的订单事实（展示与执行共用）。 */
    public com.yuanyuan.trade.api.OrderActionPolicy.OrderActionContext context(TradeOrderRow o, ParentOrderRow p) {
        return DefaultOrderActionPolicy.paidContext(
                o.fulfillmentType,
                OrderStatus.valueOf(o.status),
                instant(p.payDeadline),
                paidCancel.coolingEndsAt(o),
                o.aftersaleStatus != null && !"NONE".equals(o.aftersaleStatus));
    }

    public OrderDetailView detail(TradeOrderRow o, ParentOrderRow p, Viewer viewer) {
        OrderStatus status = OrderStatus.valueOf(o.status);
        List<OrderItemRow> items = orders.itemsOf(o.orderNo);
        List<OrderDetailView.TimelineEntry> timeline = new ArrayList<>();
        timeline.add(new OrderDetailView.TimelineEntry("Ordered", instant(o.createdAt)));
        if (o.paidAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Paid", instant(o.paidAt)));
        }
        if (o.shippedAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Shipped", instant(o.shippedAt)));
        }
        if (o.closedAt != null) {
            timeline.add(new OrderDetailView.TimelineEntry("Canceled", instant(o.closedAt)));
        }
        String statusText =
                viewer == Viewer.BUYER ? BuiltinFlow.buyerStatusText(status) : BuiltinFlow.opsStatusText(status);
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
                lines(items),
                breakdown(o),
                List.of(),
                p.paymentBrief,
                instant(p.payDeadline),
                instant(o.createdAt),
                instant(o.paidAt),
                o.closeReason == null ? null : CloseReason.valueOf(o.closeReason),
                actions(o, p, viewer),
                ext);
    }

    static String subText(TradeOrderRow o, ParentOrderRow p) {
        if (OrderStatus.WAIT_PAY.name().equals(o.status)) {
            return "Complete payment by the deadline or the order will be canceled.";
        }
        if ("FULL".equals(o.refundStatus)) {
            return "Refunded";
        }
        if ("PARTIAL".equals(o.refundStatus)) {
            return "Partially refunded";
        }
        if (OrderStatus.WAIT_SHIP.name().equals(o.status) && o.promisedDeliveryTo != null) {
            return "Arrives by " + o.promisedDeliveryTo;
        }
        return null;
    }

    public List<LineView> lines(List<OrderItemRow> items) {
        List<LineView> out = new ArrayList<>();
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
                    Money.usd(i.unitPrice),
                    new Quantity(i.quantity),
                    Money.usd(i.discountAmount),
                    Money.usd(i.payAmount),
                    AftersaleSummary.valueOf(i.aftersaleStatus),
                    TradeJson.readStringMap(i.extAttrs),
                    null));
        }
        return out;
    }

    public PriceBreakdownView breakdown(TradeOrderRow o) {
        Money orderPromo = Money.zero();
        Money coupon = Money.zero();
        for (AmountDetailRow d : orders.detailsOf(o.orderNo)) {
            if ("COUPON".equals(d.type)) {
                coupon = coupon.minus(Money.usd(d.amount));
            } else if ("ORDER_PROMO".equals(d.type) || "GIFT_PROMO".equals(d.type) || "ITEM_PROMO".equals(d.type)) {
                orderPromo = orderPromo.minus(Money.usd(d.amount));
            }
        }
        return new PriceBreakdownView(
                Money.usd(o.itemAmount),
                orderPromo,
                coupon,
                Money.usd(o.freightAmount),
                Money.usd(o.shippingDiscountAmount),
                Money.usd(o.taxAmount),
                Money.usd(o.regulatoryFeeAmount),
                Money.usd(o.payAmount),
                Money.usd(o.discountAmount.add(o.shippingDiscountAmount)));
    }

    public SellerOrderRowView row(TradeOrderRow o, int itemCount) {
        ReceiverSnapshot r = TradeJson.read(o.receiverSnapshot, ReceiverSnapshot.class);
        String masked = r == null || r.email() == null ? "user#" + o.userId : PiiMasker.maskEmail(r.email());
        return new SellerOrderRowView(
                o.orderNo,
                o.parentOrderNo,
                OrderStatus.valueOf(o.status),
                masked,
                itemCount,
                Money.usd(o.payAmount),
                instant(o.createdAt),
                instant(o.paidAt),
                null);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
