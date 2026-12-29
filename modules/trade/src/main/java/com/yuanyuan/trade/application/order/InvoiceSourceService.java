package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.InvoiceSourceApi;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 开票取数（cn-#39）：行净额读订单行实付与已退，运费余额与售后同一口径（{@link TradeInternalApi#getRefundable} 的运费余额）。 */
@Service
class InvoiceSourceService implements InvoiceSourceApi {

    private final OrderLines orders;
    private final TradeInternalApi internal;

    InvoiceSourceService(OrderLines orders, TradeInternalApi internal) {
        this.orders = orders;
        this.internal = internal;
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceSource source(String orderNo) {
        TradeOrderRow o = orders.requireOrder(orderNo);
        List<SourceLine> lines = new ArrayList<>();
        for (OrderItemRow i : orders.itemsOf(orderNo)) {
            Money pay = Money.of(i.payAmount, SiteContext.currency());
            Money refunded = Money.of(nz(i.refundedAmount), SiteContext.currency());
            lines.add(new SourceLine(
                    i.itemId,
                    ItemType.valueOf(i.itemType),
                    i.title,
                    i.taxCode,
                    i.quantity,
                    i.quantity.subtract(nz(i.refundedQuantity)),
                    pay.minus(refunded),
                    i.taxRate));
        }
        Money freight = internal.getRefundable(orderNo).freight().balance();
        return new InvoiceSource(
                o.orderNo,
                o.parentOrderNo,
                o.userId,
                OrderStatus.valueOf(o.status),
                o.completedAt == null ? null : o.completedAt.toInstant(ZoneOffset.UTC),
                lines,
                freight,
                o.freightTaxRate,
                o.bizCode,
                o.sellerId,
                o.cooperationMode == CooperationMode.MARKETPLACE);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
