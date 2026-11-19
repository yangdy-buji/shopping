package com.yuanyuan.analytics.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 流量分析报表（引流页「来源归因」报表、「交易漏斗分析」看板；评审页 A4：流量指标统一由分析模块提供；平台 SPI 计划 K3）。
 * 日期为业务日（America/Los_Angeles，含两端，最多 366 天）。渠道表读日汇总 {@code ana_daily_channel_stats}（每小时滚动重算当天与前一天）。
 */
public interface TrafficReportApi {

    /** 归因模型。 */
    enum Model {
        LAST_NON_DIRECT,
        FIRST,
        LINEAR
    }

    /** 层级：SOURCE = 来源 + 媒介（平台）；CAMPAIGN = 再按活动；CONTENT = 再按帖子变体。 */
    enum Level {
        SOURCE,
        CAMPAIGN,
        CONTENT
    }

    /** 按层级汇总的渠道表（按销售额倒序）。 */
    List<ChannelRow> channels(LocalDate from, LocalDate to, Model model, Level level);

    /** 每日合计（折线），没有数据的日期补 0。 */
    List<DailyPoint> daily(LocalDate from, LocalDate to, Model model);

    /** 自报来源与自动归因（最后一次非直接访问）并排：每个答案 × 自动归因来源的子单数与销售额（按作答业务日）。 */
    List<SelfReportedRow> selfReported(LocalDate from, LocalDate to);

    /**
     * 漏斗：经分析接入包（K2 PostHog）的漏斗端口查询 8 步（到达 → 发货），结果缓存（{@code analytics.posthog.funnel-cache}）；开关
     * {@code analytics.posthog} 关闭、没有提供方或查询失败时 {@code connected = false}、步骤为空。
     */
    FunnelView funnel(LocalDate from, LocalDate to);

    /**
     * @param campaign CAMPAIGN / CONTENT 层级才有值；空串表示未带活动
     * @param clicks 短链真人点击
     * @param sessions 落地触点数（访问）
     * @param orders 归因子单数（线性模型为权重和）
     * @param margin 只含已发货且成本已入账的子单（K3-1）；没有为空
     * @param marginOrders 计入毛利的子单数（与 orders 同口径），前端据此提示“部分订单未发货”
     * @param newCustomers 首单买家（每天去重后相加）
     */
    record ChannelRow(
            String source,
            String medium,
            String campaign,
            String content,
            long clicks,
            long sessions,
            BigDecimal orders,
            Money revenue,
            Money margin,
            BigDecimal marginOrders,
            long newCustomers) {}

    record DailyPoint(LocalDate date, long clicks, long sessions, BigDecimal orders, Money revenue) {}

    /**
     * @param answer SurveyApi.Answer 名称（含 SKIPPED）
     * @param autoSource 同一子单最后一次非直接访问归因的来源；未归因为空串
     */
    record SelfReportedRow(String answer, String autoSource, long orders, Money revenue) {}

    /** @param connected 漏斗数据源已接入（analytics.posthog 打开且提供方支持漏斗查询，本次查询成功） */
    record FunnelView(boolean connected, List<FunnelStep> steps) {}

    record FunnelStep(String step, long count) {}
}
