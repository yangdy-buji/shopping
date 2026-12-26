package com.yuanyuan.cnsite;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 支付宝经典网关的进程内桩（中国站 C3-2，cn-#32）：查单、关单、登录换码；应答节点按测试时生成的支付宝私钥签名（接入包按支付宝公钥验签）。
 * 交易在买家「打开跳转地址」（{@link #open}）前不存在；{@link #pay} 把交易改成已支付来模拟回调丢失。只为整链测试，不校验应用签名。
 */
final class AlipayStub {

    private static final Pattern OUT_TRADE_NO = Pattern.compile("\"out_trade_no\"\\s*:\\s*\"([^\"]+)\"");

    record Call(String method, String outTradeNo) {}

    final List<Call> calls = new CopyOnWriteArrayList<>();
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final PrivateKey alipayKey;
    private final HttpServer server;

    AlipayStub(PrivateKey alipayKey) {
        this.alipayKey = alipayKey;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/gateway.do", this::handle);
        server.start();
    }

    String gateway() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do";
    }

    /** 买家打开了收银台（支付宝此时建单，等待付款）。 */
    void open(String outTradeNo) {
        states.putIfAbsent(outTradeNo, "WAIT_BUYER_PAY");
    }

    /** 买家付了款（不发通知）。 */
    void pay(String outTradeNo) {
        states.put(outTradeNo, "TRADE_SUCCESS");
    }

    String state(String outTradeNo) {
        return states.get(outTradeNo);
    }

    long count(String method) {
        return calls.stream().filter(c -> c.method().equals(method)).count();
    }

    private void handle(HttpExchange ex) throws IOException {
        Map<String, String> p = form(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String method = p.getOrDefault("method", "");
        if (method.equals("alipay.system.oauth.token")) {
            // 登录换码（cn-#122）：授权码 AC-x 对应用户 openid-x；成功应答没有 code 字段
            calls.add(new Call(method, p.get("code")));
            String node = "{\"open_id\":\"openid-" + p.get("code") + "\",\"access_token\":\"tok\",\"expires_in\":300}";
            reply(ex, "alipay_system_oauth_token_response", node);
            return;
        }
        Matcher m = OUT_TRADE_NO.matcher(p.getOrDefault("biz_content", ""));
        String outTradeNo = m.find() ? m.group(1) : "";
        calls.add(new Call(method, outTradeNo));
        String state = states.get(outTradeNo);
        String node;
        if (state == null) {
            node =
                    "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\",\"sub_msg\":\"交易不存在\"}";
        } else if (method.equals("alipay.trade.query")) {
            node = "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"" + outTradeNo
                    + "\",\"trade_no\":\"2026AL" + outTradeNo + "\",\"trade_status\":\"" + state
                    + "\",\"total_amount\":\"12.30\"}";
        } else if (method.equals("alipay.trade.close")) {
            states.put(outTradeNo, "TRADE_CLOSED");
            node = "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"" + outTradeNo + "\"}";
        } else {
            node = "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.INVALID_PARAMETER\"}";
        }
        reply(ex, method.replace('.', '_') + "_response", node);
    }

    private void reply(HttpExchange ex, String name, String node) throws IOException {
        byte[] out =
                ("{\"" + name + "\":" + node + ",\"sign\":\"" + sign(node) + "\"}").getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    String sign(String content) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(alipayKey);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, String> form(String body) {
        Map<String, String> p = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                p.put(
                        URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return p;
    }
}
