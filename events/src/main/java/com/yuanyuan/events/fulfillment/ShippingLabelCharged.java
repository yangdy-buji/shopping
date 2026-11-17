package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 面单费用确定（购买面单、承运商补收或作废退费）：结算记应付物流供应商，自营记 SELF_LOGISTICS_COST；平台不承担运费。幂等键 packageNo + chargeType。bizNo = packageNo。
 *
 * @param orderNo 正向面单；退货面单为空
 * @param aftersaleNo 退货面单；正向为空
 * @param chargeType PURCHASE / ADJUSTMENT / VOID_REFUND
 * @param amount PURCHASE 为面单费，ADJUSTMENT 为补收（可负），VOID_REFUND 为退回的面单费（正数）
 */
public record ShippingLabelCharged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String packageNo,
        String orderNo,
        String aftersaleNo,
        long sellerId,
        String provider,
        String chargeType,
        Money amount,
        Money costAdjustment,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public ShippingLabelCharged {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public ShippingLabelCharged(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String packageNo,
            String orderNo,
            String aftersaleNo,
            long sellerId,
            String provider,
            String chargeType,
            Money amount,
            Money costAdjustment) {
        this(
                eventId,
                bizNo,
                occurredAt,
                packageNo,
                orderNo,
                aftersaleNo,
                sellerId,
                provider,
                chargeType,
                amount,
                costAdjustment,
                "");
    }
}
