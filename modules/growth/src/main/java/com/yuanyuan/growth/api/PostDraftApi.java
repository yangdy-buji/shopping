package com.yuanyuan.growth.api;

import java.util.List;

/**
 * 生成帖子草稿（平台 SPI 计划 G2 步骤 2、8）：后台新建与选品复盘「加推」（X4，source = SELECTION_REVIEW）共用。
 * {@code requestId} 幂等：同一 requestId 只生成一篇，重复调用返回原帖。AI 调用在事务外；AI 不可用或开关 growth.ai-creative 关闭时给空白变体让人写。
 * 不要在事务里调用（内部会调 AI）。总开关 growth.enabled 关闭时 GRW_DISABLED。
 */
public interface PostDraftApi {

    PostAdminApi.PostView createDraft(CreatePostDraftCommand command);

    /** 来源：MANUAL（后台）、SELECTION_REVIEW（选品复盘加推）、TREND（趋势主题一键带入）。 */
    String SOURCE_MANUAL = "MANUAL";

    String SOURCE_SELECTION_REVIEW = "SELECTION_REVIEW";

    String SOURCE_TREND = "TREND";

    /**
     * @param requestId 幂等键（1–64 位）
     * @param topic 主题（运营输入或趋势主题名）
     * @param campaignId 活动（可空；决定 utm_campaign）
     * @param trendTopicId 选品趋势主题（可空；growth 不依赖 selection，由调用方传入）
     * @param trendEvidence 趋势证据摘要（可空，≤ 2000 字；不得含个人信息）
     * @param productIds 引用的商品（产品 id，最多 10 个；可空列表）
     * @param targets 目标平台与账号（至少一个，同一平台只取第一个）
     * @param useAi 是否用 AI 生成文案
     * @param source 见 SOURCE_*
     * @param operatorId 员工 id（系统为 0）
     */
    record CreatePostDraftCommand(
            String requestId,
            String topic,
            Long campaignId,
            Long trendTopicId,
            String trendEvidence,
            List<Long> productIds,
            List<VariantTarget> targets,
            boolean useAi,
            String source,
            long operatorId) {}

    /** @param accountId 社媒账号（可空，提交审核前须选） */
    record VariantTarget(Platform platform, Long accountId) {}
}
