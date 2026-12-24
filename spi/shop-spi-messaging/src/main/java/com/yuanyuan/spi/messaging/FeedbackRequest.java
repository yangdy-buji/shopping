package com.yuanyuan.spi.messaging;

import java.util.Map;

/**
 * 回调原始请求（契约 1.1）：验签需要逐字节原文。
 *
 * @param headers 请求头（名称小写）
 */
public record FeedbackRequest(Map<String, String> headers, byte[] body) {

    public FeedbackRequest {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        body = body == null ? new byte[0] : body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    /** 请求体含收件地址：只输出长度。 */
    @Override
    public String toString() {
        return "FeedbackRequest[headers=" + headers.keySet() + ", body=" + body.length + " bytes]";
    }
}
