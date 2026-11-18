package com.yuanyuan.spi.logistics;

import java.util.Map;

/**
 * 入站 webhook 原文。
 *
 * @param headers 名称小写
 */
public record WebhookRequest(Map<String, String> headers, byte[] body) {

    public WebhookRequest {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    @Override
    public String toString() {
        return "WebhookRequest[headers=" + headers.keySet() + ", bytes=" + (body == null ? 0 : body.length) + "]";
    }
}
