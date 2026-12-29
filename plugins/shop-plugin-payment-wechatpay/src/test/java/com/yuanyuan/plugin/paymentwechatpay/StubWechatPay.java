package com.yuanyuan.plugin.paymentwechatpay;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 进程内的微信支付 APIv3：核对商户请求签名（错签 401），用平台私钥给应答签名。 */
final class StubWechatPay implements AutoCloseable {

    record Req(String method, String pathAndQuery, String body, boolean signatureOk) {}

    record Res(int status, String body) {}

    static final String SERIAL = "PUB_KEY_ID_TEST";
    private static final Pattern FIELD = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    final List<Req> requests = new CopyOnWriteArrayList<>();
    volatile Function<Req, Res> responder = r -> new Res(404, "{\"code\":\"NOT_FOUND\"}");
    volatile boolean tamperSignature;
    private final HttpServer server;

    StubWechatPay() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String pq = ex.getRequestURI().getRawPath()
                    + (ex.getRequestURI().getRawQuery() == null
                            ? ""
                            : "?" + ex.getRequestURI().getRawQuery());
            String signed = body.contains("name=\"meta\"")
                    ? body.substring(body.indexOf("\r\n\r\n") + 4, body.indexOf("\r\n--", body.indexOf("\r\n\r\n") + 4))
                    : body;
            boolean ok = signatureOk(
                    ex.getRequestMethod(), pq, signed, ex.getRequestHeaders().getFirst("Authorization"));
            Req req = new Req(ex.getRequestMethod(), pq, body, ok);
            requests.add(req);
            Res res = ok ? responder.apply(req) : new Res(401, "{\"code\":\"SIGN_ERROR\"}");
            byte[] out = res.body() == null ? new byte[0] : res.body().getBytes(StandardCharsets.UTF_8);
            String ts = String.valueOf(System.currentTimeMillis() / 1000);
            String nonce = WechatPayCrypto.nonce();
            String sig = WechatPayCrypto.sign(
                    TestKeys.PLATFORM.getPrivate(),
                    WechatPayCrypto.responseMessage(ts, nonce, res.body() == null ? "" : res.body()));
            if (tamperSignature) {
                sig = WechatPayCrypto.sign(TestKeys.MERCHANT.getPrivate(), "other");
            }
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.getResponseHeaders().add("Wechatpay-Timestamp", ts);
            ex.getResponseHeaders().add("Wechatpay-Nonce", nonce);
            ex.getResponseHeaders().add("Wechatpay-Signature", sig);
            ex.getResponseHeaders().add("Wechatpay-Serial", SERIAL);
            ex.sendResponseHeaders(res.status(), res.status() == 204 ? -1 : out.length);
            if (res.status() != 204) {
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(out);
                }
            }
            ex.close();
        });
        server.start();
    }

    private static boolean signatureOk(String method, String pq, String body, String auth) {
        if (auth == null || !auth.startsWith(WechatPayCrypto.AUTH_SCHEMA + " ")) {
            return false;
        }
        Map<String, String> f = new java.util.HashMap<>();
        Matcher m = FIELD.matcher(auth);
        while (m.find()) {
            f.put(m.group(1), m.group(2));
        }
        if (!"1900000001".equals(f.get("mchid")) || !"SERIAL-1".equals(f.get("serial_no"))) {
            return false;
        }
        String msg = WechatPayCrypto.requestMessage(
                method, pq, Long.parseLong(f.get("timestamp")), f.get("nonce_str"), "GET".equals(method) ? "" : body);
        return WechatPayCrypto.verify(TestKeys.MERCHANT.getPublic(), msg, f.get("signature"));
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
