package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleGiftView;
import com.yuanyuan.aftersale.api.AftersaleItemView;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.LogView;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;

/** 买家端售后接口的响应（id 与金额以字符串收发，金额为 {amount, currency}）。 */
final class AftersaleResponses {

    private AftersaleResponses() {}

    record AfsMoney(String amount, String currency) {
        static AfsMoney of(Money m) {
            return m == null
                    ? null
                    : new AfsMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    static String qty(Quantity q) {
        return q == null ? null : q.value().stripTrailingZeros().toPlainString();
    }

    record AftersaleResult(String aftersaleNo, String status, Instant nodeDeadlineAt, List<String> actions) {
        static AftersaleResult of(AftersaleView v) {
            return new AftersaleResult(v.aftersaleNo(), v.status().name(), v.nodeDeadlineAt(), v.actions());
        }
    }

    record SummaryResponse(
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
            boolean policyIn) {
        static SummaryResponse of(AftersaleSummaryView v) {
            return new SummaryResponse(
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
                    v.policyIn());
        }
    }

    record PageResponse(List<SummaryResponse> items, long total, int page, int size) {
        static PageResponse of(PageResult<AftersaleSummaryView> r) {
            return new PageResponse(
                    r.items().stream().map(SummaryResponse::of).toList(), r.total(), r.page(), r.size());
        }
    }

    record SplitResponse(String itemId, String component, String sourceId, String bearer, AfsMoney amount) {
        static SplitResponse of(RefundSplit s) {
            return new SplitResponse(
                    String.valueOf(s.itemId()),
                    s.component().name(),
                    s.sourceId(),
                    s.bearer(),
                    AfsMoney.of(s.amount()));
        }
    }

    record ItemResponse(
            String itemId,
            String offerId,
            String title,
            String itemType,
            String quantity,
            AfsMoney maxRefundable,
            AfsMoney applyAmount,
            AfsMoney approvedAmount,
            AfsMoney inspectedAmount) {
        static ItemResponse of(AftersaleItemView v) {
            return new ItemResponse(
                    String.valueOf(v.itemId()),
                    String.valueOf(v.offerId()),
                    v.title(),
                    v.itemType().name(),
                    qty(v.quantity()),
                    AfsMoney.of(v.maxRefundable()),
                    AfsMoney.of(v.applyAmount()),
                    AfsMoney.of(v.approvedAmount()),
                    AfsMoney.of(v.inspectedAmount()));
        }
    }

    record GiftResponse(
            String giftItemId, String title, String quantity, AfsMoney deductValue, String handling, String result) {
        static GiftResponse of(AftersaleGiftView g) {
            return new GiftResponse(
                    String.valueOf(g.giftItemId()),
                    g.title(),
                    qty(g.quantity()),
                    AfsMoney.of(g.deductValue()),
                    g.handling().name(),
                    g.result().name());
        }
    }

    record ShipmentResponse(
            String method,
            String carrierCode,
            String trackingNo,
            String labelUrl,
            String qrCodeUrl,
            AfsMoney labelFee,
            Instant shipBy,
            Instant shippedAt,
            Instant signedAt,
            String inspectResult,
            String inspectRemark) {
        static ShipmentResponse of(ReturnShipmentView v) {
            return v == null
                    ? null
                    : new ShipmentResponse(
                            v.method().name(),
                            v.carrierCode(),
                            v.trackingNo(),
                            v.labelUrl(),
                            v.qrCodeUrl(),
                            AfsMoney.of(v.labelFee()),
                            v.shipBy(),
                            v.shippedAt(),
                            v.signedAt(),
                            v.inspectResult() == null ? null : v.inspectResult().name(),
                            v.inspectRemark());
        }
    }

    record LogResponse(
            String actorType,
            String action,
            String content,
            AfsMoney proposedAmount,
            List<String> evidenceUrls,
            Instant at) {
        static LogResponse of(LogView l) {
            return new LogResponse(
                    l.actorType().name(),
                    l.action().name(),
                    l.content(),
                    AfsMoney.of(l.proposedAmount()),
                    l.evidenceUrls(),
                    l.at());
        }
    }

    record DetailResponse(
            SummaryResponse summary,
            String systemTrigger,
            String responsibility,
            String description,
            List<ItemResponse> items,
            List<GiftResponse> gifts,
            AfsMoney refundFreight,
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            String caseNo,
            ShipmentResponse returnShipment,
            List<LogResponse> timeline,
            List<String> actions) {
        static DetailResponse of(AftersaleDetailView d) {
            return new DetailResponse(
                    SummaryResponse.of(d.summary()),
                    d.systemTrigger() == null ? null : d.systemTrigger().name(),
                    d.responsibility().name(),
                    d.description(),
                    d.items().stream().map(ItemResponse::of).toList(),
                    d.gifts().stream().map(GiftResponse::of).toList(),
                    AfsMoney.of(d.refundFreight()),
                    AfsMoney.of(d.returnLabelFee()),
                    AfsMoney.of(d.giftDeduction()),
                    d.caseNo(),
                    ShipmentResponse.of(d.returnShipment()),
                    d.timeline().stream().map(LogResponse::of).toList(),
                    d.actions());
        }
    }

    record ReasonResponse(String code, String name, String responsibility, boolean requireEvidence) {}

    record GiftToReturnResponse(String giftItemId, String title, String quantity, AfsMoney deductIfNotReturned) {}

    record EligibilityResponse(
            List<String> allowedTypes,
            List<ReasonResponse> reasons,
            String maxQuantity,
            AfsMoney maxRefundable,
            Instant deadline,
            String notAllowedReason,
            List<String> returnMethods,
            AfsMoney estimatedLabelFee,
            boolean policyIn,
            List<GiftToReturnResponse> giftsToReturn) {
        static EligibilityResponse of(AftersaleBuyerApi.EligibilityView v) {
            return new EligibilityResponse(
                    v.allowedTypes().stream().map(Enum::name).toList(),
                    v.reasons().stream()
                            .map(r -> new ReasonResponse(
                                    r.code(), r.name(), r.responsibility().name(), r.requireEvidence()))
                            .toList(),
                    qty(v.maxQuantity()),
                    AfsMoney.of(v.maxRefundable()),
                    v.deadline(),
                    v.notAllowedReason(),
                    v.returnMethods().stream().map(Enum::name).toList(),
                    AfsMoney.of(v.estimatedLabelFee()),
                    v.policyIn(),
                    v.giftsToReturn().stream()
                            .map(g -> new GiftToReturnResponse(
                                    String.valueOf(g.giftItemId()),
                                    g.title(),
                                    qty(g.quantity()),
                                    AfsMoney.of(g.deductIfNotReturned())))
                            .toList());
        }
    }

    record LabelResponse(
            String carrierCode, String trackingNo, String labelUrl, String qrCodeUrl, AfsMoney fee, Instant expiresAt) {
        static LabelResponse of(ReturnLabelView v) {
            return v == null
                    ? null
                    : new LabelResponse(
                            v.carrierCode(),
                            v.trackingNo(),
                            v.labelUrl(),
                            v.qrCodeUrl(),
                            AfsMoney.of(v.fee()),
                            v.expiresAt());
        }
    }

    record EscalateResponse(String caseNo) {}

    record UploadResponse(String fileKey, String uploadUrl, Instant expiresAt) {}
}
