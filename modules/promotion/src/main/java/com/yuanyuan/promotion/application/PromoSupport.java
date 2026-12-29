package com.yuanyuan.promotion.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.promotion.api.AudienceRule;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.domain.CouponCandidate;
import com.yuanyuan.promotion.domain.PromotionRule;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 模块内部的行映射、JSON 与时间换算（DATETIME(3) UTC，截到毫秒）。 */
final class PromoSupport {

    /** 规则 JSON 缺省的布尔字段按 false 读（迁移播种或历史数据可能只写部分字段）。 */
    static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .build();

    static final ScopeRule ALL = new ScopeRule(null, null, null, null, null, null, null, null, null, false, true);

    private PromoSupport() {}

    static LocalDateTime ldt(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static Money money(BigDecimal amount, String currency) {
        return amount == null
                ? null
                : new Money(amount, Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }

    static BigDecimal amount(Money m) {
        return m == null ? null : m.amount();
    }

    static String write(Object value) {
        return value == null ? null : JSON.writeValueAsString(value);
    }

    static <T> T read(String json, Class<T> type) {
        return json == null || json.isBlank() ? null : JSON.readValue(json, type);
    }

    static List<Map<String, Object>> readList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JSON.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
    }

    static ScopeRule scope(String json) {
        ScopeRule s = read(json, ScopeRule.class);
        return s == null ? ALL : s;
    }

    static PromotionRule rule(PromotionRow r) {
        PromotionType type = PromotionType.valueOf(r.type);
        Money remaining = r.budget == null
                ? null
                : money(r.budget.subtract(r.usedAmount), r.currency).max(money(BigDecimal.ZERO, r.currency));
        return new PromotionRule(
                r.id,
                r.sellerId,
                type,
                r.name,
                scope(r.scope),
                type == PromotionType.ORDER_THRESHOLD ? read(r.rules, ThresholdRules.class) : null,
                type == PromotionType.FREE_SHIPPING ? read(r.rules, FreeShippingRule.class) : null,
                Boolean.TRUE.equals(r.includeSalePrice),
                Bearer.valueOf(r.bearer),
                r.priority == null ? 0 : r.priority,
                r.version == null ? 0 : r.version,
                remaining);
    }

    static Money templateBudgetRemaining(CouponTemplateRow t) {
        if (t.budget == null || CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
            return null;
        }
        return money(t.budget.subtract(t.usedAmount), t.currency).max(money(BigDecimal.ZERO, t.currency));
    }

    /** 已领券（couponId 非空）。 */
    static CouponCandidate candidate(CouponRow c, CouponTemplateRow t) {
        return new CouponCandidate(
                c.id,
                t.id,
                null,
                t.sellerId,
                t.name,
                CouponType.valueOf(t.type),
                money(c.faceValue != null ? c.faceValue : t.faceValue, t.currency),
                t.percentOff,
                money(t.maxDiscount, t.currency),
                money(t.threshold, t.currency),
                scope(t.scope),
                Boolean.TRUE.equals(t.stackWithThreshold),
                Bearer.valueOf(t.bearer),
                CouponPurpose.valueOf(t.purpose),
                instant(c.validFrom),
                instant(c.validTo),
                CouponStatus.valueOf(c.status),
                c.lockedOrderNo,
                t.version == null ? 0 : t.version,
                templateBudgetRemaining(t),
                true,
                Boolean.TRUE.equals(t.crossSeller));
    }

    /** 未领的模板（DISPLAY）或优惠码（codeId 非空）。 */
    static CouponCandidate templateCandidate(CouponTemplateRow t, Long codeId, Money codeBudgetRemaining, Instant now) {
        Instant[] window = window(t, now);
        Money remaining = templateBudgetRemaining(t);
        if (codeBudgetRemaining != null && (remaining == null || codeBudgetRemaining.lessThan(remaining))) {
            remaining = codeBudgetRemaining;
        }
        return new CouponCandidate(
                null,
                t.id,
                codeId,
                t.sellerId,
                t.name,
                CouponType.valueOf(t.type),
                money(t.faceValue, t.currency),
                t.percentOff,
                money(t.maxDiscount, t.currency),
                money(t.threshold, t.currency),
                scope(t.scope),
                Boolean.TRUE.equals(t.stackWithThreshold),
                Bearer.valueOf(t.bearer),
                CouponPurpose.valueOf(t.purpose),
                window[0],
                window[1],
                CouponStatus.AVAILABLE,
                null,
                t.version == null ? 0 : t.version,
                remaining,
                codeId != null,
                Boolean.TRUE.equals(t.crossSeller));
    }

    /** 券的有效期：FIXED 取模板起止；RELATIVE 为 [领取时刻, 领取时刻 + N 天]。 */
    static Instant[] window(CouponTemplateRow t, Instant issuedAt) {
        if ("RELATIVE".equals(t.validityType)) {
            int days = t.validDays == null ? 30 : t.validDays;
            return new Instant[] {issuedAt, issuedAt.plus(days, ChronoUnit.DAYS)};
        }
        return new Instant[] {instant(t.validFrom), instant(t.validTo)};
    }

    static AudienceRule audience(CouponTemplateRow t) {
        return read(t.audience, AudienceRule.class);
    }
}
