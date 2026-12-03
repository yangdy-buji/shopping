package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.domain.CouponCandidate;
import com.yuanyuan.promotion.domain.LineFacts;
import com.yuanyuan.promotion.domain.PromotionRule;
import com.yuanyuan.promotion.domain.ScopeMatcher;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromotionMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 计算所需数据的装载：生效活动、买家券、可领模板与行事实（类目路径、品牌）。生效判定读时进行（状态 + 起止时间）。 */
@Component
class PromotionCatalog {

    private final PromotionMapper promotions;
    private final CouponTemplateMapper templates;
    private final CouponMapper coupons;
    private final OfferInternalApi offers;

    PromotionCatalog(
            PromotionMapper promotions, CouponTemplateMapper templates, CouponMapper coupons, OfferInternalApi offers) {
        this.promotions = promotions;
        this.templates = templates;
        this.coupons = coupons;
        this.offers = offers;
    }

    /** ACTIVE 且 start_at ≤ now < end_at 的满减与包邮活动（买赠不在迭代 3）。 */
    List<PromotionRow> activeRows(Instant now, Collection<Long> sellerIds) {
        if (sellerIds.isEmpty()) {
            return List.of();
        }
        return promotions.selectList(effective(now).in("seller_id", sellerIds));
    }

    /**
     * 单个生效活动（活动商品筛选 PromotionQueryApi.qualifyingScope，变更 iteration-5 #760）：与 {@link #activeRows} 同一生效判定，
     * 未开始、暂停、已结束、不存在或不是满减 / 包邮的返回空。
     */
    java.util.Optional<PromotionRow> activeRow(long promotionId, Instant now) {
        return java.util.Optional.ofNullable(promotions.selectOne(effective(now).eq("id", promotionId)));
    }

    /** 单个生效活动（任何类型，含买赠；活动详情，C4-1b）：ACTIVE 且 start_at ≤ now < end_at。 */
    java.util.Optional<PromotionRow> effectiveAnyType(long promotionId, Instant now) {
        LocalDateTime t = PromoSupport.ldt(now);
        return java.util.Optional.ofNullable(promotions.selectOne(new QueryWrapper<PromotionRow>()
                .eq("id", promotionId)
                .eq("status", "ACTIVE")
                .le("start_at", t)
                .and(w -> w.isNull("end_at").or().gt("end_at", t))));
    }

    /** 生效判定（读时）：ACTIVE 且 start_at ≤ now < end_at 的满减与包邮活动。 */
    private static QueryWrapper<PromotionRow> effective(Instant now) {
        LocalDateTime t = PromoSupport.ldt(now);
        return new QueryWrapper<PromotionRow>()
                .eq("status", "ACTIVE")
                .in("`type`", List.of("ORDER_THRESHOLD", "FREE_SHIPPING"))
                .le("start_at", t)
                .and(w -> w.isNull("end_at").or().gt("end_at", t));
    }

    List<PromotionRule> active(Instant now, Collection<Long> sellerIds) {
        return activeRows(now, sellerIds).stream().map(PromoSupport::rule).toList();
    }

    /** 买家持有的可用与锁定中的券（含被本父单锁定的）。 */
    List<CouponCandidate> buyerCoupons(Long buyerId, Instant now) {
        if (buyerId == null) {
            return List.of();
        }
        List<CouponRow> rows = coupons.selectList(new QueryWrapper<CouponRow>()
                .eq("buyer_id", buyerId)
                .in("status", List.of(CouponStatus.AVAILABLE.name(), CouponStatus.LOCKED.name()))
                .gt("valid_to", PromoSupport.ldt(now))
                .orderByAsc("valid_to")
                .last("LIMIT 200"));
        Map<Long, CouponTemplateRow> tpl =
                templatesById(rows.stream().map(r -> r.templateId).collect(Collectors.toSet()));
        List<CouponCandidate> out = new ArrayList<>();
        for (CouponRow c : rows) {
            CouponTemplateRow t = tpl.get(c.templateId);
            if (t != null) {
                out.add(PromoSupport.candidate(c, t));
            }
        }
        return out;
    }

    Map<Long, CouponTemplateRow> templatesById(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, CouponTemplateRow> out = new HashMap<>();
        templates.selectByIds(ids).forEach(t -> out.put(t.id, t));
        return out;
    }

    /** 可领取的模板：CLAIM、ACTIVE、营销用途、在领取期内、未领完。 */
    List<CouponTemplateRow> claimableTemplates(Instant now) {
        LocalDateTime t = PromoSupport.ldt(now);
        List<CouponTemplateRow> rows = templates.selectList(new QueryWrapper<CouponTemplateRow>()
                .eq("distribution", "CLAIM")
                .eq("status", "ACTIVE")
                .eq("purpose", "MARKETING")
                .and(w -> w.isNull("valid_to").or().gt("valid_to", t))
                .orderByDesc("id")
                .last("LIMIT 100"));
        return rows.stream()
                .filter(r -> r.totalQuantity == null || r.issuedCount < r.totalQuantity)
                .toList();
    }

    /** 买家按模板已持有的券数（含已使用，不含作废）。 */
    Map<Long, Long> heldByTemplate(Long buyerId, Collection<Long> templateIds) {
        if (buyerId == null || templateIds.isEmpty()) {
            return Map.of();
        }
        return coupons
                .selectList(new QueryWrapper<CouponRow>()
                        .select("template_id")
                        .eq("buyer_id", buyerId)
                        .in("template_id", templateIds)
                        .ne("status", "VOIDED"))
                .stream()
                .collect(Collectors.groupingBy(r -> r.templateId, Collectors.counting()));
    }

    /** 只有范围按类目或品牌圈品时才向商品模块补齐类目路径与品牌（交易只传叶子类目，品牌为空）。 */
    Map<String, LineFacts> facts(List<QuoteLine> lines, List<ScopeRule> scopes) {
        if (lines.isEmpty() || scopes.stream().noneMatch(ScopeMatcher::needsFacts)) {
            return Map.of();
        }
        List<Long> productIds = lines.stream()
                .map(QuoteLine::productId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, LineFacts> byProduct = new HashMap<>();
        for (OfferInternalApi.ProductIndexView p : offers.getProductsForIndex(productIds)) {
            byProduct.put(
                    p.productId(),
                    new LineFacts(p.categoryPathIds() == null ? List.of() : p.categoryPathIds(), p.brandId()));
        }
        Map<String, LineFacts> out = new LinkedHashMap<>();
        for (QuoteLine l : lines) {
            LineFacts f = l.productId() == null ? null : byProduct.get(l.productId());
            if (f != null) {
                out.put(l.lineKey(), f);
            }
        }
        return out;
    }

    static Set<Long> sellers(List<QuoteLine> lines) {
        return lines.stream().map(QuoteLine::sellerId).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
