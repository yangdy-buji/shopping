package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.idempotency.IdempotencyKey;
import com.yuanyuan.common.idempotency.IdempotencyStore;
import com.yuanyuan.events.promotion.PromotionChanged;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.CouponValidity;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.ValidityType;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromotionMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 营销运营（设计“服务接口”PromotionAdminApi）：满减与包邮活动、券模板（含运费券）、发券批次、赔付券、优惠码、作废与统计。
 * 活动的“未开始 / 已结束”按起止时间读时判定（库里只存 DRAFT / ACTIVE / PAUSED / ENDED，视图按时间展示 SCHEDULED / ENDED），不需要状态翻转任务。
 * 带资（bearer = PLATFORM）的营销活动、营销券模板与通用码必须设预算；赔付券（purpose = COMPENSATION）不占营销预算。买赠（GIFT）不在迭代 3。
 */
@Service
public class PromotionAdminService implements PromotionAdminApi {

    private final PromotionMapper promotions;
    private final CouponTemplateMapper templates;
    private final CouponDistributionAdmin distribution;
    private final PromoCodeAdmin promoCodes;
    private final PromotionStats stats;
    private final IdempotencyStore idempotency;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PromotionAdminService(
            PromotionMapper promotions,
            CouponTemplateMapper templates,
            CouponDistributionAdmin distribution,
            PromoCodeAdmin promoCodes,
            PromotionStats stats,
            IdempotencyStore idempotency,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.promotions = promotions;
        this.templates = templates;
        this.distribution = distribution;
        this.promoCodes = promoCodes;
        this.stats = stats;
        this.idempotency = idempotency;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 活动

    @Override
    @Transactional
    public Long savePromotion(PromotionUpsertCommand cmd) {
        return idempotent("savePromotion", cmd.requestId(), () -> doSavePromotion(cmd));
    }

    private Long doSavePromotion(PromotionUpsertCommand cmd) {
        validatePromotion(cmd);
        LocalDateTime now = now();
        Bearer bearer = cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer();
        String rules = PromoSupport.write(
                cmd.type() == PromotionType.ORDER_THRESHOLD ? sorted(cmd.thresholdRules()) : cmd.freeShippingRule());
        if (cmd.id() == null) {
            PromotionRow r = new PromotionRow();
            r.id = ids.nextId();
            r.sellerId = cmd.sellerId();
            r.type = cmd.type().name();
            fillPromotion(r, cmd, rules, bearer);
            r.usedAmount = BigDecimal.ZERO;
            r.giftUsed = 0;
            r.currency = "USD";
            r.priority = 0;
            r.status = PromotionStatus.DRAFT.name();
            r.budgetAlerted = 0;
            r.createdBy = cmd.operatorId() == null ? 0L : cmd.operatorId();
            r.version = 0;
            r.createdAt = now;
            r.updatedAt = now;
            promotions.insert(r);
            return r.id;
        }
        PromotionRow r = promotionOf(cmd.sellerId(), cmd.id());
        if (!r.type.equals(cmd.type().name())) {
            throw invalid("type", "The promotion type cannot be changed.");
        }
        if (PromotionStatus.ACTIVE.name().equals(r.status)
                || PromotionStatus.ENDED.name().equals(r.status)) {
            throw new BizException(PromotionError.PROMO_STATUS_INVALID, "Pause the promotion before editing it.");
        }
        int version = r.version;
        fillPromotion(r, cmd, rules, bearer);
        r.version = version + 1;
        r.updatedAt = now;
        if (promotions.update(r, new QueryWrapper<PromotionRow>().eq("id", r.id).eq("version", version)) == 0) {
            throw new BizException(PromotionError.PROMO_VERSION_CONFLICT);
        }
        return r.id;
    }

    private static void fillPromotion(PromotionRow r, PromotionUpsertCommand cmd, String rules, Bearer bearer) {
        r.name = cmd.name().trim();
        r.scope = PromoSupport.write(cmd.scope() == null ? PromoSupport.ALL : cmd.scope());
        r.rules = rules;
        r.includeSalePrice = cmd.includeSalePrice();
        r.exclusive = false;
        r.startAt = PromoSupport.ldt(cmd.startAt());
        r.endAt = PromoSupport.ldt(cmd.endAt());
        r.budget = PromoSupport.amount(cmd.budget());
        r.giftQuota = null;
        r.bearer = bearer.name();
        r.termsVersion = cmd.termsVersion();
    }

    private static ThresholdRules sorted(ThresholdRules r) {
        return new ThresholdRules(
                r.tiers().stream().sorted(Comparator.comparing(Tier::threshold)).toList());
    }

    static void validatePromotion(PromotionUpsertCommand cmd) {
        if (cmd.sellerId() == null || cmd.type() == null) {
            throw invalid("type", "Promotion type is required.");
        }
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw invalid("name", "Name is required (up to 128 characters).");
        }
        if (cmd.type() == PromotionType.GIFT) {
            throw invalid("type", "Gift-with-purchase promotions are not available yet.");
        }
        if (cmd.exclusive()) {
            throw invalid("exclusive", "Only gift promotions can be exclusive.");
        }
        if (cmd.startAt() == null || (cmd.endAt() != null && !cmd.endAt().isAfter(cmd.startAt()))) {
            throw invalid("endAt", "The end time must be after the start time.");
        }
        if (cmd.type() == PromotionType.ORDER_THRESHOLD) {
            List<Tier> tiers =
                    cmd.thresholdRules() == null ? null : cmd.thresholdRules().tiers();
            if (tiers == null || tiers.isEmpty() || tiers.size() > 5) {
                throw invalid("thresholdRules", "Add 1 to 5 tiers.");
            }
            List<Tier> sorted =
                    tiers.stream().sorted(Comparator.comparing(Tier::threshold)).toList();
            Set<BigDecimal> seen = new HashSet<>();
            Money prevDiscount = null;
            for (Tier t : sorted) {
                if (t.threshold() == null
                        || t.discount() == null
                        || !t.discount().isPositive()) {
                    throw invalid("thresholdRules", "Each tier needs a threshold and a positive discount.");
                }
                if (!t.threshold().greaterThan(t.discount())) {
                    throw invalid("thresholdRules", "Each threshold must be greater than its discount.");
                }
                if (!seen.add(t.threshold().amount())) {
                    throw invalid("thresholdRules", "Tier thresholds must be different.");
                }
                if (prevDiscount != null && !t.discount().greaterThan(prevDiscount)) {
                    throw invalid("thresholdRules", "Higher tiers must give larger discounts.");
                }
                prevDiscount = t.discount();
            }
        } else {
            FreeShippingRule f = cmd.freeShippingRule();
            if (f == null || f.threshold() == null || f.threshold().isNegative()) {
                throw invalid("freeShippingRule", "A free-shipping threshold is required.");
            }
        }
        Bearer bearer = cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer();
        if (bearer == Bearer.PLATFORM && (cmd.budget() == null || !cmd.budget().isPositive())) {
            throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
        }
    }

    @Override
    @Transactional
    public void changePromotionStatus(Long sellerId, Long promotionId, PromotionStatus target, Long operatorId) {
        PromotionRow r = promotionOf(sellerId, promotionId);
        PromotionStatus from = PromotionStatus.valueOf(r.status);
        PromotionStatus to = target == PromotionStatus.SCHEDULED ? PromotionStatus.ACTIVE : target;
        boolean ok = switch (to) {
            case ACTIVE -> from == PromotionStatus.DRAFT || from == PromotionStatus.PAUSED;
            case PAUSED -> from == PromotionStatus.ACTIVE;
            case ENDED -> from != PromotionStatus.ENDED;
            default -> false;
        };
        if (from == to) {
            return;
        }
        if (!ok) {
            throw new BizException(PromotionError.PROMO_STATUS_INVALID);
        }
        if (to == PromotionStatus.ACTIVE && r.endAt != null && !r.endAt.isAfter(now())) {
            throw new BizException(PromotionError.PROMO_STATUS_INVALID, "This promotion has already ended.");
        }
        if (promotions.changeStatus(r.id, r.status, to.name(), r.version, now()) == 0) {
            throw new BizException(PromotionError.PROMO_VERSION_CONFLICT);
        }
        publishChanged(r, displayStatus(to, r, clock.instant()));
    }

    void publishChanged(PromotionRow r, PromotionStatus status) {
        ScopeRule s = PromoSupport.scope(r.scope);
        boolean all = empty(s.categoryIds()) && empty(s.brandIds()) && empty(s.productIds()) && empty(s.offerIds());
        events.publishEvent(new PromotionChanged(
                DomainEvent.newEventId(),
                String.valueOf(r.id),
                clock.instant(),
                r.id,
                r.type,
                status.name(),
                s.productIds() == null ? List.of() : List.copyOf(s.productIds()),
                s.offerIds() == null ? List.of() : List.copyOf(s.offerIds()),
                all,
                s.categoryIds() == null ? List.of() : List.copyOf(s.categoryIds()),
                s.brandIds() == null ? List.of() : List.copyOf(s.brandIds())));
    }

    /** 库内 ACTIVE 按时间展示为 SCHEDULED（未开始）或 ENDED（已过结束时间）。 */
    static PromotionStatus displayStatus(PromotionStatus stored, PromotionRow r, Instant now) {
        if (stored != PromotionStatus.ACTIVE) {
            return stored;
        }
        if (r.startAt != null && now.isBefore(PromoSupport.instant(r.startAt))) {
            return PromotionStatus.SCHEDULED;
        }
        if (r.endAt != null && !now.isBefore(PromoSupport.instant(r.endAt))) {
            return PromotionStatus.ENDED;
        }
        return PromotionStatus.ACTIVE;
    }

    @Override
    public PromotionView getPromotion(Long sellerId, Long promotionId) {
        return view(promotionOf(sellerId, promotionId));
    }

    @Override
    public PageResult<PromotionView> listPromotions(PromotionQuery query, PageQuery page) {
        QueryWrapper<PromotionRow> w = new QueryWrapper<PromotionRow>()
                .eq(query.sellerId() != null, "seller_id", query.sellerId())
                .eq(
                        query.type() != null,
                        "`type`",
                        query.type() == null ? null : query.type().name())
                .like(query.keyword() != null && !query.keyword().isBlank(), "name", query.keyword());
        if (query.status() != null) {
            LocalDateTime now = now();
            switch (query.status()) {
                case SCHEDULED -> w.eq("status", "ACTIVE").gt("start_at", now);
                case ACTIVE ->
                    w.eq("status", "ACTIVE")
                            .le("start_at", now)
                            .and(x -> x.isNull("end_at").or().gt("end_at", now));
                case ENDED ->
                    w.and(x -> x.eq("status", "ENDED")
                            .or(y -> y.eq("status", "ACTIVE").le("end_at", now)));
                default -> w.eq("status", query.status().name());
            }
        }
        long total = promotions.selectCount(w);
        List<PromotionView> items =
                promotions
                        .selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                        .stream()
                        .map(this::view)
                        .toList();
        return PageResult.of(items, total, page);
    }

    private PromotionView view(PromotionRow r) {
        PromotionType type = PromotionType.valueOf(r.type);
        return new PromotionView(
                r.id,
                r.sellerId,
                type,
                r.name,
                PromoSupport.scope(r.scope),
                type == PromotionType.ORDER_THRESHOLD ? PromoSupport.read(r.rules, ThresholdRules.class) : null,
                type == PromotionType.FREE_SHIPPING ? PromoSupport.read(r.rules, FreeShippingRule.class) : null,
                null,
                Boolean.TRUE.equals(r.includeSalePrice),
                Boolean.TRUE.equals(r.exclusive),
                r.giftQuota,
                r.giftUsed,
                r.termsVersion,
                PromoSupport.instant(r.startAt),
                PromoSupport.instant(r.endAt),
                PromoSupport.money(r.budget, r.currency),
                PromoSupport.money(r.usedAmount, r.currency),
                Bearer.valueOf(r.bearer),
                displayStatus(PromotionStatus.valueOf(r.status), r, clock.instant()),
                r.version);
    }

    private PromotionRow promotionOf(Long sellerId, Long id) {
        PromotionRow r = id == null ? null : promotions.selectById(id);
        if (r == null || (sellerId != null && !sellerId.equals(r.sellerId))) {
            throw new BizException(PromotionError.PROMO_PROMOTION_NOT_FOUND);
        }
        return r;
    }

    // ---------------------------------------------------------------- 券模板

    @Override
    @Transactional
    public Long saveTemplate(CouponTemplateUpsertCommand cmd) {
        return idempotent("saveTemplate", cmd.requestId(), () -> doSaveTemplate(cmd));
    }

    private Long doSaveTemplate(CouponTemplateUpsertCommand cmd) {
        validateTemplate(cmd);
        LocalDateTime now = now();
        if (cmd.id() == null) {
            CouponTemplateRow t = new CouponTemplateRow();
            t.id = ids.nextId();
            t.sellerId = cmd.sellerId();
            fillTemplate(t, cmd);
            t.currency = "USD";
            t.issuedCount = 0;
            t.usedAmount = BigDecimal.ZERO;
            t.status = TemplateStatus.DRAFT.name();
            t.budgetAlerted = 0;
            t.createdBy = cmd.operatorId() == null ? 0L : cmd.operatorId();
            t.version = 0;
            t.createdAt = now;
            t.updatedAt = now;
            templates.insert(t);
            return t.id;
        }
        CouponTemplateRow t = templateOf(cmd.sellerId(), cmd.id());
        if (TemplateStatus.ACTIVE.name().equals(t.status)
                || TemplateStatus.ENDED.name().equals(t.status)) {
            throw new BizException(PromotionError.PROMO_STATUS_INVALID, "Pause the coupon before editing it.");
        }
        if (t.issuedCount > 0 && !t.type.equals(cmd.type().name())) {
            throw invalid("type", "The coupon type cannot be changed after coupons were issued.");
        }
        int version = t.version;
        fillTemplate(t, cmd);
        t.version = version + 1;
        t.updatedAt = now;
        if (templates.update(
                        t, new QueryWrapper<CouponTemplateRow>().eq("id", t.id).eq("version", version))
                == 0) {
            throw new BizException(PromotionError.PROMO_VERSION_CONFLICT);
        }
        return t.id;
    }

    private static void fillTemplate(CouponTemplateRow t, CouponTemplateUpsertCommand cmd) {
        CouponPurpose purpose = cmd.purpose() == null ? CouponPurpose.MARKETING : cmd.purpose();
        t.name = cmd.name().trim();
        t.type = cmd.type().name();
        t.faceValue = PromoSupport.amount(cmd.faceValue());
        t.percentOff = cmd.type() == CouponType.PERCENT_OFF ? cmd.percentOff() : null;
        t.maxDiscount = cmd.type() == CouponType.PERCENT_OFF ? PromoSupport.amount(cmd.maxDiscount()) : null;
        t.threshold =
                cmd.threshold() == null ? BigDecimal.ZERO : cmd.threshold().amount();
        t.scope = PromoSupport.write(cmd.scope() == null ? PromoSupport.ALL : cmd.scope());
        CouponValidity v = cmd.validity();
        t.validityType = v.type().name();
        t.validFrom = v.type() == ValidityType.FIXED ? PromoSupport.ldt(v.from()) : null;
        t.validTo = v.type() == ValidityType.FIXED ? PromoSupport.ldt(v.to()) : null;
        t.validDays = v.type() == ValidityType.RELATIVE ? v.days() : null;
        t.totalQuantity = cmd.totalQuantity();
        t.perUserLimit = cmd.perUserLimit() <= 0 ? 1 : cmd.perUserLimit();
        t.distribution = (purpose == CouponPurpose.COMPENSATION ? Distribution.ISSUE : cmd.distribution()).name();
        t.purpose = purpose.name();
        t.audience = PromoSupport.write(cmd.audience());
        t.stackWithThreshold = cmd.stackWithThreshold();
        t.returnOnRefund = cmd.returnOnRefund();
        t.budget = PromoSupport.amount(cmd.budget());
        t.bearer = (cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer()).name();
        t.termsVersion = cmd.termsVersion() == null || cmd.termsVersion().isBlank() ? "v1" : cmd.termsVersion();
    }

    static void validateTemplate(CouponTemplateUpsertCommand cmd) {
        if (cmd.sellerId() == null || cmd.type() == null) {
            throw invalid("type", "Coupon type is required.");
        }
        if (cmd.name() == null || cmd.name().isBlank() || cmd.name().length() > 128) {
            throw invalid("name", "Name is required (up to 128 characters).");
        }
        CouponPurpose purpose = cmd.purpose() == null ? CouponPurpose.MARKETING : cmd.purpose();
        if (cmd.distribution() == null && purpose == CouponPurpose.MARKETING) {
            throw invalid("distribution", "Choose how the coupon is distributed.");
        }
        switch (cmd.type()) {
            case AMOUNT_OFF -> {
                if (cmd.faceValue() == null || !cmd.faceValue().isPositive()) {
                    throw invalid("faceValue", "Enter the coupon amount.");
                }
            }
            case PERCENT_OFF -> {
                if (cmd.percentOff() == null
                        || cmd.percentOff().signum() <= 0
                        || cmd.percentOff().compareTo(BigDecimal.valueOf(100)) >= 0) {
                    throw invalid("percentOff", "The percentage must be between 0 and 100.");
                }
                if (cmd.maxDiscount() != null && !cmd.maxDiscount().isPositive()) {
                    throw invalid("maxDiscount", "The maximum discount must be positive.");
                }
            }
            case SHIPPING_OFF -> {
                if (cmd.faceValue() != null && !cmd.faceValue().isPositive()) {
                    throw invalid("faceValue", "Leave the cap empty for free shipping, or enter a positive cap.");
                }
            }
        }
        if (cmd.threshold() != null && cmd.threshold().isNegative()) {
            throw invalid("threshold", "The minimum spend cannot be negative.");
        }
        if (cmd.type() == CouponType.AMOUNT_OFF
                && cmd.threshold() != null
                && cmd.threshold().isPositive()
                && !cmd.threshold().greaterThan(cmd.faceValue())) {
            throw invalid("threshold", "The minimum spend must be greater than the coupon amount.");
        }
        CouponValidity v = cmd.validity();
        if (v == null || v.type() == null) {
            throw invalid("validity", "Validity is required.");
        }
        if (v.type() == ValidityType.FIXED && (v.from() == null || v.to() == null || !v.to().isAfter(v.from()))) {
            throw invalid("validity", "The end date must be after the start date.");
        }
        if (v.type() == ValidityType.RELATIVE && (v.days() == null || v.days() <= 0 || v.days() > 3650)) {
            throw invalid("validity", "Enter 1 to 3650 days.");
        }
        if (cmd.totalQuantity() != null && cmd.totalQuantity() <= 0) {
            throw invalid("totalQuantity", "Total quantity must be positive.");
        }
        Bearer bearer = cmd.bearer() == null ? Bearer.PLATFORM : cmd.bearer();
        if (purpose == CouponPurpose.MARKETING
                && bearer == Bearer.PLATFORM
                && (cmd.budget() == null || !cmd.budget().isPositive())) {
            throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
        }
    }

    @Override
    @Transactional
    public void changeTemplateStatus(Long sellerId, Long templateId, TemplateStatus target, Long operatorId) {
        CouponTemplateRow t = templateOf(sellerId, templateId);
        TemplateStatus from = TemplateStatus.valueOf(t.status);
        if (from == target) {
            return;
        }
        boolean ok = switch (target) {
            case ACTIVE -> from == TemplateStatus.DRAFT || from == TemplateStatus.PAUSED;
            case PAUSED -> from == TemplateStatus.ACTIVE;
            case ENDED -> true;
            case DRAFT -> false;
        };
        if (!ok) {
            throw new BizException(PromotionError.PROMO_STATUS_INVALID);
        }
        if (templates.changeStatus(t.id, t.status, target.name(), t.version, now()) == 0) {
            throw new BizException(PromotionError.PROMO_VERSION_CONFLICT);
        }
    }

    @Override
    public CouponTemplateView getTemplate(Long sellerId, Long templateId) {
        return templateView(templateOf(sellerId, templateId));
    }

    @Override
    public PageResult<CouponTemplateView> listTemplates(TemplateQuery query, PageQuery page) {
        QueryWrapper<CouponTemplateRow> w = new QueryWrapper<CouponTemplateRow>()
                .eq(query.sellerId() != null, "seller_id", query.sellerId())
                .eq(
                        query.type() != null,
                        "`type`",
                        query.type() == null ? null : query.type().name())
                .eq(
                        query.distribution() != null,
                        "distribution",
                        query.distribution() == null
                                ? null
                                : query.distribution().name())
                .eq(
                        query.status() != null,
                        "status",
                        query.status() == null ? null : query.status().name())
                .like(query.keyword() != null && !query.keyword().isBlank(), "name", query.keyword());
        long total = templates.selectCount(w);
        List<CouponTemplateView> items =
                templates
                        .selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()))
                        .stream()
                        .map(PromotionAdminService::templateView)
                        .toList();
        return PageResult.of(items, total, page);
    }

    static CouponTemplateView templateView(CouponTemplateRow t) {
        ValidityType vt = ValidityType.valueOf(t.validityType);
        return new CouponTemplateView(
                t.id,
                t.sellerId,
                t.name,
                CouponType.valueOf(t.type),
                CouponPurpose.valueOf(t.purpose),
                PromoSupport.money(t.faceValue, t.currency),
                t.percentOff,
                PromoSupport.money(t.maxDiscount, t.currency),
                PromoSupport.money(t.threshold, t.currency),
                PromoSupport.scope(t.scope),
                new CouponValidity(vt, PromoSupport.instant(t.validFrom), PromoSupport.instant(t.validTo), t.validDays),
                t.totalQuantity,
                t.issuedCount,
                t.perUserLimit,
                Distribution.valueOf(t.distribution),
                PromoSupport.audience(t),
                Boolean.TRUE.equals(t.stackWithThreshold),
                Boolean.TRUE.equals(t.returnOnRefund),
                PromoSupport.money(t.budget, t.currency),
                PromoSupport.money(t.usedAmount, t.currency),
                t.termsVersion,
                Bearer.valueOf(t.bearer),
                TemplateStatus.valueOf(t.status),
                t.version);
    }

    CouponTemplateRow templateOf(Long sellerId, Long id) {
        return templateOf(templates, sellerId, id);
    }

    /** 按卖家取券模板（不属于该卖家视为不存在）；发券与优惠码协作类共用。 */
    static CouponTemplateRow templateOf(CouponTemplateMapper templates, Long sellerId, Long id) {
        CouponTemplateRow t = id == null ? null : templates.selectById(id);
        if (t == null || (sellerId != null && !sellerId.equals(t.sellerId))) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_NOT_FOUND);
        }
        return t;
    }

    // ---------------------------------------------------------------- 发券、优惠码、统计（委托协作类，事务边界在本门面）

    @Override
    @Transactional
    public IssueBatchView issue(IssueCommand cmd) {
        return distribution.issue(cmd);
    }

    @Override
    public IssueBatchView getIssueBatch(Long sellerId, String batchNo) {
        return distribution.getIssueBatch(sellerId, batchNo);
    }

    @Override
    @Transactional
    public BuyerCouponApi.CouponView issueCompensationCoupon(CompensationCouponCommand cmd) {
        return distribution.issueCompensationCoupon(cmd);
    }

    @Override
    @Transactional
    public void voidCoupon(Long sellerId, Long couponId, String reason, Long operatorId) {
        distribution.voidCoupon(sellerId, couponId, reason, operatorId);
    }

    @Override
    public PageResult<BuyerCouponApi.CouponView> listCoupons(
            Long sellerId, Long buyerId, Long templateId, PageQuery page) {
        return distribution.listCoupons(sellerId, buyerId, templateId, page);
    }

    @Override
    @Transactional
    public CodeBatchView generateCodes(GenerateCodesCommand cmd) {
        return promoCodes.generateCodes(cmd);
    }

    @Override
    @Transactional
    public void disableCode(Long sellerId, Long codeId, Long operatorId) {
        promoCodes.disableCode(sellerId, codeId, operatorId);
    }

    @Override
    public PageResult<PromoCodeView> listCodes(Long sellerId, Long templateId, PageQuery page) {
        return promoCodes.listCodes(sellerId, templateId, page);
    }

    @Override
    public List<String> listBatchCodes(Long sellerId, String batchNo) {
        return promoCodes.listBatchCodes(sellerId, batchNo);
    }

    @Override
    public PromotionStatsView stats(StatsQuery q) {
        return stats.stats(q);
    }

    // ---------------------------------------------------------------- 共用

    private <T> T idempotent(String endpoint, String requestId, java.util.function.Supplier<T> action) {
        if (requestId == null || requestId.isBlank()) {
            return action.get();
        }
        IdempotencyKey key = new IdempotencyKey(
                "promotion-admin", endpoint, Hashes.sha256Hex(requestId).substring(0, 40));
        IdempotencyStore.Begin begin = idempotency.begin(key, endpoint);
        if (begin instanceof IdempotencyStore.Begin.Completed c) {
            @SuppressWarnings("unchecked")
            T id = (T) Long.valueOf(c.response());
            return id;
        }
        if (begin instanceof IdempotencyStore.Begin.InProgress) {
            throw new BizException(com.yuanyuan.common.CommonError.COMMON_IDEMPOTENCY_IN_PROGRESS);
        }
        try {
            T result = action.get();
            idempotency.complete(key, endpoint, String.valueOf(result));
            return result;
        } catch (RuntimeException e) {
            idempotency.release(key);
            throw e;
        }
    }

    private static BizException invalid(String field, String message) {
        return new BizException(PromotionError.PROMO_RULE_INVALID, message, Map.of("field", field));
    }

    private static boolean empty(java.util.Collection<?> c) {
        return c == null || c.isEmpty();
    }

    private LocalDateTime now() {
        return PromoSupport.ldt(clock.instant());
    }
}
