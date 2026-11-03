package com.yuanyuan.promotion.domain;

import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.ScopeRule;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * ScopeRule 匹配（设计“领域模型”ScopeRule.matches）：各集合为空表示不限，排除优先于包含；包含条件之间取并集（命中任一即参与）。
 * 服务子行默认不参与（includeServices），订阅续费默认不参与（subscriptionFirstPeriodOnly）。
 */
public final class ScopeMatcher {

    private ScopeMatcher() {}

    public static boolean matches(ScopeRule scope, QuoteLine line, LineFacts facts) {
        if (scope == null) {
            return line.lineType() != LineType.SERVICE;
        }
        if (line.lineType() == LineType.SERVICE && !scope.includeServices()) {
            return false;
        }
        if (line.subscriptionRenewal() && scope.subscriptionFirstPeriodOnly()) {
            return false;
        }
        if (!empty(scope.fulfillmentTypes())
                && (line.fulfillmentType() == null
                        || !scope.fulfillmentTypes()
                                .contains(line.fulfillmentType().name()))) {
            return false;
        }
        if (contains(scope.excludeProductIds(), line.productId())
                || contains(scope.excludeOfferIds(), line.offerId())
                || intersects(scope.excludeTagCodes(), line.tagCodes())) {
            return false;
        }
        boolean unrestricted = empty(scope.categoryIds())
                && empty(scope.brandIds())
                && empty(scope.productIds())
                && empty(scope.offerIds())
                && empty(scope.tagCodes());
        if (unrestricted) {
            return true;
        }
        LineFacts f = facts == null ? LineFacts.EMPTY : facts;
        Long brand = f.brandId() != null ? f.brandId() : line.brandId();
        List<Long> path = f.categoryPathIds() == null ? List.of() : f.categoryPathIds();
        boolean category = !empty(scope.categoryIds())
                && (contains(scope.categoryIds(), line.categoryId())
                        || path.stream().anyMatch(scope.categoryIds()::contains));
        return category
                || contains(scope.brandIds(), brand)
                || contains(scope.productIds(), line.productId())
                || contains(scope.offerIds(), line.offerId())
                || intersects(scope.tagCodes(), line.tagCodes());
    }

    /** 范围是否需要类目路径或品牌（决定是否向商品模块补齐行事实）。 */
    public static boolean needsFacts(ScopeRule scope) {
        return scope != null && (!empty(scope.categoryIds()) || !empty(scope.brandIds()));
    }

    private static boolean empty(Collection<?> c) {
        return c == null || c.isEmpty();
    }

    private static <T> boolean contains(Set<T> set, T value) {
        return value != null && set != null && set.contains(value);
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        if (empty(a) || empty(b)) {
            return false;
        }
        return b.stream().anyMatch(a::contains);
    }
}
