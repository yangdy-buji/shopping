package com.yuanyuan.growth.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 帖子效果（平台 SPI 计划 G4 步骤 3，主计划验收「报表能按帖子看到点击、订单、销售额」；X4 帖子互动回流 #673 的读接口）。
 *
 * <p>点击、访问、订单、销售额、毛利来自 analytics 的渠道日汇总（{@code TrafficReportApi.channels(level = CONTENT)}），按
 * {@code utm_content = pv_<变体 id 的 base36>} 对回变体（待定 G4-2，utm_content 由 G2 生成、后台不可改）；曝光、互动、平台点击、收藏取
 * {@code grw_post_metrics} 在区间结束日及之前最新一天的累计值；券取渠道券码的兑换与使用次数。日期为洛杉矶业务日（含两端，最多 366 天，同
 * analytics）。行的范围：区间结束前已发布的变体，以及区间内有带该变体 utm_content 流量的变体。
 */
public interface PostPerformanceApi {

    /** 单次最多返回的帖子数。 */
    int MAX_POSTS = 500;

    /** 每个帖子一行（各变体合计），按销售额倒序、再按点击倒序。 */
    List<PostPerformance> byPost(PerformanceQuery query);

    /** 每个变体一行（与 {@link #byPost} 同口径），顺序同上。 */
    List<VariantPerformance> byVariant(PerformanceQuery query);

    /** 归因模型（与 analytics 三种模型对应；缺省最后一次非直接访问）。 */
    enum AttributionModel {
        LAST_NON_DIRECT,
        FIRST,
        LINEAR
    }

    /**
     * @param model 空 = LAST_NON_DIRECT
     * @param campaignId 只看某活动（可空）
     * @param platform 只看某平台（可空）
     * @param productId 只看引用了某商品的帖子（可空；X4 / X1 按商品取帖子效果）
     */
    record PerformanceQuery(
            LocalDate from, LocalDate to, AttributionModel model, Long campaignId, Platform platform, Long productId) {}

    /**
     * @param impressions 平台曝光（累计）
     * @param engagements 平台互动（累计）
     * @param platformClicks 平台报告的链接点击（累计）
     * @param saves 收藏（累计）
     * @param linkClicks 短链真人点击（区间内）
     * @param sessions 带该 utm_content 的落地访问（区间内；Pinterest 帖子链接是商品页 + UTM，不经短链，看这一列）
     * @param orders 归因子单数（线性模型为权重和）
     * @param revenue 归因销售额
     * @param margin 毛利（只含已发货且成本已入账的子单；没有为空）
     * @param couponRedemptions 渠道券码被兑换次数（累计）
     * @param couponOrders 用渠道券码下单的父单数（区间内）
     */
    record Metrics(
            long impressions,
            long engagements,
            long platformClicks,
            long saves,
            long linkClicks,
            long sessions,
            BigDecimal orders,
            Money revenue,
            Money margin,
            long couponRedemptions,
            long couponOrders) {}

    /**
     * @param utmContent pv_<变体 id 的 base36>
     * @param publishStatus 变体发布状态（NONE / QUEUED / PUBLISHED / FAILED / PAUSED …）
     * @param couponCode 渠道券码（没有为空）
     */
    record VariantPerformance(
            long variantId,
            long postId,
            Platform platform,
            Long accountId,
            String utmContent,
            String publishStatus,
            Instant publishedAt,
            String externalUrl,
            String couponCode,
            Metrics metrics) {}

    record PostPerformance(
            long postId,
            String title,
            String topic,
            PostStatus status,
            Long campaignId,
            String campaignCode,
            List<Long> productIds,
            Instant firstPublishedAt,
            Metrics metrics,
            List<VariantPerformance> variants) {}
}
