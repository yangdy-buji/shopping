package com.yuanyuan.promotion.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.StorePromotionApi;
import com.yuanyuan.promotion.domain.PromotionRule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 全店满额包邮查询（StorePromotionApi，设计变更 iteration-5 #625）：活动装载与计价共用 {@link PromotionCatalog#active}
 * （同一生效判定：ACTIVE 且在起止时间内），在此只筛“范围不限”的包邮活动；按卖家缓存 60 秒（与买家站 ISR 同周期，
 * 运营改活动后最多 1 分钟反映到页面）。实际是否包邮仍以结算计价为准。
 */
@Service
class StoreFreeShippingService implements StorePromotionApi {

    static final Duration CACHE_TTL = Duration.ofSeconds(60);
    private static final String PHYSICAL = "PHYSICAL";

    private final PromotionCatalog catalog;
    private final Clock clock;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Optional<StoreFreeShippingView> value, Instant expiresAt) {}

    StoreFreeShippingService(PromotionCatalog catalog, Clock clock) {
        this.catalog = catalog;
        this.clock = clock;
    }

    @Override
    public Optional<StoreFreeShippingView> storeFreeShipping(long sellerId) {
        Instant now = clock.instant();
        Cached c = cache.get(sellerId);
        if (c != null && c.expiresAt().isAfter(now)) {
            return c.value();
        }
        Optional<StoreFreeShippingView> v = pick(catalog.active(now, List.of(sellerId)));
        cache.put(sellerId, new Cached(v, now.plus(CACHE_TTL)));
        return v;
    }

    /** 范围不限、预算未用完的包邮活动中门槛最低者（平局按优先级高、id 小，与计价选优一致）。 */
    static Optional<StoreFreeShippingView> pick(List<PromotionRule> rules) {
        return rules.stream()
                .filter(r -> r.type() == PromotionType.FREE_SHIPPING && r.freeShippingRule() != null)
                .filter(r -> storeWide(r.scope()))
                .filter(r -> r.budgetRemaining() == null || r.budgetRemaining().isPositive())
                .min(Comparator.comparing(StoreFreeShippingService::threshold)
                        .thenComparing(PromotionRule::priority, Comparator.reverseOrder())
                        .thenComparingLong(PromotionRule::id))
                .map(r -> {
                    FreeShippingRule f = r.freeShippingRule();
                    Set<String> methods = f.shippingMethods() == null ? Set.of() : Set.copyOf(f.shippingMethods());
                    return new StoreFreeShippingView(r.id(), threshold(r), methods, r.includeSalePrice());
                });
    }

    private static Money threshold(PromotionRule r) {
        Money t = r.freeShippingRule().threshold();
        return t == null ? Money.of("0", SiteContext.currency()) : t;
    }

    /** 全店：不圈品、不排除；履约类型不限或包含实物（包邮只对实物有意义）。 */
    static boolean storeWide(ScopeRule s) {
        if (s == null) {
            return true;
        }
        return empty(s.categoryIds())
                && empty(s.brandIds())
                && empty(s.productIds())
                && empty(s.offerIds())
                && empty(s.tagCodes())
                && empty(s.excludeProductIds())
                && empty(s.excludeOfferIds())
                && empty(s.excludeTagCodes())
                && (empty(s.fulfillmentTypes()) || s.fulfillmentTypes().contains(PHYSICAL));
    }

    private static boolean empty(Collection<?> c) {
        return c == null || c.isEmpty();
    }
}
