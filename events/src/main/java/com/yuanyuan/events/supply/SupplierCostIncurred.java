package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 采购单实际成本（受理时）。消费方：结算（S7，直发订单按采购单实际成本个别计价结转）、库存（S11，直发退货入平台仓的计价）。bizNo = poNo。
 *
 * @param lines 订单行、offer、平台件数与平台每件实际成本（货源单价 × pack_qty）
 * @param paymentMode 供应商的付款方式（{@code supply_supplier.payment_mode}：PREPAID_WALLET / PAY_PER_ORDER / CREDIT_TERMS / OFFLINE）；
 *     结算据此选贷方科目（预充值冲减 SUPPLIER_PREPAID，其余记 PURCHASE_PAYABLE）。S7 追加（platform-spi #900），旧事件为空
 */
public record SupplierCostIncurred(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String poNo,
        String deliveryNo,
        String orderNo,
        long sellerId,
        long supplierId,
        Money actualTotal,
        List<Line> lines,
        String paymentMode,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierCostIncurred {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /**
     * @param quantity 平台件数
     * @param unitCost 平台每件实付（货款 + 按货款分摊的运费、税与其他费用）
     * @param goodsUnitCost 平台每件货款（不含运费等，不高于 unitCost）。S11 追加（platform-spi #922），旧事件为空
     */
    public record Line(long itemId, long offerId, int quantity, Money unitCost, Money goodsUnitCost) {}
}
