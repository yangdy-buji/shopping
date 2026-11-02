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
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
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
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchMapper;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchRow;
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
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 营销运营（设计“服务接口”PromotionAdminApi）：满减与包邮活动、券模板（含运费券）、发券批次、赔付券、优惠码、作废与统计。
 * 活动的“未开始 / 已结束”按起止时间读时判定（库里只存 DRAFT / ACTIVE / PAUSED / ENDED，视图按时间展示 SCHEDULED / ENDED），不需要状态翻转任务。
 * 带资（bearer = PLATFORM）的营销活动、营销券模板与通用码必须设预算；赔付券（purpose = COMPENSATION）不占营销预算。买赠（GIFT）不在迭代 3。
 */
@Service
public class PromotionAdminService implements PromotionAdminApi {

    /** 一次性码字符集：去掉 0 / O / 1 / I 等易混字符。 */
    static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    static final int ONE_TIME_CODE_LENGTH = 12;
    static final int MAX_CODES_PER_BATCH = 10_000;
    static final long DEFAULT_COMPENSATION_TEMPLATE = 1L;
    static final int MAX_LIST_ISSUE = 10_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final PromotionMapper promotions;
    private final CouponTemplateMapper templates;
    private final CouponMapper coupons;
    private final PromoCodeMapper codes;
    private final PromotionUsageMapper usages;
    private final CouponIssueBatchMapper batches;
    private final CouponIssuer issuer;
    private final IssueBatchRunner runner;
    private final BuyerCouponService buyerCoupons;
    private final IdempotencyStore idempotency;
    private final IdGenerator ids;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Clock clock;

    PromotionAdminService(
            PromotionMapper promotions,
            CouponTemplateMapper templates,
            CouponMapper coupons,
            PromoCodeMapper codes,
            PromotionUsageMapper usages,
            CouponIssueBatchMapper batches,
            CouponIssuer issuer,
            IssueBatchRunner runner,
            BuyerCouponService buyerCoupons,
            IdempotencyStore idempotency,
            IdGenerator ids,
            org.springframework.context.ApplicationEventPublisher events,
            Clock clock) {
        this.promotions = promotions;
        this.templates = templates;
        this.coupons = coupons;
        this.codes = codes;
        this.usages = usages;
        this.batches = batches;
        this.issuer = issuer;
        this.runner = runner;
        this.buyerCoupons = buyerCoupons;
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
        CouponTemplateRow t = id == null ? null : templates.selectById(id);
        if (t == null || (sellerId != null && !sellerId.equals(t.sellerId))) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_NOT_FOUND);
        }
        return t;
    }

    // ---------------------------------------------------------------- 发券

    @Override
    @Transactional
    public IssueBatchView issue(IssueCommand cmd) {
        if (cmd.batchNo() == null || cmd.batchNo().isBlank() || cmd.batchNo().length() > 64) {
            throw invalid("batchNo", "batchNo is required.");
        }
        CouponIssueBatchRow existing = batches.selectById(cmd.batchNo());
        if (existing != null) {
            return batchView(existing);
        }
        CouponTemplateRow t = templateOf(cmd.sellerId(), cmd.templateId());
        if (!TemplateStatus.ACTIVE.name().equals(t.status)
                || CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
            throw new BizException(PromotionError.PROMO_NOT_CLAIMABLE, "Activate the coupon before issuing it.");
        }
        List<Long> buyers;
        String targetType;
        String caseNo = null;
        switch (cmd.target()) {
            case IssueTarget.BuyerList l -> {
                buyers = l.buyerIds() == null
                        ? List.of()
                        : l.buyerIds().stream().distinct().toList();
                targetType = "BUYER_LIST";
            }
            case IssueTarget.Single s -> {
                buyers = s.buyerId() == null ? List.of() : List.of(s.buyerId());
                targetType = "SINGLE";
                caseNo = s.caseNo();
            }
            case IssueTarget.Segment s -> throw invalid("target", "Audience segments are not available yet.");
            case IssueTarget.UploadedFile f ->
                throw invalid("target", "File upload is not available yet; paste buyer IDs.");
        }
        if (buyers.isEmpty() || buyers.size() > MAX_LIST_ISSUE) {
            throw invalid("target", "Provide 1 to 10,000 buyer IDs.");
        }
        LocalDateTime now = now();
        CouponIssueBatchRow b = new CouponIssueBatchRow();
        b.batchNo = cmd.batchNo();
        b.sellerId = t.sellerId;
        b.templateId = t.id;
        b.targetType = targetType;
        b.buyerIds = PromoSupport.write(buyers);
        b.caseNo = caseNo;
        b.notify = cmd.notifyByEmail();
        b.planned = buyers.size();
        b.status = "PENDING";
        b.operatorId = cmd.operatorId() == null ? 0L : cmd.operatorId();
        b.createdAt = now;
        b.updatedAt = now;
        batches.insertIgnore(b);
        if ("SINGLE".equals(targetType)) {
            // 客服单张补发同步执行，结果即时可见
            runner.run(b.batchNo);
        }
        return batchView(batches.selectById(cmd.batchNo()));
    }

    @Override
    public IssueBatchView getIssueBatch(Long sellerId, String batchNo) {
        CouponIssueBatchRow b = batches.selectById(batchNo);
        if (b == null || (sellerId != null && !sellerId.equals(b.sellerId))) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_NOT_FOUND, "Issue batch not found.");
        }
        return batchView(b);
    }

    static IssueBatchView batchView(CouponIssueBatchRow b) {
        return new IssueBatchView(b.batchNo, b.planned, b.issued, b.skipped, b.status);
    }

    @Override
    @Transactional
    public BuyerCouponApi.CouponView issueCompensationCoupon(CompensationCouponCommand cmd) {
        if (cmd.compensationNo() == null || cmd.compensationNo().isBlank() || cmd.buyerId() == null) {
            throw invalid("compensationNo", "compensationNo and buyerId are required.");
        }
        if (cmd.amount() == null || !cmd.amount().isPositive()) {
            throw invalid("amount", "The compensation amount must be positive.");
        }
        String batchNo = "COMP:" + cmd.compensationNo();
        CouponRow existing = coupons.selectOne(
                new QueryWrapper<CouponRow>().eq("issue_batch_no", batchNo).eq("buyer_id", cmd.buyerId()));
        long templateId = cmd.templateId() == null ? DEFAULT_COMPENSATION_TEMPLATE : cmd.templateId();
        CouponTemplateRow t = templates.selectById(templateId);
        if (t == null || !CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_NOT_FOUND, "Compensation coupon template not found.");
        }
        if (existing != null) {
            return buyerCoupons.view(existing, t);
        }
        int days = cmd.validDays() > 0 ? cmd.validDays() : 365;
        try {
            CouponRow c = issuer.issue(new CouponIssuer.Spec(
                    t,
                    cmd.buyerId(),
                    CouponSource.COMPENSATION,
                    null,
                    batchNo,
                    null,
                    cmd.amount().amount(),
                    days,
                    null,
                    null,
                    false,
                    true));
            return buyerCoupons.view(c, t);
        } catch (DuplicateKeyException e) {
            CouponRow again = coupons.selectOne(
                    new QueryWrapper<CouponRow>().eq("issue_batch_no", batchNo).eq("buyer_id", cmd.buyerId()));
            return buyerCoupons.view(again, t);
        }
    }

    // ---------------------------------------------------------------- 优惠码

    @Override
    @Transactional
    public CodeBatchView generateCodes(GenerateCodesCommand cmd) {
        if (cmd.batchNo() == null || cmd.batchNo().isBlank() || cmd.batchNo().length() > 32) {
            throw invalid("batchNo", "batchNo is required (up to 32 characters).");
        }
        CouponTemplateRow t = templateOf(cmd.sellerId(), cmd.templateId());
        if (!Distribution.CODE.name().equals(t.distribution)) {
            throw invalid("templateId", "Choose a coupon distributed by promo code.");
        }
        long existing = codes.selectCount(new QueryWrapper<PromoCodeRow>().eq("batch_no", cmd.batchNo()));
        if (existing > 0) {
            return new CodeBatchView(cmd.batchNo(), (int) existing, downloadUrl(cmd.batchNo()));
        }
        LocalDateTime now = now();
        if (cmd.kind() == CodeKind.PUBLIC) {
            String code = PromoCodeService.normalize(cmd.publicCode());
            if (!code.matches("[A-Z0-9_-]{4,32}")) {
                throw invalid("publicCode", "Use 4 to 32 letters, digits, '-' or '_'.");
            }
            if (cmd.maxRedemptions() == null || cmd.maxRedemptions() <= 0) {
                throw invalid("maxRedemptions", "Set a redemption limit for a public code.");
            }
            if (Bearer.PLATFORM.name().equals(t.bearer)
                    && (cmd.budget() == null || !cmd.budget().isPositive())) {
                throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
            }
            try {
                codes.insert(codeRow(t, code, CodeKind.PUBLIC, cmd, cmd.maxRedemptions(), now));
            } catch (DuplicateKeyException e) {
                throw invalid("publicCode", "This code already exists.");
            }
            return new CodeBatchView(cmd.batchNo(), 1, downloadUrl(cmd.batchNo()));
        }
        int count = cmd.count() == null ? 0 : cmd.count();
        if (count <= 0 || count > MAX_CODES_PER_BATCH) {
            throw invalid("count", "Generate 1 to 10,000 codes.");
        }
        Set<String> batch = new HashSet<>();
        while (batch.size() < count) {
            batch.add(randomCode());
        }
        for (String code : batch) {
            String c = code;
            for (int attempt = 0; ; attempt++) {
                try {
                    codes.insert(codeRow(t, c, CodeKind.ONE_TIME, cmd, 1, now));
                    break;
                } catch (DuplicateKeyException e) {
                    if (attempt >= 5) {
                        throw e;
                    }
                    c = randomCode();
                }
            }
        }
        return new CodeBatchView(cmd.batchNo(), count, downloadUrl(cmd.batchNo()));
    }

    private PromoCodeRow codeRow(
            CouponTemplateRow t, String code, CodeKind kind, GenerateCodesCommand cmd, int max, LocalDateTime now) {
        PromoCodeRow r = new PromoCodeRow();
        r.id = ids.nextId();
        r.templateId = t.id;
        r.sellerId = t.sellerId;
        r.code = code;
        r.kind = kind.name();
        r.batchNo = cmd.batchNo();
        r.maxRedemptions = max;
        r.redeemedCount = 0;
        r.budget = kind == CodeKind.PUBLIC ? PromoSupport.amount(cmd.budget()) : null;
        r.usedAmount = BigDecimal.ZERO;
        r.alerted = 0;
        r.status = "ACTIVE";
        r.createdBy = cmd.operatorId() == null ? 0L : cmd.operatorId();
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        return r;
    }

    static String randomCode() {
        StringBuilder sb = new StringBuilder(ONE_TIME_CODE_LENGTH);
        for (int i = 0; i < ONE_TIME_CODE_LENGTH; i++) {
            sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    static String downloadUrl(String batchNo) {
        return "/api/admin/v1/promotion/code-batches/" + batchNo + "/codes.csv";
    }

    @Override
    @Transactional
    public void disableCode(Long sellerId, Long codeId, Long operatorId) {
        PromoCodeRow r = codeId == null ? null : codes.selectById(codeId);
        if (r == null || (sellerId != null && !sellerId.equals(r.sellerId))) {
            throw new BizException(PromotionError.PROMO_CODE_INVALID, "Promo code not found.");
        }
        codes.disable(codeId, now());
    }

    @Override
    public PageResult<PromoCodeView> listCodes(Long sellerId, Long templateId, PageQuery page) {
        QueryWrapper<PromoCodeRow> w = new QueryWrapper<PromoCodeRow>()
                .eq(sellerId != null, "seller_id", sellerId)
                .eq(templateId != null, "template_id", templateId);
        long total = codes.selectCount(w);
        List<PromoCodeView> items =
                codes.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset())).stream()
                        .map(r -> new PromoCodeView(
                                r.id,
                                r.templateId,
                                r.code,
                                CodeKind.valueOf(r.kind),
                                r.batchNo,
                                r.maxRedemptions,
                                r.redeemedCount,
                                PromoSupport.money(r.budget, "USD"),
                                PromoSupport.money(r.usedAmount, "USD"),
                                r.status))
                        .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public List<String> listBatchCodes(Long sellerId, String batchNo) {
        return codes
                .selectList(new QueryWrapper<PromoCodeRow>()
                        .select("code")
                        .eq("batch_no", batchNo)
                        .eq(sellerId != null, "seller_id", sellerId)
                        .orderByAsc("id")
                        .last("LIMIT " + MAX_CODES_PER_BATCH))
                .stream()
                .map(r -> r.code)
                .toList();
    }

    @Override
    @Transactional
    public void voidCoupon(Long sellerId, Long couponId, String reason, Long operatorId) {
        CouponRow c = couponId == null ? null : coupons.selectById(couponId);
        if (c == null || (sellerId != null && !sellerId.equals(c.sellerId))) {
            throw new BizException(PromotionError.PROMO_COUPON_NOT_FOUND);
        }
        if ("VOIDED".equals(c.status)) {
            return;
        }
        String why = reason == null || reason.isBlank() ? "VOIDED_BY_OPS" : reason.trim();
        if (coupons.voidCoupon(couponId, why.length() > 255 ? why.substring(0, 255) : why, now()) == 0) {
            throw new BizException(PromotionError.PROMO_COUPON_STATE);
        }
    }

    @Override
    public PageResult<BuyerCouponApi.CouponView> listCoupons(
            Long sellerId, Long buyerId, Long templateId, PageQuery page) {
        QueryWrapper<CouponRow> w = new QueryWrapper<CouponRow>()
                .eq(sellerId != null, "seller_id", sellerId)
                .eq(buyerId != null, "buyer_id", buyerId)
                .eq(templateId != null, "template_id", templateId);
        long total = coupons.selectCount(w);
        List<CouponRow> rows =
                coupons.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        Map<Long, CouponTemplateRow> tpl = new java.util.HashMap<>();
        Set<Long> tids = rows.stream().map(r -> r.templateId).collect(Collectors.toSet());
        if (!tids.isEmpty()) {
            templates.selectByIds(tids).forEach(t -> tpl.put(t.id, t));
        }
        List<BuyerCouponApi.CouponView> items = rows.stream()
                .filter(r -> tpl.containsKey(r.templateId))
                .map(r -> buyerCoupons.view(r, tpl.get(r.templateId)))
                .toList();
        return PageResult.of(items, total, page);
    }

    // ---------------------------------------------------------------- 统计

    @Override
    public PromotionStatsView stats(StatsQuery q) {
        Money zero = Money.zero();
        QueryWrapper<PromotionUsageRow> w = new QueryWrapper<PromotionUsageRow>()
                .in("status", List.of("USED", "RETURNED"))
                .eq(q.sellerId() != null, "seller_id", q.sellerId());
        int issued = 0;
        int used = 0;
        Money budgetUsed = zero;
        String refType = q.refType() == null ? "PROMOTION" : q.refType();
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
                        budgetUsed = PromoSupport.money(c.usedAmount, "USD");
                    }
                }
            }
            default -> throw invalid("refType", "refType must be PROMOTION, COUPON_TEMPLATE or PROMO_CODE.");
        }
        // 赔付券成本记为赔付，不进营销统计
        w.and(x -> x.isNull("purpose").or().ne("purpose", "COMPENSATION"));
        ZoneId la = BuyerCouponService.BUSINESS_ZONE;
        if (q.from() != null) {
            w.ge("created_at", PromoSupport.ldt(q.from().atStartOfDay(la).toInstant()));
        }
        if (q.to() != null) {
            w.lt(
                    "created_at",
                    PromoSupport.ldt(q.to().plusDays(1).atStartOfDay(la).toInstant()));
        }
        List<PromotionUsageRow> rows = usages.selectList(w);
        Money discount = zero;
        Money refunded = zero;
        Set<String> orders = new HashSet<>();
        for (PromotionUsageRow u : rows) {
            discount = discount.plus(PromoSupport.money(u.amount, u.currency));
            refunded = refunded.plus(PromoSupport.money(u.refundedAmount, u.currency));
            orders.add(u.parentOrderNo);
        }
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

    static List<Long> parseBuyers(String json) {
        if (json == null) {
            return List.of();
        }
        List<Long> out = new ArrayList<>();
        for (Object o : PromoSupport.JSON.readValue(json, List.class)) {
            out.add(((Number) o).longValue());
        }
        return out;
    }
}
