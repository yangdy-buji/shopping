package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.pluginkit.PluginText;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.RefundsPort;
import com.yuanyuan.spi.payment.SplitRef;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 平台收付通退款：按子单退，钱从二级商户出（未分账时出冻结的钱，分账后出可用余额，余额不够为 RETRYABLE）。 */
final class WechatEcommerceRefunds implements RefundsPort {

    private static final String PATH = "/v3/ecommerce/refunds/";

    private final WechatPayClient client;

    WechatEcommerceRefunds(WechatPayClient client) {
        this.client = client;
    }

    static String channelRefundId(String subMchid, String outRefundNo) {
        return subMchid + "/" + outRefundNo;
    }

    @Override
    public RefundOutcome refund(CallContext ctx, RefundRequest req) {
        SplitRef split = req.split();
        if (split == null) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay combine refund needs the sub order");
        }
        JsonNode sub = WechatEcommerceSplits.subOrder(client, ctx, split);
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("sub_mchid", split.channelAccountId());
        body.put("sp_appid", PluginSettings.required(ctx, "appid", "wechatpay"));
        body.put("out_trade_no", split.splitNo());
        body.put("out_refund_no", WechatPayMapping.outNo(req.attemptNo(), "out_refund_no"));
        if (req.reason() != null && !req.reason().isBlank()) {
            body.put("reason", PluginText.limitCodePoints(req.reason(), 80));
        }
        body.put("notify_url", PluginSettings.required(ctx, "notify-url", "wechatpay"));
        ObjectNode amount = body.putObject("amount");
        amount.put("refund", WechatPayMapping.fen(req.amount()));
        amount.put("total", sub.path("amount").path("total_amount").asLong());
        amount.put("currency", "CNY");
        client.json(
                ctx,
                "ecommerce-refund",
                "POST",
                PATH + "apply",
                WechatPayPaymentProvider.JSON.writeValueAsString(body),
                true);
        // 受理应答没有退款状态，结果以通知与查询为准
        return new RefundOutcome.Pending(channelRefundId(split.channelAccountId(), req.attemptNo()), req.amount());
    }

    @Override
    public RefundOutcome query(CallContext ctx, String channelRefundId) {
        int i = channelRefundId.indexOf('/');
        if (i <= 0) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "wechatpay refund id malformed");
        }
        JsonNode r = client.json(
                ctx,
                "ecommerce-refund-query",
                "GET",
                PATH + "out-refund-no/" + WechatPayMapping.outNo(channelRefundId.substring(i + 1), "out_refund_no")
                        + "?sub_mchid=" + WechatPayMapping.outNo(channelRefundId.substring(0, i), "sub_mchid"),
                null,
                true);
        String status = r.path("status").asString("");
        RefundStatus st = WechatPayMapping.refundStatus(status);
        Money amount = WechatPayMapping.amountOf(r.path("amount"), "refund");
        return RefundOutcome.of(
                st, channelRefundId, amount, st == RefundStatus.FAILED || st == RefundStatus.CANCELED ? status : null);
    }
}
