package com.yuanyuan.web.admin.aftersale;

import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.ItemAmount;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.LogView;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.user.api.RiskApi;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 售后处理接口（{@link AftersaleAdminController}）的请求与响应 record 及入参转换：id、数量、金额以字符串收发（金额 {amount, currency}，一期只收 USD）；
 * 入参非法一律 COMMON_INVALID_ARGUMENT（400），不让 NumberFormatException 落到 500。响应 record 以 Afs 前缀命名，避免 OpenAPI schema 重名。
 */
final class AftersaleAdminDtos {

    private AftersaleAdminDtos() {}

    record AfsMoney(String amount, String currency) {
        static AfsMoney of(Money m) {
            return m == null
                    ? null
                    : new AfsMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }

        Money toMoney() {
            if (amount == null || amount.isBlank()) {
                return null;
            }
            if (currency != null
                    && !currency.isBlank()
                    && !SiteContext.currencyCode().equals(currency)) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.onlyUSDIsSupported"));
            }
            try {
                return Money.of(amount.trim(), SiteContext.currency());
            } catch (RuntimeException e) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidAmount"));
            }
        }
    }

    /**
     * 写操作结果。强制退款（迭代 4 #123）追加 reviewNo / reviewStatus：超过复核阈值时只登记待复核（reviewStatus = PENDING），
     * 此时 aftersaleNo、status 为空；复核通过后才生成售后单。
     */
    record AfsResult(
            String aftersaleNo,
            String status,
            Instant nodeDeadlineAt,
            List<String> actions,
            String reviewNo,
            String reviewStatus) {
        static AfsResult of(AftersaleView v) {
            return new AfsResult(v.aftersaleNo(), v.status().name(), v.nodeDeadlineAt(), v.actions(), null, null);
        }

        static AfsResult of(AftersaleAdminApi.ForceRefundResult r) {
            AftersaleView v = r.aftersale();
            return new AfsResult(
                    v == null ? null : v.aftersaleNo(),
                    v == null ? null : v.status().name(),
                    v == null ? null : v.nodeDeadlineAt(),
                    v == null ? List.of() : v.actions(),
                    r.review().reviewNo(),
                    r.review().status());
        }
    }

    /** 强制退款复核记录（迭代 4 #123）。reviewable = 当前员工可复核（待复核且不是发起人）。 */
    record AfsForceRefundReview(
            String reviewNo,
            String orderNo,
            String type,
            List<AfsItemInput> items,
            String reasonCode,
            String description,
            String caseNo,
            AfsMoney amount,
            AfsMoney orderForcedTotal,
            AfsMoney threshold,
            String status,
            String requestedBy,
            Instant requestedAt,
            String reviewedBy,
            Instant reviewedAt,
            String reviewRemark,
            String aftersaleNo,
            boolean reviewable) {
        static AfsForceRefundReview of(AftersaleAdminApi.ForceRefundReviewView v, long viewer) {
            return new AfsForceRefundReview(
                    v.reviewNo(),
                    v.orderNo(),
                    v.type().name(),
                    v.items().stream()
                            .map(i -> new AfsItemInput(
                                    String.valueOf(i.itemId()), qty(i.quantity()), AfsMoney.of(i.amount())))
                            .toList(),
                    v.reasonCode(),
                    v.description(),
                    v.caseNo(),
                    AfsMoney.of(v.amount()),
                    AfsMoney.of(v.orderForcedTotal()),
                    AfsMoney.of(v.threshold()),
                    v.status(),
                    String.valueOf(v.requestedBy()),
                    v.requestedAt(),
                    v.reviewedBy() == null ? null : String.valueOf(v.reviewedBy()),
                    v.reviewedAt(),
                    v.reviewRemark(),
                    v.aftersaleNo(),
                    "PENDING".equals(v.status()) && v.requestedBy() != viewer);
        }
    }

    record AfsForceRefundReviewRequest(Boolean approved, String remark) {}

    record AfsSummary(
            String aftersaleNo,
            String orderNo,
            String type,
            String status,
            String initiator,
            String reasonCode,
            AfsMoney applyAmount,
            AfsMoney refundTotal,
            String refundStatus,
            String firstItemTitle,
            Instant createdAt,
            Instant nodeDeadlineAt,
            boolean policyIn,
            String riskFlag,
            String sellerId) {
        static AfsSummary of(AftersaleSummaryView v) {
            return new AfsSummary(
                    v.aftersaleNo(),
                    v.orderNo(),
                    v.type().name(),
                    v.status().name(),
                    v.initiator().name(),
                    v.reasonCode(),
                    AfsMoney.of(v.applyAmount()),
                    AfsMoney.of(v.refundTotal()),
                    v.refundStatus() == null ? null : v.refundStatus().name(),
                    v.firstItemTitle(),
                    v.createdAt(),
                    v.nodeDeadlineAt(),
                    v.policyIn(),
                    v.riskFlag(),
                    String.valueOf(v.sellerId()));
        }
    }

    record AfsPage(List<AfsSummary> items, long total, int page, int size) {}

    record AfsSplit(String itemId, String component, String sourceId, String bearer, AfsMoney amount) {
        static AfsSplit of(RefundSplit s) {
            return new AfsSplit(
                    String.valueOf(s.itemId()),
                    s.component().name(),
                    s.sourceId(),
                    s.bearer(),
                    AfsMoney.of(s.amount()));
        }
    }

    record AfsItem(
            String itemId,
            String offerId,
            String title,
            String itemType,
            String quantity,
            AfsMoney maxRefundable,
            AfsMoney applyAmount,
            AfsMoney approvedAmount,
            AfsMoney inspectedAmount,
            List<AfsSplit> splits) {}

    record AfsGift(
            String giftItemId, String title, String quantity, AfsMoney deductValue, String handling, String result) {}

    record AfsShipment(
            String method,
            String carrierCode,
            String trackingNo,
            String labelUrl,
            AfsMoney labelFee,
            Instant shipBy,
            Instant shippedAt,
            Instant signedAt,
            String inspectResult,
            String inspectRemark,
            String labelIssue,
            String trackException) {
        static AfsShipment of(ReturnShipmentView v) {
            return v == null
                    ? null
                    : new AfsShipment(
                            v.method().name(),
                            v.carrierCode(),
                            v.trackingNo(),
                            v.labelUrl(),
                            AfsMoney.of(v.labelFee()),
                            v.shipBy(),
                            v.shippedAt(),
                            v.signedAt(),
                            v.inspectResult() == null ? null : v.inspectResult().name(),
                            v.inspectRemark(),
                            v.labelIssue(),
                            v.trackException());
        }
    }

    record AfsLog(
            String actorType,
            String action,
            String content,
            AfsMoney proposedAmount,
            List<String> evidenceUrls,
            Instant at) {
        static AfsLog of(LogView l) {
            return new AfsLog(
                    l.actorType().name(),
                    l.action().name(),
                    l.content(),
                    AfsMoney.of(l.proposedAmount()),
                    l.evidenceUrls(),
                    l.at());
        }
    }

    record AfsDetail(
            AfsSummary summary,
            String systemTrigger,
            String responsibility,
            String description,
            List<AfsItem> items,
            List<AfsGift> gifts,
            AfsMoney refundFreight,
            AfsMoney sellerBorneFreight,
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            String refundNo,
            String caseNo,
            AfsShipment returnShipment,
            List<AfsLog> timeline,
            List<String> actions) {
        static AfsDetail of(AftersaleDetailView d) {
            return new AfsDetail(
                    AfsSummary.of(d.summary()),
                    d.systemTrigger() == null ? null : d.systemTrigger().name(),
                    d.responsibility().name(),
                    d.description(),
                    d.items().stream()
                            .map(i -> new AfsItem(
                                    String.valueOf(i.itemId()),
                                    String.valueOf(i.offerId()),
                                    i.title(),
                                    i.itemType().name(),
                                    qty(i.quantity()),
                                    AfsMoney.of(i.maxRefundable()),
                                    AfsMoney.of(i.applyAmount()),
                                    AfsMoney.of(i.approvedAmount()),
                                    AfsMoney.of(i.inspectedAmount()),
                                    i.splits().stream().map(AfsSplit::of).toList()))
                            .toList(),
                    d.gifts().stream()
                            .map(g -> new AfsGift(
                                    String.valueOf(g.giftItemId()),
                                    g.title(),
                                    qty(g.quantity()),
                                    AfsMoney.of(g.deductValue()),
                                    g.handling().name(),
                                    g.result().name()))
                            .toList(),
                    AfsMoney.of(d.refundFreight()),
                    AfsMoney.of(d.sellerBorneFreight()),
                    AfsMoney.of(d.returnLabelFee()),
                    AfsMoney.of(d.giftDeduction()),
                    d.refundNo(),
                    d.caseNo(),
                    AfsShipment.of(d.returnShipment()),
                    d.timeline().stream().map(AfsLog::of).toList(),
                    d.actions());
        }
    }

    record AfsItemAmount(String itemId, AfsMoney amount) {}

    record AfsPreviewRequest(List<AfsItemAmount> approvedItems, AfsMoney refundFreight) {}

    record AfsPreviewLine(
            String itemId,
            String quantity,
            AfsMoney maxByQuantity,
            AfsMoney lineBalance,
            AfsMoney approved,
            List<AfsSplit> splits,
            String violation) {}

    record AfsPreview(
            String aftersaleNo,
            List<AfsPreviewLine> lines,
            AfsMoney refundFreight,
            AfsMoney freightBalance,
            List<AfsSplit> freightSplits,
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            AfsMoney refundTotal,
            boolean valid) {}

    record AfsApproveRequest(
            List<AfsItemAmount> approvedItems,
            AfsMoney refundFreight,
            String returnMethod,
            String returnWarehouseId,
            Boolean reshipWithReturn) {}

    record AfsRejectRequest(String reason, List<String> evidenceFileKeys) {}

    record AfsNegotiateRequest(String message, AfsMoney proposedAmount, Boolean internalNote) {}

    record AfsInspectRequest(
            String result,
            String remark,
            List<String> evidenceFileKeys,
            List<String> restockItemIds,
            Map<String, Boolean> giftReturned,
            Map<String, AfsMoney> inspectedAmounts) {}

    record AfsItemInput(String itemId, String quantity, AfsMoney amount) {}

    record AfsSellerRefundRequest(String orderNo, List<AfsItemInput> items, String reasonCode, String description) {}

    record AfsOnBehalfRequest(
            String orderNo,
            String type,
            List<AfsItemInput> items,
            String reasonCode,
            String description,
            String caseNo,
            Boolean force) {}

    record AfsTimeoutConfig(String type, String node, int timeoutMinutes, String timeoutAction) {}

    record AfsRefundRisk(String buyerId, String level, boolean abuseListed, int inrCount90d, String refundRate) {
        static AfsRefundRisk of(RiskApi.RefundRiskView v) {
            return new AfsRefundRisk(
                    String.valueOf(v.buyerId()),
                    v.level(),
                    v.abuseListed(),
                    v.inrCount90d(),
                    v.refundRate() == null ? "0" : v.refundRate().toPlainString());
        }
    }

    record AfsRefundAbuseRequest(String status, String reason) {}

    static String requestId(String key) {
        return key == null || key.isBlank() ? UUID.randomUUID().toString() : key;
    }

    static String qty(Quantity q) {
        return q == null ? null : q.value().stripTrailingZeros().toPlainString();
    }

    static Map<Long, Money> amounts(List<AfsItemAmount> in) {
        if (in == null || in.isEmpty()) {
            return null;
        }
        Map<Long, Money> m = new LinkedHashMap<>();
        for (AfsItemAmount a : in) {
            m.put(
                    id(a.itemId()),
                    a.amount() == null
                            ? Money.zero(SiteContext.currency())
                            : a.amount().toMoney());
        }
        return m;
    }

    static List<ItemAmount> amountList(List<AfsItemAmount> in) {
        Map<Long, Money> m = amounts(in);
        return m == null
                ? null
                : m.entrySet().stream()
                        .map(e -> new ItemAmount(e.getKey(), e.getValue()))
                        .toList();
    }

    static List<ItemApply> items(List<AfsItemInput> in) {
        if (in == null) {
            return List.of();
        }
        return in.stream()
                .map(i -> new ItemApply(
                        id(i.itemId()),
                        quantity(i.quantity()),
                        i.amount() == null ? null : i.amount().toMoney()))
                .toList();
    }

    /** 可选数量：空为 null（按整行）；非数字 400（曾直接 Quantity.of，非法输入落到 500）。 */
    static Quantity quantity(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Quantity.of(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidQuantity"));
        }
    }

    static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v);
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldInvalid", type.getSimpleName()));
        }
    }
}
