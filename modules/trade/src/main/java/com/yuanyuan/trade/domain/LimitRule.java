package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.api.CountDimension;
import com.yuanyuan.trade.api.LimitScope;
import com.yuanyuan.trade.api.LimitWindow;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.Set;

/**
 * 限购规则（交易“领域模型 / limit”PurchaseLimit；专题“防恶意占库存与限购”§3）：只对 GOODS 行生效，按 offer 计。
 * 多条规则同时命中时全部校验，取最严格的结果。
 */
public record LimitRule(
        long id,
        long sellerId,
        LimitScope scope,
        long scopeId,
        Quantity perOrderMax,
        Quantity perBuyerMax,
        LimitWindow window,
        Set<CountDimension> dimensions,
        boolean refundReturns,
        boolean hot,
        Instant startAt,
        Instant endAt,
        int priority) {

    /** 业务日按 America/Los_Angeles（总纲 §11）。 */
    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    public String windowKey(Instant now) {
        if (window == null) {
            return "ALL";
        }
        LocalDate d = now.atZone(BUSINESS_ZONE).toLocalDate();
        return switch (window) {
            case DAY -> d.toString();
            case WEEK -> d.get(IsoFields.WEEK_BASED_YEAR) + "-W" + d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            case MONTH -> YearMonth.from(d).toString();
            case ACTIVITY -> "ACT-" + id;
            case LIFETIME -> "ALL";
        };
    }

    public boolean activeAt(Instant at) {
        return (startAt == null || !at.isBefore(startAt)) && (endAt == null || at.isBefore(endAt));
    }

    /** 规则是否覆盖该 offer。 */
    public boolean covers(long offerSellerId, long offerId, long productId, long categoryId) {
        if (sellerId != offerSellerId && scope != LimitScope.GLOBAL) {
            return false;
        }
        return switch (scope) {
            case GLOBAL -> true;
            case CATEGORY -> scopeId == categoryId;
            case PRODUCT -> scopeId == productId;
            case OFFER -> scopeId == offerId;
        };
    }

    /** 每人周期限购是否计数（有 perBuyerMax 才计数）。 */
    public boolean counts() {
        return perBuyerMax != null;
    }
}
