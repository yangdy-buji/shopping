package com.yuanyuan.cnsite;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 微信支付 APIv3 的进程内桩（中国站 C3-1c，cn-#31）：Native / JSAPI 建单、按商户单号查单、关单、退款；应答按测试时生成的平台私钥签名
 * （接入包按微信支付公钥验签）。不发回调，测试用 {@link #pay} 把订单改成已支付来模拟“回调丢失”。只为整链测试，不校验商户签名。
 */
final class WechatPayStub {

    static final String SERIAL = "PUB_KEY_ID_CN";
    private static final Pattern OUT_TRADE_NO = Pattern.compile("\"out_trade_no\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern TOTAL = Pattern.compile("\"total\"\\s*:\\s*(\\d+)");

    private static final Pattern OUT_REFUND_NO = Pattern.compile("\"out_refund_no\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern REFUND = Pattern.compile("\"refund\"\\s*:\\s*(\\d+)");

    record Call(String method, String path, String body) {}

    final List<Call> calls = new CopyOnWriteArrayList<>();
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final Map<String, Long> totals = new ConcurrentHashMap<>();
    private final PrivateKey platformKey;
    private final HttpServer server;
    /** 平台收付通（多商家，iteration-5 #1071）。 */
    final WechatEcommerceStub ecommerce;

    WechatPayStub(PrivateKey platformKey) {
        this.platformKey = platformKey;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/v3/pay/transactions/", this::handle);
        server.createContext("/v3/refund/domestic/refunds", this::refund);
        server.createContext("/cgi-bin/stable_token", this::mp);
        server.createContext("/wxa/sec/order/upload_shipping_info", this::mp);
        ecommerce = new WechatEcommerceStub(server, this::reply);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** 买家在微信里付了款（不发回调）。 */
    void pay(String outTradeNo) {
        states.put(outTradeNo, "SUCCESS");
    }

    String state(String outTradeNo) {
        return states.get(outTradeNo);
    }

    /** 小程序发货信息录入依次返回的 errcode（cn-#36）；空了返回 0。 */
    final java.util.Queue<Long> uploadErrcodes = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** 小程序服务端接口（cn-#36）：stable_token 回固定令牌，upload_shipping_info 按 {@link #uploadErrcodes} 回 errcode。 */
    private void mp(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getRawQuery();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(new Call(ex.getRequestMethod(), path + (query == null ? "" : "?" + query), body));
        String out;
        if (path.equals("/cgi-bin/stable_token")) {
            out = "{\"access_token\":\"MPTOKEN\",\"expires_in\":7200}";
        } else {
            Long code = uploadErrcodes.poll();
            out = "{\"errcode\":" + (code == null ? 0 : code) + ",\"errmsg\":\"ok\"}";
        }
        byte[] b = out.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        try (java.io.OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }

    List<Call> uploads() {
        return calls.stream()
                .filter(c -> c.path().startsWith("/wxa/sec/order/upload_shipping_info"))
                .toList();
    }

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(new Call(method, path, body));
        String prefix = "/v3/pay/transactions/out-trade-no/";
        if ("POST".equals(method) && (path.endsWith("/native") || path.endsWith("/jsapi") || path.endsWith("/h5"))) {
            String otn = group(OUT_TRADE_NO, body);
            states.putIfAbsent(otn, "NOTPAY");
            totals.put(otn, Long.parseLong(group(TOTAL, body)));
            reply(
                    ex,
                    200,
                    path.endsWith("/native")
                            ? "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=" + otn + "\"}"
                            : path.endsWith("/h5")
                                    ? "{\"h5_url\":\"https://wx.tenpay.com/checkmweb?prepay_id=wx" + otn + "\"}"
                                    : "{\"prepay_id\":\"wx" + otn + "\"}");
        } else if ("POST".equals(method) && path.startsWith(prefix) && path.endsWith("/close")) {
            String otn = path.substring(prefix.length(), path.length() - "/close".length());
            states.computeIfPresent(otn, (k, v) -> "NOTPAY".equals(v) ? "CLOSED" : v);
            reply(ex, 204, "");
        } else if ("GET".equals(method) && path.startsWith(prefix)) {
            String otn = path.substring(prefix.length());
            String state = states.get(otn);
            if (state == null) {
                reply(ex, 404, "{\"code\":\"ORDER_NOT_EXIST\",\"message\":\"order not exist\"}");
                return;
            }
            long total = totals.get(otn);
            String paid = "SUCCESS".equals(state)
                    ? ",\"transaction_id\":\"4200" + otn.hashCode()
                            + "\",\"success_time\":\"2026-12-03T12:00:00+08:00\""
                    : "";
            reply(
                    ex,
                    200,
                    "{\"mchid\":\"1900000001\",\"out_trade_no\":\"" + otn + "\",\"trade_state\":\"" + state + "\""
                            + paid + ",\"amount\":{\"total\":" + total + ",\"payer_total\":" + total
                            + ",\"currency\":\"CNY\"}}");
        } else {
            reply(ex, 404, "{\"code\":\"NOT_FOUND\",\"message\":\"no route\"}");
        }
    }

    /** 退款：受理即成功。 */
    private void refund(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(new Call(ex.getRequestMethod(), ex.getRequestURI().getPath(), body));
        String no = group(OUT_REFUND_NO, body);
        String amount = group(REFUND, body);
        reply(
                ex,
                200,
                "{\"refund_id\":\"5030" + no + "\",\"out_refund_no\":\"" + no + "\",\"status\":\"SUCCESS\","
                        + "\"success_time\":\"2026-12-28T12:00:00+08:00\",\"amount\":{\"refund\":" + amount
                        + ",\"payer_refund\":" + amount + ",\"currency\":\"CNY\"}}");
    }

    private static String group(Pattern p, String s) {
        Matcher m = p.matcher(s);
        if (!m.find()) {
            throw new IllegalArgumentException("missing " + p.pattern());
        }
        return m.group(1);
    }

    private void reply(HttpExchange ex, int status, String body) throws IOException {
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.getResponseHeaders().add("Request-ID", "req-" + nonce);
        ex.getResponseHeaders().add("Wechatpay-Timestamp", ts);
        ex.getResponseHeaders().add("Wechatpay-Nonce", nonce);
        ex.getResponseHeaders().add("Wechatpay-Serial", SERIAL);
        ex.getResponseHeaders().add("Wechatpay-Signature", sign(ts + "\n" + nonce + "\n" + body + "\n"));
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        if (status == 204) {
            ex.sendResponseHeaders(204, -1);
        } else {
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
        }
        ex.close();
    }

    private String sign(String message) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(platformKey);
            s.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
