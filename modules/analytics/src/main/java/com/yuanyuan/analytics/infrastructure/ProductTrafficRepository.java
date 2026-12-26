package com.yuanyuan.analytics.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 按商品的归因与短链点击查询（平台 SPI 计划 X1；只读写 ana_* 表）。 */
@Repository
public class ProductTrafficRepository {

    private final JdbcClient jdbc;

    public ProductTrafficRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record OfferLine(String orderNo, long itemId, long offerId, long productId, String title, int quantity) {}

    public record ProductRow(
            long productId,
            String title,
            long orders,
            BigDecimal attributedOrders,
            BigDecimal revenue,
            String currency) {}

    public record TargetClicks(String targetUrl, long clicks) {}

    public record ChannelRow(
            long offerId,
            String source,
            String medium,
            String campaign,
            String content,
            BigDecimal orders,
            BigDecimal revenue,
            String currency) {}

    /** 指定 offer 的子单按 LAST_NON_DIRECT 来源拆分（没有归因行的子单记 direct，权重 1）。 */
    public List<ChannelRow> channelsByOffers(List<Long> offerIds, LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT o.offer_id,
                               COALESCE(a.source, 'direct') AS source, a.medium, a.campaign, a.content,
                               COALESCE(SUM(COALESCE(a.weight, 1)), 0) AS orders,
                               COALESCE(SUM(a.revenue), 0) AS revenue,
                               COALESCE(MAX(a.currency), 'USD') AS currency
                          FROM (SELECT DISTINCT order_no, offer_id FROM ana_order_offer
                                 WHERE offer_id IN (:ids) AND paid_at >= :from AND paid_at < :to) o
                          LEFT JOIN ana_order_attribution a
                            ON a.order_no = o.order_no AND a.model = 'LAST_NON_DIRECT'
                         GROUP BY o.offer_id, COALESCE(a.source, 'direct'), a.medium, a.campaign, a.content
                         ORDER BY o.offer_id, orders DESC""")
                .param("ids", offerIds)
                .param("from", from)
                .param("to", to)
                .query((rs, i) -> new ChannelRow(
                        rs.getLong("offer_id"),
                        rs.getString("source"),
                        rs.getString("medium"),
                        rs.getString("campaign"),
                        rs.getString("content"),
                        rs.getBigDecimal("orders"),
                        rs.getBigDecimal("revenue"),
                        rs.getString("currency")))
                .list();
    }

    /** 目标地址含 {@code /p/} 的全部短链在区间内的点击（不含机器人；不限条数，供按款过滤）。 */
    public List<TargetClicks> allProductLinkClicks(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT l.target_url, SUM(h.clicks) AS clicks
                          FROM ana_link_click_hourly h
                          JOIN ana_short_link l ON l.id = h.short_link_id
                         WHERE h.hour >= ? AND h.hour < ? AND l.target_url LIKE '%/p/%'
                         GROUP BY l.target_url""")
                .params(from, to)
                .query((rs, i) -> new TargetClicks(rs.getString("target_url"), rs.getLong("clicks")))
                .list();
    }

    public void insertOfferLines(List<OfferLine> lines, LocalDateTime paidAt, LocalDateTime now) {
        for (OfferLine l : lines) {
            jdbc.sql(
                            "INSERT IGNORE INTO ana_order_offer (order_no, item_id, offer_id, product_id, title, quantity, paid_at, created_at)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(l.orderNo(), l.itemId(), l.offerId(), l.productId(), l.title(), l.quantity(), paidAt, now)
                    .update();
        }
    }

    public void deleteOrder(String orderNo) {
        jdbc.sql("DELETE FROM ana_order_offer WHERE order_no = ?")
                .param(orderNo)
                .update();
    }

    /** 每个商品：子单数、非直接来源的权重和与收入（LAST_NON_DIRECT）。 */
    public List<ProductRow> ordersByProduct(LocalDateTime from, LocalDateTime to, int limit) {
        return jdbc.sql("""
                        SELECT o.product_id,
                               MAX(o.title) AS title,
                               COUNT(DISTINCT o.order_no) AS orders,
                               COALESCE(SUM(CASE WHEN a.source <> 'direct' THEN a.weight END), 0) AS attributed,
                               COALESCE(SUM(CASE WHEN a.source <> 'direct' THEN a.revenue END), 0) AS revenue,
                               COALESCE(MAX(a.currency), 'USD') AS currency
                          FROM (SELECT DISTINCT order_no, product_id, title FROM ana_order_offer
                                 WHERE paid_at >= ? AND paid_at < ?) o
                          LEFT JOIN ana_order_attribution a
                            ON a.order_no = o.order_no AND a.model = 'LAST_NON_DIRECT'
                         GROUP BY o.product_id
                         ORDER BY orders DESC, o.product_id
                         LIMIT ?""")
                .params(from, to, limit)
                .query((rs, i) -> new ProductRow(
                        rs.getLong("product_id"),
                        rs.getString("title"),
                        rs.getLong("orders"),
                        rs.getBigDecimal("attributed"),
                        rs.getBigDecimal("revenue"),
                        rs.getString("currency")))
                .list();
    }

    /** 目标地址含 {@code /p/} 的短链在区间内的点击（不含机器人）。 */
    public List<TargetClicks> productLinkClicks(LocalDateTime from, LocalDateTime to, int limit) {
        return jdbc.sql("""
                        SELECT l.target_url, SUM(h.clicks) AS clicks
                          FROM ana_link_click_hourly h
                          JOIN ana_short_link l ON l.id = h.short_link_id
                         WHERE h.hour >= ? AND h.hour < ? AND l.target_url LIKE '%/p/%'
                         GROUP BY l.target_url
                         ORDER BY clicks DESC
                         LIMIT ?""")
                .params(from, to, limit)
                .query((rs, i) -> new TargetClicks(rs.getString("target_url"), rs.getLong("clicks")))
                .list();
    }
}
