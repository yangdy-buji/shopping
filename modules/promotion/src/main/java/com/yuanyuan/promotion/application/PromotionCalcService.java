package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.events.promotion.CouponReturned;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.domain.BudgetRef;
import com.yuanyuan.promotion.domain.CouponCandidate;
import com.yuanyuan.promotion.domain.OrderLockStatus;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import com.yuanyuan.promotion.domain.PromotionRule;
import com.yuanyuan.promotion.domain.QuoteEngine;
import com.yuanyuan.promotion.domain.UsageStatus;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.IdentityCounterMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockRow;
import com.yuanyuan.promotion.infrastructure.PromotionRefundMapper;
import com.yuanyuan.promotion.infrastructure.PromotionUsageMapper;
import com.yuanyuan.promotion.infrastructure.PromotionUsageRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 营销计算与占用（设计“与交易的协作”“退款规则”；迭代 3 切片 2 替换迭代 2 空实现）：
 * <ul>
 *   <li>quote：装载生效活动、买家券（DISPLAY 加可领未领的模板）与优惠码候选，交 {@link QuoteEngine} 纯计算</li>
 *   <li>lock：父单级头 promotion_order_lock 负责幂等、墓碑与 getUsage（迭代 2 #56）；首次锁定按命中项写 promotion_usage，
 *       并条件更新预算、券状态、优惠码兑换次数与新客名额，任一失败抛 PROMO_LOCK_FAILED（随交易事务整体回滚）</li>
 *   <li>markUsed / release：占用 LOCKED → USED / RELEASED，券、预算、优惠码、新客名额同事务迁移</li>
 *   <li>onRefund：按售后单号幂等，累加已退分摊；整父单 GOODS 行退完时按模板返还券并发 CouponReturned</li>
 * </ul>
 * 买赠不在迭代 3：dropGift 空操作、checkGiftReturn 恒为无需退赠品（变更 iteration-3 #60）。
 */
@Service
public class PromotionCalcService implements PromotionCalcApi {

    static final Duration TOMBSTONE_TTL = Duration.ofDays(7);
    static final String REF_PROMOTION = QuoteEngine.REF_PROMOTION;
    /** 付款时按支付方式身份复核每人限领与新客名额的计数口径（coupon_claim_identity / new_buyer_quota 的 identity_type）。 */
    static final String PAYMENT_IDENTITY = "PAYMENT";

    private final PromotionCatalog catalog;
    private final PromoCodeValidator promoCodes;
    private final NewBuyers newBuyers;
    private final BudgetLedger budgets;
    private final CouponIssuer issuer;
    private final PromotionOrderLockMapper locks;
    private final PromotionUsageMapper usages;
    private final CouponMapper coupons;
    private final CouponTemplateMapper templates;
    private final PromoCodeMapper codes;
    private final IdentityCounterMapper identities;
    private final PromotionRefundMapper refunds;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    PromotionCalcService(
            PromotionCatalog catalog,
            PromoCodeValidator promoCodes,
            NewBuyers newBuyers,
            BudgetLedger budgets,
            CouponIssuer issuer,
            PromotionOrderLockMapper locks,
            PromotionUsageMapper usages,
            CouponMapper coupons,
            CouponTemplateMapper templates,
            PromoCodeMapper codes,
            IdentityCounterMapper identities,
            PromotionRefundMapper refunds,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.catalog = catalog;
        this.promoCodes = promoCodes;
        this.newBuyers = newBuyers;
        this.budgets = budgets;
        this.issuer = issuer;
        this.locks = locks;
        this.usages = usages;
        this.coupons = coupons;
        this.templates = templates;
        this.codes = codes;
        this.identities = identities;
        this.refunds = refunds;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    /** 一次计算及其输入（lock 需要候选与活动来写占用）。 */
    record Computation(QuoteResult result, List<PromotionRule> promotions, List<CouponCandidate> coupons) {}

    @Override
    public QuoteResult quote(QuoteRequest request) {
        return compute(request, null).result();
    }

    /**
     * 一次优惠计算：取生效中的活动与买家可用的券（新客专享券只在买家仍是新客时参与，新客判定一次计算只查一次）；展示模式另加买家还没领的
     * 可领模板；带优惠码时校验并作为候选。连同商品与运费、范围事实交给 {@link QuoteEngine#quote} 求最优组合，返回结果与参与的活动和券。
     */
    Computation compute(QuoteRequest req, String ownOrderNo) {
        Instant now = req.at() == null ? clock.instant() : req.at();
        Currency currency = Currency.getInstance(req.currency() == null ? SiteContext.currencyCode() : req.currency());
        List<QuoteLine> lines = req.lines() == null ? List.of() : req.lines();
        List<PromotionRule> promotions = catalog.active(now, PromotionCatalog.sellers(lines));
        List<CouponCandidate> candidates = new ArrayList<>();
        boolean isNew = false;
        boolean newChecked = false;
        List<CouponCandidate> held = catalog.buyerCoupons(req.buyerId(), now);
        Map<Long, CouponTemplateRow> heldTemplates = catalog.templatesById(
                held.stream().map(CouponCandidate::templateId).collect(java.util.stream.Collectors.toSet()));
        for (CouponCandidate c : held) {
            CouponTemplateRow t = heldTemplates.get(c.templateId());
            if (t != null && NewBuyers.newBuyerOnly(PromoSupport.audience(t)) && c.lockedOrderNo() == null) {
                if (!newChecked) {
                    isNew = newBuyers.isNew(req.buyerId());
                    newChecked = true;
                }
                if (!isNew) {
                    continue;
                }
            }
            candidates.add(c);
        }
        if (req.mode() == QuoteMode.DISPLAY) {
            List<CouponTemplateRow> claimable = catalog.claimableTemplates(now);
            Map<Long, Long> heldCount = catalog.heldByTemplate(
                    req.buyerId(), claimable.stream().map(t -> t.id).toList());
            for (CouponTemplateRow t : claimable) {
                if (heldCount.getOrDefault(t.id, 0L) > 0) {
                    continue;
                }
                boolean newOnly = NewBuyers.newBuyerOnly(PromoSupport.audience(t));
                if (newOnly && !newChecked) {
                    // 新客判定跨模块查询用户生命周期：一次计算只查一次（此前每个新客模板各查一次）
                    isNew = newBuyers.isNew(req.buyerId());
                    newChecked = true;
                }
                if (!newOnly || isNew) {
                    candidates.add(PromoSupport.templateCandidate(t, null, null, now));
                }
            }
        }
        PromoCodeOutcome outcome = null;
        CouponCandidate codeCandidate = null;
        if (req.promoCode() != null && !req.promoCode().isBlank()) {
            String clientKey = req.client() == null
                    ? null
                    : Objects.toString(req.client().deviceId(), "") + "|"
                            + Objects.toString(req.client().ip(), "");
            PromoCodeValidator.CodeCheck check = promoCodes.validate(req.promoCode(), req.buyerId(), clientKey, now);
            outcome = check.outcome();
            codeCandidate = check.candidate();
            if (codeCandidate != null) {
                candidates.add(codeCandidate);
            }
        }
        List<ScopeRule> scopes = new ArrayList<>();
        promotions.forEach(p -> scopes.add(p.scope()));
        candidates.forEach(c -> scopes.add(c.scope()));
        QuoteEngine.Input in = new QuoteEngine.Input(
                req.mode(),
                now,
                ownOrderNo,
                currency,
                lines,
                req.freights(),
                catalog.facts(lines, scopes),
                promotions,
                candidates,
                codeCandidate,
                req.selection(),
                outcome,
                UUID.randomUUID().toString());
        return new Computation(QuoteEngine.quote(in), promotions, candidates);
    }

    // ---------------------------------------------------------------- 锁定

    @Override
    @Transactional
    public QuoteResult lock(LockCommand command) {
        String no = command.parentOrderNo();
        QuoteRequest req = command.request();
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        PromotionOrderLockRow existing = locks.find(no);
        if (existing != null && !OrderLockStatus.isReleased(existing.status)) {
            return compute(req, no).result();
        }
        if (existing != null && tombstoneActive(existing, now)) {
            throw new BizException(PromotionError.PROMO_ORDER_ABORTED);
        }
        Computation c = compute(req, no);
        QuoteResult result = c.result();
        if (command.expectedDiscount() != null && command.expectedDiscount().compareTo(result.totalDiscount()) != 0) {
            throw new BizException(PromotionError.PROMO_QUOTE_CHANGED);
        }
        Long buyerId = req.buyerId();
        String currency = result.totalDiscount().currency().getCurrencyCode();
        if (existing == null) {
            if (locks.insertLocked(no, buyerId, result.totalDiscount().amount(), currency, now) == 0) {
                // 并发的同父单 lock：以先到者为准
                return result;
            }
        } else {
            if (locks.relock(
                            no,
                            existing.version,
                            buyerId,
                            result.totalDiscount().amount(),
                            now)
                    == 0) {
                throw new BizException(PromotionError.PROMO_ORDER_ABORTED);
            }
            usages.deleteReleased(no);
        }
        for (AppliedPromo a : result.applied()) {
            occupy(no, buyerId, req, a, result, c, now);
        }
        return result;
    }

    /**
     * 下单锁定一项已应用的优惠，记一条 LOCKED 的使用记录（带分摊）。活动扣活动预算；优惠码先核销码并扣码的预算，再给买家发一张对应模板的券；
     * 已持有的券按订单锁定。非赔付券还扣券模板预算，新客专享券另占新客名额。任一步失败（预算不足、券已被占等）都报锁定失败，由调用方整单回滚。
     */
    private void occupy(
            String no,
            Long buyerId,
            QuoteRequest req,
            AppliedPromo a,
            QuoteResult r,
            Computation c,
            LocalDateTime now) {
        PromotionUsageRow u = newUsage(no, buyerId, a, r, now);
        if (REF_PROMOTION.equals(a.refType())) {
            occupyPromotion(u, a, c);
        } else {
            occupyCoupon(u, no, buyerId, req, a, c, now);
        }
        usages.insert(u);
    }

    /** 新建一条 LOCKED 的使用记录（带分摊），归属字段由后续步骤填写。 */
    private PromotionUsageRow newUsage(String no, Long buyerId, AppliedPromo a, QuoteResult r, LocalDateTime now) {
        PromotionUsageRow u = new PromotionUsageRow();
        u.id = ids.nextId();
        u.parentOrderNo = no;
        u.buyerId = buyerId == null ? 0L : buyerId;
        u.promoKind = a.kind().name();
        u.amount = a.amount().amount();
        u.refundedAmount = BigDecimal.ZERO;
        u.currency = a.amount().currency().getCurrencyCode();
        u.bearer = a.bearer().name();
        u.allocations = PromoSupport.write(allocations(r, a));
        u.status = UsageStatus.LOCKED.name();
        u.version = 0;
        u.createdAt = now;
        u.updatedAt = now;
        return u;
    }

    /** 活动：扣活动预算，记卖家与活动引用。 */
    private void occupyPromotion(PromotionUsageRow u, AppliedPromo a, Computation c) {
        PromotionRule p = c.promotions().stream()
                .filter(x -> x.id() == a.refId())
                .findFirst()
                .orElseThrow();
        if (!budgets.consume(BudgetRef.PROMOTION, p.id(), u.amount)) {
            throw lockFailed();
        }
        u.sellerId = p.sellerId();
        u.refType = REF_PROMOTION;
        u.refId = p.id();
    }

    /** 券（优惠码或已持有的券）：先锁定券，再扣券模板预算（赔付券不扣）、新客专享券另占新客名额，记卖家、券、模板与用途。 */
    private void occupyCoupon(
            PromotionUsageRow u,
            String no,
            Long buyerId,
            QuoteRequest req,
            AppliedPromo a,
            Computation c,
            LocalDateTime now) {
        CouponCandidate cc = c.coupons().stream()
                .filter(x -> x.refType().equals(a.refType()) && x.refId() == a.refId())
                .findFirst()
                .orElseThrow();
        if (buyerId == null) {
            throw lockFailed();
        }
        long couponId = lockCoupon(u, no, buyerId, req, a, cc, now);
        if (cc.purpose() != CouponPurpose.COMPENSATION
                && !budgets.consume(BudgetRef.COUPON_TEMPLATE, cc.templateId(), u.amount)) {
            throw lockFailed();
        }
        CouponTemplateRow t = catalog.templatesById(List.of(cc.templateId())).get(cc.templateId());
        if (t != null && NewBuyers.newBuyerOnly(PromoSupport.audience(t))) {
            occupyNewBuyerQuota(no, buyerId, req, now);
        }
        u.sellerId = cc.sellerId();
        u.refType = CouponCandidate.REF_COUPON;
        u.refId = couponId;
        u.templateId = cc.templateId();
        u.purpose = cc.purpose() == null
                ? CouponPurpose.MARKETING.name()
                : cc.purpose().name();
    }

    /** 锁定券并返回券 id：优惠码先核销码并扣码的预算，再给买家发一张对应模板的券；已持有的券按订单锁定；其他引用类型报锁定失败。 */
    private long lockCoupon(
            PromotionUsageRow u,
            String no,
            Long buyerId,
            QuoteRequest req,
            AppliedPromo a,
            CouponCandidate cc,
            LocalDateTime now) {
        long couponId;
        if (CouponCandidate.REF_PROMO_CODE.equals(a.refType())) {
            long codeId = cc.codeId();
            if (codes.redeem(codeId, now) == 0 || !budgets.consume(BudgetRef.PROMO_CODE, codeId, u.amount)) {
                throw lockFailed();
            }
            CouponTemplateRow t =
                    catalog.templatesById(List.of(cc.templateId())).get(cc.templateId());
            CouponRow coupon = issuer.issue(new CouponIssuer.Spec(
                    t,
                    buyerId,
                    CouponSource.CODE,
                    codeId,
                    null,
                    null,
                    null,
                    null,
                    no,
                    req.client() == null ? null : req.client().deviceId(),
                    true,
                    false));
            couponId = coupon.id;
            u.codeId = codeId;
        } else if (CouponCandidate.REF_COUPON.equals(a.refType())) {
            couponId = cc.couponId();
            if (coupons.lock(couponId, buyerId, no, now) == 0) {
                throw lockFailed();
            }
        } else {
            throw lockFailed();
        }
        return couponId;
    }

    /** 新客名额：账号与设备任一口径已被其他父单占用即不可用新客优惠。 */
    private void occupyNewBuyerQuota(String no, long buyerId, QuoteRequest req, LocalDateTime now) {
        for (String[] key :
                issuer.keys(buyerId, req.client() == null ? null : req.client().deviceId())) {
            if (identities.insertQuota(key[0], key[1], no, now) == 0
                    && !no.equals(identities.quotaOwner(key[0], key[1]))) {
                throw lockFailed();
            }
        }
    }

    private static List<Map<String, Object>> allocations(QuoteResult r, AppliedPromo a) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (a.kind() == PromoKind.SHIPPING_PROMO) {
            for (FreightAllocation f : r.freightAllocations()) {
                if (f.refType().equals(a.refType()) && f.refId() == a.refId()) {
                    out.add(Map.of("key", f.groupKey(), "amount", f.amount().toPlainString()));
                }
            }
        } else {
            for (LineAllocation l : r.lineAllocations()) {
                if (l.kind() == a.kind() && l.refType().equals(a.refType()) && Objects.equals(l.refId(), a.refId())) {
                    out.add(Map.of("key", l.lineKey(), "amount", l.amount().toPlainString()));
                }
            }
        }
        return out;
    }

    private static BizException lockFailed() {
        return new BizException(PromotionError.PROMO_LOCK_FAILED);
    }

    @Override
    public void dropGift(String parentOrderNo, String giftLineKey) {
        // 买赠不在迭代 3：没有赠品行
    }

    // ---------------------------------------------------------------- 付款复核

    @Override
    @Transactional
    public IdentityCheckResult checkIdentityOnPay(String parentOrderNo, String identityHash) {
        if (identityHash == null || identityHash.isBlank()) {
            return new IdentityCheckResult(true, null, List.of());
        }
        String hash = Hashes.sha256Hex("PAYMENT:" + identityHash);
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        List<PromotionUsageRow> rows = locked(parentOrderNo).stream()
                .filter(u -> CouponCandidate.REF_COUPON.equals(u.refType) && u.templateId != null)
                .toList();
        if (rows.isEmpty()) {
            return new IdentityCheckResult(true, null, List.of());
        }
        Map<Long, CouponTemplateRow> templates =
                catalog.templatesById(rows.stream().map(u -> u.templateId).toList());
        // 先建行再按模板 id 顺序锁住身份计数行：同一支付方式的并发付款确认在这里排队，校验与计数之间不会被另一笔插入
        // （原先普通查询后无条件加一，同卡多账号并发可越过每人限领；全局 review 2026-12-19 C-01）
        List<Long> lockOrder = rows.stream()
                .map(u -> templates.get(u.templateId))
                .filter(t -> t != null && !CouponPurpose.COMPENSATION.name().equals(t.purpose))
                .map(t -> t.id)
                .distinct()
                .sorted()
                .toList();
        for (Long templateId : lockOrder) {
            identities.ensureClaim(templateId, PAYMENT_IDENTITY, hash, now);
            identities.lockClaim(templateId, PAYMENT_IDENTITY, hash);
        }
        List<Long> denied = new ArrayList<>();
        List<Long> newBuyerCoupons = new ArrayList<>();
        List<PromotionUsageRow> toCount = new ArrayList<>();
        Map<Long, Integer> pending = new HashMap<>();
        for (PromotionUsageRow u : rows) {
            CouponTemplateRow t = templates.get(u.templateId);
            if (t == null || CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
                continue;
            }
            int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
            Integer count = identities.claimCount(t.id, PAYMENT_IDENTITY, hash);
            Long last = identities.lastCoupon(t.id, PAYMENT_IDENTITY, hash);
            if (!Objects.equals(last, u.refId)) {
                // 本单同一模板已排队计入的也算上：否则一单两张同模板的券会各自通过
                int counted = (count == null ? 0 : count) + pending.getOrDefault(t.id, 0);
                if (counted >= limit) {
                    denied.add(u.refId);
                } else {
                    pending.merge(t.id, 1, Integer::sum);
                    toCount.add(u);
                }
            }
            if (NewBuyers.newBuyerOnly(PromoSupport.audience(t))) {
                newBuyerCoupons.add(u.refId);
                String owner = identities.quotaOwner(PAYMENT_IDENTITY, hash);
                if (owner != null && !owner.equals(parentOrderNo)) {
                    denied.add(u.refId);
                }
            }
        }
        if (!denied.isEmpty()) {
            return new IdentityCheckResult(
                    false, PromotionError.PROMO_CLAIM_LIMIT_BY_PAYMENT.code(), List.copyOf(new HashSet<>(denied)));
        }
        // 名额先占再计数：INSERT IGNORE 没插进去且名额不属于本父单 = 并发下被别的父单先占，此时还没有任何计数写入
        if (!newBuyerCoupons.isEmpty()
                && identities.insertQuota(PAYMENT_IDENTITY, hash, parentOrderNo, now) == 0
                && !parentOrderNo.equals(identities.quotaOwner(PAYMENT_IDENTITY, hash))) {
            return new IdentityCheckResult(
                    false,
                    PromotionError.PROMO_CLAIM_LIMIT_BY_PAYMENT.code(),
                    List.copyOf(new HashSet<>(newBuyerCoupons)));
        }
        for (PromotionUsageRow u : toCount) {
            CouponTemplateRow t = templates.get(u.templateId);
            int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
            if (identities.incClaim(t.id, PAYMENT_IDENTITY, hash, limit, u.refId, now) == 0) {
                // 计数行已锁、上面按限额校验过：到这里说明数据被锁外的写入改了，回滚交调用方重试
                throw new IllegalStateException("coupon claim identity changed concurrently: template=" + t.id);
            }
        }
        return new IdentityCheckResult(true, null, List.of());
    }

    // ---------------------------------------------------------------- 核销与释放

    @Override
    @Transactional
    public void markUsed(String parentOrderNo) {
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        locks.markUsed(parentOrderNo, now);
        for (PromotionUsageRow u : locked(parentOrderNo)) {
            if (usages.transit(u.id, UsageStatus.LOCKED.name(), UsageStatus.USED.name(), now) == 1
                    && CouponCandidate.REF_COUPON.equals(u.refType)) {
                coupons.use(u.refId, parentOrderNo, u.amount, now);
            }
        }
        identities.useQuota(parentOrderNo, now);
    }

    @Override
    @Transactional
    public void release(String parentOrderNo) {
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        for (PromotionUsageRow u : locked(parentOrderNo)) {
            if (usages.transit(u.id, UsageStatus.LOCKED.name(), UsageStatus.RELEASED.name(), now) == 0) {
                continue;
            }
            if (REF_PROMOTION.equals(u.refType)) {
                budgets.giveBack(BudgetRef.PROMOTION, u.refId, u.amount);
                continue;
            }
            if (u.codeId != null) {
                if (coupons.voidLocked(u.refId, parentOrderNo, "ORDER_CLOSED", now) == 1) {
                    identities.undoClaim(u.templateId, u.refId, now);
                    templates.decIssued(u.templateId, now);
                }
                codes.unredeem(u.codeId, now);
                budgets.giveBack(BudgetRef.PROMO_CODE, u.codeId, u.amount);
            } else {
                coupons.release(u.refId, parentOrderNo, now);
            }
            if (!CouponPurpose.COMPENSATION.name().equals(u.purpose)) {
                budgets.giveBack(BudgetRef.COUPON_TEMPLATE, u.templateId, u.amount);
            }
        }
        identities.releaseQuota(parentOrderNo);
        locks.release(parentOrderNo, now.plus(TOMBSTONE_TTL), now);
    }

    @Override
    public UsageStatusView getUsage(String parentOrderNo) {
        PromotionOrderLockRow row = locks.find(parentOrderNo);
        if (row == null) {
            return new UsageStatusView(parentOrderNo, "NONE", false);
        }
        return new UsageStatusView(parentOrderNo, row.status, tombstoneActive(row, PromoSupport.ldt(clock.instant())));
    }

    private List<PromotionUsageRow> locked(String parentOrderNo) {
        return usages.selectList(new QueryWrapper<PromotionUsageRow>()
                .eq("parent_order_no", parentOrderNo)
                .eq("status", UsageStatus.LOCKED.name()));
    }

    private static boolean tombstoneActive(PromotionOrderLockRow row, LocalDateTime now) {
        return OrderLockStatus.isReleased(row.status) && row.tombstoneUntil != null && row.tombstoneUntil.isAfter(now);
    }

    // ---------------------------------------------------------------- 退款

    @Override
    public GiftReturnRequirement checkGiftReturn(GiftReturnQuery query) {
        return new GiftReturnRequirement(List.of());
    }

    /**
     * 售后退款回冲优惠（按售后单幂等）：把本次退款里各优惠的分摊累加到父单的使用记录（优惠码的同时按码 id 计）。对已使用的券：整单退完且模板
     * 允许退款返还时把原券还给买家并发 CouponReturned；赔付券退过款又补发过的不再整张返还，返还失败或不返还时按本次退款金额补发赔付券。
     */
    @Override
    @Transactional
    public void onRefund(RefundNotice notice) {
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        if (refunds.insertRefund(notice.aftersaleNo(), notice.parentOrderNo(), notice.wholeOrderFullyRefunded(), now)
                == 0) {
            return;
        }
        List<PromotionUsageRow> rows =
                usages.selectList(new QueryWrapper<PromotionUsageRow>().eq("parent_order_no", notice.parentOrderNo()));
        if (rows.isEmpty()) {
            return;
        }
        Map<Long, BigDecimal> refunded = new LinkedHashMap<>();
        if (notice.refundedAllocations() != null) {
            for (LineAllocation a : notice.refundedAllocations()) {
                if (a.refId() != null && a.amount() != null) {
                    refunded.merge(a.refId(), a.amount().amount().abs(), BigDecimal::add);
                }
            }
        }
        Map<Long, BigDecimal> thisRefund = new LinkedHashMap<>();
        for (PromotionUsageRow u : rows) {
            BigDecimal amt = refunded.getOrDefault(u.refId, BigDecimal.ZERO);
            if (u.codeId != null) {
                amt = amt.add(refunded.getOrDefault(u.codeId, BigDecimal.ZERO));
            }
            thisRefund.put(u.id, amt);
            if (amt.signum() > 0) {
                usages.addRefunded(u.id, amt, now);
            }
        }
        Map<Long, CouponTemplateRow> templates = catalog.templatesById(rows.stream()
                .filter(u -> u.templateId != null)
                .map(u -> u.templateId)
                .toList());
        for (PromotionUsageRow u : rows) {
            if (!CouponCandidate.REF_COUPON.equals(u.refType)
                    || !UsageStatus.USED.name().equals(u.status)) {
                continue;
            }
            CouponTemplateRow t = templates.get(u.templateId);
            boolean compensation = CouponPurpose.COMPENSATION.name().equals(u.purpose)
                    || (t != null && CouponPurpose.COMPENSATION.name().equals(t.purpose));
            BigDecimal amt = thisRefund.getOrDefault(u.id, BigDecimal.ZERO);
            // 赔付券此前已部分退款并补发过：整单退完时不再整张返还原券（否则买家所得超过负债），改为补发本次退回部分
            boolean reissuedBefore = compensation && u.refundedAmount != null && u.refundedAmount.signum() > 0;
            boolean returnOriginal = notice.wholeOrderFullyRefunded()
                    && t != null
                    && Boolean.TRUE.equals(t.returnOnRefund)
                    && !reissuedBefore;
            if (returnOriginal) {
                // 返还失败（原券已过期等）：营销券照旧不处理；赔付券往下补发，避免负债已贷回却没有对应的券
                if (coupons.returnAfterRefund(u.refId, notice.parentOrderNo(), now) == 1) {
                    usages.transit(u.id, UsageStatus.USED.name(), UsageStatus.RETURNED.name(), now);
                    events.publishEvent(new CouponReturned(
                            DomainEvent.newEventId(),
                            String.valueOf(u.refId),
                            clock.instant(),
                            u.refId,
                            u.buyerId,
                            notice.parentOrderNo(),
                            notice.aftersaleNo(),
                            notice.bizCode()));
                    continue;
                }
                if (!compensation) {
                    continue;
                }
            }
            if (compensation && t != null && amt.signum() > 0) {
                reissueCompensation(u, t, amt, notice.aftersaleNo());
            }
        }
    }

    /**
     * 赔付券退款补发（检查表 D5 用户决定补发；变更 iteration-4 #400）：退款中赔付券（purpose = COMPENSATION）拆回的金额，结算已在退款凭证里
     * 贷回 COMPENSATION_COUPON_LIABILITY（#360）；原券不返还时补发一张等额赔付券，使负债与券一一对应。补发本身不再记账（负债已由退款凭证贷回，
     * 再走 CompensationPaid 会重复）。模板沿用原券模板，有效期沿用原券的天数（取不到按 365 天，同赔付券默认）。
     * 幂等：同一售后单只进入一次（promotion_refund），券批次 REISSUE:{售后单号}:{原券 id} + 买家唯一键兜底。
     * CouponIssued 带 reason = REFUND_REISSUE 与售后单号，通知据此发退款场景专用的交易类模板（变更 iteration-4 #407）。
     */
    private void reissueCompensation(PromotionUsageRow u, CouponTemplateRow t, BigDecimal amount, String aftersaleNo) {
        String batchNo = "REISSUE:" + aftersaleNo + ":" + u.refId;
        if (coupons.selectCount(new QueryWrapper<CouponRow>()
                        .eq("issue_batch_no", batchNo)
                        .eq("buyer_id", u.buyerId))
                > 0) {
            return;
        }
        CouponRow original = coupons.selectById(u.refId);
        int days = 365;
        if (original != null && original.validFrom != null && original.validTo != null) {
            long span = Duration.between(original.validFrom, original.validTo).toDays();
            if (span > 0) {
                days = (int) Math.min(span, 3650);
            }
        }
        issuer.issue(new CouponIssuer.Spec(
                t,
                u.buyerId,
                CouponSource.COMPENSATION,
                null,
                batchNo,
                null,
                amount,
                days,
                null,
                null,
                false,
                true,
                CouponIssued.REFUND_REISSUE,
                aftersaleNo));
    }

    /** 有占用的父单（OrderPaid 时才记录订单行，供退款判定）。 */
    /** 父单还有 LOCKED 的占用 = OrderPaid 的核销（markUsed）还没处理到；已支付订单核销后不会再有 LOCKED。 */
    boolean awaitingMarkUsed(String parentOrderNo) {
        return !locked(parentOrderNo).isEmpty();
    }

    boolean hasUsage(String parentOrderNo) {
        return usages.selectCount(new QueryWrapper<PromotionUsageRow>().eq("parent_order_no", parentOrderNo)) > 0;
    }
}
