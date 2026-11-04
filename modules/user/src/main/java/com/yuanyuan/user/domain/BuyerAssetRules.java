package com.yuanyuan.user.domain;

import com.yuanyuan.user.api.BuyerAssetApi.ViewedProduct;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.StockAlertStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 买家资产规则（用户、商家与权限“买家资产模块”；变更 iteration-5 #205–#209）。 */
public final class BuyerAssetRules {

    /** 设计：只保留 90 天且最多 200 条。 */
    public static final Duration VIEW_RETENTION = Duration.ofDays(90);

    public static final int MAX_VIEWS = 200;
    /** 一次合并的本地记录上限（与买家端本地保留条数一致）。 */
    public static final int MAX_MERGE = 50;

    public static final int MAX_FAVORITES = 1000;
    public static final int MAX_WAITING_ALERTS = 200;
    /** 设计 DDL：订阅后 90 天。 */
    public static final Duration ALERT_TTL = Duration.ofDays(90);

    private BuyerAssetRules() {}

    /** 设计：只在未拒绝分析类同意时记录。没有记录（未决定）视为未拒绝。 */
    public static boolean viewsAllowed(ConsentStatus analytics) {
        return analytics != ConsentStatus.DENIED && analytics != ConsentStatus.WITHDRAWN;
    }

    /** WAITING 且已过期按 EXPIRED（读时判定，定时任务只是把状态补上）。 */
    public static StockAlertStatus effectiveStatus(StockAlertStatus stored, Instant expiresAt, Instant now) {
        return stored == StockAlertStatus.WAITING && !expiresAt.isAfter(now) ? StockAlertStatus.EXPIRED : stored;
    }

    /** 本地记录来自浏览器，不可信：同一商品取最新，未来时间按现在，90 天前丢弃，留最新的 {@link #MAX_MERGE} 条，最新在前。 */
    public static List<ViewedProduct> sanitizeMerge(List<ViewedProduct> views, Instant now) {
        if (views == null) {
            return List.of();
        }
        Instant floor = now.minus(VIEW_RETENTION);
        Map<Long, Instant> latest = new HashMap<>();
        for (ViewedProduct v : views) {
            if (v == null || v.productId() <= 0 || v.viewedAt() == null) {
                continue;
            }
            Instant at = v.viewedAt().isAfter(now) ? now : v.viewedAt();
            if (at.isBefore(floor)) {
                continue;
            }
            latest.merge(v.productId(), at, (a, b) -> a.isAfter(b) ? a : b);
        }
        return latest.entrySet().stream()
                .map(e -> new ViewedProduct(e.getKey(), e.getValue().truncatedTo(ChronoUnit.MILLIS)))
                .sorted(Comparator.comparing(ViewedProduct::viewedAt)
                        .reversed()
                        .thenComparing(ViewedProduct::productId))
                .limit(MAX_MERGE)
                .toList();
    }
}
