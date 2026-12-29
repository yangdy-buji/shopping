package com.yuanyuan.plugin.paymentwechatpay;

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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 微信支付收款：建单（JSAPI：小程序与公众号；H5：手机浏览器；Native 扫码）、查单与关单。 */
final class WechatPayPayments implements PaymentsPort {

    /** 手机微信内置浏览器（公众号 JSAPI，cn-#68）。 */
    static final String CLIENT_OFFICIAL_ACCOUNT = "wechat-h5";

    /** 手机浏览器（不在微信里）：H5 支付（cn-#87）。 */
    static final String CLIENT_MOBILE_BROWSER = "h5";

    private final WechatPayClient client;

    WechatPayPayments(WechatPayClient client) {
        this.client = client;
    }

    @Override
    public PaymentOutcome create(CallContext ctx, CreatePaymentRequest req) {
        String outTradeNo = WechatPayMapping.outNo(req.txnNo(), "out_trade_no");
        if (outTradeNo.length() < 6 || outTradeNo.length() > 32) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay out_trade_no must be 6-32 chars");
        }
        long total = WechatPayMapping.fen(req.amount());
        boolean jsapi = req.payerOpenId() != null && !req.payerOpenId().isBlank();
        boolean h5 = !jsapi && CLIENT_MOBILE_BROWSER.equals(req.clientType());
        if (h5 && !h5Enabled(ctx)) {
            // 手机扫不了自己屏幕上的码，不退回扫码
            throw SpiException.unsupported("wechatpay h5 pay (h5-enabled)");
        }
        String appid = appid(ctx, req, jsapi);
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("appid", appid);
        body.put("mchid", PluginSettings.required(ctx, "mchid", "wechatpay"));
        body.put("description", PluginText.limitCodePoints(description(ctx, req), 127));
        body.put("out_trade_no", outTradeNo);
        body.put("notify_url", PluginSettings.required(ctx, "notify-url", "wechatpay"));
        ObjectNode amount = body.putObject("amount");
        amount.put("total", total);
        amount.put("currency", "CNY");
        if (jsapi) {
            body.putObject("payer").put("openid", req.payerOpenId());
        }
        if (h5) {
            putH5Scene(body, req);
        }
        String path = "/v3/pay/transactions/" + (jsapi ? "jsapi" : h5 ? "h5" : "native");
        JsonNode res =
                client.json(ctx, "create", "POST", path, WechatPayPaymentProvider.JSON.writeValueAsString(body), false);
        return new PaymentOutcome.AwaitingMethod(outTradeNo, frontAction(ctx, req, appid, jsapi, h5, res));
    }

    /** 从下单应答取前端动作（单笔与合单下单的应答相同）。 */
    static FrontAction frontAction(
            CallContext ctx, CreatePaymentRequest req, String appid, boolean jsapi, boolean h5, JsonNode res) {
        if (jsapi) {
            String prepayId = res.path("prepay_id").asString("");
            if (prepayId.isBlank()) {
                throw SpiException.unknownOutcome("wechatpay jsapi returned no prepay_id", null);
            }
            return new FrontAction(FrontAction.Type.WECHAT_JSAPI, jsapiParams(ctx, appid, prepayId));
        } else if (h5) {
            return new FrontAction(FrontAction.Type.REDIRECT_URL, h5Redirect(ctx, req, res));
        } else {
            String codeUrl = res.path("code_url").asString("");
            if (codeUrl.isBlank()) {
                throw SpiException.unknownOutcome("wechatpay native returned no code_url", null);
            }
            return new FrontAction(FrontAction.Type.QR_CODE, codeUrl);
        }
    }

    /** 商户号已开通 H5 支付（参数 {@code h5-enabled}，缺省 false：微信审核通过前下单会被拒，不能把付不了的方式列给买家）。 */
    static boolean h5Enabled(CallContext ctx) {
        return PluginSettings.nonBlank(ctx, "h5-enabled")
                .map(v -> "true".equalsIgnoreCase(v.trim()))
                .orElse(false);
    }

    static Map<String, String> publicConfig(CallContext ctx) {
        String appId = ctx.setting("appid").orElse("");
        return h5Enabled(ctx) ? Map.of("appId", appId, "h5Enabled", "true") : Map.of("appId", appId);
    }

    /** H5 下单必填的场景信息：付款人 IP（微信核对它与打开付款页的 IP）与场景类型。 */
    static void putH5Scene(ObjectNode body, CreatePaymentRequest req) {
        String ip = req.payerClientIp();
        if (ip == null || ip.isBlank()) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay h5 requires the payer client ip");
        }
        ObjectNode scene = body.putObject("scene_info");
        scene.put("payer_client_ip", ip.trim());
        scene.putObject("h5_info").put("type", "Wap");
    }

    /** h5_url 原样使用，只在末尾追加 redirect_url（微信只允许追加这一个参数）；{@code {parent}} 换成父单号。 */
    private static String h5Redirect(CallContext ctx, CreatePaymentRequest req, JsonNode res) {
        String url = res.path("h5_url").asString("");
        if (url.isBlank()) {
            throw SpiException.unknownOutcome("wechatpay h5 returned no h5_url", null);
        }
        String ret = PluginSettings.nonBlank(ctx, "return-url").orElse(null);
        if (ret == null) {
            return url;
        }
        String parent =
                req.transferGroup() == null ? "" : URLEncoder.encode(req.transferGroup(), StandardCharsets.UTF_8);
        return url + (url.contains("?") ? "&" : "?") + "redirect_url="
                + URLEncoder.encode(ret.replace("{parent}", parent), StandardCharsets.UTF_8);
    }

    /**
     * 下单用的 AppID：须是签发付款人 openid 的那个。手机微信内置浏览器（发起端 {@code wechat-h5}，公众号 JSAPI，cn-#68）用公众号 AppID
     * （参数 {@code oa-appid}，没配拒绝）；小程序与扫码用 {@code appid}（小程序 AppID）。
     */
    static String appid(CallContext ctx, CreatePaymentRequest req, boolean jsapi) {
        if (jsapi && CLIENT_OFFICIAL_ACCOUNT.equals(req.clientType())) {
            return PluginSettings.required(ctx, "oa-appid", "wechatpay");
        }
        return PluginSettings.required(ctx, "appid", "wechatpay");
    }

    static String description(CallContext ctx, CreatePaymentRequest req) {
        if (req.statementDescriptor() != null && !req.statementDescriptor().isBlank()) {
            return req.statementDescriptor();
        }
        String base = PluginSettings.nonBlank(ctx, "description").orElse("订单支付");
        return req.transferGroup() == null ? base : base + " " + req.transferGroup();
    }

    /**
     * 调起支付的参数包（小程序 wx.requestPayment、公众号 WeixinJSBridge getBrandWCPayRequest 同一格式）：
     * paySign = SHA256withRSA(appId\ntimeStamp\nnonceStr\npackage\n)。
     */
    private static String jsapiParams(CallContext ctx, String appid, String prepayId) {
        String ts = String.valueOf(ctx.clock().instant().getEpochSecond());
        String nonce = WechatPayCrypto.nonce();
        String pkg = "prepay_id=" + prepayId;
        String paySign = WechatPayCrypto.sign(
                WechatPayClient.merchantKey(ctx), appid + "\n" + ts + "\n" + nonce + "\n" + pkg + "\n");
        ObjectNode p = WechatPayPaymentProvider.JSON.createObjectNode();
        p.put("appId", appid);
        p.put("timeStamp", ts);
        p.put("nonceStr", nonce);
        p.put("package", pkg);
        p.put("signType", "RSA");
        p.put("paySign", paySign);
        return WechatPayPaymentProvider.JSON.writeValueAsString(p);
    }

    @Override
    public MethodPreview inspect(CallContext ctx, String confirmationToken) {
        throw SpiException.unsupported("wechatpay inspect");
    }

    @Override
    public PaymentOutcome confirm(CallContext ctx, ConfirmRequest request) {
        throw SpiException.unsupported("wechatpay confirm");
    }

    @Override
    public PaymentDetails query(CallContext ctx, String channelPaymentId) {
        return WechatPayMapping.details(client.queryOrder(ctx, channelPaymentId), channelPaymentId);
    }

    @Override
    public void cancel(CallContext ctx, String channelPaymentId) {
        JsonNode order = client.queryOrder(ctx, channelPaymentId);
        PaymentStatus st = WechatPayMapping.status(order.path("trade_state").asString(""));
        if (st == PaymentStatus.SUCCEEDED) {
            // 已付款不能关单：交给平台按成功推进（只认一笔成功 / 重复支付退款）
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay order already paid");
        }
        if (st == PaymentStatus.CANCELED) {
            return;
        }
        ObjectNode body = WechatPayPaymentProvider.JSON.createObjectNode();
        body.put("mchid", PluginSettings.required(ctx, "mchid", "wechatpay"));
        client.json(
                ctx,
                "close",
                "POST",
                "/v3/pay/transactions/out-trade-no/" + WechatPayMapping.outNo(channelPaymentId, "out_trade_no")
                        + "/close",
                WechatPayPaymentProvider.JSON.writeValueAsString(body),
                false);
    }
}
