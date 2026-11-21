package com.yuanyuan.growth.api;

import java.util.List;

/**
 * 渠道券码（平台 SPI 计划 G4 步骤 4；评审页 B13：用营销现有的发码能力，promotion 不改）。每个变体一个公开码：经
 * {@code PromotionAdminApi.generateCodes}（批次号 = {@code grw-<变体 id 的 base36>}，幂等）按券模板生成，总兑换次数
 * {@code growth.coupon.max-redemptions}（200），模板须为发码分发、每人限 1（待定 G4-3）；码写进变体文案，所以只能在草稿状态生成。
 * 开关 {@code growth.channel-coupon}。
 */
public interface ChannelCouponApi {

    /**
     * 为帖子的每个变体生成（已有的直接返回）渠道券码并写进文案（「Use code XXXX at checkout.」，不写金额以免价格检查不一致）。
     *
     * @param templateId 券模板（空 = 帖子所属活动的券规则）
     */
    List<ChannelCouponView> issueForPost(IssueCouponCommand command);

    /** 帖子各变体的券码与兑换、使用次数。 */
    List<ChannelCouponView> ofPost(long postId);

    record IssueCouponCommand(long postId, int expectedVersion, Long templateId, long operatorId) {}

    /**
     * @param redemptions 已兑换次数（领到券）
     * @param ordersUsed 用这个码下单的父单数
     */
    record ChannelCouponView(
            long variantId,
            Platform platform,
            long templateId,
            String code,
            String batchNo,
            Integer maxRedemptions,
            long redemptions,
            long ordersUsed) {}
}
