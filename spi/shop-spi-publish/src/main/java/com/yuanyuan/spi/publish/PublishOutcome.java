package com.yuanyuan.spi.publish;

import java.time.Duration;
import java.util.Objects;

/**
 * 发布结果（密封）。内容被平台拒绝是结果（{@link Rejected}，不重试、通知运营），不是异常；可重试与结果未知用 {@code SpiException}：429 →
 * RATE_LIMITED（带 retryAfter）、5xx 与连接失败 → RETRYABLE、401 → AUTH_FAILED、账号未连接 → BUSINESS_REJECTED（ACCOUNT_NOT_LINKED）、写请求读超时 → UNKNOWN_OUTCOME。
 */
public sealed interface PublishOutcome {

    /**
     * 已发出。
     *
     * @param ref 提供方的帖子引用
     * @param url 平台上的帖子地址（可空：平台还没给）
     * @param platformPostId 平台上的帖子 id（可空）
     */
    record Published(ExternalPostRef ref, String url, String platformPostId) implements PublishOutcome {
        public Published {
            Objects.requireNonNull(ref, "ref");
        }
    }

    /**
     * 已受理、平台异步处理中（视频转码、TikTok），之后用 {@link PublisherProvider#status} 查。
     *
     * @param retryAfter 建议多久后查
     */
    record Pending(ExternalPostRef ref, Duration retryAfter) implements PublishOutcome {
        public Pending {
            Objects.requireNonNull(ref, "ref");
            retryAfter = retryAfter == null || retryAfter.isNegative() ? Duration.ofMinutes(1) : retryAfter;
        }
    }

    /**
     * 被平台或提供方拒绝（内容违规、格式不符、重复内容）：不重试。
     *
     * @param reasonCode {@link PublishReasons} 的原因码
     * @param message 平台给的说明（不含凭证与个人信息）
     */
    record Rejected(String reasonCode, String message) implements PublishOutcome {
        public Rejected {
            Objects.requireNonNull(reasonCode, "reasonCode");
            message = message == null ? "" : message;
        }
    }
}
