package com.yuanyuan.plugin.paymentalipay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.pluginkit.PluginText;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 支付宝收款：本地签跳转地址、查单与关单。 */
final class AlipayPayments implements PaymentsPort {

    private final AlipayClient api;

    AlipayPayments(AlipayClient api) {
        this.api = api;
    }

    @Override
    public PaymentOutcome create(CallContext ctx, CreatePaymentRequest req) {
        String outTradeNo = AlipayMapping.outNo(req.txnNo(), "out_trade_no");
        String client = req.clientType() == null ? "web" : req.clientType();
        if (client.equals("miniprogram") || client.equals("app")) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay page pay needs a browser: " + client);
        }
        boolean wap = client.equals("h5");
        ObjectNode biz = AlipayPaymentProvider.JSON.createObjectNode();
        biz.put("out_trade_no", outTradeNo);
        biz.put("total_amount", AlipayMapping.yuanText(req.amount()));
        biz.put("subject", PluginText.limitCodePoints(subject(ctx, req), 256));
        biz.put("product_code", wap ? "QUICK_WAP_WAY" : "FAST_INSTANT_TRADE_PAY");
        Instant expire = ctx.clock()
                .instant()
                .plus(Duration.ofMinutes(PluginSettings.longValue(ctx, "time-expire-minutes", 30)));
        biz.put(
                "time_expire",
                LocalDateTime.ofInstant(expire, AlipayBill.BEIJING).format(AlipayMapping.TIME));
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("notify_url", PluginSettings.required(ctx, "notify-url", "alipay"));
        String ret = returnUrl(ctx, req.transferGroup());
        if (ret != null) {
            extra.put("return_url", ret);
            if (wap) {
                biz.put("quit_url", ret);
            }
        }
        Map<String, String> p =
                AlipayClient.signed(ctx, wap ? "alipay.trade.wap.pay" : "alipay.trade.page.pay", extra, biz);
        String url = AlipayClient.gateway(ctx) + "?" + AlipayCrypto.form(p);
        return new PaymentOutcome.AwaitingMethod(outTradeNo, new FrontAction(FrontAction.Type.REDIRECT_URL, url));
    }

    private String subject(CallContext ctx, CreatePaymentRequest req) {
        if (req.statementDescriptor() != null && !req.statementDescriptor().isBlank()) {
            return req.statementDescriptor();
        }
        String base = ctx.setting("subject").filter(s -> !s.isBlank()).orElse("订单支付");
        return req.transferGroup() == null ? base : base + " " + req.transferGroup();
    }

    private String returnUrl(CallContext ctx, String parent) {
        String t = ctx.setting("return-url").filter(s -> !s.isBlank()).orElse(null);
        if (t == null) {
            return null;
        }
        return t.replace("{parent}", parent == null ? "" : AlipayCrypto.enc(parent));
    }

    @Override
    public MethodPreview inspect(CallContext ctx, String confirmationToken) {
        throw SpiException.unsupported("alipay inspect");
    }

    @Override
    public PaymentOutcome confirm(CallContext ctx, ConfirmRequest request) {
        throw SpiException.unsupported("alipay confirm");
    }

    @Override
    public PaymentDetails query(CallContext ctx, String channelPaymentId) {
        JsonNode o = api.queryOrder(ctx, channelPaymentId);
        if (o == null) {
            return new PaymentDetails(
                    channelPaymentId,
                    PaymentStatus.REQUIRES_PAYMENT_METHOD,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
        return AlipayMapping.details(o, channelPaymentId);
    }

    @Override
    public void cancel(CallContext ctx, String channelPaymentId) {
        JsonNode order = api.queryOrder(ctx, channelPaymentId);
        if (order == null) {
            // 买家没打开过跳转地址：支付宝上没有单可关，旧地址在 time_expire 后不能再付；万一付了按重复支付退款
            return;
        }
        PaymentStatus st = AlipayMapping.status(order.path("trade_status").asString(""));
        if (st == PaymentStatus.SUCCEEDED) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay trade already paid");
        }
        if (st == PaymentStatus.CANCELED) {
            return;
        }
        AlipayClient.Reply r = api.call(ctx, "alipay.trade.close", AlipayMapping.outTrade(channelPaymentId));
        if (r.ok() || "ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            return;
        }
        if ("ACQ.TRADE_STATUS_ERROR".equals(r.subCode())) {
            JsonNode again = api.queryOrder(ctx, channelPaymentId);
            if (again != null
                    && AlipayMapping.status(again.path("trade_status").asString("")) == PaymentStatus.SUCCEEDED) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "alipay trade already paid");
            }
            return;
        }
        throw AlipayClient.classify("close", r, false);
    }
}
