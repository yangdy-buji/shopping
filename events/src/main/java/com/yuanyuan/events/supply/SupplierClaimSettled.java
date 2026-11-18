package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 供应商索赔赔付结果（S9 发布；S3 只建类）。消费方：结算（S7）。bizNo = claimNo。
 *
 * @param settlementType WALLET_CREDIT（退回余额）/ RECEIVABLE（应收）/ RESHIP（补发，无金额）
 */
public record SupplierClaimSettled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String claimNo,
        String poNo,
        String orderNo,
        String aftersaleNo,
        long supplierId,
        Money settledAmount,
        String settlementType,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierClaimSettled {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
