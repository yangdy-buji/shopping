package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.pluginkit.PluginText;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.TokenCache;
import com.yuanyuan.spi.payment.ShippingInfoPort;
import com.yuanyuan.spi.payment.ShippingInfoRequest;
import com.yuanyuan.spi.payment.ShippingInfoResult;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 小程序发货信息录入（契约 1.2，中国站 cn-#36）：{@code POST /wxa/sec/order/upload_shipping_info}，按「商户号 + 商户订单号」定位订单。
 *
 * <ul>
 *   <li>凭证 {@code miniProgramAppSecret}（小程序 AppSecret），AppID 取连接参数 {@code appid}（与小程序登录同一个）；参数 {@code mp-base-url}（缺省
 *       https://api.weixin.qq.com）
 *   <li>接口调用凭据用 stable_token 普通模式（{@code force_refresh=false}）：买家端小程序登录也用同一 AppID 换 stable_token，强制刷新会让对方缓存的令牌
 *       失效，所以这里永远不强制刷新；令牌失效（40001 / 42001 / 40014）只清本地缓存、按需重试
 *   <li>快递公司编码：平台编码 → 微信 delivery_id（get_delivery_list，约 1400 家），内置承运商字典里中国九家（用正式小程序调接口核对过，cn-#120）；新增快递公司先用
 *       get_delivery_list 核对，再在连接参数 {@code express-codes} 配置（如 {@code DBL=DBL}）。映射不到时不发送，返回 REJECTED
 *       （EXPRESS_CODE_MISSING），配置后在后台重试即可——不发未经核实的编码（每笔支付只有一次修改机会）
 *   <li>errcode：0 上传成功；10060002（已发货）/ 10060023（内容没变）按已上传；-1 与令牌失效、网络错误为 RETRY；其余为 REJECTED
 *   <li>合单支付（包裹带子单号，#1072）改用 {@code upload_combined_shipping_info}：合单号定位整笔支付，每笔子单各带自己的包裹；两种定位都用下单的平台商户号
 * </ul>
 * 日志只记 errcode，不记请求体（含 openid 与联系方式）。
 */
final class WechatShippingInfo implements ShippingInfoPort {

    private static final Logger log = LoggerFactory.getLogger(WechatShippingInfo.class);

    static final String DEFAULT_MP_BASE_URL = "https://api.weixin.qq.com";
    static final String TOKEN_KEY = "mp-stable-token";
    /** 令牌失效：40001 无效、42001 过期、40014 不合法。 */
    static final Set<Long> TOKEN_ERRORS = Set.of(40001L, 42001L, 40014L);
    /** 已有发货信息：10060002 已发货、10060023 发货信息未更新。 */
    static final Set<Long> ALREADY = Set.of(10060002L, 10060023L);
    /** 承运商字典里中国九家的微信快递编码（2026-12-25 用正式小程序调 get_delivery_list 核对，两边编码相同）。其余按连接参数 express-codes。 */
    static final java.util.Map<String, String> BUILT_IN_EXPRESS_CODES = java.util.Map.of(
            "SF", "SF", "ZTO", "ZTO", "YTO", "YTO", "JD", "JD", "YD", "YD", "STO", "STO", "EMS", "EMS", "YZPY", "YZPY",
            "JTSD", "JTSD");

    /** 北京时间（upload_time 用 RFC 3339 带时区）。 */
    static final ZoneOffset BEIJING = ZoneOffset.ofHours(8);

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public ShippingInfoResult upload(CallContext ctx, ShippingInfoRequest req) {
        String mchid = PluginSettings.nonBlank(ctx, "mchid").orElse(null);
        String appid = PluginSettings.nonBlank(ctx, "appid").orElse(null);
        String secret = ctx.credentials()
                .get("miniProgramAppSecret")
                .filter(s -> !s.isBlank())
                .orElse(null);
        if (mchid == null || appid == null || secret == null) {
            return new ShippingInfoResult(
                    ShippingInfoResult.Outcome.REJECTED,
                    "NOT_CONFIGURED",
                    "mchid / appid / miniProgramAppSecret missing");
        }
        if (req.payerOpenId() == null || req.payerOpenId().isBlank()) {
            return new ShippingInfoResult(ShippingInfoResult.Outcome.REJECTED, "PAYER_MISSING", "payer openid missing");
        }
        java.util.Map<String, String> codes = expressCodes(ctx);
        for (ShippingInfoRequest.ShippingPackage p : req.packages()) {
            if (req.logisticsType() == ShippingInfoRequest.LogisticsType.EXPRESS
                    && (p.carrierCode() == null || !codes.containsKey(p.carrierCode()))) {
                return new ShippingInfoResult(
                        ShippingInfoResult.Outcome.REJECTED,
                        "EXPRESS_CODE_MISSING",
                        "no wechat express code for carrier " + p.carrierCode());
            }
        }
        boolean combined = req.packages().stream().anyMatch(p -> !p.splitNo().isEmpty());
        String path = combined ? "upload_combined_shipping_info" : "upload_shipping_info";
        String body = combined ? combinedBody(mchid, req, codes) : body(mchid, req, codes);
        String token;
        try {
            token = ctx.tokens().get(TOKEN_KEY, () -> stableToken(ctx, appid, secret));
        } catch (TokenFailure e) {
            return new ShippingInfoResult(e.outcome, e.code, e.getMessage());
        }
        JsonNode reply;
        try {
            reply = post(ctx, "/wxa/sec/order/" + path + "?access_token=" + token, body);
        } catch (IOException e) {
            log.warn("wechat {} io error: {}", path, e.getClass().getSimpleName());
            return new ShippingInfoResult(ShippingInfoResult.Outcome.RETRY, "IO", "network error");
        }
        long errcode = reply.path("errcode").asLong(0);
        String errmsg = reply.path("errmsg").asString("");
        if (errcode == 0) {
            return ShippingInfoResult.uploaded();
        }
        log.info("wechat {} errcode={}", path, errcode);
        if (ALREADY.contains(errcode)) {
            return new ShippingInfoResult(ShippingInfoResult.Outcome.ALREADY_UPLOADED, String.valueOf(errcode), errmsg);
        }
        if (TOKEN_ERRORS.contains(errcode)) {
            ctx.tokens().invalidate(TOKEN_KEY);
            return new ShippingInfoResult(ShippingInfoResult.Outcome.RETRY, String.valueOf(errcode), errmsg);
        }
        if (errcode == -1) {
            return new ShippingInfoResult(ShippingInfoResult.Outcome.RETRY, "-1", errmsg);
        }
        return new ShippingInfoResult(ShippingInfoResult.Outcome.REJECTED, String.valueOf(errcode), errmsg);
    }

    static String body(String mchid, ShippingInfoRequest req, java.util.Map<String, String> codes) {
        ObjectNode root = WechatPayPaymentProvider.JSON.createObjectNode();
        order(root, mchid, req.channelPaymentId(), req, req.packages(), codes);
        return finish(root, req);
    }

    /** 合单：外层是合单号，每笔子单一段。 */
    static String combinedBody(String mchid, ShippingInfoRequest req, java.util.Map<String, String> codes) {
        ObjectNode root = WechatPayPaymentProvider.JSON.createObjectNode();
        orderKey(root, mchid, req.channelPaymentId());
        ArrayNode subs = root.putArray("sub_orders");
        java.util.Map<String, java.util.List<ShippingInfoRequest.ShippingPackage>> bySplit =
                new java.util.LinkedHashMap<>();
        req.packages()
                .forEach(p -> bySplit.computeIfAbsent(p.splitNo(), k -> new java.util.ArrayList<>())
                        .add(p));
        bySplit.forEach((splitNo, packages) -> order(subs.addObject(), mchid, splitNo, req, packages, codes));
        return finish(root, req);
    }

    private static void orderKey(ObjectNode n, String mchid, String outTradeNo) {
        ObjectNode key = n.putObject("order_key");
        key.put("order_number_type", 1);
        key.put("mchid", mchid);
        key.put("out_trade_no", outTradeNo);
    }

    /** 一笔订单：包裹 ≤ 1 为统一发货（delivery_mode 1），多于 1 为分拆发货（2，带 is_all_delivered）。 */
    private static void order(
            ObjectNode n,
            String mchid,
            String outTradeNo,
            ShippingInfoRequest req,
            java.util.List<ShippingInfoRequest.ShippingPackage> packages,
            java.util.Map<String, String> codes) {
        orderKey(n, mchid, outTradeNo);
        n.put("logistics_type", req.logisticsType().code());
        boolean split = packages.size() > 1;
        n.put("delivery_mode", split ? 2 : 1);
        if (split) {
            n.put("is_all_delivered", req.allDelivered());
        }
        ArrayNode list = n.putArray("shipping_list");
        for (ShippingInfoRequest.ShippingPackage p : packages) {
            ObjectNode x = list.addObject();
            if (p.trackingNo() != null && !p.trackingNo().isBlank()) {
                x.put("tracking_no", p.trackingNo());
            }
            if (p.carrierCode() != null && codes.containsKey(p.carrierCode())) {
                x.put("express_company", codes.get(p.carrierCode()));
            }
            x.put("item_desc", truncate(p.itemDesc() == null || p.itemDesc().isBlank() ? "商品" : p.itemDesc(), 120));
            if (p.receiverContact() != null && !p.receiverContact().isBlank()) {
                x.putObject("contact").put("receiver_contact", p.receiverContact());
            }
        }
    }

    private static String finish(ObjectNode root, ShippingInfoRequest req) {
        root.put(
                "upload_time",
                req.uploadTime()
                        .truncatedTo(ChronoUnit.MILLIS)
                        .atOffset(BEIJING)
                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        root.putObject("payer").put("openid", req.payerOpenId());
        return root.toString();
    }

    /** 内置编码 + 连接参数 express-codes（逗号分隔的 平台编码=微信编码，覆盖内置）。 */
    static java.util.Map<String, String> expressCodes(CallContext ctx) {
        java.util.Map<String, String> m = new java.util.HashMap<>(BUILT_IN_EXPRESS_CODES);
        ctx.setting("express-codes").ifPresent(v -> {
            for (String pair : v.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && eq < pair.length() - 1) {
                    m.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        });
        return m;
    }

    static String truncate(String s, int max) {
        return PluginText.limitCodePoints(s, max);
    }

    /** stable_token 普通模式：永不 force_refresh（见类注释）。提前 5 分钟过期。 */
    private TokenCache.Token stableToken(CallContext ctx, String appid, String secret) {
        ObjectNode b = WechatPayPaymentProvider.JSON.createObjectNode();
        b.put("grant_type", "client_credential");
        b.put("appid", appid);
        b.put("secret", secret);
        b.put("force_refresh", false);
        JsonNode reply;
        try {
            reply = post(ctx, "/cgi-bin/stable_token", b.toString());
        } catch (IOException e) {
            throw new TokenFailure(ShippingInfoResult.Outcome.RETRY, "IO", "stable_token network error");
        }
        String token = reply.path("access_token").asString(null);
        if (token == null || token.isBlank()) {
            long errcode = reply.path("errcode").asLong(-1);
            log.warn("wechat stable_token errcode={}", errcode);
            throw new TokenFailure(
                    errcode == -1 ? ShippingInfoResult.Outcome.RETRY : ShippingInfoResult.Outcome.REJECTED,
                    "TOKEN_" + errcode,
                    "stable_token failed");
        }
        long expiresIn = reply.path("expires_in").asLong(7200);
        return new TokenCache.Token(token, ctx.clock().instant().plusSeconds(Math.max(60, expiresIn - 300)));
    }

    private JsonNode post(CallContext ctx, String pathAndQuery, String body) throws IOException {
        ctx.checkDeadline();
        String base = PluginSettings.nonBlank(ctx, "mp-base-url")
                .orElse(DEFAULT_MP_BASE_URL)
                .replaceAll("/$", "");
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + pathAndQuery))
                .timeout(Duration.ofMillis(PluginSettings.longValue(ctx, "read-timeout-ms", 10000)))
                .header("Content-Type", "application/json")
                .header("User-Agent", "shop-plugin-payment-wechatpay")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        if (res.statusCode() / 100 != 2) {
            throw new IOException("http " + res.statusCode());
        }
        try {
            return WechatPayPaymentProvider.JSON.readTree(res.body());
        } catch (JacksonException e) {
            throw new IOException("bad json", e);
        }
    }

    /** 换令牌失败：带出结果分类（不走 SpiException，平台据结果重试或列出）。 */
    static final class TokenFailure extends RuntimeException {
        final ShippingInfoResult.Outcome outcome;
        final String code;

        TokenFailure(ShippingInfoResult.Outcome outcome, String code, String message) {
            super(message, null, false, false);
            this.outcome = outcome;
            this.code = code;
        }
    }
}
