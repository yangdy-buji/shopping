package com.yuanyuan.spi.support;

/**
 * 客服工具契约的标准原因码（{@code SpiException.reasonCode()}，都配 {@code INVALID_REQUEST}），平台翻译成 CHANNEL_OPEN_SIGNATURE_INVALID（400）：
 *
 * <ul>
 *   <li>{@link #SIGNATURE_INVALID}：签名不符、缺签名头、时间戳不合法或超出时间窗、本连接没有配置密钥
 *   <li>{@link #MALFORMED_PAYLOAD}：验签通过但请求体不是合规负载（不是 JSON、缺事件 id 或类型）
 *   <li>{@link #FIELD_TOO_LONG}：字段超过平台落库长度（事件 id 128、会话 id 64、消息 id 40）
 * </ul>
 */
public final class SupportReasons {

    public static final String SIGNATURE_INVALID = "SIGNATURE_INVALID";
    public static final String MALFORMED_PAYLOAD = "MALFORMED_PAYLOAD";
    public static final String FIELD_TOO_LONG = "FIELD_TOO_LONG";

    private SupportReasons() {}
}
