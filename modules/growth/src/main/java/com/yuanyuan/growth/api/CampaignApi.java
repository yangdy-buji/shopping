package com.yuanyuan.growth.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/** 活动（平台 SPI 计划 G2；对应 utm_campaign）。编码 {@code [a-z0-9_]{3,40}}，如 {@code bf2026_kitchen}（待定 G2-3 推荐规则），建后不能改。 */
public interface CampaignApi {

    List<CampaignView> list();

    CampaignView get(long campaignId);

    CampaignView create(SaveCampaignCommand command);

    /** 条件更新；编码不能改。 */
    CampaignView update(long campaignId, int expectedVersion, SaveCampaignCommand command);

    /**
     * @param couponRuleId 券规则 id（G4 渠道券码用，可空）
     * @param budget 预算（可空）
     * @param status ACTIVE / ENDED
     */
    record SaveCampaignCommand(
            String code,
            String name,
            Instant startAt,
            Instant endAt,
            Long couponRuleId,
            Money budget,
            String status,
            long operatorId) {}

    record CampaignView(
            long campaignId,
            String code,
            String name,
            Instant startAt,
            Instant endAt,
            Long couponRuleId,
            Money budget,
            String status,
            int version,
            Instant createdAt,
            Instant updatedAt) {}
}
