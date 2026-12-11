package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.plugin.paymentpaypal.PayPalClient.PayPalHttpException;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.RefundsPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** PayPal 退款：按 capture 退。 */
final class PayPalRefunds implements RefundsPort {

    private static final Logger log = LoggerFactory.getLogger(PayPalRefunds.class);

    private final PayPalClient client;

    PayPalRefunds(PayPalClient client) {
        this.client = client;
    }

    /** 按 capture 退款（PayPal-Request-Id = attemptNo）。渠道明确拒绝返回 FAILED + issue；已全额退款抛 ALREADY_REFUNDED。 */
    @Override
    public RefundOutcome refund(CallContext ctx, RefundRequest cmd) {
        String captureId = cmd.channelChargeId();
        if (captureId == null) {
            JsonNode cap = PayPalJson.capture(client.getOrder(ctx, cmd.channelPaymentId()));
            captureId = PayPalJson.text(cap, "id");
        }
        if (captureId == null) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal order has no capture");
        }
        ObjectNode body = PayPalJson.JSON.createObjectNode();
        ObjectNode amount = body.putObject("amount");
        amount.put("currency_code", cmd.amount().currency().getCurrencyCode());
        amount.put("value", PayPalJson.value(cmd.amount()));
        body.put("invoice_id", cmd.refundNo());
        try {
            JsonNode r = client.call(
                    ctx, "POST", "/v2/payments/captures/" + captureId + "/refund", body.toString(), cmd.attemptNo());
            return PayPalJson.refundResult(r);
        } catch (PayPalHttpException e) {
            if ("CAPTURE_FULLY_REFUNDED".equals(e.issue)) {
                throw client.fail("refund", e);
            }
            if (e.status == 422 && e.issue != null && PayPalJson.REFUND_REJECT_ISSUES.contains(e.issue)) {
                log.warn("paypal refund rejected: refund={} issue={}", cmd.refundNo(), e.issue);
                return new RefundOutcome.Failed(null, cmd.amount(), e.issue);
            }
            throw client.fail("refund", e);
        }
    }

    @Override
    public RefundOutcome query(CallContext ctx, String channelRefundId) {
        return PayPalJson.refundResult(
                client.callOrFail(ctx, "GET", "/v2/payments/refunds/" + channelRefundId, null, null));
    }
}
