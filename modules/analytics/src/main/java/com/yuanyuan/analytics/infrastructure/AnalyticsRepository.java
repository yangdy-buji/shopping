package com.yuanyuan.analytics.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 流量分析自有表 ana_*（V202612229301）的读写；时间参数一律 UTC LocalDateTime。 */
@Repository
public class AnalyticsRepository {

    private final JdbcClient jdbc;

    public AnalyticsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 触点

    public record TouchpointRow(
            long id,
            String anonId,
            Long userId,
            LocalDateTime occurredAt,
            String source,
            String medium,
            String campaign,
            String content,
            Long shortLinkId,
            String referrerHost,
            String landingType,
            boolean direct) {}

    public void insertTouchpoint(TouchpointRow r, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO ana_touchpoint (id, anon_id, user_id, occurred_at, source, medium, campaign, content,
                          short_link_id, referrer_host, landing_type, is_direct, created_at)
                        VALUES (:id, :anon, :user, :at, :source, :medium, :campaign, :content, :link, :ref, :landing, :direct, :now)""")
                .param("id", r.id())
                .param("anon", r.anonId())
                .param("user", r.userId())
                .param("at", r.occurredAt())
                .param("source", r.source())
                .param("medium", r.medium())
                .param("campaign", r.campaign())
                .param("content", r.content())
                .param("link", r.shortLinkId())
                .param("ref", r.referrerHost())
                .param("landing", r.landingType())
                .param("direct", r.direct() ? 1 : 0)
                .param("now", now)
                .update();
    }

    /** 已合并到该用户的最近一个匿名访客 id（登录合并后的触点）。 */
    public Optional<String> latestAnonOf(long userId) {
        return jdbc.sql("SELECT anon_id FROM ana_touchpoint WHERE user_id = ? ORDER BY occurred_at DESC LIMIT 1")
                .param(userId)
                .query(String.class)
                .optional();
    }

    /** 该匿名访客已合并到的用户（取任一已合并的触点）。 */
    public Optional<Long> mergedUserOf(String anonId) {
        return jdbc.sql("SELECT user_id FROM ana_touchpoint WHERE anon_id = ? AND user_id IS NOT NULL LIMIT 1")
                .param(anonId)
                .query(Long.class)
                .optional();
    }

    public int mergeToUser(String anonId, long userId) {
        return jdbc.sql("UPDATE ana_touchpoint SET user_id = ? WHERE anon_id = ? AND user_id IS NULL")
                .params(userId, anonId)
                .update();
    }

    /** 归因候选：匿名 id 或用户 id 在 [from, to] 内的触点（按时间、id 升序，最多 limit 条，取最近的）。 */
    public List<TouchpointRow> touchpointsFor(
            String anonId, long userId, LocalDateTime from, LocalDateTime to, int limit) {
        String cols =
                "id, anon_id, user_id, occurred_at, source, medium, campaign, content, short_link_id, referrer_host,"
                        + " landing_type, is_direct";
        String sql = "SELECT * FROM (SELECT " + cols
                + " FROM ana_touchpoint WHERE user_id = :user AND occurred_at BETWEEN :from AND :to"
                + (anonId == null
                        ? ""
                        : " UNION SELECT " + cols + " FROM ana_touchpoint WHERE anon_id = :anon"
                                + " AND occurred_at BETWEEN :from AND :to")
                + ") t ORDER BY occurred_at DESC, id DESC LIMIT :limit";
        JdbcClient.StatementSpec spec = jdbc.sql(sql)
                .param("user", userId)
                .param("from", from)
                .param("to", to)
                .param("limit", limit);
        if (anonId != null) {
            spec = spec.param("anon", anonId);
        }
        List<TouchpointRow> rows = spec.query((rs, i) -> new TouchpointRow(
                        rs.getLong("id"),
                        rs.getString("anon_id"),
                        (Long) rs.getObject("user_id", Long.class),
                        rs.getObject("occurred_at", LocalDateTime.class),
                        rs.getString("source"),
                        rs.getString("medium"),
                        rs.getString("campaign"),
                        rs.getString("content"),
                        (Long) rs.getObject("short_link_id", Long.class),
                        rs.getString("referrer_host"),
                        rs.getString("landing_type"),
                        rs.getInt("is_direct") == 1))
                .list();
        return rows.reversed();
    }

    /** 删除 cutoff 之前的触点（每批 1000 行）；返回本批删除数。 */
    public int purgeTouchpointsBefore(LocalDateTime cutoff) {
        return jdbc.sql("DELETE FROM ana_touchpoint WHERE occurred_at < ? LIMIT 1000")
                .param(cutoff)
                .update();
    }

    // ---------------------------------------------------------------- 短链

    public record ShortLinkRow(
            long id,
            String code,
            String targetUrl,
            String utmJson,
            Long variantId,
            Long campaignId,
            String status,
            long createdBy,
            LocalDateTime createdAt,
            long clicks,
            long botClicks) {}

    private static final String LINK_COLS =
            "l.id, l.code, l.target_url, l.utm, l.variant_id, l.campaign_id, l.status," + " l.created_by, l.created_at";

    /** 插入新短链；码冲突返回 false。 */
    public boolean insertShortLink(
            long id,
            String code,
            String targetUrl,
            String utmJson,
            Long variantId,
            Long campaignId,
            long createdBy,
            LocalDateTime now) {
        try {
            jdbc.sql("""
                            INSERT INTO ana_short_link (id, code, target_url, utm, variant_id, campaign_id, status, created_by,
                              created_at, updated_at, version)
                            VALUES (:id, :code, :target, :utm, :variant, :campaign, 'ACTIVE', :by, :now, :now, 0)""")
                    .param("id", id)
                    .param("code", code)
                    .param("target", targetUrl)
                    .param("utm", utmJson)
                    .param("variant", variantId)
                    .param("campaign", campaignId)
                    .param("by", createdBy)
                    .param("now", now)
                    .update();
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;
        }
    }

    public Optional<ShortLinkRow> shortLinkByCode(String code) {
        return jdbc.sql("SELECT " + LINK_COLS + ", 0 AS clicks, 0 AS bot_clicks FROM ana_short_link l WHERE l.code = ?")
                .param(code)
                .query(AnalyticsRepository::link)
                .optional();
    }

    public Optional<ShortLinkRow> shortLinkById(long id) {
        return jdbc.sql(withClicks("WHERE l.id = ?", ""))
                .param(id)
                .query(AnalyticsRepository::link)
                .optional();
    }

    public List<ShortLinkRow> recentShortLinks(int limit) {
        return jdbc.sql(withClicks("", " ORDER BY l.id DESC LIMIT ?"))
                .param(limit)
                .query(AnalyticsRepository::link)
                .list();
    }

    private static String withClicks(String where, String tail) {
        return "SELECT " + LINK_COLS
                + ", COALESCE(SUM(h.clicks), 0) AS clicks, COALESCE(SUM(h.bot_clicks), 0) AS bot_clicks"
                + " FROM ana_short_link l LEFT JOIN ana_link_click_hourly h ON h.short_link_id = l.id " + where
                + " GROUP BY " + LINK_COLS + tail;
    }

    /** 条件更新为停用（已停用返回 0）。 */
    public int disableShortLink(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE ana_short_link SET status = 'DISABLED', updated_at = ?, version = version + 1"
                        + " WHERE id = ? AND status = 'ACTIVE'")
                .params(now, id)
                .update();
    }

    public void addClick(
            long shortLinkId, LocalDateTime hour, String deviceClass, int clicks, int botClicks, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO ana_link_click_hourly (short_link_id, hour, device_class, clicks, bot_clicks, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE clicks = clicks + VALUES(clicks), bot_clicks = bot_clicks + VALUES(bot_clicks),
                          updated_at = VALUES(updated_at)""")
                .params(shortLinkId, hour, deviceClass, clicks, botClicks, now)
                .update();
    }

    private static ShortLinkRow link(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ShortLinkRow(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("target_url"),
                rs.getString("utm"),
                (Long) rs.getObject("variant_id", Long.class),
                (Long) rs.getObject("campaign_id", Long.class),
                rs.getString("status"),
                rs.getLong("created_by"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getLong("clicks"),
                rs.getLong("bot_clicks"));
    }

    // ---------------------------------------------------------------- 订单归因

    public void insertOrderAnon(
            String orderNo, String anonId, long userId, String bizCode, LocalDateTime paidAt, LocalDateTime now) {
        jdbc.sql("INSERT IGNORE INTO ana_order_anon (order_no, anon_id, user_id, biz_code, paid_at, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(orderNo, anonId, userId, bizCode, paidAt, now)
                .update();
    }

    /** 删掉一个子单的归因与快照（测试单）。 */
    public void deleteOrder(String orderNo) {
        jdbc.sql("DELETE FROM ana_order_attribution WHERE order_no = ?")
                .param(orderNo)
                .update();
        jdbc.sql("DELETE FROM ana_order_anon WHERE order_no = ?").param(orderNo).update();
    }

    /** 归因快照补父单号与是否账号首单（K3：新客数）。 */
    public void markOrderMeta(String orderNo, String parentOrderNo, boolean firstOrder) {
        jdbc.sql("UPDATE ana_order_anon SET parent_order_no = ?, first_order = ? WHERE order_no = ?")
                .params(parentOrderNo, firstOrder ? 1 : 0, orderNo)
                .update();
    }

    public boolean attributed(String orderNo) {
        return jdbc.sql("SELECT COUNT(*) FROM ana_order_attribution WHERE order_no = ?")
                        .param(orderNo)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public record AttributionRow(
            long id,
            String orderNo,
            String model,
            Long touchpointId,
            String source,
            String medium,
            String campaign,
            String content,
            BigDecimal weight,
            BigDecimal revenue,
            String currency,
            String bizCode,
            LocalDateTime paidAt) {}

    public void insertAttribution(AttributionRow r, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO ana_order_attribution (id, order_no, model, touchpoint_id, source, medium, campaign, content,
                          weight, revenue, currency, margin, biz_code, paid_at, created_at)
                        VALUES (:id, :order, :model, :tp, :source, :medium, :campaign, :content, :weight, :revenue, :currency,
                          NULL, :biz, :paid, :now)""")
                .param("id", r.id())
                .param("order", r.orderNo())
                .param("model", r.model())
                .param("tp", r.touchpointId())
                .param("source", r.source())
                .param("medium", r.medium())
                .param("campaign", r.campaign())
                .param("content", r.content())
                .param("weight", r.weight())
                .param("revenue", r.revenue())
                .param("currency", r.currency())
                .param("biz", r.bizCode())
                .param("paid", r.paidAt())
                .param("now", now)
                .update();
    }

    public List<AttributionRow> attributionsOf(String orderNo) {
        return jdbc.sql("""
                        SELECT id, order_no, model, touchpoint_id, source, medium, campaign, content, weight, revenue, currency,
                          biz_code, paid_at
                        FROM ana_order_attribution WHERE order_no = ?
                        ORDER BY FIELD(model, 'LAST_NON_DIRECT', 'FIRST', 'LINEAR'), id""")
                .param(orderNo)
                .query((rs, i) -> new AttributionRow(
                        rs.getLong("id"),
                        rs.getString("order_no"),
                        rs.getString("model"),
                        (Long) rs.getObject("touchpoint_id", Long.class),
                        rs.getString("source"),
                        rs.getString("medium"),
                        rs.getString("campaign"),
                        rs.getString("content"),
                        rs.getBigDecimal("weight"),
                        rs.getBigDecimal("revenue"),
                        rs.getString("currency"),
                        rs.getString("biz_code"),
                        rs.getObject("paid_at", LocalDateTime.class)))
                .list();
    }
}
