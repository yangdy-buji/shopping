package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.plugin.paymentpaypal.PayPalClient.PayPalHttpException;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.PaymentsPort;
import com.yuanyuan.spi.payment.WalletOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** PayPal 收款：确认令牌即已批准的 PayPal 订单，确认即 capture。 */
final class PayPalPayments implements PaymentsPort {

    private static final Logger log = LoggerFactory.getLogger(PayPalPayments.class);

    private final PayPalClient client;

    PayPalPayments(PayPalClient client) {
        this.client = client;
    }

    /** PayPal 不在落单后建单：渠道订单在落单前由 createWalletOrder 建好。 */
    @Override
    public PaymentOutcome create(CallContext ctx, CreatePaymentRequest request) {
        throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal orders are created before the order");
    }

    /** 确认令牌 = 已批准的 PayPal 订单号：取付款人身份（payer id），不扣款。 */
    @Override
    public MethodPreview inspect(CallContext ctx, String confirmationToken) {
        WalletOrder o = PayPalJson.walletOrder(client.getOrder(ctx, confirmationToken));
        if (!o.approved() || o.payer() == null) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal order not approved");
        }
        return o.payer();
    }

    /**
     * capture（PayPal-Request-Id = txnNo）。资金来源被拒（INSTRUMENT_DECLINED 等）返回 FAILED；订单已被 capture（ORDER_ALREADY_CAPTURED）
     * 按查询结果返回。
     */
    @Override
    public PaymentOutcome confirm(CallContext ctx, ConfirmRequest cmd) {
        String orderId = cmd.channelPaymentId();
        try {
            JsonNode order = client.call(ctx, "POST", "/v2/checkout/orders/" + orderId + "/capture", "{}", cmd.txnNo());
            return PayPalJson.paymentResult(order);
        } catch (PayPalHttpException e) {
            if (e.issue != null && PayPalJson.DECLINE_ISSUES.contains(e.issue)) {
                log.info("paypal capture declined: order={} issue={}", orderId, e.issue);
                return new PaymentOutcome.Failed(orderId, FrontAction.none(), e.issue, PayPalJson.failReason(e.issue));
            }
            if ("ORDER_ALREADY_CAPTURED".equals(e.issue)) {
                return PayPalJson.paymentResult(client.getOrder(ctx, orderId));
            }
            throw client.fail("capture", e);
        }
    }

    @Override
    public PaymentDetails query(CallContext ctx, String channelPaymentId) {
        return PayPalJson.queryResult(client.getOrder(ctx, channelPaymentId));
    }

    /** CAPTURE 订单没有作废接口：未扣款即视为已作废；已扣款或处理中抛 STATE。 */
    @Override
    public void cancel(CallContext ctx, String channelPaymentId) {
        PaymentStatus st = PayPalJson.status(client.getOrder(ctx, channelPaymentId));
        if (st == PaymentStatus.SUCCEEDED || st == PaymentStatus.PROCESSING) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "paypal order already captured");
        }
    }
}
