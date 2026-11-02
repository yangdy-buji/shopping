package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.domain.CouponCandidate;
import com.yuanyuan.promotion.domain.PromoCodeValidator;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 优惠码校验（设计“防薅羊毛·不可转让、优惠码爆破”）：码统一转大写；通用码与一次性码都挂券模板（distribution = CODE）。
 * quote 只校验（不占用 redeemed_count、不生成券）；输错按账号与会话 / IP 计数，每小时 10 次后要求人机验证。
 */
@Component
class PromoCodeService implements PromoCodeValidator {

    static final int MAX_FAILURES_PER_HOUR = 10;
    static final String MSG_INVALID = PromotionError.PROMO_CODE_INVALID.defaultMessage();

    private final PromoCodeMapper codes;
    private final CouponTemplateMapper templates;
    private final PromotionCatalog catalog;
    private final NewBuyers newBuyers;
    private final StringRedisTemplate redis;

    PromoCodeService(
            PromoCodeMapper codes,
            CouponTemplateMapper templates,
            PromotionCatalog catalog,
            NewBuyers newBuyers,
            StringRedisTemplate redis) {
        this.codes = codes;
        this.templates = templates;
        this.catalog = catalog;
        this.newBuyers = newBuyers;
        this.redis = redis;
    }

    static String normalize(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }

    @Override
    public CodeCheck validate(String raw, Long buyerId, String clientKey, Instant now) {
        String code = normalize(raw);
        if (challengeRequired(buyerId, clientKey)) {
            return invalid(code, PromotionError.PROMO_CODE_CHALLENGE_REQUIRED.defaultMessage());
        }
        PromoCodeRow row = find(code);
        String problem = problem(row, buyerId, now);
        if (problem != null) {
            recordFailure(buyerId, clientKey, code);
            return invalid(code, problem);
        }
        CouponTemplateRow t = templates.selectById(row.templateId);
        Money codeBudget = row.budget == null
                ? null
                : Money.usd(row.budget.subtract(row.usedAmount).max(BigDecimal.ZERO));
        CouponCandidate candidate = PromoSupport.templateCandidate(t, row.id, codeBudget, now);
        return new CodeCheck(new PromoCodeOutcome(code, true, "Code applied: " + t.name), candidate);
    }

    PromoCodeRow find(String code) {
        if (code.isEmpty() || code.length() > 32) {
            return null;
        }
        return codes.selectOne(new QueryWrapper<PromoCodeRow>().eq("code", code));
    }

    /** 不可用原因（英文，面向买家）；null 表示可用。 */
    String problem(PromoCodeRow row, Long buyerId, Instant now) {
        if (row == null || "DISABLED".equals(row.status)) {
            return MSG_INVALID;
        }
        if ("EXHAUSTED".equals(row.status) || (row.maxRedemptions != null && row.redeemedCount >= row.maxRedemptions)) {
            return "This promo code has been fully redeemed.";
        }
        if (row.budget != null && row.usedAmount.compareTo(row.budget) >= 0) {
            return "This promo code has been fully redeemed.";
        }
        CouponTemplateRow t = templates.selectById(row.templateId);
        if (t == null || !"ACTIVE".equals(t.status) || !"CODE".equals(t.distribution)) {
            return MSG_INVALID;
        }
        Instant[] window = PromoSupport.window(t, now);
        if ((window[0] != null && now.isBefore(window[0])) || (window[1] != null && !now.isBefore(window[1]))) {
            return "This promo code has expired.";
        }
        if (t.totalQuantity != null && t.issuedCount >= t.totalQuantity) {
            return "This promo code has been fully redeemed.";
        }
        if (NewBuyers.newBuyerOnly(PromoSupport.audience(t)) && !newBuyers.isNew(buyerId)) {
            return "This promo code is for new customers only.";
        }
        if (buyerId != null) {
            int limit = t.perUserLimit == null || t.perUserLimit <= 0 ? 1 : t.perUserLimit;
            long held = catalog.heldByTemplate(buyerId, List.of(t.id)).getOrDefault(t.id, 0L);
            if (held >= limit) {
                return "You have already used this promo code.";
            }
        }
        return null;
    }

    private static CodeCheck invalid(String code, String message) {
        return new CodeCheck(new PromoCodeOutcome(code, false, message), null);
    }

    boolean challengeRequired(Long buyerId, String clientKey) {
        for (String key : keys(buyerId, clientKey)) {
            String v = safeGet(key);
            if (v != null && Integer.parseInt(v) >= MAX_FAILURES_PER_HOUR) {
                return true;
            }
        }
        return false;
    }

    /** 同一身份同一错码一小时只计一次：结算页每次重算都会带着会话里的错码再校验，不能重复计数。 */
    void recordFailure(Long buyerId, String clientKey, String code) {
        for (String key : keys(buyerId, clientKey)) {
            try {
                Boolean first = redis.opsForValue()
                        .setIfAbsent(key + ":" + Hashes.sha256Hex(code).substring(0, 16), "1", Duration.ofHours(1));
                if (!Boolean.TRUE.equals(first)) {
                    continue;
                }
                Long n = redis.opsForValue().increment(key);
                if (n != null && n == 1L) {
                    redis.expire(key, Duration.ofHours(1));
                }
            } catch (RuntimeException e) {
                // 限流计数失败不影响校验结果
            }
        }
    }

    private String safeGet(String key) {
        try {
            return redis.opsForValue().get(key);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<String> keys(Long buyerId, String clientKey) {
        List<String> out = new java.util.ArrayList<>();
        if (buyerId != null) {
            out.add("promo:code:fail:u:" + buyerId);
        }
        if (clientKey != null && !clientKey.isBlank()) {
            out.add("promo:code:fail:c:"
                    + com.yuanyuan.common.crypto.Hashes.sha256Hex(clientKey).substring(0, 32));
        }
        return out;
    }
}
