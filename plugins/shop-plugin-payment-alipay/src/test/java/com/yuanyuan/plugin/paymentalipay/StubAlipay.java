package com.yuanyuan.plugin.paymentalipay;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/** 进程内的支付宝经典网关：核对应用签名（错签回 40002 isv.invalid-signature），用支付宝私钥给应答节点签名；另提供账单下载。 */
final class StubAlipay implements AutoCloseable {

    /** 一次网关请求：接口名、业务参数、全部参数、应用签名是否正确。 */
    record Req(String method, JsonNode biz, Map<String, String> params, boolean signatureOk) {}

    final List<Req> requests = new CopyOnWriteArrayList<>();
    /** 返回应答节点 JSON（不含签名）。 */
    volatile Function<Req, String> responder =
            r -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}";

    volatile boolean tamperSignature;
    final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final HttpServer server;

    StubAlipay() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            Map<String, String> p = AlipayCrypto.parseForm(body);
            boolean ok = AlipayCrypto.verify(
                    TestKeys.APP.getPublic(), AlipayCrypto.signContent(p, Set.of("sign")), p.get("sign"));
            JsonNode biz = AlipayPaymentProvider.JSON.readTree(p.getOrDefault("biz_content", "{}"));
            Req req = new Req(p.get("method"), biz, p, ok);
            requests.add(req);
            String node = ok
                    ? responder.apply(req)
                    : "{\"code\":\"40002\",\"msg\":\"Invalid Arguments\",\"sub_code\":\"isv.invalid-signature\"}";
            String sig =
                    AlipayCrypto.sign(tamperSignature ? TestKeys.APP.getPrivate() : TestKeys.ALIPAY.getPrivate(), node);
            String name = (p.get("method") == null ? "error" : p.get("method").replace('.', '_')) + "_response";
            byte[] out = ("{\"" + name + "\":" + node + ",\"sign\":\"" + sig + "\"}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
            ex.sendResponseHeaders(200, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
            ex.close();
        });
        server.createContext("/bills/", ex -> {
            byte[] f = files.get(ex.getRequestURI().getPath());
            ex.sendResponseHeaders(f == null ? 404 : 200, f == null ? -1 : f.length);
            if (f != null) {
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(f);
                }
            }
            ex.close();
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String gateway() {
        return baseUrl() + "/gateway.do";
    }

    long count(String method) {
        return requests.stream().filter(r -> method.equals(r.method())).count();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
