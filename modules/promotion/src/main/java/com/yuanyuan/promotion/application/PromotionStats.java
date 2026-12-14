package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromotionStatsView;
import com.yuanyuan.promotion.api.PromotionAdminApi.StatsQuery;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import com.yuanyuan.promotion.infrastructure.PromotionMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import com.yuanyuan.promotion.infrastructure.PromotionUsageMapper;
import com.yuanyuan.promotion.infrastructure.PromotionUsageRow;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 营销统计（PromotionAdminApi.stats；从 PromotionAdminService 拆出）：按活动 / 券模板 / 优惠码汇总已使用与已返还的占用，
 * 净优惠 = 优惠 − 已退分摊；赔付券成本记为赔付，不进营销统计；日期按站点业务日。
 */
@Component
class PromotionStats {

    private final PromotionMapper promotions;
    private final CouponTemplateMapper templates;
    private final CouponMapper coupons;
    private final PromoCodeMapper codes;
    private final PromotionUsageMapper usages;

    PromotionStats(
            PromotionMapper promotions,
            CouponTemplateMapper templates,
            CouponMapper coupons,
            PromoCodeMapper codes,
            PromotionUsageMapper usages) {
        this.promotions = promotions;
        this.templates = templates;
        this.coupons = coupons;
        this.codes = codes;
        this.usages = usages;
    }

    /**
     * 营销效果统计（按活动、券模板或优惠码，可限卖家与站点业务日区间）：汇总已使用与已退回的使用记录的优惠额、已退额、订单数与退款率，
     * 不含赔付券。券模板另给发放数、已用张数与预算已用，优惠码给核销数与预算已用；未知类型报参数错误。
     */
    public PromotionStatsView stats(StatsQuery q) {
        Money zero = Money.zero(SiteContext.currency());
        QueryWrapper<PromotionUsageRow> w = new QueryWrapper<PromotionUsageRow>()
                .in("status", List.of("USED", "RETURNED"))
                .eq(q.sellerId() != null, "seller_id", q.sellerId());
        String refType = q.refType() == null ? "PROMOTION" : q.refType();
        RefFigures ref = filterByRef(q, refType, w, zero);
        int issued = ref.issued();
        int used = ref.used();
        Money budgetUsed = ref.budgetUsed();
        filterByPurposeAndPeriod(q, w);
        List<PromotionUsageRow> rows = usages.selectList(w);
        UsageTotals totals = totals(rows, zero);
        Money discount = totals.discount();
        Money refunded = totals.refunded();
        Set<String> orders = totals.orders();
        if (!"COUPON_TEMPLATE".equals(refType)) {
            used = orders.size();
        }
        BigDecimal refundRate = discount.isZero()
                ? BigDecimal.ZERO
                : refunded.amount().divide(discount.amount(), 4, java.math.RoundingMode.HALF_UP);
        return new PromotionStatsView(
                orders.size(),
                discount,
                discount.minus(refunded),
                zero,
                zero,
                refundRate,
                issued,
                used,
                budgetUsed,
                0,
                0,
                zero);
    }

    /** 按引用类型统计的发放数、已用张数与预算已用。 */
    private record RefFigures(int issued, int used, Money budgetUsed) {}

    /** 使用记录汇总：优惠额、已退额与涉及的父单。 */
    private record UsageTotals(Money discount, Money refunded, Set<String> orders) {}

    /** 按引用类型（活动 / 券模板 / 优惠码）加筛选条件，并取发放数、已用张数与预算已用；未知类型报参数错误。 */
    private RefFigures filterByRef(StatsQuery q, String refType, QueryWrapper<PromotionUsageRow> w, Money zero) {
        int issued = 0;
        int used = 0;
        Money budgetUsed = zero;
        switch (refType) {
            case "PROMOTION" -> {
                w.eq("ref_type", "PROMOTION").eq(q.refId() != null, "ref_id", q.refId());
                if (q.refId() != null) {
                    PromotionRow r = promotions.selectById(q.refId());
                    budgetUsed = r == null ? zero : PromoSupport.money(r.usedAmount, r.currency);
                }
            }
            case "COUPON_TEMPLATE" -> {
                w.eq("ref_type", "COUPON").eq(q.refId() != null, "template_id", q.refId());
                if (q.refId() != null) {
                    CouponTemplateRow t = templates.selectById(q.refId());
                    if (t != null) {
                        issued = t.issuedCount;
                        budgetUsed = PromoSupport.money(t.usedAmount, t.currency);
                        used = Math.toIntExact(coupons.selectCount(new QueryWrapper<CouponRow>()
                                .eq("template_id", t.id)
                                .eq("status", "USED")));
                    }
                }
            }
            case "PROMO_CODE" -> {
                w.eq("ref_type", "COUPON").eq(q.refId() != null, "code_id", q.refId());
                if (q.refId() != null) {
                    PromoCodeRow c = codes.selectById(q.refId());
                    if (c != null) {
                        issued = c.redeemedCount;
                        budgetUsed = PromoSupport.money(c.usedAmount, SiteContext.currencyCode());
                    }
                }
            }
            default -> throw invalid("refType", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "statsRefType"));
        }
        return new RefFigures(issued, used, budgetUsed);
    }

    /** 排除赔付券，按站点业务日限定起止日期。 */
    private static void filterByPurposeAndPeriod(StatsQuery q, QueryWrapper<PromotionUsageRow> w) {
        // 赔付券成本记为赔付，不进营销统计
        w.and(x -> x.isNull("purpose").or().ne("purpose", "COMPENSATION"));
        ZoneId zone = BuyerCouponService.BUSINESS_ZONE;
        if (q.from() != null) {
            w.ge("created_at", PromoSupport.ldt(q.from().atStartOfDay(zone).toInstant()));
        }
        if (q.to() != null) {
            w.lt(
                    "created_at",
                    PromoSupport.ldt(q.to().plusDays(1).atStartOfDay(zone).toInstant()));
        }
    }

    /** 汇总使用记录的优惠额与已退额，收集涉及的父单。 */
    private static UsageTotals totals(List<PromotionUsageRow> rows, Money zero) {
        Money discount = zero;
        Money refunded = zero;
        Set<String> orders = new HashSet<>();
        for (PromotionUsageRow u : rows) {
            discount = discount.plus(PromoSupport.money(u.amount, u.currency));
            refunded = refunded.plus(PromoSupport.money(u.refundedAmount, u.currency));
            orders.add(u.parentOrderNo);
        }
        return new UsageTotals(discount, refunded, orders);
    }

    private static BizException invalid(String field, MessageText message) {
        return new BizException(PromotionError.PROMO_RULE_INVALID, message, Map.of("field", field));
    }
}
