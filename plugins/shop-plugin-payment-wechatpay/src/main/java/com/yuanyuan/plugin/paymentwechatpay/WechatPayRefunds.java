package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.pluginkit.PluginText;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundsPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 微信支付退款与退款查询。 */
final class WechatPayRefunds implements RefundsPort {

    private final WechatPayClient client;

    WechatPayRefunds(WechatPayClient client) {
        this.client = client;
    }

    @Override
    public RefundOutcome refund(CallContext ctx, RefundRequest req) {
        String outTradeNo = WechatPayMapping.outNo(req.channelPaymentId(), "out_trade_no");
        String outRefundNo = WechatPayMapping.outNo(req.attemptNo(), "out_refund_no");
        long refund = WechatPayMapping.fen(req.amount());
        // 微信退款要原订单总额：先查单（未支付的订单不能退款）
        JsonNode order = client.queryOrder(ctx, outTradeNo);
        if (WechatPayMapping.status(order.path("trade_state").asString("")) != PaymentStatus.SUCCEEDED) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay order not paid");
        }
        long total = order.path("amount").path("total").asLong();
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("out_trade_no", outTradeNo);
        body.put("out_refund_no", outRefundNo);
        if (req.reason() != null && !req.reason().isBlank()) {
            body.put("reason", PluginText.limitCodePoints(req.reason(), 80));
        }
        body.put("notify_url", PluginSettings.required(ctx, "notify-url", "wechatpay"));
        ObjectNode amount = body.putObject("amount");
        amount.put("refund", refund);
        amount.put("total", total);
        amount.put("currency", "CNY");
        JsonNode res = client.json(
                ctx,
                "refund",
                "POST",
                "/v3/refund/domestic/refunds",
                WechatPayPaymentProvider.JSON.writeValueAsString(body),
                true);
        return WechatPayMapping.refundOutcome(res, outRefundNo, req.amount());
    }

    @Override
    public RefundOutcome query(CallContext ctx, String channelRefundId) {
        JsonNode res = client.json(
                ctx,
                "refund-query",
                "GET",
                "/v3/refund/domestic/refunds/" + WechatPayMapping.outNo(channelRefundId, "out_refund_no"),
                null,
                true);
        return WechatPayMapping.refundOutcome(res, channelRefundId, null);
    }
}
