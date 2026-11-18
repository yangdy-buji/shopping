package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.Map;

/**
 * 验签通过的 webhook 报文（{@link WebhookPort#verify} 的结果，交回 {@link WebhookPort#parse}）。平台以 {@code dedupKey} 去重写收件箱。
 *
 * @param dedupKey 报文级去重键（如 CJ 的 messageId；供应商不给时由包按内容摘要生成，同一报文必须稳定）
 * @param topic 主题（认不出时为 null）
 * @param body 原始请求体
 * @param headers 请求头（名称小写）
 * @param receivedAt 平台收到的时间
 */
public record VerifiedMessage(
        String dedupKey, EventTopic topic, byte[] body, Map<String, String> headers, Instant receivedAt) {

    public VerifiedMessage {
        Models.text(dedupKey, "message.dedupKey");
        body = body == null ? new byte[0] : body.clone();
        headers = Models.attrs(headers);
        Models.required(receivedAt, "receivedAt");
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    @Override
    public String toString() {
        return "VerifiedMessage[dedupKey=" + dedupKey + ", topic=" + topic + ", body=" + body.length + " bytes]";
    }
}
