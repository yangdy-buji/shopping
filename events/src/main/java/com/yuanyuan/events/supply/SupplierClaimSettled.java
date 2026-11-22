package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 供应商索赔赔付结果（S9 发布；S3 只建类）。消费方：结算（S7）。bizNo = claimNo。
 *
 * @param settlementType {@link #REFUND_TO_BALANCE}（退回供应商余额）/ {@link #RECEIVABLE}（供应商应付我方、线下收回）/ {@link #RESHIP}（补发，金额 0）
 *     / {@link #REJECTED}（驳回，金额 0）。取值由 S7 定（platform-spi #899），S9 按此发布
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

    /** 赔款退回供应商余额（CJ 钱包等预充值）：结算借 SUPPLIER_PREPAID、贷 DROPSHIP_COGS。 */
    public static final String REFUND_TO_BALANCE = "REFUND_TO_BALANCE";
    /** 供应商同意赔付、款项线下收回（人工供应商、账期）：结算借 SUPPLIER_CLAIM_RECEIVABLE、贷 DROPSHIP_COGS。 */
    public static final String RECEIVABLE = "RECEIVABLE";
    /** 供应商补发：不涉及金额，结算不出凭证。 */
    public static final String RESHIP = "RESHIP";
    /** 驳回：金额 0，结算不出凭证。 */
    public static final String REJECTED = "REJECTED";

    public SupplierClaimSettled {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
