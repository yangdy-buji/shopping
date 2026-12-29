package com.yuanyuan.plugin.paymentwechatpay;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.payment.ShippingInfoRequest;
import com.yuanyuan.spi.payment.ShippingInfoResult;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 小程序发货信息录入（cn-#36）：请求体、stable_token 只用普通模式并缓存、errcode 分类。 */
class WechatShippingInfoTest {

    record Call(String path, String body) {}

    private HttpServer server;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    /** upload_shipping_info 依次返回的 errcode；空了返回 0。 */
    private final Queue<Long> uploadErrcodes = new ArrayDeque<>();

    private final WechatPayPaymentProvider provider = new WechatPayPaymentProvider();
    private CallContext ctx;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String pq = ex.getRequestURI().getRawPath()
                    + (ex.getRequestURI().getRawQuery() == null
                            ? ""
                            : "?" + ex.getRequestURI().getRawQuery());
            calls.add(new Call(pq, body));
            String out;
            if (pq.startsWith("/cgi-bin/stable_token")) {
                out = "{\"access_token\":\"TOKEN" + calls.size() + "\",\"expires_in\":7200}";
            } else {
                Long code;
                synchronized (uploadErrcodes) {
                    code = uploadErrcodes.poll();
                }
                out = "{\"errcode\":" + (code == null ? 0 : code) + ",\"errmsg\":\"x\"}";
            }
            byte[] b = out.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
            ex.close();
        });
        server.start();
        Map<String, String> settings = new HashMap<>();
        settings.put("mp-base-url", "http://127.0.0.1:" + server.getAddress().getPort());
        settings.put("mchid", "1900000001");
        settings.put("appid", "wx-app");
        settings.put("express-codes", "SF=SF, DBL = DBL");
        ctx = TckCallContexts.of(Map.of("miniProgramAppSecret", "mp-secret"), settings);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ShippingInfoResult upload(ShippingInfoRequest r) {
        return provider.shippingInfo().orElseThrow().upload(ctx, r);
    }

    private static ShippingInfoRequest express(int packages) {
        List<ShippingInfoRequest.ShippingPackage> ps = new java.util.ArrayList<>();
        for (int i = 0; i < packages; i++) {
            ps.add(new ShippingInfoRequest.ShippingPackage("SF100" + i, "SF", "保温杯 等 2 件", "+86-138****1234"));
        }
        return new ShippingInfoRequest(
                "TXN1234567890",
                "oPAYER",
                ShippingInfoRequest.LogisticsType.EXPRESS,
                true,
                ps,
                Instant.parse("2026-12-03T02:00:00Z"));
    }

    @Test
    void uploadsByMerchantOrderNumberWithAStableToken() {
        assertThat(upload(express(1)).outcome()).isEqualTo(ShippingInfoResult.Outcome.UPLOADED);

        assertThat(calls).hasSize(2);
        JsonNode token = WechatPayPaymentProvider.JSON.readTree(calls.get(0).body());
        assertThat(calls.get(0).path()).isEqualTo("/cgi-bin/stable_token");
        assertThat(token.path("appid").asString()).isEqualTo("wx-app");
        // 普通模式：强制刷新会让小程序登录那边缓存的令牌失效
        assertThat(token.path("force_refresh").asBoolean(true)).isFalse();

        assertThat(calls.get(1).path()).isEqualTo("/wxa/sec/order/upload_shipping_info?access_token=TOKEN1");
        JsonNode b = WechatPayPaymentProvider.JSON.readTree(calls.get(1).body());
        assertThat(b.path("order_key").path("order_number_type").asInt()).isEqualTo(1);
        assertThat(b.path("order_key").path("mchid").asString()).isEqualTo("1900000001");
        assertThat(b.path("order_key").path("out_trade_no").asString()).isEqualTo("TXN1234567890");
        assertThat(b.path("logistics_type").asInt()).isEqualTo(1);
        assertThat(b.path("delivery_mode").asInt()).isEqualTo(1);
        assertThat(b.has("is_all_delivered")).isFalse();
        JsonNode p = b.path("shipping_list").get(0);
        assertThat(p.path("tracking_no").asString()).isEqualTo("SF1000");
        assertThat(p.path("express_company").asString()).isEqualTo("SF");
        assertThat(p.path("contact").path("receiver_contact").asString()).isEqualTo("+86-138****1234");
        assertThat(b.path("upload_time").asString()).isEqualTo("2026-12-03T10:00:00+08:00");
        assertThat(b.path("payer").path("openid").asString()).isEqualTo("oPAYER");

        // 令牌缓存：第二次只调上传
        upload(express(1));
        assertThat(calls).hasSize(3);
    }

    @Test
    void severalPackagesAreASplitDelivery() {
        upload(express(3));
        JsonNode b = WechatPayPaymentProvider.JSON.readTree(calls.getLast().body());
        assertThat(b.path("delivery_mode").asInt()).isEqualTo(2);
        assertThat(b.path("is_all_delivered").asBoolean()).isTrue();
        assertThat(b.path("shipping_list")).hasSize(3);
    }

    /** 合单支付（iteration-5 #1072）：合单号定位整笔支付，每笔子单带自己的包裹。 */
    @Test
    void combinedPaymentsReportEachSubOrderSeparately() {
        ShippingInfoRequest r = new ShippingInfoRequest(
                "TXN1",
                "oPAYER",
                ShippingInfoRequest.LogisticsType.EXPRESS,
                true,
                List.of(
                        new ShippingInfoRequest.ShippingPackage("SF1", "SF", "保温杯*1", null, "TXN1_01"),
                        new ShippingInfoRequest.ShippingPackage("YT1", "YTO", "茶杯*1", null, "TXN1_02"),
                        new ShippingInfoRequest.ShippingPackage("SF2", "SF", "杯盖*1", null, "TXN1_01")),
                Instant.parse("2026-12-03T02:00:00Z"));

        assertThat(new WechatEcommerceProvider()
                        .shippingInfo()
                        .orElseThrow()
                        .upload(ctx, r)
                        .outcome())
                .isEqualTo(ShippingInfoResult.Outcome.UPLOADED);

        assertThat(calls.getLast().path()).startsWith("/wxa/sec/order/upload_combined_shipping_info?access_token=");
        JsonNode b = WechatPayPaymentProvider.JSON.readTree(calls.getLast().body());
        assertThat(b.path("order_key").path("out_trade_no").asString()).isEqualTo("TXN1");
        assertThat(b.has("shipping_list")).isFalse();
        assertThat(b.path("payer").path("openid").asString()).isEqualTo("oPAYER");
        JsonNode first = b.path("sub_orders").get(0);
        assertThat(first.path("order_key").path("out_trade_no").asString()).isEqualTo("TXN1_01");
        assertThat(first.path("order_key").path("mchid").asString()).isEqualTo("1900000001");
        assertThat(first.path("delivery_mode").asInt()).isEqualTo(2);
        assertThat(first.path("shipping_list")).hasSize(2);
        JsonNode second = b.path("sub_orders").get(1);
        assertThat(second.path("delivery_mode").asInt()).isEqualTo(1);
        assertThat(second.path("shipping_list").get(0).path("express_company").asString())
                .isEqualTo("YTO");
    }

    @Test
    void virtualDeliveryCarriesNoTrackingNumberOrCarrier() {
        ShippingInfoRequest v = new ShippingInfoRequest(
                "TXN1234567890",
                "oPAYER",
                ShippingInfoRequest.LogisticsType.VIRTUAL,
                true,
                List.of(new ShippingInfoRequest.ShippingPackage(null, null, "洗车次卡*1", null)),
                Instant.parse("2026-12-03T02:00:00Z"));

        assertThat(upload(v).outcome()).isEqualTo(ShippingInfoResult.Outcome.UPLOADED);

        JsonNode b = WechatPayPaymentProvider.JSON.readTree(calls.getLast().body());
        assertThat(b.path("logistics_type").asInt()).isEqualTo(3);
        assertThat(b.path("delivery_mode").asInt()).isEqualTo(1);
        JsonNode p = b.path("shipping_list").get(0);
        assertThat(p.has("tracking_no")).isFalse();
        assertThat(p.has("express_company")).isFalse();
        assertThat(p.has("contact")).isFalse();
        assertThat(p.path("item_desc").asString()).isEqualTo("洗车次卡*1");
    }

    @Test
    void errcodesAreClassified() {
        uploadErrcodes.add(10060002L);
        assertThat(upload(express(1)).outcome()).isEqualTo(ShippingInfoResult.Outcome.ALREADY_UPLOADED);
        uploadErrcodes.add(-1L);
        assertThat(upload(express(1)).outcome()).isEqualTo(ShippingInfoResult.Outcome.RETRY);
        uploadErrcodes.add(10060031L);
        ShippingInfoResult rejected = upload(express(1));
        assertThat(rejected.outcome()).isEqualTo(ShippingInfoResult.Outcome.REJECTED);
        assertThat(rejected.code()).isEqualTo("10060031");

        // 令牌失效：清缓存、本次重试，下次重新换（仍是普通模式）
        uploadErrcodes.add(40001L);
        assertThat(upload(express(1)).outcome()).isEqualTo(ShippingInfoResult.Outcome.RETRY);
        upload(express(1));
        List<Call> tokens = calls.stream()
                .filter(c -> c.path().startsWith("/cgi-bin/stable_token"))
                .toList();
        assertThat(tokens).hasSize(2);
        assertThat(tokens).allSatisfy(c -> assertThat(c.body()).contains("\"force_refresh\":false"));
    }

    @Test
    void withoutTheAppSecretItIsRejectedWithoutCallingWechat() {
        ctx = TckCallContexts.of(Map.of(), Map.of("mchid", "1900000001", "appid", "wx-app"));
        ShippingInfoResult r = upload(express(1));
        assertThat(r.outcome()).isEqualTo(ShippingInfoResult.Outcome.REJECTED);
        assertThat(r.code()).isEqualTo("NOT_CONFIGURED");
        assertThat(calls).isEmpty();
    }

    @Test
    void aCarrierWithoutAVerifiedWechatCodeIsNotSent() {
        ShippingInfoRequest unknown = new ShippingInfoRequest(
                "TXN1234567890",
                "oPAYER",
                ShippingInfoRequest.LogisticsType.EXPRESS,
                true,
                List.of(new ShippingInfoRequest.ShippingPackage("UC1", "UC", "x", null)),
                Instant.parse("2026-12-03T02:00:00Z"));
        ShippingInfoResult r = upload(unknown);
        assertThat(r.outcome()).isEqualTo(ShippingInfoResult.Outcome.REJECTED);
        assertThat(r.code()).isEqualTo("EXPRESS_CODE_MISSING");
        assertThat(calls).isEmpty();
        // 承运商字典里的九家内置、不用配置；另配的 DBL 去掉了空白
        assertThat(WechatShippingInfo.expressCodes(ctx))
                .containsOnlyKeys("SF", "ZTO", "YTO", "JD", "YD", "STO", "EMS", "YZPY", "JTSD", "DBL")
                .containsEntry("JTSD", "JTSD")
                .containsEntry("DBL", "DBL");
    }

    @Test
    void itemDescriptionIsCappedAt120Characters() {
        assertThat(WechatShippingInfo.truncate("好".repeat(130), 120)).hasSize(120);
    }
}
