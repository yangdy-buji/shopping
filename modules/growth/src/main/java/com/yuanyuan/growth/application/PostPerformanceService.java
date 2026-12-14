package com.yuanyuan.growth.application;

import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.api.TrafficReportApi.ChannelRow;
import com.yuanyuan.analytics.api.TrafficReportApi.Level;
import com.yuanyuan.analytics.api.TrafficReportApi.Model;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostPerformanceApi;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.CampaignRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import com.yuanyuan.growth.infrastructure.LinkageRepository.CouponRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository.MetricsRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository.ReportVariant;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 帖子效果报表（平台 SPI 计划 G4 步骤 3）：流量与归因只读 analytics 的渠道日汇总（CONTENT 层级，按 utm_content 对回变体，不直接查 ana_* 表），
 * 平台指标读本模块的 grw_post_metrics，券读渠道券码的营销统计。帖子行 = 各变体之和（毛利只在有毛利的变体上相加；都没有为空）。
 */
@Service
class PostPerformanceService implements PostPerformanceApi {

    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final int MAX_VARIANTS = MAX_POSTS * 5;

    private final TrafficReportApi traffic;
    private final GrowthRepository growth;
    private final LinkageRepository repo;
    private final ChannelCouponService coupons;

    PostPerformanceService(
            TrafficReportApi traffic, GrowthRepository growth, LinkageRepository repo, ChannelCouponService coupons) {
        this.traffic = traffic;
        this.growth = growth;
        this.repo = repo;
        this.coupons = coupons;
    }

    record Traffic(long clicks, long sessions, BigDecimal orders, Money revenue, Money margin) {}

    /**
     * 按变体出帖子效果：日期区间不合法抛 GRW_INVALID，归因模型缺省 LAST_NON_DIRECT；流量取 analytics 渠道日汇总 CONTENT 层级里 pv_ 开头的 utm_content，
     * 同 content 相加。
     * 变体取区间内（业务日时区）发布或在流量里出现的，可按活动、平台、商品筛选，最多 MAX_VARIANTS 个；
     * 平台指标取 grw_post_metrics 截至结束日的最新一天，券为渠道券码的兑换与使用次数；按收入、链接点击倒序，再按变体 id 排序。
     */
    @Override
    public List<VariantPerformance> byVariant(PerformanceQuery q) {
        if (q == null || q.from() == null || q.to() == null || q.to().isBefore(q.from())) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        Model model = q.model() == null
                ? Model.LAST_NON_DIRECT
                : Model.valueOf(q.model().name());
        // utm_content → 流量（同一变体只有一个来源，跨来源也按 content 相加）
        Map<String, Traffic> byContent = new HashMap<>();
        for (ChannelRow r : traffic.channels(q.from(), q.to(), model, Level.CONTENT)) {
            if (r.content() == null || !r.content().startsWith("pv_")) {
                continue;
            }
            byContent.merge(
                    r.content(),
                    new Traffic(r.clicks(), r.sessions(), r.orders(), r.revenue(), r.margin()),
                    PostPerformanceService::plus);
        }
        LocalDateTime from =
                LocalDateTime.ofInstant(q.from().atStartOfDay(BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
        LocalDateTime before = LocalDateTime.ofInstant(
                q.to().plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
        List<ReportVariant> vs = repo.reportVariants(
                from,
                before,
                byContent.keySet(),
                q.campaignId(),
                q.platform() == null ? null : q.platform().name(),
                q.productId(),
                MAX_VARIANTS);
        List<Long> ids = vs.stream().map(ReportVariant::variantId).toList();
        Map<Long, MetricsRow> metrics = new HashMap<>();
        repo.latestMetrics(ids, q.to()).forEach(m -> metrics.put(m.variantId(), m));
        Map<Long, CouponRow> couponRows = new HashMap<>();
        repo.couponsOfVariants(ids).forEach(c -> couponRows.put(c.variantId(), c));
        List<VariantPerformance> out = new ArrayList<>();
        for (ReportVariant v : vs) {
            Traffic t = byContent.get(v.utmContent());
            MetricsRow m = metrics.get(v.variantId());
            CouponRow c = couponRows.get(v.variantId());
            ChannelCouponService.Usage u = c == null ? new ChannelCouponService.Usage(0, 0) : coupons.usage(c);
            out.add(new VariantPerformance(
                    v.variantId(),
                    v.postId(),
                    Platform.parse(v.platform()),
                    v.accountId(),
                    v.utmContent(),
                    v.publishStatus(),
                    instant(v.publishedAt()),
                    v.externalUrl(),
                    c == null ? null : c.code(),
                    new Metrics(
                            m == null ? 0 : m.impressions(),
                            m == null ? 0 : m.engagements(),
                            m == null ? 0 : m.clicksPlatform(),
                            m == null ? 0 : m.saves(),
                            t == null ? 0 : t.clicks(),
                            t == null ? 0 : t.sessions(),
                            t == null ? BigDecimal.ZERO : t.orders(),
                            t == null ? Money.zero(SiteContext.currency()) : t.revenue(),
                            t == null ? null : t.margin(),
                            u.redemptions(),
                            u.ordersUsed())));
        }
        out.sort(Comparator.comparing(
                        (VariantPerformance x) -> x.metrics().revenue().amount())
                .reversed()
                .thenComparing(Comparator.comparingLong(
                                (VariantPerformance x) -> x.metrics().linkClicks())
                        .reversed())
                .thenComparing(Comparator.comparingLong(VariantPerformance::variantId)));
        return out;
    }

    @Override
    public List<PostPerformance> byPost(PerformanceQuery q) {
        List<VariantPerformance> variants = byVariant(q);
        Map<Long, List<VariantPerformance>> byPost = new LinkedHashMap<>();
        for (VariantPerformance v : variants) {
            byPost.computeIfAbsent(v.postId(), k -> new ArrayList<>()).add(v);
        }
        Map<Long, String> campaignCodes = new HashMap<>();
        List<PostPerformance> out = new ArrayList<>();
        for (Map.Entry<Long, List<VariantPerformance>> e : byPost.entrySet()) {
            if (out.size() >= MAX_POSTS) {
                break;
            }
            var post = growth.findPost(e.getKey()).orElse(null);
            if (post == null) {
                continue;
            }
            List<VariantPerformance> list = e.getValue();
            Metrics sum = list.stream()
                    .map(VariantPerformance::metrics)
                    .reduce(PostPerformanceService::sum)
                    .orElseThrow();
            Instant first = list.stream()
                    .map(VariantPerformance::publishedAt)
                    .filter(java.util.Objects::nonNull)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            String campaignCode = post.campaignId() == null
                    ? null
                    : campaignCodes.computeIfAbsent(
                            post.campaignId(),
                            id -> growth.findCampaign(id).map(CampaignRow::code).orElse(null));
            out.add(new PostPerformance(
                    post.id(),
                    post.title(),
                    post.topic(),
                    PostStatus.valueOf(post.status()),
                    post.campaignId(),
                    campaignCode,
                    GrowthJson.longs(post.productIdsJson()),
                    first,
                    sum,
                    List.copyOf(list)));
        }
        out.sort(Comparator.comparing(
                        (PostPerformance x) -> x.metrics().revenue().amount())
                .reversed()
                .thenComparing(Comparator.comparingLong(
                                (PostPerformance x) -> x.metrics().linkClicks())
                        .reversed())
                .thenComparing(Comparator.comparingLong(PostPerformance::postId).reversed()));
        return out;
    }

    private static Traffic plus(Traffic a, Traffic b) {
        return new Traffic(
                a.clicks() + b.clicks(),
                a.sessions() + b.sessions(),
                a.orders().add(b.orders()),
                a.revenue().plus(b.revenue()),
                a.margin() == null
                        ? b.margin()
                        : b.margin() == null ? a.margin() : a.margin().plus(b.margin()));
    }

    private static Metrics sum(Metrics a, Metrics b) {
        return new Metrics(
                a.impressions() + b.impressions(),
                a.engagements() + b.engagements(),
                a.platformClicks() + b.platformClicks(),
                a.saves() + b.saves(),
                a.linkClicks() + b.linkClicks(),
                a.sessions() + b.sessions(),
                a.orders().add(b.orders()),
                a.revenue().plus(b.revenue()),
                a.margin() == null
                        ? b.margin()
                        : b.margin() == null ? a.margin() : a.margin().plus(b.margin()),
                a.couponRedemptions() + b.couponRedemptions(),
                a.couponOrders() + b.couponOrders());
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
