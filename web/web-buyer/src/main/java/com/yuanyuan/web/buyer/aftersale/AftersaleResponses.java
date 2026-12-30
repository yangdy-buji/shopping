package com.yuanyuan.web.buyer.aftersale;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleGiftView;
import com.yuanyuan.aftersale.api.AftersaleItemView;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.LogView;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.ReturnAddressView;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.merchant.api.SellerOnboardingApi;
import com.yuanyuan.web.buyer.site.StatusTexts;
import java.time.Instant;
import java.util.List;
import java.util.Map;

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

    record AfsResult(String aftersaleNo, String status, Instant nodeDeadlineAt, List<String> actions) {
        static AfsResult of(AftersaleView v) {
            return new AfsResult(v.aftersaleNo(), v.status().name(), v.nodeDeadlineAt(), v.actions());
        }
    }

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
            String statusText,
            List<String> actions,
            String firstItemImage) {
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
                    StatusTexts.aftersale(v.status().name()),
                    v.actions(),
                    v.firstItemImage());
        }
    }

    record AfsPage(List<AfsSummary> items, long total, int page, int size) {
        static AfsPage of(PageResult<AftersaleSummaryView> r) {
            return new AfsPage(r.items().stream().map(AfsSummary::of).toList(), r.total(), r.page(), r.size());
        }
    }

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
            String image) {
        static AfsItem of(AftersaleItemView v) {
            return new AfsItem(
                    String.valueOf(v.itemId()),
                    String.valueOf(v.offerId()),
                    v.title(),
                    v.itemType().name(),
                    qty(v.quantity()),
                    AfsMoney.of(v.maxRefundable()),
                    AfsMoney.of(v.applyAmount()),
                    AfsMoney.of(v.approvedAmount()),
                    AfsMoney.of(v.inspectedAmount()),
                    v.image());
        }
    }

    record AfsGift(
            String giftItemId, String title, String quantity, AfsMoney deductValue, String handling, String result) {
        static AfsGift of(AftersaleGiftView g) {
            return new AfsGift(
                    String.valueOf(g.giftItemId()),
                    g.title(),
                    qty(g.quantity()),
                    AfsMoney.of(g.deductValue()),
                    g.handling().name(),
                    g.result().name());
        }
    }

    record AfsShipment(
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
            String inspectRemark,
            String labelIssue,
            String trackException,
            String carrierName) {
        /** @param carrierNames 承运商编码到名称；查不到名称时 carrierName 为空，客户端回落编码 */
        static AfsShipment of(ReturnShipmentView v, Map<String, String> carrierNames) {
            return v == null
                    ? null
                    : new AfsShipment(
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
                            v.inspectRemark(),
                            v.labelIssue(),
                            v.trackException(),
                            v.carrierCode() == null ? null : carrierNames.get(v.carrierCode()));
        }
    }

    record AfsLog(
            String actorType,
            String action,
            String content,
            AfsMoney proposedAmount,
            List<String> evidenceUrls,
            Instant at,
            String actionText) {
        static AfsLog of(LogView l) {
            return new AfsLog(
                    l.actorType().name(),
                    l.action().name(),
                    l.content(),
                    AfsMoney.of(l.proposedAmount()),
                    l.evidenceUrls(),
                    l.at(),
                    StatusTexts.aftersaleAction(l.action().name()));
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
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            String caseNo,
            AfsShipment returnShipment,
            List<AfsLog> timeline,
            List<String> actions,
            String refundTo,
            AfsReturnAddress returnAddress) {
        static AfsDetail of(AftersaleDetailView d) {
            return of(d, null, Map.of(), AfsReturnAddress.of(d.returnAddress()));
        }

        /** @param refundTo 退款原路退回的支付方式摘要（如 “PayPal”“Visa •••• 4242”，迭代 5 切片 5E），取自订单的付款方式 */
        static AfsDetail of(
                AftersaleDetailView d,
                String refundTo,
                Map<String, String> carrierNames,
                AfsReturnAddress returnAddress) {
            return new AfsDetail(
                    AfsSummary.of(d.summary()),
                    d.systemTrigger() == null ? null : d.systemTrigger().name(),
                    d.responsibility().name(),
                    d.description(),
                    d.items().stream().map(AfsItem::of).toList(),
                    d.gifts().stream().map(AfsGift::of).toList(),
                    AfsMoney.of(d.refundFreight()),
                    AfsMoney.of(d.returnLabelFee()),
                    AfsMoney.of(d.giftDeduction()),
                    d.caseNo(),
                    AfsShipment.of(d.returnShipment(), carrierNames),
                    d.timeline().stream().map(AfsLog::of).toList(),
                    d.actions(),
                    refundTo,
                    returnAddress);
        }
    }

    /** 自寄退货的收件地址（小程序审计 S3，cn-#60）：只在自寄且等待寄回 / 寄回途中时有值；仓库没登记发货地址时 name 是仓库名、phone 为空。 */
    record AfsReturnAddress(
            String name,
            String phone,
            String country,
            String region,
            String city,
            String district,
            String regionCode,
            String line1,
            String line2,
            String postalCode) {
        static AfsReturnAddress of(ReturnAddressView a) {
            return a == null
                    ? null
                    : new AfsReturnAddress(
                            a.name(),
                            a.phone(),
                            a.country(),
                            a.region(),
                            a.city(),
                            a.district(),
                            a.regionCode(),
                            a.line1(),
                            a.line2(),
                            a.postalCode());
        }

        static AfsReturnAddress of(SellerOnboardingApi.SellerAddress a) {
            return new AfsReturnAddress(
                    a.contactName(),
                    a.phone(),
                    a.country(),
                    a.region(),
                    a.city(),
                    null,
                    null,
                    a.line1(),
                    a.line2(),
                    a.postalCode());
        }

        @Override
        public String toString() {
            return "AfsReturnAddress[region=" + region + ", city=" + city + "]";
        }
    }

    record AfsReason(String code, String name, String responsibility, boolean requireEvidence) {}

    record AfsGiftToReturn(String giftItemId, String title, String quantity, AfsMoney deductIfNotReturned) {}

    record AfsEligibility(
            List<String> allowedTypes,
            List<AfsReason> reasons,
            String maxQuantity,
            AfsMoney maxRefundable,
            Instant deadline,
            String notAllowedReason,
            List<String> returnMethods,
            AfsMoney estimatedLabelFee,
            boolean policyIn,
            List<AfsGiftToReturn> giftsToReturn,
            AfsVirtual virtual,
            List<AfsMoney> refundByQuantity,
            String deadlineKind,
            boolean pickupAddressRequired,
            Integer qualityHours) {
        /**
         * refundByQuantity：第 i 项 = 申请 i + 1 件时的预估可退（后端按件折算，前端只展示，变更 iteration-5 #744）。
         * deadlineKind：RETURN 无理由退货截止、QUALITY 只能按质量问题申请的截止（cn-#64）；没有 deadline 时为 null。
         */
        static AfsEligibility of(AftersaleBuyerApi.EligibilityView v) {
            return new AfsEligibility(
                    v.allowedTypes().stream().map(Enum::name).toList(),
                    v.reasons().stream()
                            .map(r -> new AfsReason(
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
                            .map(g -> new AfsGiftToReturn(
                                    String.valueOf(g.giftItemId()),
                                    g.title(),
                                    qty(g.quantity()),
                                    AfsMoney.of(g.deductIfNotReturned())))
                            .toList(),
                    AfsVirtual.of(v.virtual()),
                    v.refundByQuantity() == null
                            ? List.of()
                            : v.refundByQuantity().stream().map(AfsMoney::of).toList(),
                    v.deadlineKind(),
                    v.pickupAddressRequired(),
                    v.qualityHours());
        }
    }

    /**
     * 虚拟商品可退（迭代 5 切片 5A）：type VOUCHER / CREDENTIAL；maxUses 服务券可退次数、maxQuantity 凭证可退份数；
     * block 为 NON_REFUNDABLE / CREDENTIAL_VIEWED 时可申请但需客服核实。
     */
    record AfsVirtual(String type, boolean refundable, int maxUses, String maxQuantity, AfsMoney amount, String block) {
        static AfsVirtual of(AftersaleBuyerApi.VirtualRefundView v) {
            return v == null
                    ? null
                    : new AfsVirtual(
                            v.type(),
                            v.refundable(),
                            v.maxUses(),
                            qty(v.maxQuantity()),
                            AfsMoney.of(v.amount()),
                            v.block());
        }
    }

    record AfsLabel(
            String carrierCode, String trackingNo, String labelUrl, String qrCodeUrl, AfsMoney fee, Instant expiresAt) {
        static AfsLabel of(ReturnLabelView v) {
            return v == null
                    ? null
                    : new AfsLabel(
                            v.carrierCode(),
                            v.trackingNo(),
                            v.labelUrl(),
                            v.qrCodeUrl(),
                            AfsMoney.of(v.fee()),
                            v.expiresAt());
        }
    }

    record AfsEscalate(String caseNo) {}

    record AfsUpload(String fileKey, String uploadUrl, Instant expiresAt) {}
}
