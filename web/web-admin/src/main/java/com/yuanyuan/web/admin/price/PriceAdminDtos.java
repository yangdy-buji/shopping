package com.yuanyuan.web.admin.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.GuardrailScope;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 价格管理接口（{@link PriceAdminController}）的请求与响应 record 及转换：id 以字符串收发，金额为 {amount, currency}（{@link PriceMoney}）；
 * 响应 record 以 Price 前缀命名，避免 OpenAPI schema 重名。
 */
final class PriceAdminDtos {

    private PriceAdminDtos() {}

    record PriceItemRequest(String offerId, PriceType type, PriceMoney amount, Instant startAt, Instant endAt) {}

    record PriceChangeRequestBody(String requestId, String reason, List<PriceItemRequest> items) {}

    record PriceItemResultItem(
            String offerId, PriceType type, String status, List<String> hits, String message, String changeRequestId) {}

    record PriceChangeResultResponse(String requestId, List<PriceItemResultItem> items) {}

    record PricePreviewResponse(int affectedOffers, String avgChangePct, List<PriceItemResultItem> flagged) {}

    record PriceSaleRequest(String requestId, String offerId, PriceMoney amount, Instant startAt, Instant endAt) {}

    record PriceMsrpRequest(String offerId, PriceMoney amount, String evidenceRef) {}

    record PriceMsrpEvidenceUploadRequest(String offerId, String contentType, Long contentLength) {}

    /** PUT uploadUrl 时必须带 headers；fileKey 填进 evidenceRef。 */
    record PriceMsrpEvidenceTicket(String fileKey, String uploadUrl, java.util.Map<String, String> headers) {}

    record PriceMsrpEvidenceUrlRequest(String fileKey) {}

    record PriceMsrpEvidenceUrl(String url) {}

    record PriceIdResponse(String priceId) {}

    record PriceDecisionRequest(Boolean approve, String reason) {}

    record PriceMsrpPendingItem(
            String priceId,
            String offerId,
            String productId,
            PriceMoney amount,
            String evidenceRef,
            String createdBy,
            Instant createdAt) {}

    record PriceGuardrailRequest(
            GuardrailScope scope,
            String scopeId,
            PriceMoney minPrice,
            PriceMoney maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            Boolean requireApproval) {}

    record PriceLineItem(
            String priceId,
            PriceType type,
            PriceMoney amount,
            Instant startAt,
            Instant endAt,
            String status,
            String msrpVerifyStatus,
            String evidenceRef,
            String createdBy,
            String approvedBy,
            Instant createdAt) {}

    record PriceReferenceItem(
            PriceMoney wasPrice,
            int wasDays,
            int saleDays90,
            boolean wasEligible,
            PriceMoney msrp,
            Instant computedAt) {}

    /**
     * @param source LIST / SALE；没有有效价时 effective 为空
     * @param strikeType WAS_PRICE / MSRP / NONE
     */
    record PriceEffectiveItem(
            PriceMoney unitPrice,
            PriceMoney regularPrice,
            String source,
            String priceVersion,
            PriceMoney strikePrice,
            String strikeType,
            Instant saleEndsAt) {}

    record PriceOfferOverview(
            String offerId,
            String productId,
            String priceVersion,
            PriceEffectiveItem effective,
            List<PriceLineItem> lines,
            PriceReferenceItem reference) {}

    record PriceLogItem(
            String id,
            PriceType priceType,
            PriceMoney oldAmount,
            PriceMoney newAmount,
            Instant effectiveAt,
            ChangeSource source,
            String requestRef,
            String operatorId,
            String reason,
            String priceVersion,
            Instant createdAt) {}

    record PriceApprovalItem(
            String id,
            String requestId,
            String offerId,
            String productId,
            PriceType priceType,
            PriceMoney currentAmount,
            PriceMoney newAmount,
            Instant startAt,
            Instant endAt,
            ChangeSource source,
            List<String> hits,
            String status,
            String operatorId,
            String reason,
            Instant createdAt) {}

    record PriceGuardrailItem(
            String id,
            GuardrailScope scope,
            String scopeId,
            PriceMoney minPrice,
            PriceMoney maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            boolean requireApproval,
            String updatedBy,
            Instant updatedAt) {}

    record PriceDailyItem(
            LocalDate bizDate,
            PriceMoney effectivePrice,
            PriceMoney regularPrice,
            boolean onSale,
            boolean onShelf,
            String unitsSold) {}

    record PriceMsrpEvidenceItem(
            String priceId,
            PriceMoney amount,
            String evidenceRef,
            String verifyStatus,
            String verifiedBy,
            Instant verifiedAt,
            Instant validUntil,
            Instant submittedAt) {}

    record PriceStrikeEvidenceResponse(
            String offerId,
            PriceMoney strikePrice,
            String strikeType,
            PriceReferenceItem reference,
            List<PriceMsrpEvidenceItem> msrp,
            List<PriceDailyItem> daily) {}

    static PriceSellerApi.ChangePriceCommand command(PriceChangeRequestBody req, long op) {
        if (req.items() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.itemsMustNotBeEmpty"));
        }
        return new PriceSellerApi.ChangePriceCommand(
                requestId(req.requestId()),
                ChangeSource.FORM,
                req.reason(),
                req.items().stream()
                        .map(i -> new PriceSellerApi.PriceItem(
                                parse(i.offerId()), i.type(), PriceMoney.required(i.amount()), i.startAt(), i.endAt()))
                        .toList(),
                op);
    }

    static String requestId(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.requestIdMax64Characters"));
        }
        return id;
    }

    static List<PriceItemResultItem> items(List<PriceSellerApi.PriceItemResult> items) {
        return items.stream()
                .map(i -> new PriceItemResultItem(
                        String.valueOf(i.offerId()),
                        i.type(),
                        i.status().name(),
                        i.hits().stream().map(Enum::name).toList(),
                        i.message(),
                        i.changeRequestId() == 0 ? null : String.valueOf(i.changeRequestId())))
                .toList();
    }

    static PriceChangeResultResponse result(PriceSellerApi.PriceChangeResult r) {
        return new PriceChangeResultResponse(r.requestId(), items(r.items()));
    }

    static PriceLineItem line(PriceSellerApi.PriceLineView l) {
        return new PriceLineItem(
                String.valueOf(l.priceId()),
                l.type(),
                PriceMoney.of(l.amount()),
                l.startAt(),
                l.endAt(),
                l.status(),
                l.msrpVerifyStatus(),
                l.evidenceRef(),
                String.valueOf(l.createdBy()),
                l.approvedBy() == null ? null : String.valueOf(l.approvedBy()),
                l.createdAt());
    }

    static PriceReferenceItem reference(PriceSellerApi.ReferencePriceView r) {
        return new PriceReferenceItem(
                PriceMoney.of(r.wasPrice()),
                r.wasDays(),
                r.saleDays90(),
                r.wasEligible(),
                PriceMoney.of(r.msrp()),
                r.computedAt());
    }

    static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
