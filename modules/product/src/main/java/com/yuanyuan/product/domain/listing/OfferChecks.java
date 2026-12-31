package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.CONDITIONS;
import static com.yuanyuan.product.domain.listing.ListingValidator.DELIVERY_MODES;
import static com.yuanyuan.product.domain.listing.ListingValidator.FULFILLMENT_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.SERVICE_MODES;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.VirtualConfig;
import com.yuanyuan.product.api.ReturnExemptReason;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.domain.listing.ListingDocument.Offer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** listing-md/v1 offer 与服务选项校验（自 ListingValidator 拆分）。 */
final class OfferChecks extends ListingCheck {

    OfferChecks(ListingCheck context) {
        super(context);
    }

    /**
     * 校验发品文档的 offer 段并规范化（缺 offer 段时记必填并返回 null）：成色（缺省 NEW）、履约类型、配送方式取枚举，保修条款须是本店可用的，
     * 类目没有默认退货政策时 returnPolicy 必填且天数 1–365，标题后缀不超过 128 字且不含价格或促销词；服务券与数字凭证的履约配置按后台同一套
     * 规则校验，实物商品丢弃履约配置。问题都记入 issues，返回规范化后的 offer。
     */
    Offer offer() {
        Offer o = doc.offer();
        if (o == null) {
            if (!issues.has(IssueCode.FIELD_TYPE, "offer")) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "offer",
                        "The offer section is required.",
                        "offer: {itemCondition, fulfillmentType, deliveryModes, ...}");
            }
            return null;
        }
        String condition = condition(o);
        String fulfillmentType = fulfillmentType(o);
        List<String> deliveryModes = deliveryModes(o);
        checkWarrantyTerms(o);
        checkReturnPolicy(o);
        checkTitleSuffix(o);
        Map<String, Object> config = fulfillmentConfig(o, fulfillmentType);
        return new Offer(
                condition,
                fulfillmentType,
                deliveryModes,
                o.freightTemplateId(),
                o.warrantyTermsId(),
                o.returnPolicy(),
                o.titleSuffix(),
                config);
    }

    /** 成色：缺省 NEW，须在可选枚举内。 */
    private String condition(Offer o) {
        String condition = o.itemCondition() == null ? "NEW" : o.itemCondition();
        if (!CONDITIONS.contains(condition)) {
            enumError("offer.itemCondition", condition, CONDITIONS);
        }
        return condition;
    }

    /** 履约类型：必填，按别名规范化后须在可选枚举内；返回规范化后的值（缺失时原样返回）。 */
    private String fulfillmentType(Offer o) {
        String fulfillmentType = o.fulfillmentType();
        if (!missing("offer.fulfillmentType", o.fulfillmentType())) {
            fulfillmentType =
                    FulfillmentType.parse(o.fulfillmentType()).map(Enum::name).orElse(o.fulfillmentType());
            if (!FULFILLMENT_TYPES.contains(fulfillmentType)) {
                enumError("offer.fulfillmentType", o.fulfillmentType(), FULFILLMENT_TYPES);
            }
        }
        return fulfillmentType;
    }

    /** 配送方式：逐个按别名规范化并校验枚举。 */
    private List<String> deliveryModes(Offer o) {
        List<String> deliveryModes = new ArrayList<>();
        for (String m : o.deliveryModes()) {
            String mode = DeliveryBy.parse(m).map(Enum::name).orElse(m);
            if (!DELIVERY_MODES.contains(mode)) {
                enumError("offer.deliveryModes", m, DELIVERY_MODES);
            }
            deliveryModes.add(mode);
        }
        return deliveryModes;
    }

    /** 保修条款须是本店可用的。 */
    private void checkWarrantyTerms(Offer o) {
        if (o.warrantyTermsId() != null && !lookups.warrantyTermsUsable(o.warrantyTermsId())) {
            issues.field(
                    IssueCode.ENUM_NOT_ALLOWED,
                    "offer.warrantyTermsId",
                    "Warranty terms " + o.warrantyTermsId() + " don't exist for this merchant.",
                    "an active warrantyTermsId of the shop");
        }
    }

    /** 退货政策：类目没有默认退货政策时必填；写了的话 returnable 必填，可退时天数 1–365。 */
    private void checkReturnPolicy(Offer o) {
        var rp = o.returnPolicy();
        if (category != null && !category.returnPolicyResolvable(rp)) {
            // 与提交转换同一判定：类目没有默认退货政策时必须写，否则提交时 saveOffer 才失败（变更 iteration-5 #793）
            issues.field(
                    IssueCode.FIELD_REQUIRED,
                    "offer.returnPolicy",
                    "This category has no default return policy, so offer.returnPolicy is required.",
                    "{returnable, returnDays, buyerPaysReturnShipping}");
        }
        if (rp != null) {
            if (rp.returnable() == null) {
                issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnable", null, "true or false");
            } else if (rp.returnable()) {
                if (rp.returnDays() == null) {
                    issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnDays", null, "integer 1-365");
                } else if (rp.returnDays() < 1 || rp.returnDays() > 365) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            "offer.returnPolicy.returnDays",
                            "returnDays must be 1-365.",
                            "1-365");
                } else if (SiteContext.chinaSite() && rp.returnDays() < ReturnPolicy.CHINA_MIN_RETURN_DAYS) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            "offer.returnPolicy.returnDays",
                            "Online sales in China must accept returns for at least 7 days.",
                            "7-365");
                }
            } else if (SiteContext.chinaSite()) {
                checkExemptReason(rp.exemptReason());
            }
        }
    }

    /** 中国站不支持七天无理由只能是法定的几类（cn-#167）；生鲜类目的理由由类目默认的时限带出，不用写。 */
    private void checkExemptReason(String reason) {
        List<String> allowed =
                Arrays.stream(ReturnExemptReason.values()).map(Enum::name).toList();
        if (reason == null) {
            if (category == null || !category.hasDefaultReturnPolicy()) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "offer.returnPolicy.exemptReason",
                        "A non-returnable item needs a legal reason.",
                        String.join(", ", allowed));
            }
        } else if (!allowed.contains(reason)) {
            issues.field(
                    IssueCode.ENUM_NOT_ALLOWED,
                    "offer.returnPolicy.exemptReason",
                    "\"" + reason + "\" is not a legal reason to refuse returns.",
                    String.join(", ", allowed));
        }
    }

    /** 标题后缀：不超过 128 字，不含价格或促销词。 */
    private void checkTitleSuffix(Offer o) {
        if (o.titleSuffix() != null) {
            if (o.titleSuffix().length() > 128) {
                tooLong("offer.titleSuffix", 128);
            }
            lookups.contentRules()
                    .priceOrPromo(o.titleSuffix())
                    .forEach(h -> issues.field(
                            h.code(),
                            "offer.titleSuffix",
                            "titleSuffix contains \"" + h.matched() + "\".",
                            "no price or promotion"));
        }
    }

    /** 履约配置：服务券与数字凭证按后台同一套规则校验，实物商品丢弃（返回 null）。 */
    private Map<String, Object> fulfillmentConfig(Offer o, String fulfillmentType) {
        Map<String, Object> config = o.fulfillmentConfig();
        FulfillmentType ft = FulfillmentType.parse(fulfillmentType).orElse(null);
        if (ft != null && ft != FulfillmentType.PHYSICAL) {
            // 服务券 / 数字凭证：履约配置与管理后台同一套校验（迭代 5 切片 5A）
            for (VirtualConfig.Issue i : VirtualConfig.validate(ft, config)) {
                issues.field(
                        "missing".equals(i.variant()) ? IssueCode.FIELD_REQUIRED : IssueCode.FIELD_TYPE,
                        "offer." + i.field(),
                        DefaultMessages.find(i.text()).orElse(null),
                        ft == FulfillmentType.VOUCHER
                                ? "{totalUses, validDays | validTo, allStores | storeIds, maxUsesPerRedemption, refundPolicy}"
                                : "{source: POOL, lowStockThreshold, autoCompleteDays}");
            }
        } else {
            config = null;
        }
        return config;
    }

    /** 与 OfferSellerApi.saveOfferServices 同一口径（切片 U4，变更 iteration-5 #278）：不合法的绑定作为 Issue 打回，不到落库才失败。 */
    void serviceOptions() {
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < doc.serviceOptions().size(); i++) {
            var s = doc.serviceOptions().get(i);
            String p = "serviceOptions[" + i + "]";
            if (!missing(p + ".serviceOfferId", s.serviceOfferId())) {
                if (!seen.add(s.serviceOfferId())) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p + ".serviceOfferId",
                            "Service offer " + s.serviceOfferId() + " is listed more than once.",
                            "each serviceOfferId once");
                } else if (!lookups.serviceOfferUsable(s.serviceOfferId())) {
                    issues.field(
                            IssueCode.ENUM_NOT_ALLOWED,
                            p + ".serviceOfferId",
                            "Service offer " + s.serviceOfferId()
                                    + " doesn't exist or isn't one of your service offers.",
                            "a service offer of your store");
                }
            }
            if (!missing(p + ".mode", s.mode()) && !SERVICE_MODES.contains(s.mode())) {
                enumError(p + ".mode", s.mode(), SERVICE_MODES);
            }
        }
        if (doc.serviceOptions().isEmpty() || doc.offer() == null) {
            return;
        }
        var o = doc.offer();
        boolean physical = o.fulfillmentType() == null
                || FulfillmentType.parse(o.fulfillmentType()).orElse(null) == FulfillmentType.PHYSICAL;
        boolean sellerDelivery =
                o.deliveryModes().stream().anyMatch(m -> DeliveryBy.parse(m).orElse(null) == DeliveryBy.SELLER);
        if (!physical || sellerDelivery) {
            issues.field(
                    IssueCode.ENUM_NOT_ALLOWED,
                    "serviceOptions",
                    "Services can only be added to physical items delivered by the platform.",
                    "offer.fulfillmentType PHYSICAL and offer.deliveryModes [PLATFORM]");
        }
    }
}
