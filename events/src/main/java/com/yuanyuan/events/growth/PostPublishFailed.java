package com.yuanyuan.events.growth;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 社媒帖子变体发布失败、不再自动重试（growth-events，平台 SPI 计划 G3 步骤 4）。bizNo = 变体 id。原因：平台或提供方拒绝内容、发布前自动检查不过、
 * 素材不能用、账号未授权、重试用尽等。订阅方（以后的收件箱通知、G4 报表）按变体 id 回查；事件不带文案与账号信息。
 *
 * @param postId 帖子 id
 * @param variantId 变体 id
 * @param platform 平台（PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / X）
 * @param reasonCode 原因码（CONTENT_REJECTED、MEDIA_INVALID、CHECK_FAILED、AUTH、RETRIES_EXHAUSTED 等）
 * @param bizCode 业务身份编码
 */
public record PostPublishFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long postId,
        long variantId,
        String platform,
        String reasonCode,
        String bizCode)
        implements DomainEvent, BizCoded {

    public PostPublishFailed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
