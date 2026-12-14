package com.yuanyuan.promotion.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.IdentityCounterMapper;
import com.yuanyuan.user.api.RiskApi;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 发券的公共步骤（领取、批量发放、兑换优惠码、赔付券）：条件扣减模板发放量 → 写券 → 按合并身份（账号、设备）计每人限领 → 发 CouponIssued。
 * 须在调用方事务内执行，任一步失败抛异常整体回滚。合并身份键由用户风控 identityKeys 给出（HMAC），营销只存哈希；
 * 领券时没有收货地址与支付方式，地址口径不计、支付方式口径在付款时由 checkIdentityOnPay 复核（变更 iteration-3 #63）。
 */
@Component
class CouponIssuer {

    private final CouponMapper coupons;
    private final CouponTemplateMapper templates;
    private final IdentityCounterMapper identities;
    private final RiskApi risk;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    CouponIssuer(
            CouponMapper coupons,
            CouponTemplateMapper templates,
            IdentityCounterMapper identities,
            RiskApi risk,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock) {
        this.coupons = coupons;
        this.templates = templates;
        this.identities = identities;
        this.risk = risk;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    /**
     * @param faceValue 覆盖模板面额（赔付券），可空
     * @param validDays 覆盖有效期天数（赔付券），可空
     * @param lockedOrderNo 非空时券直接为 LOCKED（提交订单时兑换优惠码），不发 CouponIssued
     * @param countIdentity 计每人限领（赔付券与客服补发不计）
     * @param reason CouponIssued.reason（如 REFUND_REISSUE），一般为空
     * @param refNo reason 的关联单号（REFUND_REISSUE 为售后单号）
     */
    record Spec(
            CouponTemplateRow template,
            long buyerId,
            CouponSource source,
            Long codeId,
            String batchNo,
            String requestId,
            BigDecimal faceValue,
            Integer validDays,
            String lockedOrderNo,
            String deviceId,
            boolean countIdentity,
            boolean sendNotice,
            String reason,
            String refNo) {

        Spec(
                CouponTemplateRow template,
                long buyerId,
                CouponSource source,
                Long codeId,
                String batchNo,
                String requestId,
                BigDecimal faceValue,
                Integer validDays,
                String lockedOrderNo,
                String deviceId,
                boolean countIdentity,
                boolean sendNotice) {
            this(
                    template,
                    buyerId,
                    source,
                    codeId,
                    batchNo,
                    requestId,
                    faceValue,
                    validDays,
                    lockedOrderNo,
                    deviceId,
                    countIdentity,
                    sendNotice,
                    null,
                    null);
        }
    }

    /**
     * 发一张券：模板发放量按条件加 1（发完报 PROMO_TEMPLATE_EXHAUSTED），有效期取指定天数或模板的有效期（无截止时按 3650 天），
     * 带下单号时直接锁定在该订单上。撞唯一键（同一 requestId 或赔付单并发）时冲回发放量再抛出，由调用方回查已有券。
     * 需要时按账号与设备计领取次数；未锁定的券发 CouponIssued。
     */
    CouponRow issue(Spec s) {
        CouponTemplateRow t = s.template();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        LocalDateTime ldt = PromoSupport.ldt(now);
        if (templates.incIssued(t.id, ldt) == 0) {
            throw new BizException(PromotionError.PROMO_TEMPLATE_EXHAUSTED);
        }
        Instant[] window = s.validDays() != null
                ? new Instant[] {now, now.plus(s.validDays(), ChronoUnit.DAYS)}
                : PromoSupport.window(t, now);
        CouponRow c = new CouponRow();
        c.id = ids.nextId();
        c.templateId = t.id;
        c.sellerId = t.sellerId;
        c.buyerId = s.buyerId();
        c.source = s.source().name();
        c.codeId = s.codeId();
        c.issueBatchNo = s.batchNo();
        c.requestId = s.requestId();
        c.faceValue = s.faceValue();
        c.status = (s.lockedOrderNo() == null ? CouponStatus.AVAILABLE : CouponStatus.LOCKED).name();
        c.lockedOrderNo = s.lockedOrderNo();
        c.lockedAt = s.lockedOrderNo() == null ? null : ldt;
        c.validFrom = PromoSupport.ldt(window[0] == null ? now : window[0]);
        c.validTo = PromoSupport.ldt(window[1] == null ? now.plus(3650, ChronoUnit.DAYS) : window[1]);
        c.currency = t.currency;
        c.version = 0;
        c.createdAt = ldt;
        c.updatedAt = ldt;
        try {
            coupons.insert(c);
        } catch (DuplicateKeyException e) {
            // 撞唯一键（同一 requestId / 赔付单并发）：调用方会捕获并回查已有券，事务不回滚，
            // 已条件 +1 的模板发放量须在此冲回，否则每次撞键都多计一张、总量被提前耗尽
            templates.decIssued(t.id, ldt);
            throw e;
        }
        if (s.countIdentity()) {
            countIdentity(t, s.buyerId(), s.deviceId(), c.id, ldt);
        }
        if (s.lockedOrderNo() == null) {
            events.publishEvent(new CouponIssued(
                    DomainEvent.newEventId(),
                    String.valueOf(c.id),
                    now,
                    c.id,
                    t.id,
                    s.buyerId(),
                    c.source,
                    t.purpose,
                    t.name,
                    PromoSupport.money(c.faceValue != null ? c.faceValue : t.faceValue, t.currency),
                    t.percentOff,
                    PromoSupport.money(t.threshold, t.currency),
                    PromoSupport.instant(c.validTo),
                    s.sendNotice(),
                    s.reason(),
                    s.refNo(),
                    BizCoded.NONE));
        }
        return c;
    }

    /** 每人限领：账号与设备两个口径分别计数，任一口径到达 per_user_limit 即拒绝。 */
    void countIdentity(CouponTemplateRow t, long buyerId, String deviceId, long couponId, LocalDateTime now) {
        int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
        for (String[] key : keys(buyerId, deviceId)) {
            identities.ensureClaim(t.id, key[0], key[1], now);
            if (identities.incClaim(t.id, key[0], key[1], limit, couponId, now) == 0) {
                throw new BizException(PromotionError.PROMO_CLAIM_LIMIT);
            }
        }
    }

    /** [类型, 哈希]：ACCOUNT、DEVICE（无设备时只有账号）。 */
    List<String[]> keys(long buyerId, String deviceId) {
        RiskApi.IdentityKeys k = risk.identityKeys(buyerId, null, deviceId, null);
        List<String[]> out = new ArrayList<>();
        if (k.accountHash() != null) {
            out.add(new String[] {"ACCOUNT", k.accountHash()});
        }
        if (k.deviceHash() != null) {
            out.add(new String[] {"DEVICE", k.deviceHash()});
        }
        return out;
    }
}
