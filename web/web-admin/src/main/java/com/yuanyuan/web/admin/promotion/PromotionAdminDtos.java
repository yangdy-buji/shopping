package com.yuanyuan.web.admin.promotion;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.promotion.api.AudienceRule;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ValidityType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 营销中心接口的请求与响应（id、金额以字符串收发；金额 {amount, currency}，一期只收 USD、最多 2 位小数）。 */
final class PromotionAdminDtos {

    private static final Pattern AMOUNT = Pattern.compile("^\\d{1,16}(\\.\\d{1,2})?$");

    private PromotionAdminDtos() {}

    record PromoMoney(String amount, String currency) {
        static PromoMoney of(Money m) {
            return m == null
                    ? null
                    : new PromoMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /** 适用范围；集合为空表示不限，排除优先。 */
    record PromoScope(
            List<String> categoryIds,
            List<String> brandIds,
            List<String> productIds,
            List<String> offerIds,
            List<String> excludeProductIds,
            List<String> excludeOfferIds,
            Boolean includeServices,
            java.util.Set<String> tagCodes,
            java.util.Set<String> excludeTagCodes) {

        /** 追加标签圈品前的构造器。 */
        PromoScope(
                List<String> categoryIds,
                List<String> brandIds,
                List<String> productIds,
                List<String> offerIds,
                List<String> excludeProductIds,
                List<String> excludeOfferIds,
                Boolean includeServices) {
            this(
                    categoryIds,
                    brandIds,
                    productIds,
                    offerIds,
                    excludeProductIds,
                    excludeOfferIds,
                    includeServices,
                    null,
                    null);
        }

        static PromoScope of(ScopeRule s) {
            if (s == null) {
                return null;
            }
            return new PromoScope(
                    strings(s.categoryIds()),
                    strings(s.brandIds()),
                    strings(s.productIds()),
                    strings(s.offerIds()),
                    strings(s.excludeProductIds()),
                    strings(s.excludeOfferIds()),
                    s.includeServices(),
                    s.tagCodes(),
                    s.excludeTagCodes());
        }

        ScopeRule toRule() {
            return new ScopeRule(
                    null,
                    ids(categoryIds),
                    ids(brandIds),
                    ids(productIds),
                    ids(offerIds),
                    ids(excludeProductIds),
                    ids(excludeOfferIds),
                    tagCodes,
                    excludeTagCodes,
                    Boolean.TRUE.equals(includeServices),
                    true);
        }
    }

    record PromoTier(PromoMoney threshold, PromoMoney discount) {}

    record PromotionRequest(
            String requestId,
            String type,
            String name,
            PromoScope scope,
            List<PromoTier> tiers,
            PromoMoney freeShippingThreshold,
            List<String> shippingMethods,
            Boolean includeSalePrice,
            Instant startAt,
            Instant endAt,
            PromoMoney budget,
            String bearer,
            String termsVersion) {}

    record PromotionItem(
            String id,
            String type,
            String name,
            PromoScope scope,
            List<PromoTier> tiers,
            PromoMoney freeShippingThreshold,
            List<String> shippingMethods,
            boolean includeSalePrice,
            Instant startAt,
            Instant endAt,
            PromoMoney budget,
            PromoMoney budgetUsed,
            String bearer,
            String termsVersion,
            String status,
            int version) {

        static PromotionItem of(PromotionAdminApi.PromotionView v) {
            List<PromoTier> tiers = v.thresholdRules() == null
                    ? List.of()
                    : v.thresholdRules().tiers().stream()
                            .map(t -> new PromoTier(PromoMoney.of(t.threshold()), PromoMoney.of(t.discount())))
                            .toList();
            return new PromotionItem(
                    String.valueOf(v.id()),
                    v.type().name(),
                    v.name(),
                    PromoScope.of(v.scope()),
                    tiers,
                    v.freeShippingRule() == null
                            ? null
                            : PromoMoney.of(v.freeShippingRule().threshold()),
                    v.freeShippingRule() == null || v.freeShippingRule().shippingMethods() == null
                            ? List.of()
                            : List.copyOf(v.freeShippingRule().shippingMethods()),
                    v.includeSalePrice(),
                    v.startAt(),
                    v.endAt(),
                    PromoMoney.of(v.budget()),
                    PromoMoney.of(v.budgetUsed()),
                    v.bearer().name(),
                    v.termsVersion(),
                    v.status().name(),
                    v.version());
        }
    }

    record PromoTemplateRequest(
            String requestId,
            String name,
            String type,
            String purpose,
            PromoMoney faceValue,
            String percentOff,
            PromoMoney maxDiscount,
            PromoMoney threshold,
            PromoScope scope,
            String validityType,
            Instant validFrom,
            Instant validTo,
            Integer validDays,
            Integer totalQuantity,
            Integer perUserLimit,
            String distribution,
            Boolean newBuyerOnly,
            Boolean stackWithThreshold,
            Boolean returnOnRefund,
            PromoMoney budget,
            String bearer,
            String termsVersion,
            Boolean crossSeller) {

        AudienceRule audience() {
            return Boolean.TRUE.equals(newBuyerOnly) ? new AudienceRule(true, Set.of(), true) : null;
        }

        CouponValidity validity() {
            ValidityType t = validityType == null ? null : ValidityType.valueOf(validityType);
            return t == null ? null : new CouponValidity(t, validFrom, validTo, validDays);
        }
    }

    record PromoTemplateItem(
            String id,
            String name,
            String type,
            String purpose,
            PromoMoney faceValue,
            String percentOff,
            PromoMoney maxDiscount,
            PromoMoney threshold,
            PromoScope scope,
            String validityType,
            Instant validFrom,
            Instant validTo,
            Integer validDays,
            Integer totalQuantity,
            int issuedCount,
            int perUserLimit,
            String distribution,
            boolean newBuyerOnly,
            boolean stackWithThreshold,
            boolean returnOnRefund,
            PromoMoney budget,
            PromoMoney usedAmount,
            String bearer,
            String termsVersion,
            String status,
            int version,
            boolean crossSeller) {

        static PromoTemplateItem of(PromotionAdminApi.CouponTemplateView v) {
            CouponValidity val = v.validity();
            return new PromoTemplateItem(
                    String.valueOf(v.id()),
                    v.name(),
                    v.type().name(),
                    v.purpose().name(),
                    PromoMoney.of(v.faceValue()),
                    v.percentOff() == null
                            ? null
                            : v.percentOff().stripTrailingZeros().toPlainString(),
                    PromoMoney.of(v.maxDiscount()),
                    PromoMoney.of(v.threshold()),
                    PromoScope.of(v.scope()),
                    val == null ? null : val.type().name(),
                    val == null ? null : val.from(),
                    val == null ? null : val.to(),
                    val == null ? null : val.days(),
                    v.totalQuantity(),
                    v.issuedCount(),
                    v.perUserLimit(),
                    v.distribution().name(),
                    v.audience() != null && v.audience().newBuyerOnly(),
                    v.stackWithThreshold(),
                    v.returnOnRefund(),
                    PromoMoney.of(v.budget()),
                    PromoMoney.of(v.usedAmount()),
                    v.bearer().name(),
                    v.termsVersion(),
                    v.status().name(),
                    v.version(),
                    v.crossSeller());
        }
    }

    record PromoStatusRequest(String status) {}

    /** buyerIds 与 buyerId 二选一：名单批量发放或客服单张补发（caseNo 关联工单）。 */
    record PromoIssueRequest(
            String batchNo,
            String templateId,
            List<String> buyerIds,
            String buyerId,
            String caseNo,
            Boolean notifyByEmail,
            /* 上传文件发券：POST /issues/uploads 签发的 fileKey（与 buyerIds / buyerId 三选一，变更 iteration-4 #385） */
            String fileKey) {
        PromoIssueRequest(
                String batchNo,
                String templateId,
                List<String> buyerIds,
                String buyerId,
                String caseNo,
                Boolean notifyByEmail) {
            this(batchNo, templateId, buyerIds, buyerId, caseNo, notifyByEmail, null);
        }
    }

    record PromoIssueBatchItem(String batchNo, int planned, int issued, int skipped, String status) {
        static PromoIssueBatchItem of(PromotionAdminApi.IssueBatchView v) {
            return new PromoIssueBatchItem(v.batchNo(), v.planned(), v.issued(), v.skipped(), v.status());
        }
    }

    record PromoGenerateCodesRequest(
            String batchNo,
            String templateId,
            String kind,
            String publicCode,
            Integer count,
            Integer maxRedemptions,
            PromoMoney budget) {}

    record PromoCodeBatchItem(String batchNo, int count, String downloadUrl) {}

    record PromoCodeItem(
            String id,
            String templateId,
            String code,
            String kind,
            String batchNo,
            Integer maxRedemptions,
            int redeemedCount,
            PromoMoney budget,
            PromoMoney usedAmount,
            String status) {
        static PromoCodeItem of(PromotionAdminApi.PromoCodeView v) {
            return new PromoCodeItem(
                    String.valueOf(v.id()),
                    String.valueOf(v.templateId()),
                    v.code(),
                    v.kind().name(),
                    v.batchNo(),
                    v.maxRedemptions(),
                    v.redeemedCount(),
                    PromoMoney.of(v.budget()),
                    PromoMoney.of(v.usedAmount()),
                    v.status());
        }
    }

    record PromoCouponItem(
            String couponId,
            String templateId,
            String name,
            String type,
            String purpose,
            String source,
            PromoMoney faceValue,
            Instant validTo,
            String status,
            String usedOrderNo) {
        static PromoCouponItem of(BuyerCouponApi.CouponView c) {
            return new PromoCouponItem(
                    String.valueOf(c.couponId()),
                    String.valueOf(c.templateId()),
                    c.name(),
                    c.type().name(),
                    c.purpose().name(),
                    c.source().name(),
                    PromoMoney.of(c.faceValue()),
                    c.validTo(),
                    c.status().name(),
                    c.usedOrderNo());
        }
    }

    record PromoVoidRequest(String reason) {}

    record PromoStatsItem(
            long ordersUsed,
            PromoMoney discountTotal,
            PromoMoney netDiscount,
            String refundRate,
            int issued,
            int used,
            PromoMoney budgetUsed) {
        static PromoStatsItem of(PromotionAdminApi.PromotionStatsView v) {
            return new PromoStatsItem(
                    v.ordersUsed(),
                    PromoMoney.of(v.discountTotal()),
                    PromoMoney.of(v.netDiscount()),
                    v.refundRate().toPlainString(),
                    v.issued(),
                    v.used(),
                    PromoMoney.of(v.budgetUsed()));
        }
    }

    record PromoIdResponse(String id) {}

    // ---------------------------------------------------------------- 解析

    static Money money(PromoMoney m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return null;
        }
        String a = m.amount().trim();
        if (!AMOUNT.matcher(a).matches()
                || (m.currency() != null
                        && !m.currency().isBlank()
                        && !SiteContext.currencyCode().equals(m.currency()))) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidAmountValue", a));
        }
        return Money.of(new BigDecimal(a), SiteContext.currency());
    }

    static BigDecimal decimal(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidNumberValue", s));
        }
    }

    static long id(String s) {
        try {
            long v = Long.parseLong(s);
            if (v <= 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
    }

    static Long optionalId(String s) {
        return s == null || s.isBlank() ? null : id(s);
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.fieldInvalid", field));
        }
    }

    private static Set<Long> ids(List<String> s) {
        if (s == null) {
            return Set.of();
        }
        Set<Long> out = new LinkedHashSet<>();
        s.stream().filter(x -> x != null && !x.isBlank()).forEach(x -> out.add(id(x.trim())));
        return out;
    }

    private static List<String> strings(Set<Long> s) {
        return s == null ? List.of() : s.stream().map(String::valueOf).toList();
    }
}
