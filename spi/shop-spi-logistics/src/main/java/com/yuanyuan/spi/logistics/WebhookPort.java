package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;

/** 入站 webhook（不经熔断）。原始字节由平台收下、收件箱由平台写；包只验签与标准化。 */
public interface WebhookPort {

    /**
     * 验签（密钥为连接凭证 {@code webhookSecret}）并标准化。签名不对、未配置密钥或请求体不是合法事件抛 {@code INVALID_REQUEST}
     * （{@link ShippingReasons#WEBHOOK_SIGNATURE_INVALID}）。测试模式事件只标 {@link ShippingNotification#testMode()}，是否丢弃由平台决定。
     */
    ShippingNotification parse(CallContext ctx, WebhookRequest request);
}
