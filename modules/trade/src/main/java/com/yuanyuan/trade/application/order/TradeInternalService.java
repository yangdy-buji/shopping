package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.OrderRefundStatus;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * TradeInternalApi（只给售后；变更 iteration-3 #10、#21）：自动完成暂停 / 恢复、售后用订单快照、行与组件级可退余额。
 * 可退余额只读 order_amount_detail（原值）与 order_refund_detail（已退，含改地址差额），是 pricing-core RefundCalculator 的输入。
 */
@Service
class TradeInternalService implements TradeInternalApi {

    private final OrderLines orders;
    private final RefundDetailMapper refunds;
    private final OrderCompletionService completion;
    private final OrderViews views;

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;

    TradeInternalService(
            OrderLines orders,
            RefundDetailMapper refunds,
            OrderCompletionService completion,
            OrderViews views,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions) {
        this.extDefinitions = extDefinitions;
        this.views = views;
        this.orders = orders;
        this.refunds = refunds;
        this.completion = completion;
    }

    @Override
    @Transactional
    public boolean pauseAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo) {
        return completion.pause(orderNo, reason, bizNo, "SYSTEM");
    }

    @Override
    @Transactional
    public void resumeAutoComplete(String orderNo, AutoCompleteHoldReason reason, String bizNo) {
        completion.resume(orderNo, reason, bizNo == null ? "" : bizNo, "SYSTEM");
    }

    /**
     * 售后用的子单视图（itemIds 为空取全部行）：每行带已退件数与金额、税额、售后政策、发货与签收时间、传到售后环节的标签与属性，
     * 赠品行带赠品价值；子单带争议冻结、承诺送达上限日末、已付与已退运费（含运费优惠）、父单与子单合并的扩展属性、收货邮编前三位。
     */
    @Override
    public OrderForAftersaleView getOrderForAftersale(String orderNo, List<Long> itemIds) {
        TradeOrderRow o = orders.requireOrder(orderNo);
        ParentOrderRow p = orders.parent(o.parentOrderNo);
        List<AmountDetailRow> details = orders.detailsOf(orderNo);
        List<RefundDetailRow> refunded = refundsOf(orderNo);
        Instant shippedAt = instant(o.shippedAt);
        List<ItemForAftersale> items = new ArrayList<>();
        for (OrderItemRow i : orders.itemsOf(orderNo)) {
            if (itemIds != null && !itemIds.isEmpty() && !itemIds.contains(i.itemId)) {
                continue;
            }
            Money giftValue = "GIFT".equals(i.itemType)
                    ? Money.of(i.itemAmount, SiteContext.currency())
                    : Money.zero(SiteContext.currency());
            items.add(new ItemForAftersale(
                    i.itemId,
                    ItemType.valueOf(i.itemType),
                    i.parentItemId,
                    i.offerId,
                    i.productId,
                    i.title,
                    i.giftPromotionId,
                    i.giftLineKey,
                    giftValue,
                    new Quantity(i.quantity),
                    new Quantity(nz(i.refundedQuantity)),
                    Money.of(i.payAmount, SiteContext.currency()),
                    Money.of(nz(i.refundedAmount), SiteContext.currency()),
                    Money.of(nz(i.taxAmount), SiteContext.currency()),
                    i.afterSalePolicy,
                    shippedAt,
                    instant(i.signedAt),
                    // 传到售后环节的标签与属性（propagate 含 AFTERSALE），售后按它判定（如 plat.final_sale）
                    com.yuanyuan.trade.domain.LineAttrs.forStage(
                            extDefinitions.all(),
                            TradeJson.readStringMap(i.tags),
                            TradeJson.readStringMap(i.extAttrs),
                            com.yuanyuan.trade.domain.LineAttrs.AFTERSALE)));
        }
        Map<String, String> ext = new LinkedHashMap<>(TradeJson.readStringMap(p == null ? null : p.extAttrs));
        ext.putAll(TradeJson.readStringMap(o.extAttrs));
        Money freightPaid =
                sum(details, d -> d.itemId == null && ("FREIGHT".equals(d.type) || "SHIPPING_PROMO".equals(d.type)));
        Money freightRefunded = Money.zero(SiteContext.currency());
        for (RefundDetailRow r : refunded) {
            if (r.itemId == 0 && ("FREIGHT".equals(r.component) || "SHIPPING_PROMO".equals(r.component))) {
                freightRefunded = freightRefunded.plus(Money.of(r.amount, SiteContext.currency()));
            }
        }
        return new OrderForAftersaleView(
                o.orderNo,
                o.parentOrderNo,
                o.payNo,
                o.userId,
                o.sellerId,
                OrderStatus.valueOf(o.status),
                OrderRefundStatus.valueOf(o.refundStatus == null ? "NONE" : o.refundStatus),
                o.fulfillmentType,
                o.deliveryBy,
                views.disputeHold(o.orderNo),
                instant(o.paidAt),
                shippedAt,
                instant(o.deliveredAt),
                instant(o.completedAt),
                FulfillCommands.endOfDay(o.promisedDeliveryTo),
                freightPaid,
                freightRefunded,
                ext,
                items,
                zip3(o.receiverSnapshot),
                o.bizCode,
                OrderViews.pickup(o));
    }

    /** 当前收货邮编前 3 位（receiver_snapshot 改地址时更新）；没有收货地（虚拟商品）为空。 */
    static String zip3(String receiverSnapshot) {
        com.yuanyuan.trade.api.ReceiverSnapshot r =
                TradeJson.read(receiverSnapshot, com.yuanyuan.trade.api.ReceiverSnapshot.class);
        String zip = r == null || r.zip() == null ? null : r.zip().trim();
        return zip == null || zip.length() < 3 ? null : zip.substring(0, 3);
    }

    @Override
    public Map<Long, String> itemImages(java.util.Collection<Long> itemIds) {
        return orders.itemImages(itemIds);
    }

    @Override
    public RefundableView getRefundable(String orderNo) {
        TradeOrderRow o = orders.requireOrder(orderNo);
        List<AmountDetailRow> details = orders.detailsOf(orderNo);
        List<RefundDetailRow> refunded = refundsOf(orderNo);
        List<LineBalance> lines = new ArrayList<>();
        for (OrderItemRow i : orders.itemsOf(orderNo)) {
            lines.add(new LineBalance(
                    i.itemId,
                    ItemType.valueOf(i.itemType),
                    i.parentItemId,
                    new Quantity(i.quantity),
                    new Quantity(nz(i.refundedQuantity)),
                    Money.of(i.payAmount, SiteContext.currency()),
                    Money.of(nz(i.refundedAmount), SiteContext.currency()),
                    components(details, refunded, i.itemId)));
        }
        List<ComponentBalance> freightComponents = components(details, refunded, null);
        Money paid = Money.zero(SiteContext.currency());
        Money freightRefunded = Money.zero(SiteContext.currency());
        for (ComponentBalance c : freightComponents) {
            paid = paid.plus(c.original());
            freightRefunded = freightRefunded.plus(c.refunded());
        }
        return new RefundableView(
                o.orderNo,
                o.parentOrderNo,
                o.payNo,
                Money.of(o.payAmount, SiteContext.currency()),
                Money.of(nz(o.refundedAmount), SiteContext.currency()),
                new FreightBalance(paid, freightRefunded, freightComponents),
                lines);
    }

    /**
     * 一行（itemId 非空）或子单级（itemId 为空）的组件余额：按 (component, sourceId) 合并原值，已退按同键累计（子单级退款账本 item_id = 0）。
     */
    static List<ComponentBalance> components(
            List<AmountDetailRow> details, List<RefundDetailRow> refunded, Long itemId) {
        Map<String, ComponentBalance> out = new LinkedHashMap<>();
        for (AmountDetailRow d : details) {
            boolean match = itemId == null ? d.itemId == null : itemId.equals(d.itemId);
            if (!match) {
                continue;
            }
            String source = d.sourceId == null ? "" : d.sourceId;
            out.merge(
                    d.type + "|" + source,
                    new ComponentBalance(
                            AmountComponent.valueOf(d.type),
                            source,
                            d.bearer,
                            Money.of(d.amount, SiteContext.currency()),
                            Money.zero(SiteContext.currency()),
                            d.purpose),
                    (a, b) -> new ComponentBalance(
                            a.component(),
                            a.sourceId(),
                            a.bearer(),
                            a.original().plus(b.original()),
                            a.refunded(),
                            a.purpose() != null ? a.purpose() : b.purpose()));
        }
        long key = itemId == null ? 0L : itemId;
        for (RefundDetailRow r : refunded) {
            if (r.itemId == null || r.itemId != key) {
                continue;
            }
            String k = r.component + "|" + (r.sourceId == null ? "" : r.sourceId);
            ComponentBalance c = out.get(k);
            if (c != null) {
                out.put(
                        k,
                        new ComponentBalance(
                                c.component(),
                                c.sourceId(),
                                c.bearer(),
                                c.original(),
                                c.refunded().plus(Money.of(r.amount, SiteContext.currency())),
                                c.purpose()));
            }
        }
        return List.copyOf(out.values());
    }

    private List<RefundDetailRow> refundsOf(String orderNo) {
        return refunds.selectList(
                new QueryWrapper<RefundDetailRow>().eq("order_no", orderNo).orderByAsc("id"));
    }

    private static Money sum(List<AmountDetailRow> details, java.util.function.Predicate<AmountDetailRow> p) {
        Money m = Money.zero(SiteContext.currency());
        for (AmountDetailRow d : details) {
            if (p.test(d)) {
                m = m.plus(Money.of(d.amount, SiteContext.currency()));
            }
        }
        return m;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
