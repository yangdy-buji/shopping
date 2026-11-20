package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 服务券核销（变更 iteration-5 #5）。bizNo = redemptionNo。订阅：trade（券全部到终态时完成虚拟子单）、notification（“已核销 n 次，剩余 m 次”）、
 * 评价（firstRedemption = true 时生成评价资格，随评价切片）。
 *
 * @param remainingUses 本券剩余可用次数（不含冻结中）
 * @param firstRedemption 本券此前未核销过
 * @param offerId 评价资格用（切片 5B 追加，变更 iteration-5 #34；发布登记里的旧事件为空）
 * @param productId 同上
 * @param title 同上
 * @param payAmount 本券实付，评价的激励判定用（实付为 0 视为免费获得）
 */
public record VoucherRedeemed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String voucherNo,
        String orderNo,
        long itemId,
        long buyerId,
        long sellerId,
        String redemptionNo,
        int uses,
        int remainingUses,
        long storeId,
        boolean firstRedemption,
        Long offerId,
        Long productId,
        String title,
        Money payAmount,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public VoucherRedeemed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
