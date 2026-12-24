package com.yuanyuan.spi.messaging;

import java.util.List;
import java.util.Objects;

/**
 * 一次回调的解析结果（契约 1.1）。
 *
 * @param eventId 供应商侧的回调 id（重投时不变，平台按它去重与记日志）
 * @param eventType 供应商侧的事件类型原文（如 {@code email.bounced}），只用于日志与指标
 * @param items 要写抑制名单的条目；不需要处理的事件为空
 */
public record FeedbackBatch(String eventId, String eventType, List<MailFeedback> items) {

    public FeedbackBatch {
        Objects.requireNonNull(eventId, "eventId");
        eventType = eventType == null ? "" : eventType;
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 验签通过但无需处理的事件。 */
    public static FeedbackBatch ignored(String eventId, String eventType) {
        return new FeedbackBatch(eventId, eventType, List.of());
    }
}
