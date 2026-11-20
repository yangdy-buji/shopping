package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 核销撤销（核销员在撤销时限内撤销误操作）。bizNo = redemptionNo。订阅：trade（券恢复可用后把已完成的虚拟子单退回履约中，变更 iteration-5 #325）、
 * notification（更正邮件）、评价（撤销后本券没有核销记录时收回资格）。
 *
 * @param buyerId 买家（通知用）
 * @param remainingUses 撤销后剩余可用次数
 * @param noRedemptionLeft 撤销后本券已无有效核销
 * @param itemId 订单行（评价资格按行）
 */
public record VoucherRedemptionReversed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        String redemptionNo,
        int uses,
        long operatorId,
        long buyerId,
        int remainingUses,
        boolean noRedemptionLeft,
        long itemId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public VoucherRedemptionReversed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
