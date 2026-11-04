package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 买家资产（用户、商家与权限“买家资产模块”；波次 3 切片 U1，变更 iteration-5 #200–#219）：收藏、最近浏览、到货通知。
 * 调用方：web-buyer（商品卡片与价格由它取）、web-admin（订阅人数）。写操作都按业务键天然幂等。
 */
public interface BuyerAssetApi {

    /** 超过上限抛 USER_FAVORITE_LIMIT；已收藏时不变。商品是否存在由 web-buyer 校验。 */
    void addFavorite(long buyerId, long productId);

    void removeFavorite(long buyerId, long productId);

    /** 最近收藏的在前。 */
    PageResult<FavoriteView> listFavorites(long buyerId, PageQuery page);

    Set<Long> favoritedAmong(long buyerId, Collection<Long> productIds);

    /** 只在未拒绝分析类同意时记录；返回是否写入。 */
    boolean recordView(long buyerId, long productId);

    /** 最近的在前，只含 90 天内；limit 最多 200。 */
    List<ViewedProduct> recentViews(long buyerId, int limit);

    void clearViews(long buyerId);

    /**
     * 游客本地记录登录后合并：取较新的 viewed_at，未来时间按现在，90 天前的丢弃，一次最多 50 条，合并后截到 200 条；
     * 拒绝分析类同意时不写。返回写入条数。
     */
    int mergeViews(long buyerId, List<ViewedProduct> views);

    /**
     * 订阅：已在等待时不变（保留排队位置）；已结束的行复用并重新排队，90 天有效。超过上限抛 USER_STOCK_ALERT_LIMIT。
     * 这次订阅是发到货邮件的依据：买家此前在邮件里退订过到货通知时，先取消旧的订阅，再重新打开偏好。
     * 是否有货由 web-buyer 校验。
     */
    void subscribeStockAlert(SubscribeStockAlertCommand command);

    void cancelStockAlert(long buyerId, long offerId);

    /** 最近订阅的在前，只含等待中与已通知的行。 */
    PageResult<StockAlertView> listStockAlerts(long buyerId, PageQuery page);

    boolean hasWaitingStockAlert(long buyerId, long offerId);

    /** 库存管理页的订阅人数（不含已过期）；没有订阅的 offer 不在结果中。调用方保证 offer 属于当前商家。 */
    Map<Long, Long> countWaitingAlerts(Collection<Long> offerIds);

    /** 隐私导出：本人的全部买家资产。 */
    AssetExport exportAssets(long buyerId);

    record FavoriteView(long productId, Instant createdAt) {}

    record ViewedProduct(long productId, Instant viewedAt) {}

    /**
     * @param ip 证据，可空
     * @param userAgent 证据，可空
     */
    record SubscribeStockAlertCommand(long buyerId, long offerId, long productId, String ip, String userAgent) {

        @Override
        public String toString() {
            return "SubscribeStockAlertCommand[offerId=" + offerId + "]";
        }
    }

    record StockAlertView(
            long offerId,
            long productId,
            StockAlertStatus status,
            String channel,
            Instant subscribedAt,
            Instant notifiedAt,
            Instant expiresAt) {}

    record AssetExport(List<FavoriteView> favorites, List<ViewedProduct> views, List<StockAlertView> stockAlerts) {}
}
