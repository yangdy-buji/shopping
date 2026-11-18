package com.yuanyuan.spi.support;

import java.util.Map;

/**
 * 入站原始请求（webhook 或侧栏）：平台收下原始字节交给包验签（验签需要逐字节原文）。
 *
 * @param headers 请求头（名称小写）
 */
public record WebhookRequest(Map<String, String> headers, byte[] body) {

    public WebhookRequest {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        body = body == null ? new byte[0] : body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    /** 请求体含客户邮箱：只输出长度。 */
    @Override
    public String toString() {
        return "WebhookRequest[headers=" + headers.keySet() + ", body=" + body.length + " bytes]";
    }
}
