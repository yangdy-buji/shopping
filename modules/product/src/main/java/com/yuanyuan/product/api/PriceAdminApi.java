package com.yuanyuan.product.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 价格治理（价格模型“服务接口”PriceAdminApi；管理后台“价格治理”）：改价审批、护栏、MSRP 核验、划线价证据。
 * 相对设计新增 {@link #listGuardrails}（护栏设置页）。
 */
public interface PriceAdminApi {

    /** 审批 PENDING_APPROVAL 的改价单：通过即写入并生效；驳回须填原因。不能审批自己发起的改价。 */
    void approveChange(long changeRequestId, long approverId, boolean approve, String reason);

    PageResult<PriceChangeRequestView> listPendingApprovals(PageQuery page);

    /** 按 (scope, scopeId) 新建或覆盖。 */
    void saveGuardrail(SaveGuardrailCommand cmd);

    List<GuardrailView> listGuardrails();

    /** 核验 MSRP：通过后 90 天内可作划线价（替代该 offer 之前的 MSRP）；驳回须填原因。 */
    void verifyMsrp(long priceId, long operatorId, boolean verified, String reason);

    /** 待核验的 MSRP（最早提交的在前；管理后台 #21 的核验队列，变更 iteration-5 #249）。 */
    PageResult<PendingMsrpView> listPendingMsrp(PageQuery page);

    /** @param evidenceRef MSRP 依据 */
    record PendingMsrpView(
            long priceId,
            long offerId,
            long productId,
            Money amount,
            String evidenceRef,
            long createdBy,
            Instant createdAt) {}

    /** 应对问询：区间内每日价（price_daily）、参考价与 MSRP 依据；区间最长 366 天。 */
    StrikeEvidenceView getStrikeEvidence(long offerId, LocalDate from, LocalDate to);

    /**
     * @param currentAmount 提交时该类型的当前价（首次设价为空）
     * @param reviewReason 驳回原因
     */
    record PriceChangeRequestView(
            long id,
            String requestId,
            long sellerId,
            long offerId,
            long productId,
            PriceType priceType,
            Money currentAmount,
            Money newAmount,
            Instant startAt,
            Instant endAt,
            ChangeSource source,
            List<GuardrailHit> hits,
            ChangeRequestStatus status,
            long operatorId,
            Long approverId,
            String reason,
            String reviewReason,
            Instant createdAt) {}

    /** @param scopeId GLOBAL 为 0 */
    record SaveGuardrailCommand(
            GuardrailScope scope,
            long scopeId,
            Money minPrice,
            Money maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            boolean requireApproval,
            long operatorId) {}

    record GuardrailView(
            long id,
            GuardrailScope scope,
            long scopeId,
            Money minPrice,
            Money maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            boolean requireApproval,
            long updatedBy,
            Instant updatedAt) {}

    /**
     * @param strikeType WAS_PRICE / MSRP / NONE（当前时刻的划线价）
     */
    record StrikeEvidenceView(
            long offerId,
            long productId,
            Money strikePrice,
            String strikeType,
            PriceSellerApi.ReferencePriceView reference,
            List<MsrpEvidenceView> msrp,
            List<PriceDailyView> daily) {}

    /**
     * @param verifyStatus PENDING / VERIFIED / REJECTED
     * @param verifiedAt 核验时刻（有效期起点）
     * @param validUntil 核验有效期截止
     */
    record MsrpEvidenceView(
            long priceId,
            Money amount,
            String evidenceRef,
            String verifyStatus,
            Long verifiedBy,
            Instant verifiedAt,
            Instant validUntil,
            Instant submittedAt) {}

    record PriceDailyView(
            LocalDate bizDate,
            Money effectivePrice,
            Money regularPrice,
            boolean onSale,
            boolean onShelf,
            BigDecimal unitsSold) {}
}
