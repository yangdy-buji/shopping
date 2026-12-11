package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.WebhookPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import java.security.PublicKey;
import java.util.Map;
import java.util.Set;

/** 支付宝异步通知：验签与解析。 */
final class AlipayWebhooks implements WebhookPort {

    @Override
    public ParsedWebhook parse(CallContext ctx, WebhookRequest req) {
        Map<String, String> p = AlipayCrypto.parseForm(req.body());
        PublicKey key = AlipayClient.alipayKey(ctx);
        String sign = p.get("sign");
        if (key == null
                || !"RSA2".equals(p.get("sign_type"))
                || !AlipayCrypto.verify(key, AlipayCrypto.signContent(p, Set.of("sign", "sign_type")), sign)) {
            throw invalidSignature("signature invalid or key missing");
        }
        String appId = ctx.setting("app-id").orElse("");
        if (!appId.isBlank() && !appId.equals(p.get("app_id"))) {
            throw invalidSignature("app_id mismatch");
        }
        String seller = ctx.setting("seller-id").orElse("");
        if (!seller.isBlank() && p.containsKey("seller_id") && !seller.equals(p.get("seller_id"))) {
            throw invalidSignature("seller_id mismatch");
        }
        String outTradeNo = p.getOrDefault("out_trade_no", "");
        String status = p.getOrDefault("trade_status", "");
        String outBizNo = p.getOrDefault("out_biz_no", "");
        boolean refundNotice = !outBizNo.isBlank()
                || !p.getOrDefault("refund_fee", "").isBlank()
                || !p.getOrDefault("gmt_refund", "").isBlank();
        // 收件箱去重键：同一交易同一状态只认一次（notify_id 是否在重发间不变未见承诺，不依赖它）
        String id = outTradeNo + ":" + status + (refundNotice ? ":" + outBizNo : "");
        PaymentEvent event =
                refundNotice ? null : AlipayMapping.event(id, p, ctx.clock().instant());
        return new ParsedWebhook(
                id,
                p.getOrDefault("notify_type", "trade_status_sync") + ":" + status,
                event,
                AlipayPaymentProvider.ACK);
    }

    private SpiException invalidSignature(String why) {
        return SpiException.invalidRequest(PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "alipay notify " + why);
    }
}
