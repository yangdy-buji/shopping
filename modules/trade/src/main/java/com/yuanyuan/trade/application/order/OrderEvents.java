package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 订单事件负载的组装（订单行摘要、金额明细）。 */
final class OrderEvents {

    private OrderEvents() {}

    static List<OrderLineBrief> lines(List<OrderItemRow> items) {
        List<OrderLineBrief> out = new ArrayList<>();
        for (OrderItemRow i : items) {
            out.add(new OrderLineBrief(
                    i.orderNo,
                    i.itemId,
                    i.itemType,
                    i.parentItemId,
                    i.offerId,
                    i.productId,
                    i.title,
                    i.image,
                    new Quantity(i.quantity),
                    Money.of(i.unitPrice, SiteContext.currency()),
                    Money.of(i.payAmount, SiteContext.currency()),
                    i.extAttrs == null ? Map.of() : TradeJson.readStringMap(i.extAttrs),
                    i.tags == null ? Map.of() : TradeJson.readStringMap(i.tags),
                    i.itemAmount == null ? null : Money.of(i.itemAmount, SiteContext.currency()),
                    categoryId(i.productSnapshot)));
        }
        return out;
    }

    private static Long categoryId(String productSnapshot) {
        return productSnapshot == null
                ? null
                : TradeJson.read(productSnapshot, OrderSnapshots.ProductSnapshot.class)
                        .categoryId();
    }

    static List<OrderPaid.AmountDetailBrief> details(List<AmountDetailRow> rows) {
        List<OrderPaid.AmountDetailBrief> out = new ArrayList<>();
        for (AmountDetailRow d : rows) {
            out.add(new OrderPaid.AmountDetailBrief(
                    d.itemId,
                    d.type,
                    d.sourceId == null ? "" : d.sourceId,
                    d.bearer,
                    d.purpose,
                    Money.of(d.amount, SiteContext.currency())));
        }
        return out;
    }
}
