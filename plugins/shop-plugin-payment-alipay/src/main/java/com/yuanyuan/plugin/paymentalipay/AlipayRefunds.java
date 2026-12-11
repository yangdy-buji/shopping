package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.pluginkit.PluginText;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.RefundsPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 支付宝退款与退款查询。 */
final class AlipayRefunds implements RefundsPort {

    private final AlipayClient api;

    AlipayRefunds(AlipayClient api) {
        this.api = api;
    }

    @Override
    public RefundOutcome refund(CallContext ctx, RefundRequest req) {
        String outTradeNo = AlipayMapping.outNo(req.channelPaymentId(), "out_trade_no");
        String outRequestNo = AlipayMapping.outNo(req.attemptNo(), "out_request_no");
        ObjectNode biz = AlipayPaymentProvider.JSON.createObjectNode();
        biz.put("out_trade_no", outTradeNo);
        biz.put("refund_amount", AlipayMapping.yuanText(req.amount()));
        biz.put("out_request_no", outRequestNo);
        if (req.reason() != null && !req.reason().isBlank()) {
            biz.put("refund_reason", PluginText.limitCodePoints(req.reason(), 256));
        }
        AlipayClient.Reply r = api.call(ctx, "alipay.trade.refund", biz);
        if (!r.ok()) {
            throw AlipayClient.classify("refund", r, true);
        }
        if ("Y".equals(r.body().path("fund_change").asString(""))) {
            return RefundOutcome.of(
                    RefundStatus.SUCCEEDED, AlipayMapping.refundId(outTradeNo, outRequestNo), req.amount(), null);
        }
        // fund_change = N：同一退款请求号重复提交时也是 N（之前那次可能已退成），以退款查询为准
        RefundOutcome q = queryRefund(ctx, outTradeNo, outRequestNo);
        return q.amount() == null ? RefundOutcome.of(q.status(), q.channelRefundId(), req.amount(), null) : q;
    }

    @Override
    public RefundOutcome query(CallContext ctx, String channelRefundId) {
        int i = channelRefundId == null ? -1 : channelRefundId.indexOf(':');
        if (i <= 0) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "alipay refund id malformed");
        }
        return queryRefund(ctx, channelRefundId.substring(0, i), channelRefundId.substring(i + 1));
    }

    /**
     * 退款查询：返回了这笔退款（out_request_no 有值）且 refund_status 为空或 REFUND_SUCCESS 即已退成；查不到退款记录按处理中（退款请求未到支付宝时
     * 平台按超时规则处理，不当成失败另起一笔）。
     */
    private RefundOutcome queryRefund(CallContext ctx, String outTradeNo, String outRequestNo) {
        ObjectNode biz = AlipayMapping.outTrade(outTradeNo);
        biz.put("out_request_no", AlipayMapping.outNo(outRequestNo, "out_request_no"));
        biz.putArray("query_options").add("gmt_refund_pay");
        AlipayClient.Reply r = api.call(ctx, "alipay.trade.fastpay.refund.query", biz);
        if (!r.ok()) {
            throw AlipayClient.classify("refund-query", r, true);
        }
        JsonNode b = r.body();
        String id = AlipayMapping.refundId(outTradeNo, outRequestNo);
        boolean found = !b.path("out_request_no").asString("").isBlank()
                || !b.path("refund_amount").asString("").isBlank();
        String st = b.path("refund_status").asString("");
        RefundStatus status =
                found && (st.isBlank() || "REFUND_SUCCESS".equals(st)) ? RefundStatus.SUCCEEDED : RefundStatus.PENDING;
        return RefundOutcome.of(
                status, id, AlipayMapping.yuan(b.path("refund_amount").asString(null)), null);
    }
}
