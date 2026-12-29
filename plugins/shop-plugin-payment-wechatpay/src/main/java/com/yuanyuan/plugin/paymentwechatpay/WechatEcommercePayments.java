package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.pluginkit.PluginText;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ConfirmRequest;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.MethodPreview;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentSplit;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.PaymentsPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 合单支付：下单、查单、关单（官方「合单支付」）。 */
final class WechatEcommercePayments implements PaymentsPort {

    /** 官方上限：一个合单最多 50 个子单。 */
    private static final int MAX_SPLITS = 50;

    private final WechatPayClient client;

    WechatEcommercePayments(WechatPayClient client) {
        this.client = client;
    }

    @Override
    public PaymentOutcome create(CallContext ctx, CreatePaymentRequest req) {
        String combineNo = WechatPayMapping.outNo(req.txnNo(), "combine_out_trade_no");
        checkSplits(req);
        boolean jsapi = req.payerOpenId() != null && !req.payerOpenId().isBlank();
        boolean h5 = !jsapi && WechatPayPayments.CLIENT_MOBILE_BROWSER.equals(req.clientType());
        if (h5 && !WechatPayPayments.h5Enabled(ctx)) {
            throw SpiException.unsupported("wechatpay h5 pay (h5-enabled)");
        }
        String appid = WechatPayPayments.appid(ctx, req, jsapi);
        String mchid = PluginSettings.required(ctx, "mchid", "wechatpay");
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("combine_appid", appid);
        body.put("combine_mchid", mchid);
        body.put("combine_out_trade_no", combineNo);
        body.put("notify_url", PluginSettings.required(ctx, "notify-url", "wechatpay"));
        if (jsapi) {
            body.putObject("combine_payer_info").put("openid", req.payerOpenId());
        }
        if (h5) {
            WechatPayPayments.putH5Scene(body, req);
        }
        String description = PluginText.limitCodePoints(WechatPayPayments.description(ctx, req), 127);
        ArrayNode subs = body.putArray("sub_orders");
        for (PaymentSplit s : req.splits()) {
            ObjectNode sub = subs.addObject();
            sub.put("mchid", mchid);
            sub.put("sub_mchid", s.channelAccountId());
            sub.put("out_trade_no", WechatPayMapping.outNo(s.splitNo(), "out_trade_no"));
            sub.put("attach", s.splitNo());
            sub.put("description", description);
            ObjectNode amount = sub.putObject("amount");
            amount.put("total_amount", WechatPayMapping.fen(s.amount()));
            amount.put("currency", "CNY");
            ObjectNode settle = sub.putObject("settle_info");
            settle.put("profit_sharing", true);
            if (s.subsidy().isPositive()) {
                settle.put("subsidy_amount", WechatPayMapping.fen(s.subsidy()));
            }
        }
        JsonNode res = client.json(
                ctx,
                "combine-create",
                "POST",
                "/v3/combine-transactions/" + (jsapi ? "jsapi" : h5 ? "h5" : "native"),
                WechatPayPaymentProvider.JSON.writeValueAsString(body),
                false);
        return new PaymentOutcome.AwaitingMethod(
                combineNo, WechatPayPayments.frontAction(ctx, req, appid, jsapi, h5, res));
    }

    private static void checkSplits(CreatePaymentRequest req) {
        if (req.splits().isEmpty() || req.splits().size() > MAX_SPLITS) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay combine needs 1-50 sub orders");
        }
        Money sum = req.splits().stream()
                .map(PaymentSplit::amount)
                .reduce(Money::plus)
                .orElseThrow();
        if (sum.amount().compareTo(req.amount().amount()) != 0) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay sub orders do not add up");
        }
        for (PaymentSplit s : req.splits()) {
            if (!req.txnNo().equals(WechatEcommerceMapping.combineNo(s.splitNo()))
                    || s.splitNo().length() > 32) {
                throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay sub order no malformed");
            }
        }
    }

    @Override
    public MethodPreview inspect(CallContext ctx, String confirmationToken) {
        throw SpiException.unsupported("wechatpay inspect");
    }

    @Override
    public PaymentOutcome confirm(CallContext ctx, ConfirmRequest request) {
        throw SpiException.unsupported("wechatpay confirm");
    }

    static JsonNode queryCombine(WechatPayClient client, CallContext ctx, String combineNo) {
        return client.json(
                ctx,
                "combine-query",
                "GET",
                "/v3/combine-transactions/out-trade-no/" + WechatPayMapping.outNo(combineNo, "combine_out_trade_no"),
                null,
                false);
    }

    @Override
    public PaymentDetails query(CallContext ctx, String channelPaymentId) {
        return WechatEcommerceMapping.details(queryCombine(client, ctx, channelPaymentId), channelPaymentId);
    }

    @Override
    public void cancel(CallContext ctx, String channelPaymentId) {
        JsonNode order = queryCombine(client, ctx, channelPaymentId);
        PaymentStatus st = WechatEcommerceMapping.status(order);
        if (st == PaymentStatus.SUCCEEDED) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay combine order already paid");
        }
        if (st == PaymentStatus.CANCELED) {
            return;
        }
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("combine_appid", order.path("combine_appid").asString(""));
        ArrayNode subs = body.putArray("sub_orders");
        for (JsonNode sub : order.path("sub_orders")) {
            ObjectNode s = subs.addObject();
            s.put("mchid", sub.path("mchid").asString(""));
            s.put("sub_mchid", sub.path("sub_mchid").asString(""));
            s.put("out_trade_no", sub.path("out_trade_no").asString(""));
        }
        client.json(
                ctx,
                "combine-close",
                "POST",
                "/v3/combine-transactions/out-trade-no/" + channelPaymentId + "/close",
                WechatPayPaymentProvider.JSON.writeValueAsString(body),
                false);
    }
}
