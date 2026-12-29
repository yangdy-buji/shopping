package com.yuanyuan.promotion.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionAdminApi.CouponTemplateUpsertCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromotionUpsertCommand;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.ValidityType;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 活动与券模板的保存前校验（纯函数，PROMO_RULE_INVALID 带 field 定位字段）。从 {@link PromotionAdminService} 拆出
 * （2026-11-02 review 跟进 D），规则不变：满减 1–5 档、门槛递增且优惠递增；带资（PLATFORM）的营销活动与营销券模板必须设预算。
 */
final class PromotionRules {

    private PromotionRules() {}

    static BizException invalid(String field, MessageText message) {
        return new BizException(PromotionError.PROMO_RULE_INVALID, message, Map.of("field", field));
    }

    /**
     * 校验活动：类型与名称必填，满赠暂不开放、互斥只用于满赠，结束时间须晚于开始。满减 1–5 档，每档门槛大于优惠、门槛不重复且门槛越高优惠越大；
     * 包邮门槛不为负。平台承担的活动必须设正的预算（PROMO_BUDGET_REQUIRED）。
     */
    static void validatePromotion(PromotionUpsertCommand cmd) {
        if (cmd.sellerId() == null || cmd.type() == null) {
            throw invalid("type", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "promotionTypeRequired"));
        }
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw invalid("name", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "nameRequired"));
        }
        if (cmd.type() == PromotionType.GIFT) {
            throw invalid("type", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "giftUnavailable"));
        }
        if (cmd.exclusive()) {
            throw invalid("exclusive", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "exclusiveGiftOnly"));
        }
        if (cmd.startAt() == null || (cmd.endAt() != null && !cmd.endAt().isAfter(cmd.startAt()))) {
            throw invalid("endAt", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "timeRange"));
        }
        if (cmd.type() == PromotionType.ORDER_THRESHOLD) {
            List<Tier> tiers =
                    cmd.thresholdRules() == null ? null : cmd.thresholdRules().tiers();
            if (tiers == null || tiers.isEmpty() || tiers.size() > 5) {
                throw invalid("thresholdRules", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "tierCount"));
            }
            List<Tier> sorted =
                    tiers.stream().sorted(Comparator.comparing(Tier::threshold)).toList();
            Set<BigDecimal> seen = new HashSet<>();
            Money prevDiscount = null;
            for (Tier t : sorted) {
                if (t.threshold() == null
                        || t.discount() == null
                        || !t.discount().isPositive()) {
                    throw invalid(
                            "thresholdRules", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "tierFields"));
                }
                if (!t.threshold().greaterThan(t.discount())) {
                    throw invalid(
                            "thresholdRules", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "tierThreshold"));
                }
                if (!seen.add(t.threshold().amount())) {
                    throw invalid(
                            "thresholdRules", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "tierDuplicate"));
                }
                if (prevDiscount != null && !t.discount().greaterThan(prevDiscount)) {
                    throw invalid(
                            "thresholdRules", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "tierOrder"));
                }
                prevDiscount = t.discount();
            }
        } else {
            FreeShippingRule f = cmd.freeShippingRule();
            if (f == null || f.threshold() == null || f.threshold().isNegative()) {
                throw invalid(
                        "freeShippingRule",
                        MessageText.variant(PromotionError.PROMO_RULE_INVALID, "freeShippingThreshold"));
            }
        }
        Bearer bearer = cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer();
        if (bearer == Bearer.PLATFORM && (cmd.budget() == null || !cmd.budget().isPositive())) {
            throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
        }
    }

    /**
     * 校验券模板：类型与名称必填，营销券必须选发放方式；满减券面额为正且有门槛时门槛须大于面额，折扣券折扣在 (0, 100) 之间且封顶为正，
     * 运费券封顶为正；门槛不为负；有效期（固定区间或领取后 1–3650 天）与总量合法。平台承担的营销券必须设正的预算（PROMO_BUDGET_REQUIRED）。
     */
    static void validateTemplate(CouponTemplateUpsertCommand cmd) {
        if (cmd.sellerId() == null || cmd.type() == null) {
            throw invalid("type", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "couponTypeRequired"));
        }
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw invalid("name", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "nameRequired"));
        }
        CouponPurpose purpose = cmd.purpose() == null ? CouponPurpose.MARKETING : cmd.purpose();
        if (cmd.distribution() == null && purpose == CouponPurpose.MARKETING) {
            throw invalid(
                    "distribution", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "distributionRequired"));
        }
        switch (cmd.type()) {
            case AMOUNT_OFF -> {
                if (cmd.faceValue() == null || !cmd.faceValue().isPositive()) {
                    throw invalid(
                            "faceValue", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "amountRequired"));
                }
            }
            case PERCENT_OFF -> {
                if (cmd.percentOff() == null
                        || cmd.percentOff().signum() <= 0
                        || cmd.percentOff().compareTo(BigDecimal.valueOf(100)) >= 0) {
                    throw invalid("percentOff", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "percentRange"));
                }
                if (cmd.maxDiscount() != null && !cmd.maxDiscount().isPositive()) {
                    throw invalid("maxDiscount", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "maxDiscount"));
                }
            }
            case SHIPPING_OFF -> {
                if (cmd.faceValue() != null && !cmd.faceValue().isPositive()) {
                    throw invalid("faceValue", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "shippingCap"));
                }
            }
        }
        if (cmd.threshold() != null && cmd.threshold().isNegative()) {
            throw invalid("threshold", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "minSpendNegative"));
        }
        if (cmd.type() == CouponType.AMOUNT_OFF
                && cmd.threshold() != null
                && cmd.threshold().isPositive()
                && !cmd.threshold().greaterThan(cmd.faceValue())) {
            throw invalid("threshold", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "minSpendTooLow"));
        }
        CouponValidity v = cmd.validity();
        if (v == null || v.type() == null) {
            throw invalid("validity", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "validityRequired"));
        }
        if (v.type() == ValidityType.FIXED && (v.from() == null || v.to() == null || !v.to().isAfter(v.from()))) {
            throw invalid("validity", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "dateRange"));
        }
        if (v.type() == ValidityType.RELATIVE && (v.days() == null || v.days() <= 0 || v.days() > 3650)) {
            throw invalid("validity", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "validDays"));
        }
        if (cmd.totalQuantity() != null && cmd.totalQuantity() <= 0) {
            throw invalid("totalQuantity", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "totalQuantity"));
        }
        Bearer bearer = cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer();
        if (cmd.crossSeller() && (bearer != Bearer.PLATFORM || cmd.type() == CouponType.SHIPPING_OFF)) {
            throw invalid("crossSeller", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "crossSeller"));
        }
        if (purpose == CouponPurpose.MARKETING
                && bearer == Bearer.PLATFORM
                && (cmd.budget() == null || !cmd.budget().isPositive())) {
            throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
        }
    }
}
