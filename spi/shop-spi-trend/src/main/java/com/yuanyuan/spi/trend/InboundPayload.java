package com.yuanyuan.spi.trend;

import java.time.Instant;
import java.util.Objects;

/**
 * 推送 / 导入的载荷。鉴权与去重由平台做；同一载荷解析两次结果相同（TCK 校验）。{@code toString} 不输出正文。
 *
 * @param contentType {@value #CSV}（每行一条：关键词,链接,备注；首行可以是表头）或提供方自己的类型
 * @param body 正文
 * @param receivedAt 平台收到的时间（作为信号的观察时间）
 */
public record InboundPayload(String contentType, String body, Instant receivedAt) {

    public static final String CSV = "text/csv";

    public InboundPayload {
        if (contentType == null || contentType.isBlank()) {
            throw new IllegalArgumentException("contentType is required");
        }
        body = body == null ? "" : body;
        Objects.requireNonNull(receivedAt, "receivedAt");
    }

    @Override
    public String toString() {
        return "InboundPayload[contentType=" + contentType + ", length=" + body.length() + ", receivedAt=" + receivedAt
                + "]";
    }
}
