package com.yuanyuan.spi.logistics;

import java.util.Map;

/**
 * 入站 webhook 原文。
 *
 * @param headers 名称小写
 */
public record WebhookRequest(Map<String, String> headers, byte[] body) {

    /**
     * 推送地址最后一段的密钥，由平台入口放在这个名字下（契约 1.4，cn-#126）：供应商推送没有签名时（顺丰），包用它判断请求来源。
     * 请求自己带的同名头会被平台丢弃。
     */
    public static final String PATH_TOKEN = "x-webhook-path-token";

    public WebhookRequest {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    @Override
    public String toString() {
        return "WebhookRequest[headers=" + headers.keySet() + ", bytes=" + (body == null ? 0 : body.length) + "]";
    }
}
