package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.BuyerOrderApi.RebuyView;
import com.yuanyuan.trade.api.BuyerOrderApi.ReceiptOrder;
import com.yuanyuan.trade.api.BuyerOrderApi.ReceiptView;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.api.Viewer;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 再次购买与收据（phase1-closeout A12，iteration-4 #335；06-交易“收据与再次购买（G6）”）。
 *
 * <ul>
 *   <li>再次购买：OrderActionPolicy.check(REBUY) → 子单的商品行（GOODS；赠品与服务行不单独加回）逐行按原数量调 {@link CartApi#add}
 *       （与详情页加购同一校验：下架、无货、限购已满抛 TRADE_CART_NOT_ALLOWED，数量按可售与限购截断），价格按当前价；加不进的行返回标题
 *   <li>收据：付款后按订单快照即时组装（父单下全部子单的行、金额分解与已退款），版本 = 1 + 退款笔数；不存 PDF（偏差见 #335）
 * </ul>
 */
@Component
public class RebuyReceiptService {

    private final OrderLines orders;
    private final OrderViews views;
    private final OrderActionPolicy policy;
    private final CartApi cart;
    private final OrderProgressMapper progress;
    private final Clock clock;

    RebuyReceiptService(
            OrderLines orders,
            OrderViews views,
            OrderActionPolicy policy,
            CartApi cart,
            OrderProgressMapper progress,
            Clock clock) {
        this.orders = orders;
        this.views = views;
        this.policy = policy;
        this.cart = cart;
        this.progress = progress;
        this.clock = clock;
    }

    /** 再次购买的一行：offer、原数量与标题。 */
    /** @param optionalServices 当时勾选的可选服务（06-交易“再次购买”；INCLUDED 与赠品不单独加回） */
    public record ReorderLine(long offerId, Quantity quantity, String title, List<Long> optionalServices) {}

    /**
     * 可再次购买的行（结算 REORDER 来源与“加入购物车”共用）：订单须属于买家（否则 TRADE_ORDER_NOT_FOUND），且 OrderActionPolicy 允许 REBUY；
     * 只取商品行（GOODS），赠品与服务行不单独加回。
     */
    public List<ReorderLine> reorderLines(long userId, String orderNo) {
        TradeOrderRow o = orders.order(orderNo);
        if (o == null || o.userId == null || o.userId != userId || o.buyerDeletedAt != null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        ParentOrderRow p = orders.parent(o.parentOrderNo);
        policy.check(OrderActionCodes.REBUY, views.context(o, p, false), Viewer.BUYER, clock.instant());
        List<ReorderLine> out = new ArrayList<>();
        List<OrderItemRow> rows = orders.itemsOf(o.orderNo);
        for (OrderItemRow i : rows) {
            if (!ItemType.GOODS.name().equals(i.itemType) || i.offerId == null) {
                continue;
            }
            Quantity qty = i.quantity == null || i.quantity.signum() <= 0
                    ? Quantity.ONE
                    : Quantity.of(Math.max(1, i.quantity.intValue()));
            List<Long> services = rows.stream()
                    .filter(x -> ItemType.SERVICE.name().equals(x.itemType)
                            && i.itemId.equals(x.parentItemId)
                            && "OPTIONAL".equals(x.serviceMode))
                    .map(x -> x.offerId)
                    .toList();
            out.add(new ReorderLine(i.offerId, qty, i.title, services));
        }
        return out;
    }

    RebuyView rebuy(long userId, TradeOrderRow o) {
        int added = 0;
        List<String> unavailable = new ArrayList<>();
        CartApi.CartOwner owner = new CartApi.CartOwner(userId, null);
        for (ReorderLine l : reorderLines(userId, o.orderNo)) {
            try {
                cart.add(
                        owner,
                        new CartApi.AddCartItemCommand(l.offerId(), null, l.optionalServices(), l.quantity(), null));
                added++;
            } catch (BizException e) {
                // 不可加购（下架、无货、限购已满、购物车已满等）：跳过该行并提示；其余行照常加入
                unavailable.add(l.title());
            }
        }
        return new RebuyView(added, unavailable);
    }

    ReceiptView receipt(long userId, String parentOrderNo) {
        ParentOrderRow p = orders.parent(parentOrderNo);
        if (p == null || p.userId == null || p.userId != userId) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        if (p.paidAt == null) {
            throw new BizException(
                    TradeError.TRADE_ACTION_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_ACTION_NOT_ALLOWED, "receiptUnavailable"));
        }
        // 买家删除的子单不再出现在收据里；全部删除后没有收据（iteration-5 #1057）
        List<TradeOrderRow> children = new ArrayList<>(orders.ordersOf(parentOrderNo).stream()
                .filter(c -> c.buyerDeletedAt == null)
                .toList());
        if (children.isEmpty()) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        children.sort(Comparator.comparing(c -> c.orderNo));
        List<ReceiptOrder> out = new ArrayList<>();
        PriceBreakdownView total = null;
        Money refunded = Money.zero(SiteContext.currency());
        ReceiverSnapshot shipTo = null;
        for (TradeOrderRow c : children) {
            OrderDetailView d = views.detail(c, p, Viewer.BUYER);
            Money r = Money.of(c.refundedAmount == null ? BigDecimal.ZERO : c.refundedAmount, SiteContext.currency());
            out.add(new ReceiptOrder(c.orderNo, c.sellerId, OrderStatus.valueOf(c.status), d.lines(), d.price(), r));
            total = total == null ? d.price() : plus(total, d.price());
            refunded = refunded.plus(r);
            if (shipTo == null && d.receiver() != null) {
                shipTo = d.receiver();
            }
        }
        int refunds = children.isEmpty()
                ? 0
                : progress.countRefunds(children.stream().map(c -> c.orderNo).toList());
        return new ReceiptView(
                "R" + parentOrderNo,
                1 + refunds,
                parentOrderNo,
                p.createdAt.toInstant(ZoneOffset.UTC),
                p.paidAt.toInstant(ZoneOffset.UTC),
                p.paymentBrief,
                Boolean.TRUE.equals(p.giftOrder),
                shipTo,
                out,
                total,
                refunded);
    }

    static PriceBreakdownView plus(PriceBreakdownView a, PriceBreakdownView b) {
        return new PriceBreakdownView(
                a.itemAmount().plus(b.itemAmount()),
                a.orderPromo().plus(b.orderPromo()),
                a.coupon().plus(b.coupon()),
                a.freight().plus(b.freight()),
                a.shippingDiscount().plus(b.shippingDiscount()),
                a.tax().plus(b.tax()),
                a.regulatoryFee().plus(b.regulatoryFee()),
                a.payAmount().plus(b.payAmount()),
                a.saved() == null || b.saved() == null ? null : a.saved().plus(b.saved()));
    }
}
