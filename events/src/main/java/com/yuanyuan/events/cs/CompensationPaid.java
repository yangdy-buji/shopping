package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 赔付已发放（发券成功或人工打款登记）：结算按出资方记账（平台或自营承担记 COMPENSATION_EXPENSE / COMPENSATION_COUPON_LIABILITY），通知买家。改发放方式不重发。bizNo = compensationNo。
 *
 * @param bearer PLATFORM / SELLER
 * @param payoutMethod COUPON / MANUAL_PAYOUT
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record CompensationPaid(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String compensationNo,
        String sourceType,
        String sourceNo,
        String caseNo,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String bearer,
        String type,
        Money amount,
        String payoutMethod,
        Long couponId,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public CompensationPaid {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A6 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；客服模块发事件一律传真实业务身份。A7 删除。 */
    public CompensationPaid(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String compensationNo,
            String sourceType,
            String sourceNo,
            String caseNo,
            String aftersaleNo,
            String orderNo,
            long userId,
            long sellerId,
            String bearer,
            String type,
            Money amount,
            String payoutMethod,
            Long couponId) {
        this(
                eventId,
                bizNo,
                occurredAt,
                compensationNo,
                sourceType,
                sourceNo,
                caseNo,
                aftersaleNo,
                orderNo,
                userId,
                sellerId,
                bearer,
                type,
                amount,
                payoutMethod,
                couponId,
                "");
    }
}
