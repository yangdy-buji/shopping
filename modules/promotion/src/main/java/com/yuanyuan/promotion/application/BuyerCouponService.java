package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponTab;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.GiftRule;
import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.PromotionQueryApi;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.domain.LineFacts;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import com.yuanyuan.promotion.domain.ScopeMatcher;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家券与活动标签（设计“服务接口”BuyerCouponApi、PromotionQueryApi）：领券中心与详情页可领券、领取（requestId 幂等，每人限领按合并身份）、
 * “我的券”主动兑换优惠码（立即扣减并生成可用券）、我的券三个页签、活动标签（与搜索全量重建同一实现）。
 */
@Service
public class BuyerCouponService implements BuyerCouponApi, PromotionQueryApi {

    static final Duration EXPIRING_SOON = Duration.ofDays(3);
    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    static final DateTimeFormatter DATE_CN = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE);
    static final int MAX_TAG_BATCH = 500;
    static final int OFFER_BATCH = 200;

    private final PromotionCatalog catalog;
    private final CouponIssuer issuer;
    private final CouponMapper coupons;
    private final PromoCodeMapper codes;
    private final PromoCodeService promoCodes;
    private final NewBuyers newBuyers;
    private final OfferInternalApi offers;
    private final RiskApi risk;
    private final Clock clock;

    BuyerCouponService(
            PromotionCatalog catalog,
            CouponIssuer issuer,
            CouponMapper coupons,
            PromoCodeMapper codes,
            PromoCodeService promoCodes,
            NewBuyers newBuyers,
            OfferInternalApi offers,
            RiskApi risk,
            Clock clock) {
        this.catalog = catalog;
        this.issuer = issuer;
        this.coupons = coupons;
        this.codes = codes;
        this.promoCodes = promoCodes;
        this.newBuyers = newBuyers;
        this.offers = offers;
        this.risk = risk;
        this.clock = clock;
    }

    @Override
    public List<ClaimableCouponView> listClaimable(Long buyerId, Long offerId) {
        Instant now = clock.instant();
        List<CouponTemplateRow> templates = catalog.claimableTemplates(now);
        if (offerId != null) {
            QuoteLine line = offerLines(List.of(offerId)).get(offerId);
            if (line == null) {
                return List.of();
            }
            List<ScopeRule> scopes =
                    templates.stream().map(t -> PromoSupport.scope(t.scope)).toList();
            LineFacts facts = catalog.facts(List.of(line), scopes).get(line.lineKey());
            templates = templates.stream()
                    .filter(t -> (Boolean.TRUE.equals(t.crossSeller) || t.sellerId.equals(line.sellerId()))
                            && ScopeMatcher.matches(PromoSupport.scope(t.scope), line, facts))
                    .toList();
        }
        Map<Long, Long> held = catalog.heldByTemplate(
                buyerId, templates.stream().map(t -> t.id).toList());
        Boolean isNew = null;
        List<ClaimableCouponView> out = new ArrayList<>();
        for (CouponTemplateRow t : templates) {
            if (NewBuyers.newBuyerOnly(PromoSupport.audience(t))) {
                if (isNew == null) {
                    isNew = newBuyers.isNew(buyerId);
                }
                if (buyerId != null && !isNew) {
                    continue;
                }
            }
            out.add(new ClaimableCouponView(
                    t.id,
                    t.name,
                    CouponType.valueOf(t.type),
                    PromoSupport.money(t.faceValue, t.currency),
                    t.percentOff,
                    PromoSupport.money(t.maxDiscount, t.currency),
                    PromoSupport.money(t.threshold, t.currency),
                    validityText(t),
                    t.termsVersion,
                    held.getOrDefault(t.id, 0L) > 0));
        }
        return out;
    }

    @Override
    @Transactional
    public CouponView claim(ClaimCommand cmd) {
        CouponRow existing = byRequest(cmd.buyerId(), cmd.requestId());
        if (existing != null) {
            return view(existing, template(existing.templateId));
        }
        Instant now = clock.instant();
        CouponTemplateRow t = template(cmd.templateId());
        if (t == null) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_NOT_FOUND);
        }
        Instant[] window = PromoSupport.window(t, now);
        if (!"CLAIM".equals(t.distribution)
                || !"ACTIVE".equals(t.status)
                || !CouponPurpose.MARKETING.name().equals(t.purpose)
                || (window[1] != null && !now.isBefore(window[1]))
                || (NewBuyers.newBuyerOnly(PromoSupport.audience(t)) && !newBuyers.isNew(cmd.buyerId()))) {
            throw new BizException(PromotionError.PROMO_NOT_CLAIMABLE);
        }
        int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
        if (catalog.heldByTemplate(cmd.buyerId(), List.of(t.id)).getOrDefault(t.id, 0L) >= limit) {
            throw new BizException(PromotionError.PROMO_CLAIM_LIMIT);
        }
        try {
            CouponRow c = issuer.issue(new CouponIssuer.Spec(
                    t,
                    cmd.buyerId(),
                    CouponSource.CLAIM,
                    null,
                    null,
                    cmd.requestId(),
                    null,
                    null,
                    null,
                    cmd.client() == null ? null : cmd.client().deviceId(),
                    true,
                    false));
            return view(c, t);
        } catch (DuplicateKeyException e) {
            CouponRow again = byRequest(cmd.buyerId(), cmd.requestId());
            if (again == null) {
                throw e;
            }
            return view(again, t);
        }
    }

    @Override
    @Transactional
    public CouponView redeemCode(RedeemCodeCommand cmd) {
        CouponRow existing = byRequest(cmd.buyerId(), cmd.requestId());
        if (existing != null) {
            return view(existing, template(existing.templateId));
        }
        Instant now = clock.instant();
        String clientKey = cmd.client() == null ? null : cmd.client().ip();
        if (promoCodes.challengeRequired(cmd.buyerId(), clientKey)
                && (cmd.challengeToken() == null
                        || !risk.verifyChallenge(cmd.requestId(), cmd.challengeToken(), clientKey))) {
            throw new BizException(PromotionError.PROMO_CODE_CHALLENGE_REQUIRED);
        }
        PromoCodeValidator.CodeCheck check = promoCodes.validate(cmd.code(), cmd.buyerId(), clientKey, now);
        if (!check.outcome().valid()) {
            // 营销原因码对应的文案 key（iteration-4 #292）
            throw new BizException(
                    PromotionError.PROMO_CODE_INVALID, check.outcome().text());
        }
        PromoCodeRow code = promoCodes.find(PromoCodeService.normalize(cmd.code()));
        if (codes.redeem(code.id, PromoSupport.ldt(now)) == 0) {
            throw new BizException(
                    PromotionError.PROMO_CODE_INVALID,
                    MessageText.variant(PromotionError.PROMO_CODE_INVALID, "fullyRedeemed"));
        }
        CouponTemplateRow t = template(code.templateId);
        CouponRow c = issuer.issue(new CouponIssuer.Spec(
                t,
                cmd.buyerId(),
                CouponSource.CODE,
                code.id,
                null,
                cmd.requestId(),
                null,
                null,
                null,
                cmd.client() == null ? null : cmd.client().deviceId(),
                true,
                false));
        return view(c, t);
    }

    @Override
    public PageResult<CouponView> myCoupons(Long buyerId, CouponTab tab, PageQuery page) {
        java.time.LocalDateTime now = PromoSupport.ldt(clock.instant());
        CouponTab t = tab == null ? CouponTab.AVAILABLE : tab;
        long total = coupons.selectCount(tabFilter(buyerId, t, now));
        QueryWrapper<CouponRow> q = tabFilter(buyerId, t, now);
        switch (t) {
            case AVAILABLE -> q.orderByAsc("valid_to");
            case USED -> q.orderByDesc("used_at");
            case EXPIRED -> q.orderByDesc("valid_to");
        }
        List<CouponRow> rows =
                coupons.selectList(q.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        Map<Long, CouponTemplateRow> tpl =
                catalog.templatesById(rows.stream().map(r -> r.templateId).collect(Collectors.toSet()));
        List<CouponView> items = rows.stream()
                .filter(r -> tpl.containsKey(r.templateId))
                .map(r -> view(r, tpl.get(r.templateId)))
                .toList();
        return PageResult.of(items, total, page);
    }

    private static QueryWrapper<CouponRow> tabFilter(Long buyerId, CouponTab tab, java.time.LocalDateTime now) {
        QueryWrapper<CouponRow> q = new QueryWrapper<CouponRow>().eq("buyer_id", buyerId);
        return switch (tab) {
            case AVAILABLE ->
                q.in("status", List.of(CouponStatus.AVAILABLE.name(), CouponStatus.LOCKED.name()))
                        .gt("valid_to", now);
            case USED -> q.eq("status", CouponStatus.USED.name());
            case EXPIRED ->
                q.and(w -> w.eq("status", "EXPIRED")
                        .or(x -> x.eq("status", "AVAILABLE").le("valid_to", now)));
        };
    }

    @Override
    public Map<Long, List<PromotionTagView>> promotionTags(List<Long> offerIds) {
        return tagsByOffers(offerIds);
    }

    @Override
    public Map<Long, List<PromotionTagView>> tagsByOffers(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        if (offerIds.size() > MAX_TAG_BATCH) {
            throw new BizException(
                    PromotionError.PROMO_RULE_INVALID,
                    MessageText.variant(PromotionError.PROMO_RULE_INVALID, "offerBatchLimit"));
        }
        Map<Long, QuoteLine> lines = offerLines(offerIds);
        Set<Long> sellers = lines.values().stream().map(QuoteLine::sellerId).collect(Collectors.toSet());
        List<PromotionRow> rows = catalog.activeRows(clock.instant(), sellers);
        List<ScopeRule> scopes =
                rows.stream().map(r -> PromoSupport.scope(r.scope)).toList();
        Map<String, LineFacts> facts = catalog.facts(new ArrayList<>(lines.values()), scopes);
        Map<Long, List<PromotionTagView>> out = new LinkedHashMap<>();
        for (Long offerId : offerIds) {
            QuoteLine l = lines.get(offerId);
            List<PromotionTagView> tags = new ArrayList<>();
            if (l != null) {
                for (PromotionRow r : rows) {
                    ScopeRule scope = PromoSupport.scope(r.scope);
                    if (r.sellerId.equals(l.sellerId())
                            && (Boolean.TRUE.equals(r.includeSalePrice) || !l.salePrice())
                            && ScopeMatcher.matches(scope, l, facts.get(l.lineKey()))) {
                        tags.add(new PromotionTagView(
                                r.id, PromotionType.valueOf(r.type), tagText(r), List.of(), r.termsVersion));
                    }
                }
            }
            out.put(offerId, tags);
        }
        return out;
    }

    @Override
    public java.util.Optional<QualifyingScopeView> qualifyingScope(long promotionId) {
        return catalog.activeRow(promotionId, clock.instant()).map(r -> {
            ScopeRule scope = PromoSupport.scope(r.scope);
            return new QualifyingScopeView(
                    r.id,
                    r.sellerId,
                    PromotionType.valueOf(r.type),
                    tagText(r),
                    Boolean.TRUE.equals(r.includeSalePrice),
                    scope,
                    productsOf(scope.offerIds()),
                    productsOf(scope.excludeOfferIds()));
        });
    }

    @Override
    public java.util.Optional<QualifyingScopeView> couponQualifyingScope(long templateId) {
        CouponTemplateRow t = template(templateId);
        if (t == null || TemplateStatus.DRAFT.name().equals(t.status)) {
            return java.util.Optional.empty();
        }
        ScopeRule scope = PromoSupport.scope(t.scope);
        return java.util.Optional.of(new QualifyingScopeView(
                t.id,
                Boolean.TRUE.equals(t.crossSeller) ? QualifyingScopeView.ALL_SELLERS : t.sellerId,
                null,
                t.name,
                true,
                scope,
                productsOf(scope.offerIds()),
                productsOf(scope.excludeOfferIds())));
    }

    @Override
    public java.util.Optional<CouponDetailView> couponDetail(long buyerId, long couponId) {
        CouponRow c = coupons.selectById(couponId);
        if (c == null || c.buyerId == null || c.buyerId != buyerId) {
            return java.util.Optional.empty();
        }
        CouponTemplateRow t = template(c.templateId);
        if (t == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new CouponDetailView(view(c, t), scopeSummary(PromoSupport.scope(t.scope))));
    }

    /** 适用范围摘要（活动详情与券详情共用）：offer 级范围换算成所属产品；没有任何包含条件即不限商品。 */
    private ScopeSummary scopeSummary(ScopeRule scope) {
        Set<Long> products = new java.util.LinkedHashSet<>(orEmpty(scope.productIds()));
        products.addAll(productsOf(scope.offerIds()));
        Set<Long> excluded = new java.util.LinkedHashSet<>(orEmpty(scope.excludeProductIds()));
        excluded.addAll(productsOf(scope.excludeOfferIds()));
        boolean all = orEmpty(scope.categoryIds()).isEmpty()
                && orEmpty(scope.brandIds()).isEmpty()
                && products.isEmpty()
                && orEmpty(scope.tagCodes()).isEmpty();
        return new ScopeSummary(
                all,
                Set.copyOf(orEmpty(scope.categoryIds())),
                Set.copyOf(orEmpty(scope.brandIds())),
                Set.copyOf(products),
                Set.copyOf(excluded),
                Set.copyOf(orEmpty(scope.fulfillmentTypes())),
                scope.includeServices());
    }

    @Override
    public java.util.Optional<PromotionDetailView> promotionDetail(long promotionId) {
        return catalog.effectiveAnyType(promotionId, clock.instant()).map(r -> {
            ScopeRule scope = PromoSupport.scope(r.scope);
            PromotionType type = PromotionType.valueOf(r.type);
            List<Tier> tiers = List.of();
            FreeShippingRule free = null;
            GiftDetail gift = null;
            switch (type) {
                case ORDER_THRESHOLD -> {
                    ThresholdRules rules = PromoSupport.read(r.rules, ThresholdRules.class);
                    tiers = rules == null || rules.tiers() == null
                            ? List.of()
                            : rules.tiers().stream()
                                    .sorted(java.util.Comparator.comparing(Tier::threshold))
                                    .toList();
                }
                case FREE_SHIPPING -> free = PromoSupport.read(r.rules, FreeShippingRule.class);
                case GIFT -> {
                    GiftRule g = PromoSupport.read(r.rules, GiftRule.class);
                    if (g != null) {
                        gift = new GiftDetail(
                                g.trigger(),
                                g.threshold(),
                                g.repeatable(),
                                g.perOrderMax(),
                                g.chooseCount(),
                                g.perBuyerLimit(),
                                g.pool() == null ? List.of() : List.copyOf(g.pool()),
                                g.returnPolicyText());
                    }
                }
            }
            return new PromotionDetailView(
                    r.id,
                    type,
                    type == PromotionType.GIFT ? giftText(r) : tagText(r),
                    PromoSupport.instant(r.startAt),
                    r.endAt == null ? null : PromoSupport.instant(r.endAt),
                    tiers,
                    free,
                    gift,
                    Boolean.TRUE.equals(r.includeSalePrice),
                    scopeSummary(scope),
                    r.termsVersion);
        });
    }

    private static <T> Set<T> orEmpty(Set<T> s) {
        return s == null ? Set.of() : s;
    }

    /** offer → 所属产品（商品模块批量上限 200，分批）。 */
    private Set<Long> productsOf(Set<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Set.of();
        }
        List<Long> ids = List.copyOf(offerIds);
        Set<Long> out = new java.util.HashSet<>();
        for (int i = 0; i < ids.size(); i += OFFER_BATCH) {
            offers.batchGetOfferSnapshot(ids.subList(i, Math.min(i + OFFER_BATCH, ids.size())))
                    .forEach(o -> out.add(o.productId()));
        }
        return out;
    }

    /**
     * 标签文案按站点：美国站英文 “Save $5 on $50+” / “Free shipping on $35+”；中国站中文 “满¥50减¥5” / “满¥35包邮”（C4-1b，cn-#41）。
     * 货币符号取规则里金额自己的币种。
     */
    static String tagText(PromotionRow r) {
        boolean cn = SiteContext.chinaSite();
        if ("FREE_SHIPPING".equals(r.type)) {
            FreeShippingRule f = PromoSupport.read(r.rules, FreeShippingRule.class);
            if (f == null || f.threshold() == null || f.threshold().isZero()) {
                return cn ? "包邮" : "Free shipping";
            }
            return cn ? "满" + money(f.threshold()) + "包邮" : "Free shipping on " + money(f.threshold()) + "+";
        }
        ThresholdRules rules = PromoSupport.read(r.rules, ThresholdRules.class);
        if (rules == null || rules.tiers() == null || rules.tiers().isEmpty()) {
            return r.name;
        }
        return rules.tiers().stream()
                .sorted(java.util.Comparator.comparing(Tier::threshold))
                .map(t -> cn
                        ? "满" + money(t.threshold()) + "减" + money(t.discount())
                        : "Save " + money(t.discount()) + " on " + money(t.threshold()) + "+")
                .collect(Collectors.joining(cn ? "，" : ", "));
    }

    /** 买赠活动说明（活动详情用）：满额赠 / 买就送 / 买 N 件赠；金额门槛按站点币种。 */
    static String giftText(PromotionRow r) {
        boolean cn = SiteContext.chinaSite();
        GiftRule g = PromoSupport.read(r.rules, GiftRule.class);
        if (g == null || g.trigger() == null || g.threshold() == null) {
            return r.name;
        }
        if (g.trigger() == com.yuanyuan.promotion.api.GiftTrigger.AMOUNT) {
            String m = money(Money.of(g.threshold(), SiteContext.currency()));
            return cn ? "满" + m + "赠" : "Free gift with " + m + "+ purchase";
        }
        int n = g.threshold().intValue();
        if (n <= 1) {
            return cn ? "买就送" : "Free gift with purchase";
        }
        return cn ? "买" + n + "件赠" : "Free gift when you buy " + n;
    }

    /** 金额带货币符号：USD $、CNY ¥，其余前置币种代码；整数去掉 .00。 */
    static String money(Money m) {
        String code = m.currency().getCurrencyCode();
        String symbol = switch (code) {
            case "USD" -> "$";
            case "CNY" -> "¥";
            default -> code + " ";
        };
        return symbol + plain(m);
    }

    private static String plain(Money m) {
        String s = m.toPlainString();
        return s.endsWith(".00") ? s.substring(0, s.length() - 3) : s;
    }

    static String validityText(CouponTemplateRow t) {
        return validityText(t, SiteContext.chinaSite());
    }

    /** 领券中心的有效期说明，按站点语言（中国站中文，cn-#76）。 */
    static String validityText(CouponTemplateRow t, boolean cn) {
        if ("RELATIVE".equals(t.validityType)) {
            int days = t.validDays == null ? 30 : t.validDays;
            return cn ? "领取后 " + days + " 天内有效" : "Valid for " + days + " days after claiming";
        }
        if (t.validTo == null) {
            return cn ? "长期有效" : "No expiration";
        }
        var end = PromoSupport.instant(t.validTo).atZone(BUSINESS_ZONE);
        return cn ? "有效期至 " + DATE_CN.format(end) : "Valid until " + DATE.format(end);
    }

    // ---------------------------------------------------------------- 共用

    CouponView view(CouponRow c, CouponTemplateRow t) {
        Instant now = clock.instant();
        Instant validTo = PromoSupport.instant(c.validTo);
        CouponStatus status = CouponStatus.valueOf(c.status);
        if (status == CouponStatus.AVAILABLE && validTo != null && !now.isBefore(validTo)) {
            status = CouponStatus.EXPIRED;
        }
        boolean soon = status == CouponStatus.AVAILABLE && validTo != null && validTo.isBefore(now.plus(EXPIRING_SOON));
        ScopeRule scope = PromoSupport.scope(t.scope);
        return new CouponView(
                c.id,
                t.id,
                t.name,
                CouponType.valueOf(t.type),
                CouponPurpose.valueOf(t.purpose),
                CouponSource.valueOf(c.source),
                PromoSupport.money(c.faceValue != null ? c.faceValue : t.faceValue, t.currency),
                t.percentOff,
                PromoSupport.money(t.maxDiscount, t.currency),
                PromoSupport.money(t.threshold, t.currency),
                scopeText(scope),
                PromoSupport.instant(c.validFrom),
                validTo,
                status,
                c.usedOrderNo,
                t.termsVersion,
                soon);
    }

    /** 适用范围摘要，按站点语言（中国站中文，cn-#57）。 */
    static String scopeText(ScopeRule s) {
        return scopeText(s, SiteContext.chinaSite());
    }

    static String scopeText(ScopeRule s, boolean cn) {
        boolean all = empty(s.categoryIds())
                && empty(s.brandIds())
                && empty(s.productIds())
                && empty(s.offerIds())
                && empty(s.tagCodes());
        boolean excludes = !empty(s.excludeProductIds()) || !empty(s.excludeOfferIds()) || !empty(s.excludeTagCodes());
        if (all) {
            if (excludes) {
                return cn ? "全场通用（部分商品除外）" : "Sitewide, some exclusions apply";
            }
            return cn ? "全场通用" : "Sitewide";
        }
        return cn ? "指定商品可用" : "Selected items";
    }

    private static boolean empty(java.util.Collection<?> c) {
        return c == null || c.isEmpty();
    }

    private CouponTemplateRow template(Long id) {
        return id == null ? null : catalog.templatesById(List.of(id)).get(id);
    }

    private CouponRow byRequest(Long buyerId, String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        return coupons.selectOne(
                new QueryWrapper<CouponRow>().eq("buyer_id", buyerId).eq("request_id", requestId));
    }

    /** offer → 范围匹配用的行（金额与数量不参与匹配）。 */
    Map<Long, QuoteLine> offerLines(List<Long> offerIds) {
        Map<Long, QuoteLine> out = new LinkedHashMap<>();
        for (OfferSnapshotView o : offers.batchGetOfferSnapshot(offerIds)) {
            out.put(
                    o.offerId(),
                    new QuoteLine(
                            "o:" + o.offerId(),
                            o.sellerId(),
                            o.productId(),
                            o.offerId(),
                            o.categoryId(),
                            null,
                            LineType.GOODS,
                            null,
                            o.fulfillmentType(),
                            false,
                            false,
                            Quantity.ONE,
                            Money.zero(SiteContext.currency()),
                            o.tags() == null ? Set.of() : Set.copyOf(o.tags().keySet())));
        }
        return out;
    }
}
