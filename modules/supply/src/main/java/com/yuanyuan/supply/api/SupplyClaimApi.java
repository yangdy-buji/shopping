package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 供应商索赔（平台 SPI S9，供应链页「6. 售后索赔」；platform-spi #905、#906）。调用方：web-admin（审计由调用方记），AI1 的
 * {@code supply.claim.submit} 动作包装 {@link #submit}。开关 supply.claims 关闭时写操作 {@link SupplyError#SUP_CLAIM_DISABLED}。
 */
public interface SupplyClaimApi {

    /** @param status 空 = 全部；按截止时间、建立时间排序 */
    List<ClaimView> list(String status, int limit);

    ClaimView get(String claimNo);

    /**
     * 提交给供应商：请求金额 ≤ min(供应商可赔上限, 所选行采购实付)，超出 {@link SupplyError#SUP_CLAIM_AMOUNT_EXCEEDS}（不调用供应商）；
     * 供应商没有索赔端口 {@link SupplyError#SUP_CLAIM_UNSUPPORTED}（改走 {@link #recordOffline}）。已提交的重复调用返回当前视图。
     */
    ClaimView submit(String claimNo, ClaimSubmitCommand cmd);

    ClaimView cancel(String claimNo, long operatorId);

    /** 回复供应商追问（说明不得含买家个人信息）。 */
    ClaimView reply(String claimNo, String message, List<String> evidenceUrls, long operatorId);

    /**
     * 线下索赔登记结果（供应商没有索赔端口，如人工供应商）：approved 时金额 ≥ 0（≤ 采购实付），同样发 SupplierClaimSettled
     * （退款 RECEIVABLE、补发 RESHIP、驳回 REJECTED）。
     */
    ClaimView recordOffline(String claimNo, OfflineResultCommand cmd);

    /**
     * @param type REFUND / RESHIP；空 = 草稿上的建议类型
     * @param amount 请求金额（补发可空）
     * @param reasonCode 供应商原因码；空 = 取 claimOptions 的第一个
     * @param description 说明（不得含买家个人信息）
     * @param evidenceUrls 证据链接（https）
     */
    record ClaimSubmitCommand(
            String type,
            Money amount,
            String reasonCode,
            String description,
            List<String> evidenceUrls,
            long operatorId) {}

    record OfflineResultCommand(boolean approved, Money amount, String note, long operatorId) {}

    record ClaimLineView(long itemId, String lineNo, int quantity) {}

    /**
     * @param maxAmount 可赔上限（所选行的采购实付）
     */
    record ClaimView(
            String claimNo,
            String aftersaleNo,
            long supplierId,
            String supplierName,
            String providerCode,
            String poNo,
            String orderNo,
            String type,
            String reasonCode,
            String status,
            String extClaimId,
            String extStatus,
            Money requestedAmount,
            Money settledAmount,
            Money maxAmount,
            String settlementType,
            boolean offline,
            boolean supportsClaims,
            List<ClaimLineView> lines,
            Instant deadlineAt,
            Instant submittedAt,
            Instant settledAt,
            Instant createdAt,
            int version) {}
}
