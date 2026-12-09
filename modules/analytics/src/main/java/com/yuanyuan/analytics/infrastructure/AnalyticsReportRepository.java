package com.yuanyuan.analytics.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 问卷、出库包裹、毛利与日汇总（平台 SPI 计划 K3，V202612229316）：只读写本模块 ana_* 表；时间参数一律 UTC LocalDateTime，区间左闭右开。
 */
@Repository
public class AnalyticsReportRepository {

    private final JdbcClient jdbc;

    public AnalyticsReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 问卷

    /** 这些子单中任一已有的答案（含 SKIPPED）。 */
    public Optional<String> surveyAnswerOf(List<String> orderNos) {
        if (orderNos.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT answer FROM ana_order_survey WHERE order_no IN (:orders) ORDER BY order_no LIMIT 1")
                .param("orders", orderNos)
                .query(String.class)
                .optional();
    }

    /** 插入一行；主键冲突抛 DuplicateKeyException（调用方转为已答过）。 */
    public void insertSurvey(
            String orderNo, String parentOrderNo, long userId, String answer, String otherText, LocalDateTime at) {
        jdbc.sql("INSERT INTO ana_order_survey (order_no, parent_order_no, user_id, answer, other_text, answered_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(orderNo, parentOrderNo, userId, answer, otherText, at)
                .update();
    }

    // ---------------------------------------------------------------- 出库与毛利

    public void insertPackage(
            String orderNo, String packageNo, boolean costExpected, LocalDateTime shippedAt, LocalDateTime now) {
        jdbc.sql("INSERT IGNORE INTO ana_order_package (order_no, package_no, cost_expected, shipped_at, created_at)"
                        + " VALUES (?, ?, ?, ?, ?)")
                .params(orderNo, packageNo, costExpected ? 1 : 0, shippedAt, now)
                .update();
    }

    /** 子单全部发出（只写一次）；没有归因快照（归因关闭时付款）的子单影响 0 行。 */
    public int markShipped(String orderNo, LocalDateTime shippedAt) {
        return jdbc.sql("UPDATE ana_order_anon SET shipped_at = ? WHERE order_no = ? AND shipped_at IS NULL")
                .params(shippedAt, orderNo)
                .update();
    }

    /**
     * 已发货（shipped_at 在 [from, to)）、还有毛利为空的归因行、且有包裹并且每个包裹出库都带成本的子单。成本未知（没有包裹或出库无成本）的子单永远算不出毛利，
     * 不进候选，免得它们占满批次、让后来能算的子单轮不到。
     */
    /** 待补算毛利的子单（发货时间 + 子单号游标）。 */
    public record MarginCandidate(String orderNo, LocalDateTime shippedAt) {}

    /**
     * [from, to) 内发货、归因行还没有毛利的子单，按 (shipped_at, order_no) 游标翻页（after 不含；为 null 从头取）；
     * 变更 iteration-5 #860：原先固定取最早 500 条，成本迟迟算不出的子单占满批次后新子单永远轮不到。
     */
    public List<MarginCandidate> ordersAwaitingMargin(
            LocalDateTime from, LocalDateTime to, MarginCandidate after, int limit) {
        LocalDateTime afterAt = after == null ? from : after.shippedAt();
        String afterNo = after == null ? "" : after.orderNo();
        return jdbc.sql("""
                        SELECT o.order_no, o.shipped_at FROM ana_order_anon o
                        WHERE o.shipped_at >= ? AND o.shipped_at < ?
                          AND (o.shipped_at > ? OR (o.shipped_at = ? AND o.order_no > ?))
                          AND EXISTS (SELECT 1 FROM ana_order_attribution a WHERE a.order_no = o.order_no AND a.margin IS NULL)
                          AND EXISTS (SELECT 1 FROM ana_order_package p WHERE p.order_no = o.order_no)
                          AND NOT EXISTS (SELECT 1 FROM ana_order_package p WHERE p.order_no = o.order_no AND p.cost_expected = 0)
                        ORDER BY o.shipped_at, o.order_no LIMIT ?""")
                .params(from, to, afterAt, afterAt, afterNo, limit)
                .query((rs, n) ->
                        new MarginCandidate(rs.getString("order_no"), rs.getObject("shipped_at", LocalDateTime.class)))
                .list();
    }

    public record PackageRow(String packageNo, boolean costExpected) {}

    public List<PackageRow> packagesOf(String orderNo) {
        return jdbc.sql(
                        "SELECT package_no, cost_expected FROM ana_order_package WHERE order_no = ? ORDER BY package_no")
                .param(orderNo)
                .query((rs, i) -> new PackageRow(rs.getString("package_no"), rs.getInt("cost_expected") == 1))
                .list();
    }

    public record MarginTarget(long id, String model, BigDecimal weight, BigDecimal revenue) {}

    public List<MarginTarget> attributionRowsOf(String orderNo) {
        return jdbc.sql(
                        "SELECT id, model, weight, revenue FROM ana_order_attribution WHERE order_no = ? ORDER BY model, id")
                .param(orderNo)
                .query((rs, i) -> new MarginTarget(
                        rs.getLong("id"),
                        rs.getString("model"),
                        rs.getBigDecimal("weight"),
                        rs.getBigDecimal("revenue")))
                .list();
    }

    public LocalDateTime paidAtOf(String orderNo) {
        return jdbc.sql("SELECT MAX(paid_at) FROM ana_order_attribution WHERE order_no = ?")
                .param(orderNo)
                .query(LocalDateTime.class)
                .optional()
                .orElse(null);
    }

    public void updateMargin(long attributionId, BigDecimal margin) {
        jdbc.sql("UPDATE ana_order_attribution SET margin = ? WHERE id = ? AND margin IS NULL")
                .params(margin, attributionId)
                .update();
    }

    // ---------------------------------------------------------------- 日汇总输入

    /** 来源四元组（medium、campaign、content 为空时用空串）。 */
    public record Dims(String source, String medium, String campaign, String content) {
        public Dims {
            source = source == null ? "" : source;
            medium = medium == null ? "" : medium;
            campaign = campaign == null ? "" : campaign;
            content = content == null ? "" : content;
        }
    }

    public record DimCount(Dims dims, long count) {}

    /** 当日触点数（访问）。 */
    public List<DimCount> sessions(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT source, COALESCE(medium, '') AS medium, COALESCE(campaign, '') AS campaign,
                          COALESCE(content, '') AS content, COUNT(*) AS n
                        FROM ana_touchpoint WHERE occurred_at >= ? AND occurred_at < ?
                        GROUP BY source, COALESCE(medium, ''), COALESCE(campaign, ''), COALESCE(content, '')""")
                .params(from, to)
                .query((rs, i) -> new DimCount(dims(rs), rs.getLong("n")))
                .list();
    }

    public record LinkClicks(long shortLinkId, String code, String targetUrl, String utmJson, long clicks) {}

    /** 当日各短链真人点击（小时桶为 UTC 整点，业务日边界也在整点上）。 */
    public List<LinkClicks> clicks(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT l.id, l.code, l.target_url, l.utm, SUM(h.clicks) AS n
                        FROM ana_link_click_hourly h JOIN ana_short_link l ON l.id = h.short_link_id
                        WHERE h.hour >= ? AND h.hour < ?
                        GROUP BY l.id, l.code, l.target_url, l.utm
                        HAVING SUM(h.clicks) > 0""")
                .params(from, to)
                .query((rs, i) -> new LinkClicks(
                        rs.getLong("id"),
                        rs.getString("code"),
                        rs.getString("target_url"),
                        rs.getString("utm"),
                        rs.getLong("n")))
                .list();
    }

    /**
     * @param userId 归因快照里的买家；K1 之前无快照为空
     * @param firstOrder 账号首个已付父单；K3 之前的快照为空
     */
    public record AttributedOrder(
            String orderNo,
            String model,
            Dims dims,
            BigDecimal weight,
            BigDecimal revenue,
            BigDecimal margin,
            String currency,
            Long userId,
            Boolean firstOrder) {}

    /** 当日支付的子单的归因行（三种模型）。 */
    public List<AttributedOrder> attributions(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT a.order_no, a.model, a.source, COALESCE(a.medium, '') AS medium, COALESCE(a.campaign, '') AS campaign,
                          COALESCE(a.content, '') AS content, a.weight, a.revenue, a.margin, a.currency, o.user_id, o.first_order
                        FROM ana_order_attribution a LEFT JOIN ana_order_anon o ON o.order_no = a.order_no
                        WHERE a.paid_at >= ? AND a.paid_at < ?""")
                .params(from, to)
                .query((rs, i) -> {
                    Object first = rs.getObject("first_order");
                    return new AttributedOrder(
                            rs.getString("order_no"),
                            rs.getString("model"),
                            dims(rs),
                            rs.getBigDecimal("weight"),
                            rs.getBigDecimal("revenue"),
                            rs.getBigDecimal("margin"),
                            rs.getString("currency"),
                            (Long) rs.getObject("user_id", Long.class),
                            first == null ? null : rs.getInt("first_order") == 1);
                })
                .list();
    }

    // ---------------------------------------------------------------- 日汇总

    public record StatRow(
            LocalDate statDate,
            String model,
            Dims dims,
            long clicks,
            long sessions,
            BigDecimal orders,
            BigDecimal revenue,
            BigDecimal margin,
            BigDecimal marginOrders,
            long newCustomers,
            String currency) {}

    /** 整日替换（调用方在事务里）：先删后插，当天消失的渠道也随之消失。 */
    public void replaceDay(LocalDate day, List<StatRow> rows, LocalDateTime now) {
        jdbc.sql("DELETE FROM ana_daily_channel_stats WHERE stat_date = ?")
                .param(day)
                .update();
        for (StatRow r : rows) {
            jdbc.sql("""
                            INSERT INTO ana_daily_channel_stats (stat_date, model, source, medium, campaign, content, clicks, sessions,
                              orders, revenue, margin, margin_orders, new_customers, currency, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(
                            r.statDate(),
                            r.model(),
                            r.dims().source(),
                            r.dims().medium(),
                            r.dims().campaign(),
                            r.dims().content(),
                            r.clicks(),
                            r.sessions(),
                            r.orders(),
                            r.revenue(),
                            r.margin(),
                            r.marginOrders(),
                            r.newCustomers(),
                            r.currency(),
                            now)
                    .update();
        }
    }

    // ---------------------------------------------------------------- 报表

    public record ChannelAgg(
            Dims dims,
            long clicks,
            long sessions,
            BigDecimal orders,
            BigDecimal revenue,
            BigDecimal margin,
            BigDecimal marginOrders,
            long newCustomers,
            String currency) {}

    /**
     * @param withCampaign 按活动细分
     * @param withContent 按帖子变体细分（需同时 withCampaign）
     */
    public List<ChannelAgg> channels(
            LocalDate from, LocalDate to, String model, boolean withCampaign, boolean withContent) {
        String campaign = withCampaign ? "campaign" : "''";
        String content = withContent ? "content" : "''";
        String sql = "SELECT source, medium, " + campaign + " AS campaign, " + content + " AS content,"
                + " SUM(clicks) AS clicks, SUM(sessions) AS sessions, SUM(orders) AS orders, SUM(revenue) AS revenue,"
                + " SUM(margin) AS margin, SUM(margin_orders) AS margin_orders, SUM(new_customers) AS new_customers,"
                + " MAX(currency) AS currency"
                + " FROM ana_daily_channel_stats WHERE stat_date BETWEEN ? AND ? AND model = ?"
                + " GROUP BY source, medium" + (withCampaign ? ", campaign" : "") + (withContent ? ", content" : "")
                + " ORDER BY SUM(revenue) DESC, SUM(sessions) DESC, source, medium";
        return jdbc.sql(sql).params(from, to, model).query((rs, i) -> agg(rs)).list();
    }

    public record DailyAgg(LocalDate date, long clicks, long sessions, BigDecimal orders, BigDecimal revenue) {}

    public List<DailyAgg> daily(LocalDate from, LocalDate to, String model) {
        return jdbc.sql("""
                        SELECT stat_date, SUM(clicks) AS clicks, SUM(sessions) AS sessions, SUM(orders) AS orders,
                          SUM(revenue) AS revenue
                        FROM ana_daily_channel_stats WHERE stat_date BETWEEN ? AND ? AND model = ?
                        GROUP BY stat_date ORDER BY stat_date""")
                .params(from, to, model)
                .query((rs, i) -> new DailyAgg(
                        rs.getObject("stat_date", LocalDate.class),
                        rs.getLong("clicks"),
                        rs.getLong("sessions"),
                        rs.getBigDecimal("orders"),
                        rs.getBigDecimal("revenue")))
                .list();
    }

    public record SelfReportedAgg(String answer, String autoSource, long orders, BigDecimal revenue, String currency) {}

    /** 作答时间在 [from, to) 的问卷，与同一子单的最后一次非直接访问归因并排。 */
    public List<SelfReportedAgg> selfReported(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("""
                        SELECT s.answer, COALESCE(a.source, '') AS auto_source, COUNT(*) AS orders,
                          COALESCE(SUM(a.revenue), 0) AS revenue, MAX(a.currency) AS currency
                        FROM ana_order_survey s
                        LEFT JOIN ana_order_attribution a ON a.order_no = s.order_no AND a.model = 'LAST_NON_DIRECT'
                        WHERE s.answered_at >= ? AND s.answered_at < ?
                        GROUP BY s.answer, COALESCE(a.source, '')
                        ORDER BY s.answer, COUNT(*) DESC""")
                .params(from, to)
                .query((rs, i) -> new SelfReportedAgg(
                        rs.getString("answer"),
                        rs.getString("auto_source"),
                        rs.getLong("orders"),
                        rs.getBigDecimal("revenue"),
                        rs.getString("currency")))
                .list();
    }

    private static Dims dims(ResultSet rs) throws SQLException {
        return new Dims(
                rs.getString("source"), rs.getString("medium"), rs.getString("campaign"), rs.getString("content"));
    }

    private static ChannelAgg agg(ResultSet rs) throws SQLException {
        return new ChannelAgg(
                dims(rs),
                rs.getLong("clicks"),
                rs.getLong("sessions"),
                rs.getBigDecimal("orders"),
                rs.getBigDecimal("revenue"),
                rs.getBigDecimal("margin"),
                rs.getBigDecimal("margin_orders"),
                rs.getLong("new_customers"),
                rs.getString("currency"));
    }
}
