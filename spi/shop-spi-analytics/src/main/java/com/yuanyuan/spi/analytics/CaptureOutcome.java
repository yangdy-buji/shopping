package com.yuanyuan.spi.analytics;

import java.util.List;
import java.util.Objects;

/**
 * 一批事件的采集结果。网络、限流、服务端错误、鉴权失败用 {@code SpiException}（RETRYABLE、RATE_LIMITED、QUOTA_EXHAUSTED、AUTH_FAILED）；
 * 提供方明确拒收（请求格式被判非法等，重发也不会成功）用 {@link Rejected}，平台把这些事件置为放弃、不重试。
 */
public sealed interface CaptureOutcome {

    /** 整批已受理。 */
    record Accepted(int count) implements CaptureOutcome {}

    /**
     * 被拒收的事件（其余视为已受理）。
     *
     * @param eventIds 被拒的事件 id；整批被拒时为整批
     * @param reason 原因（提供方的错误类型或状态码，不含事件内容）
     */
    record Rejected(List<String> eventIds, String reason) implements CaptureOutcome {
        public Rejected {
            eventIds = List.copyOf(Objects.requireNonNull(eventIds, "eventIds"));
            reason = reason == null ? "" : reason;
        }
    }
}
