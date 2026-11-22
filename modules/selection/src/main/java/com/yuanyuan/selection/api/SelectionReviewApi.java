package com.yuanyuan.selection.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 上架后复盘、AI 采纳率与命中率（平台 SPI 计划 X4；选品页「上架后复盘」；设计变更 platform-spi #660–#679）。卡片由任务 {@code selection.review-cards}
 * 生成；运营在卡片上采纳或不采纳 AI 建议，采纳后执行对应动作（加推 → 帖子草稿；调整 → 改标题 / 主图的修改建议；建议下架 → 下架）。动作网关（N2）
 * 合并前「采纳」= 人在后台确认即执行。
 */
public interface SelectionReviewApi {

    /** 未处理（有 AI 建议、还没采纳或不采纳）、已处理、全部。 */
    String PENDING = "PENDING";

    String ACTED = "ACTED";

    String ALL = "ALL";

    /** 开关：总开关 selection.enabled 与 selection.review 都打开。 */
    boolean enabled();

    List<ReviewView> reviews(String status, int limit);

    ReviewView review(long reviewId);

    /** 采纳或不采纳；采纳后执行动作失败时卡片仍为未处理（SEL_REVIEW_ACTION_FAILED，details.reasonKey）。不要在事务里调用。 */
    ReviewView act(ActCommand command);

    /** 最近 {@code months} 个月（含当月）的采纳率与命中率，与各来源的可信度。 */
    AiStatsView aiStats(int months);

    /** 立即生成到期卡片（任务与测试共用；开关关闭返回 0）。 */
    int generateDue();

    /** 立即回填 30 天结果并重算月度汇总（任务与测试共用；开关关闭返回 0）。 */
    int refreshHitRates();

    /**
     * @param adopt 采纳 AI 建议（false = 不采纳，只记录）
     * @param title 调整：新标题（可空；空时用 AI 的建议标题）
     * @param mainImageUrl 调整：新主图（须是商品已有图片之一；可空）
     */
    record ActCommand(long reviewId, boolean adopt, String note, String title, String mainImageUrl, long operatorId) {}

    /**
     * @param metricsJson 指标（ReviewMetricsAssembler 的 JSON：销量、毛利、流量与渠道、售后、评分、货源、热度走势、预期与对比、同类对照、标注）
     * @param verdict ABOVE / WITHIN / BELOW / NO_EXPECTATION（资源 key {@code SELECTION_REVIEW_VERDICT.*}）
     * @param aiStatus OK / NOT_GENERATED
     * @param aiRecommendation 护栏后的建议（{@code SELECTION_REVIEW_REC.*}）；AI 不可用为空
     * @param guardCode 护栏改写原因（{@code SELECTION_REVIEW_GUARD.*}）
     * @param delistConditions 满足的下架条件（{@code SELECTION_REVIEW_CONDITION.*}）
     * @param imageOptions 调整主图时可选的商品图片
     * @param pendingInboxItemId 已采纳下架、在「待我处理」里等批准的收件箱条目（AGW；没有为空）
     */
    record ReviewView(
            long reviewId,
            long listingId,
            long decisionId,
            long offerId,
            long productId,
            String title,
            String imageUrl,
            String period,
            int periodDays,
            Instant windowFrom,
            Instant windowTo,
            LocalDate bizDate,
            String metricsJson,
            String verdict,
            String aiStatus,
            String aiRecommendation,
            String aiRaw,
            String guardCode,
            List<String> delistConditions,
            List<String> reasons,
            Adjustments adjustments,
            String humanAction,
            String actionStatus,
            String actionResultJson,
            String actionNote,
            Long actedBy,
            Instant actedAt,
            String outcomeLabel,
            List<String> imageOptions,
            Instant createdAt,
            Long pendingInboxItemId) {}

    record Adjustments(String title, String imageHint, String priceHint) {}

    record AiStatsView(boolean enabled, List<MonthStats> months, List<SourceReliability> sources) {}

    /**
     * @param kind LISTING（上架决策）/ REVIEW（复盘建议）
     * @param recommendation AI 建议或 ALL
     * @param adoptionRate adopted ÷ acted（没有为空）
     * @param aiHitRate aiHits ÷ aiEvaluated
     * @param humanHitRate humanHits ÷ humanEvaluated
     */
    record MonthStats(
            String month,
            String kind,
            String recommendation,
            int total,
            int acted,
            int adopted,
            BigDecimal adoptionRate,
            int aiEvaluated,
            int aiHits,
            BigDecimal aiHitRate,
            int humanEvaluated,
            int humanHits,
            BigDecimal humanHitRate) {}

    /** @param reliability 由该来源支撑上架的商品中 30 天达到预期的比例（近 6 个月；没有可评估的为空） */
    record SourceReliability(String sourceCode, int evaluated, int met, BigDecimal reliability) {}
}
