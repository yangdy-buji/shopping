package com.yuanyuan.spi.supply;

import java.time.Instant;
import java.util.Map;

/**
 * webhook 原始请求：平台收下原始字节交给包验签（验签需要逐字节原文）。
 *
 * @param headers 请求头（名称小写）
 * @param body 原始请求体
 * @param receivedAt 平台收到的时间
 */
public record RawWebhook(Map<String, String> headers, byte[] body, Instant receivedAt) {

    public RawWebhook {
        headers = Models.attrs(headers);
        body = body == null ? new byte[0] : body.clone();
        Models.required(receivedAt, "receivedAt");
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    /** 请求体可能含收件人信息：只输出长度。 */
    @Override
    public String toString() {
        return "RawWebhook[headers=" + headers.keySet() + ", body=" + body.length + " bytes]";
    }
}
