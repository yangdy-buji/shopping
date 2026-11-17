package com.yuanyuan.spi.payment;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** webhook 验签与解析（不经熔断）。验签失败、密钥未配置、请求体不是事件一律抛 {@code INVALID_REQUEST}（{@link PaymentReasons#WEBHOOK_SIGNATURE_INVALID}）。 */
public interface WebhookPort {

    @SpiOperation(timeoutMs = PaymentTimeouts.QUERY_MS)
    ParsedWebhook parse(CallContext ctx, WebhookRequest request);
}
