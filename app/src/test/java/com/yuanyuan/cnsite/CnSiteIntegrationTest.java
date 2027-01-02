package com.yuanyuan.cnsite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.OpenSearchTestContainer;
import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.app.site.SiteIdentityCheck;
import com.yuanyuan.app.site.SiteInitService;
import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.common.testing.SoftAuthenticator;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.user.api.BuyerApi;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 中国站整链（中国站设计 §5.2–§5.5，变更 cn-#19、cn-#23–#25）：profile {@code cn} 下站点参数、站点初始化、启动校验、买家 Host 校验、
 * 北京时间业务日、中国地址保存与手机号验证码登录（短信经阿里云短信接入包发往本地桩，cn-#27）、小程序微信登录与请求头会话（微信服务端为本地桩，cn-#28）。
 *
 * <p>站点参数（币种、时区、国家、站点身份）是进程级只写一次的值，所以本类只在 app 的 surefire 执行 {@code cn-site-test}（单独的 JVM，系统属性
 * {@code shop.test.cn-site=true}）里运行；默认执行里跳过。上下文同时带 {@code site-init}：启动校验不执行，命令在上下文启动时跑一次且不退出进程，
 * 测试再校验，等价于部署顺序 migrate → site-init → web。下单的 {@code biz_code} 以 {@code .vsshop.2c} 结尾要等中国站
 * 支付、物流、税接入包（C3），见计划。
 */
@EnabledIfSystemProperty(named = "shop.test.cn-site", matches = "true")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "spring.main.web-application-type=servlet",
            "shop.site-init.exit=false",
            "shop.site.hosts=www.vsshop.cn,localhost",
            "shop.site-init.sys-config[site.icp-no]=浙ICP备2026000000号-1",
            "shop.site-init.sys-config[site.business-license.credit-code]=91330106MA2KXXXX0B",
            "shop.site-init.sys-config[site.business-license.legal-representative]=张三",
            "shop.wechat.miniprogram.app-id=wxTESTMP",
            "shop.wechat.miniprogram.app-secret=test-mp-secret",
            "shop.client.min-version.miniprogram=1.2.0"
        })
@ActiveProfiles({"web", "test", "cn", "site-init"})
class CnSiteIntegrationTest {

    /** 阿里云短信的本地桩：记下 SendSms 的表单参数，按 Dysmsapi 线格式回 OK（cn-#27）。 */
    static final List<Map<String, String>> SMS = new CopyOnWriteArrayList<>();

    static final HttpServer ALIYUN = aliyunStub();

    static HttpServer aliyunStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> form = new java.util.LinkedHashMap<>();
                for (String kv : body.split("&")) {
                    int i = kv.indexOf('=');
                    if (i > 0) {
                        form.put(
                                URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                                URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                    }
                }
                SMS.add(form);
                byte[] out = "{\"Code\":\"OK\",\"Message\":\"OK\",\"BizId\":\"biz-1\",\"RequestId\":\"r-1\"}"
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, out.length);
                ex.getResponseBody().write(out);
                ex.close();
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 微信服务端本地桩（cn-#28）：jscode2session 按 text/plain 回 openid（code 即 openid 后缀）；手机号接口回 86 号码。 */
    static final List<String> WECHAT_CALLS = new CopyOnWriteArrayList<>();

    static final HttpServer WECHAT = wechatStub();

    static HttpServer wechatStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/sns/jscode2session", ex -> {
                String q = ex.getRequestURI().getRawQuery();
                WECHAT_CALLS.add("jscode2session");
                Matcher m = Pattern.compile("js_code=([^&]+)").matcher(q);
                String code = m.find() ? m.group(1) : "none";
                reply(ex, "text/plain", "{\"openid\":\"o-" + code + "\",\"session_key\":\"sk\"}");
            });
            // 网站应用扫码（cn-#129）：unionid 由 code 决定，openid 是网站自己的
            server.createContext("/sns/oauth2/access_token", ex -> {
                Matcher m = Pattern.compile("[?&]code=([^&]+)")
                        .matcher("?" + ex.getRequestURI().getRawQuery());
                String code = m.find() ? m.group(1) : "none";
                reply(
                        ex,
                        "application/json",
                        "{\"access_token\":\"AT\",\"openid\":\"web-" + code + "\",\"unionid\":\"union-" + code + "\"}");
            });
            server.createContext("/cgi-bin/stable_token", ex -> {
                WECHAT_CALLS.add("stable_token");
                reply(ex, "application/json", "{\"access_token\":\"AT\",\"expires_in\":7200}");
            });
            server.createContext("/wxa/business/getuserphonenumber", ex -> {
                WECHAT_CALLS.add("getuserphonenumber");
                reply(
                        ex,
                        "application/json",
                        "{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138009\",\"countryCode\":\"86\"}}");
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 快递鸟本地桩（C3-3a，cn-#33）：记下表单的 RequestType 与 RequestData，1007 回顺丰运单（运单号按订单编号分配，同一订单编号同一单号），
     * 其余回成功。C3-3b（cn-#34）起像真快递鸟一样校验寄件人与收件人的省、市、区与手机号，缺了回 201（地址不全）。
     */
    static final List<Map<String, String>> KDNIAO_CALLS = new CopyOnWriteArrayList<>();

    static final Map<String, String> KDNIAO_WAYBILLS =
            new java.util.concurrent.ConcurrentHashMap<>(Map.of("DCN20261203001-1", "SF7000000000001"));

    static final java.util.concurrent.atomic.AtomicLong KDNIAO_SEQ =
            new java.util.concurrent.atomic.AtomicLong(7100000000000L);

    static boolean kdniaoPartyComplete(String requestData, String party) {
        int at = requestData.indexOf("\"" + party + "\":{");
        if (at < 0) {
            return false;
        }
        String p = requestData.substring(at, requestData.indexOf('}', at));
        return Pattern.compile("\"ProvinceName\":\"[^\"]+\"").matcher(p).find()
                && Pattern.compile("\"CityName\":\"[^\"]+\"").matcher(p).find()
                && Pattern.compile("\"ExpAreaName\":\"[^\"]+\"").matcher(p).find()
                && Pattern.compile("\"Address\":\"[^\"]+\"").matcher(p).find()
                && Pattern.compile("\"(Mobile|Tel)\":\"[^\"]+\"").matcher(p).find();
    }

    static final String KDNIAO_KEY = "it-kdniao-api-key";

    static final List<String> INSTANT_CALLS = new CopyOnWriteArrayList<>();

    static final HttpServer KDNIAO = kdniaoStub();

    static HttpServer kdniaoStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/kdniao", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> form = new java.util.LinkedHashMap<>();
                for (String kv : body.split("&")) {
                    int i = kv.indexOf('=');
                    if (i > 0) {
                        form.put(
                                URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                                URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                    }
                }
                KDNIAO_CALLS.add(form);
                if ("1007".equals(form.get("RequestType"))) {
                    String data = form.getOrDefault("RequestData", "");
                    if (!kdniaoPartyComplete(data, "Sender") || !kdniaoPartyComplete(data, "Receiver")) {
                        reply(
                                ex,
                                "application/json",
                                "{\"EBusinessID\":\"1237100\",\"Success\":false,\"ResultCode\":\"201\","
                                        + "\"Reason\":\"地址不全\"}");
                        return;
                    }
                    Matcher m = Pattern.compile("\"OrderCode\":\"([^\"]+)\"").matcher(data);
                    String order = m.find() ? m.group(1) : "none";
                    String waybill = KDNIAO_WAYBILLS.computeIfAbsent(order, k -> "SF" + KDNIAO_SEQ.incrementAndGet());
                    reply(
                            ex,
                            "application/json",
                            "{\"EBusinessID\":\"1237100\",\"Order\":{\"OrderCode\":\"" + order
                                    + "\",\"ShipperCode\":\"SF\",\"LogisticCode\":\"" + waybill + "\"},"
                                    + "\"PrintTemplate\":\"<html></html>\",\"Success\":true,\"ResultCode\":\"100\"}");
                    return;
                }
                if ("1157".equals(form.get("RequestType"))) {
                    reply(
                            ex,
                            "application/json",
                            "{\"EBusinessID\":\"1237100\",\"Success\":true,\"ResultCode\":\"100\",\"Order\":{\"TemplateData\":["
                                    + "{\"WaybillType\":\"1\",\"TemplateUrl\":\"http://127.0.0.1:"
                                    + ex.getLocalAddress().getPort() + "/label.pdf\"}]}}");
                    return;
                }
                reply(ex, "application/json", "{\"EBusinessID\":\"1237100\",\"Success\":true,\"ResultCode\":\"100\"}");
            });
            server.createContext("/label.pdf", ex -> reply(ex, "application/pdf", labelPdf()));
            // 即时配送（cn-#170）：小驼峰字段，与电子面单不是同一个地址
            server.createContext("/instant", ex -> {
                String call = URLDecoder.decode(
                        new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8);
                INSTANT_CALLS.add(call);
                String data = call.contains("interfaceType=2201")
                        ? "[{\"intraCode\":\"SFTC\",\"actualTotalFee\":12.5,\"totalDistance\":2300,\"resultCode\":100}]"
                        : "{\"kdnOrderCode\":\"KDNIT1\",\"orderStatus\":100,\"intraCode\":\"SFTC\"}";
                reply(ex, "application/json", "{\"resultCode\":100,\"reason\":\"成功\",\"data\":" + data + "}");
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static final String SF_WAYBILL = "SF9000000000001";
    static final String SF_PUSH_KEY = "it-sf-push-key-0123456789";
    static final java.util.Queue<String> SF_CALLS = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** 顺丰开放平台桩（cn-#126）：预计送达、下单、取消、面单、路由，按 serviceCode 应答。 */
    static final HttpServer SF = sfStub();

    static HttpServer sfStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/sf", ex -> {
                String call = URLDecoder.decode(
                        new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8);
                SF_CALLS.add(call);
                String msg;
                if (call.contains("EXP_RECE_CREATE_ORDER")) {
                    msg = "{\"filterResult\":2,\"waybillNoInfoList\":[{\"waybillType\":1,\"waybillNo\":\"" + SF_WAYBILL
                            + "\"}]}";
                } else if (call.contains("EXP_RECE_UPDATE_ORDER")) {
                    msg = "{\"resStatus\":2}";
                } else if (call.contains("EXP_RECE_QUERY_SFWAYBILL")) {
                    msg = "{\"waybillInfo\":{\"waybillNo\":\"" + SF_WAYBILL
                            + "\",\"meterageWeightQty\":1.5},\"waybillFeeList\":[{\"type\":\"1\",\"value\":18.5,"
                            + "\"paymentTypeCode\":\"1\"}]}";
                } else if (call.contains("EXP_RECE_SEARCH_ROUTES")) {
                    msg = "{\"routeResps\":[{\"mailNo\":\"" + SF_WAYBILL
                            + "\",\"routes\":[{\"acceptTime\":\"2026-12-24 18:30:00\",\"acceptAddress\":\"上海市\","
                            + "\"remark\":\"已收取快件\",\"opCode\":\"54\",\"firstStatusCode\":\"1\"}]}]}";
                } else {
                    msg = "{\"deliverTmDto\":[{\"businessType\":\"2\","
                            + "\"deliverTime\":\"2026-12-25 12:00:00,2026-12-25 12:00:00\",\"fee\":null}]}";
                }
                String data = call.contains("COM_RECE_CLOUD_PRINT_WAYBILLS")
                        ? "{\"success\":true,\"obj\":{\"files\":[{\"url\":\"http://127.0.0.1:"
                                + ex.getLocalAddress().getPort() + "/sf-label.pdf\",\"token\":\"it\"}]}}"
                        : "{\"success\":true,\"errorCode\":\"S0000\",\"msgData\":" + msg + "}";
                reply(
                        ex,
                        "application/json",
                        "{\"apiResultCode\":\"A1000\",\"apiErrorMsg\":\"\",\"apiResponseID\":\"it\",\"apiResultData\":\""
                                + data.replace("\"", "\\\"") + "\"}");
            });
            server.createContext("/sf-label.pdf", ex -> reply(ex, "application/pdf", labelPdf()));
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 一页空白 PDF（1157 返回的面单文件）。 */
    static byte[] labelPdf() throws java.io.IOException {
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument()) {
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var out = new java.io.ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    static void reply(com.sun.net.httpserver.HttpExchange ex, String type, String body) throws java.io.IOException {
        reply(ex, type, body.getBytes(StandardCharsets.UTF_8));
    }

    static void reply(com.sun.net.httpserver.HttpExchange ex, String type, byte[] out) throws java.io.IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    // ---------------------------------------------------------------- 诺诺电子发票桩（C3-4b，cn-#38）

    static final String NUONUO_KEY = "itNuonuoKey";
    static final String NUONUO_SECRET = "it-nuonuo-secret";
    static final java.util.concurrent.atomic.AtomicInteger NUONUO_TOKENS =
            new java.util.concurrent.atomic.AtomicInteger();
    static final java.util.concurrent.atomic.AtomicInteger NUONUO_BAD_SIGNS =
            new java.util.concurrent.atomic.AtomicInteger();
    static final List<String> NUONUO_ISSUES = new CopyOnWriteArrayList<>();
    static final Map<String, String> NUONUO_SERIALS = new java.util.concurrent.ConcurrentHashMap<>();

    /** 诺诺开放平台桩：换 token、开蓝票（订单号重复回 E9106）、按订单号查询（受理过的为已开具）；业务请求按 appSecret 验签，签错回 070301。 */
    static final HttpServer NUONUO = nuonuoStub();

    static HttpServer nuonuoStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/accessToken", ex -> {
                ex.getRequestBody().readAllBytes();
                NUONUO_TOKENS.incrementAndGet();
                reply(ex, "application/json", "{\"access_token\":\"it-token\",\"expires_in\":\"86400\"}");
            });
            server.createContext("/open/v1/services", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> q = new java.util.HashMap<>();
                for (String kv : ex.getRequestURI().getRawQuery().split("&")) {
                    int i = kv.indexOf('=');
                    q.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
                }
                String expected = nuonuoSign(q.get("senid"), q.get("nonce"), q.get("timestamp"), body);
                if (!expected.equals(ex.getRequestHeaders().getFirst("X-Nuonuo-Sign"))
                        || !"it-token".equals(ex.getRequestHeaders().getFirst("accessToken"))) {
                    NUONUO_BAD_SIGNS.incrementAndGet();
                    reply(ex, "application/json", "{\"code\":\"070301\",\"describe\":\"签名错误\"}");
                    return;
                }
                String method = ex.getRequestHeaders().getFirst("method");
                if ("nuonuo.OpeMplatform.requestBillingNew".equals(method)) {
                    Matcher m = Pattern.compile("\"orderNo\":\"([^\"]+)\"").matcher(body);
                    String order = m.find() ? m.group(1) : "none";
                    NUONUO_ISSUES.add(body);
                    if (NUONUO_SERIALS.containsKey(order)) {
                        reply(ex, "application/json", "{\"code\":\"E9106\",\"describe\":\"订单编号重复\"}");
                        return;
                    }
                    String serial = "NN" + (100000 + NUONUO_SERIALS.size());
                    NUONUO_SERIALS.put(order, serial);
                    reply(
                            ex,
                            "application/json",
                            "{\"code\":\"E0000\",\"describe\":\"开票提交成功\",\"result\":{\"invoiceSerialNum\":\"" + serial
                                    + "\"}}");
                    return;
                }
                Matcher m = Pattern.compile("\"orderNos\":\\[\"([^\"]+)\"").matcher(body);
                String order = m.find() ? m.group(1) : "none";
                String serial = NUONUO_SERIALS.get(order);
                reply(
                        ex,
                        "application/json",
                        serial == null
                                ? "{\"code\":\"E0000\",\"describe\":\"\",\"result\":[]}"
                                : "{\"code\":\"E0000\",\"describe\":\"\",\"result\":[{\"serialNo\":\"" + serial
                                        + "\",\"orderNo\":\"" + order + "\",\"status\":\"2\","
                                        + "\"allElectronicInvoiceNumber\":\"26440000000012345678\","
                                        + "\"invoiceTime\":\"2026-12-03 10:00:00\",\"orderAmount\":\"113.00\","
                                        + "\"pdfUrl\":\"https://inv.example.cn/a.pdf\"}]}");
            });
            server.start();
            return server;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String nuonuoSign(String senid, String nonce, String timestamp, String body) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA1");
            mac.init(new javax.crypto.spec.SecretKeySpec(NUONUO_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            String content = "a=services&l=v1&p=open&k=" + NUONUO_KEY + "&i=" + senid + "&n=" + nonce + "&t="
                    + timestamp + "&f=" + body;
            return java.util.Base64.getEncoder().encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void nuonuo(DynamicPropertyRegistry r) {
        String c = "shop.biz.connections.nuonuo-main.";
        String base = "http://127.0.0.1:" + NUONUO.getAddress().getPort();
        r.add(c + "settings.base-url", () -> base + "/open/v1/services");
        r.add(c + "settings.token-url", () -> base + "/accessToken");
        r.add(c + "settings.seller-tax-no", () -> "339902999999789113");
        r.add(c + "settings.clerk", () -> "开票员");
        r.add(c + "credentials.appKey", () -> "env:test.nuonuo.appkey");
        r.add(c + "credentials.appSecret", () -> "env:test.nuonuo.appsecret");
        r.add("test.nuonuo.appkey", () -> NUONUO_KEY);
        r.add("test.nuonuo.appsecret", () -> NUONUO_SECRET);
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry r) {
        var minio = com.yuanyuan.SharedContainers.minio();
        minio.start();
        String endpoint = "http://" + minio.getHost() + ":" + minio.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> "minio-test");
        r.add("shop.storage.s3.secret-key", () -> "minio-test-secret");
        r.add("shop.storage.s3.bucket", () -> "cn-test");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
    }

    @DynamicPropertySource
    static void wechat(DynamicPropertyRegistry r) {
        r.add(
                "shop.wechat.api-base",
                () -> "http://127.0.0.1:" + WECHAT.getAddress().getPort());
        r.add(
                "shop.wechat-web-login.api-base",
                () -> "http://127.0.0.1:" + WECHAT.getAddress().getPort());
        r.add("shop.wechat-web-login.app-id", () -> "wxTESTWEB");
        r.add("shop.wechat-web-login.app-secret-ref", () -> "env:test.wechatweb.secret");
        r.add("test.wechatweb.secret", () -> "test-web-secret");
    }

    static final String PASSKEY_ORIGIN = "http://localhost:8000";

    @DynamicPropertySource
    static void passkey(DynamicPropertyRegistry r) {
        r.add("shop.auth.passkey.rp-id", () -> "localhost");
        r.add("shop.auth.passkey.origins", () -> PASSKEY_ORIGIN);
    }

    @DynamicPropertySource
    static void aliyunSms(DynamicPropertyRegistry r) {
        String c = "shop.biz.connections.aliyun-sms-main.";
        r.add(
                c + "settings.endpoint",
                () -> "http://127.0.0.1:" + ALIYUN.getAddress().getPort());
        r.add(c + "settings.sign-name", () -> "vsshop");
        r.add(c + "settings.templates", () -> "AUTH_OTP:SMS_000001,PICKUP_OVERDUE:SMS_000002");
        r.add(c + "credentials.accessKeyId", () -> "env:test.aliyunsms.keyid");
        r.add(c + "credentials.accessKeySecret", () -> "env:test.aliyunsms.keysecret");
        r.add("test.aliyunsms.keyid", () -> "test-key-id");
        r.add("test.aliyunsms.keysecret", () -> "test-key-secret");
    }

    /** 微信支付（C3-1b，cn-#30）：测试时生成的平台密钥给回调签名，商户密钥只为凑齐凭证（本测试不出站）。不入库任何 PEM。 */
    static final java.security.KeyPair WECHATPAY_PLATFORM = rsa();

    static final java.security.KeyPair WECHATPAY_MERCHANT = rsa();

    /** 微信支付 APIv3 桩（C3-1c，cn-#31）：建单、查单、关单，应答用平台私钥签名。 */
    static final WechatPayStub WECHATPAY = new WechatPayStub(WECHATPAY_PLATFORM.getPrivate());

    static final String WECHATPAY_API_V3_KEY = "cnsite-apiv3-key-0123456789abcde";

    static java.security.KeyPair rsa() {
        try {
            java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pem(String label, byte[] der) {
        return "-----BEGIN " + label + "-----\n"
                + java.util.Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + label + "-----\n";
    }

    @DynamicPropertySource
    static void wechatPay(DynamicPropertyRegistry r) {
        String c = "shop.biz.connections.wechatpay-main.";
        r.add(c + "settings.base-url", WECHATPAY::baseUrl);
        r.add(c + "settings.mchid", () -> "1900000001");
        r.add(c + "settings.merchant-serial-no", () -> "SERIAL-CN");
        r.add(c + "settings.wechatpay-public-key-id", () -> "PUB_KEY_ID_CN");
        // 手机浏览器 H5 支付（cn-#87）：缺省关，这里打开
        r.add(c + "settings.h5-enabled", () -> "true");
        r.add(c + "credentials.merchantPrivateKey", () -> "env:test.wechatpay.merchantkey");
        r.add(c + "credentials.apiV3Key", () -> "env:test.wechatpay.apiv3key");
        r.add(c + "credentials.wechatpayPublicKey", () -> "env:test.wechatpay.publickey");
        // 小程序发货信息录入（C3-3d，cn-#36）：服务端接口同一个桩；只配顺丰的微信编码
        r.add(c + "settings.mp-base-url", WECHATPAY::baseUrl);
        r.add(c + "settings.express-codes", () -> "SF=SF");
        r.add(c + "credentials.miniProgramAppSecret", () -> "env:test.wechatpay.mpsecret");
        r.add("test.wechatpay.mpsecret", () -> "mp-secret");
        r.add(
                "test.wechatpay.merchantkey",
                () -> pem("PRIVATE KEY", WECHATPAY_MERCHANT.getPrivate().getEncoded()));
        r.add("test.wechatpay.apiv3key", () -> WECHATPAY_API_V3_KEY);
        r.add(
                "test.wechatpay.publickey",
                () -> pem("PUBLIC KEY", WECHATPAY_PLATFORM.getPublic().getEncoded()));
        // 平台收付通（iteration-5 #1071）：同一个桩、同一组测试密钥
        String e = "shop.biz.connections.wechatpay-ecommerce-main.";
        r.add(e + "settings.base-url", WECHATPAY::baseUrl);
        r.add(e + "settings.mp-base-url", WECHATPAY::baseUrl);
        r.add(e + "credentials.miniProgramAppSecret", () -> "env:test.wechatpay.mpsecret");
        r.add(e + "settings.mchid", () -> "1900000001");
        r.add(e + "settings.merchant-serial-no", () -> "SERIAL-CN");
        r.add(e + "settings.wechatpay-public-key-id", () -> "PUB_KEY_ID_CN");
        r.add(e + "credentials.merchantPrivateKey", () -> "env:test.wechatpay.merchantkey");
        r.add(e + "credentials.apiV3Key", () -> "env:test.wechatpay.apiv3key");
        r.add(e + "credentials.wechatpayPublicKey", () -> "env:test.wechatpay.publickey");
    }

    /** 支付宝（C3-2，cn-#32）：测试时生成的应用密钥与支付宝密钥（支付宝私钥给桩的应答与异步通知签名）。不入库任何 PEM。 */
    static final java.security.KeyPair ALIPAY_APP = rsa();

    static final java.security.KeyPair ALIPAY_PLATFORM = rsa();

    static final AlipayStub ALIPAY = new AlipayStub(ALIPAY_PLATFORM.getPrivate());

    static final String ALIPAY_APP_ID = "2021000000000099";

    @DynamicPropertySource
    static void alipay(DynamicPropertyRegistry r) {
        String c = "shop.biz.connections.alipay-main.";
        r.add(c + "settings.gateway-url", ALIPAY::gateway);
        r.add(c + "settings.app-id", () -> ALIPAY_APP_ID);
        r.add(c + "settings.seller-id", () -> "2088000000000099");
        r.add(c + "credentials.appPrivateKey", () -> "env:test.alipay.appkey");
        r.add(c + "credentials.alipayPublicKey", () -> "env:test.alipay.publickey");
        // 登录（cn-#122）：与支付同一个应用、同一对密钥
        r.add("shop.alipay-login.enabled", () -> "true");
        r.add("shop.alipay-login.app-id", () -> ALIPAY_APP_ID);
        r.add("shop.alipay-login.gateway-url", ALIPAY::gateway);
        r.add("shop.alipay-login.app-private-key-ref", () -> "env:test.alipay.appkey");
        r.add("shop.alipay-login.alipay-public-key-ref", () -> "env:test.alipay.publickey");
        // 开放平台给的是不带 PEM 头的单行 Base64
        r.add(
                "test.alipay.appkey",
                () -> java.util.Base64.getEncoder()
                        .encodeToString(ALIPAY_APP.getPrivate().getEncoded()));
        r.add(
                "test.alipay.publickey",
                () -> java.util.Base64.getEncoder()
                        .encodeToString(ALIPAY_PLATFORM.getPublic().getEncoded()));
    }

    @DynamicPropertySource
    static void kdniao(DynamicPropertyRegistry r) {
        String c = "shop.biz.connections.kdniao-sf.";
        r.add(
                c + "settings.base-url",
                () -> "http://127.0.0.1:" + KDNIAO.getAddress().getPort() + "/kdniao");
        r.add(c + "settings.ebusiness-id", () -> "1237100");
        r.add(c + "settings.month-code", () -> "7550000000");
        r.add(c + "credentials.apiKey", () -> "env:test.kdniao.key");
        r.add("test.kdniao.key", () -> KDNIAO_KEY);
        String instant = "shop.biz.connections.kdniao-instant-main.";
        r.add(
                instant + "settings.base-url",
                () -> "http://127.0.0.1:" + KDNIAO.getAddress().getPort() + "/instant");
        r.add(instant + "settings.customer-code", () -> "1237100");
        r.add(instant + "credentials.apiKey", () -> "env:test.kdniao.key");
        String sf = "shop.biz.connections.sf-open.";
        r.add(
                sf + "settings.base-url",
                () -> "http://127.0.0.1:" + SF.getAddress().getPort() + "/sf");
        for (String c1 : List.of("partnerId", "checkWord", "monthlyCard")) {
            r.add(sf + "credentials." + c1, () -> "env:test.sf." + c1);
            r.add("test.sf." + c1, () -> "it-sf-" + c1);
        }
        r.add(sf + "credentials.pushToken", () -> "env:test.sf.pushToken");
        r.add("test.sf.pushToken", () -> SF_PUSH_KEY);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.emptyDatabase();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        static org.springframework.test.context.DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }
    }

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    SiteInitService siteInit;

    @Autowired
    BizIdentityApi identities;

    @Autowired
    ConfigAdminApi config;

    @Autowired
    BizConfigRegistry spiBizConfig;

    @Autowired
    SpiConnections connections;

    @Autowired
    Environment environment;

    @Autowired
    BuyerApi buyers;

    @Autowired
    com.yuanyuan.user.api.TestAccountApi testAccounts;

    @Autowired
    com.yuanyuan.user.api.AuditApi audit;

    @Autowired
    com.yuanyuan.common.config.SysConfig sysConfig;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    org.springframework.context.ApplicationContext applicationContext;

    @Autowired
    com.yuanyuan.config.application.DbFeatureFlags featureFlags;

    @Autowired
    com.yuanyuan.inventory.api.WarehouseAdminApi warehouseAdmin;

    @Autowired
    com.yuanyuan.channel.tax.api.InvoiceChannelApi invoices;

    @Autowired
    com.yuanyuan.channel.tax.api.TaxProvider taxes;

    @Autowired
    com.yuanyuan.config.api.ConfigAdminApi configAdmin;

    @Autowired
    com.yuanyuan.payment.api.PaymentApi payment;

    @Autowired
    com.yuanyuan.payment.application.PaymentCompensation compensation;

    @Autowired
    com.yuanyuan.payment.api.PaymentShippingApi shippingUploads;

    @Autowired
    com.yuanyuan.payment.application.ShippingInfoService shippingJob;

    @Autowired
    com.yuanyuan.common.paytoken.PayTokenSigner payTokenSigner;

    @Autowired
    com.yuanyuan.channel.logistics.api.ChannelLogisticsApi logistics;

    @Autowired
    InstantDeliveryApi instantDelivery;

    @Autowired
    com.yuanyuan.fulfillment.api.FulfillmentApi fulfillment;

    @Autowired
    com.yuanyuan.payment.api.SellerApplymentApi applyments;

    @Autowired
    com.yuanyuan.fulfillment.api.SellerFulfillmentApi sellerFulfillment;

    @Autowired
    com.yuanyuan.fulfillment.api.LabelPrintApi labelPrint;

    @Autowired
    com.yuanyuan.inventory.api.StockApi stock;

    @Autowired
    com.yuanyuan.inventory.api.StockManageApi stockManage;

    @Autowired
    org.springframework.context.ApplicationEventPublisher publisher;

    @Autowired
    com.yuanyuan.invoice.api.InvoiceBuyerApi invoiceBuyer;

    @Autowired
    com.yuanyuan.invoice.api.InvoiceAdminApi invoiceAdmin;

    @Autowired
    com.yuanyuan.invoice.application.InvoiceProcessor invoiceProcessor;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    @Autowired
    com.yuanyuan.trade.api.BuyerOrderApi buyerOrders;

    @Autowired
    com.yuanyuan.trade.application.order.OrderCompletionService completion;

    @LocalServerPort
    int port;

    @Test
    void checkoutOffersStandardShippingOnly() {
        assertThat(com.yuanyuan.trade.domain.SplitPlanner.physicalMethods()).containsExactly("STANDARD");
    }

    @Test
    void cnSiteInitializesChecksHostsCutsDaysAndSavesChineseAddresses() throws Exception {
        // 站点参数（§5.1、§5.2、§5.3、§5.5）
        assertThat(SiteIdentity.code()).isEqualTo("vsshop.2c");
        assertThat(SiteContext.currencyCode()).isEqualTo("CNY");
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(SiteContext.country()).isEqualTo("CN");
        assertThat(environment.resolvePlaceholders("${shop.site.business-zone}"))
                .isEqualTo("Asia/Shanghai");

        // 站点初始化：上下文启动时 site-init 命令已跑过一次（不退出进程），中国站子树启用、美国站与 B2B 子树停用
        Map<String, String> status =
                identities.list().stream().collect(Collectors.toMap(BizIdentityView::code, BizIdentityView::status));
        assertThat(status).containsKeys("vsshop.2c", "self.vsshop.2c", "vsmall.2c", "2b");
        status.forEach((code, s) -> {
            if (code.equals("2c") || code.endsWith("vsshop.2c")) {
                assertThat(s).as(code).isEqualTo("ACTIVE");
            } else {
                assertThat(s).as(code).isEqualTo("DISABLED");
            }
        });
        // 支付路由对齐站点币种（cn-#29）：USD 规则停用、CNY 规则（微信支付、支付宝）启用
        Map<String, Integer> routeStates = jdbc
                .sql("SELECT provider, enabled FROM provider_route")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getInt(2)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, Math::min));
        assertThat(routeStates)
                .containsEntry("stripe", 0)
                .containsEntry("paypal", 0)
                .containsEntry("wechatpay", 1)
                .containsEntry("wechatpay-ecommerce", 1)
                .containsEntry("alipay", 1);
        // 幂等：再跑一次没有变更
        assertThat(siteInit.run()).isEmpty();
        assertThat(config.listFlags())
                .filteredOn(f -> f.key().startsWith("b2b.") || f.key().startsWith("chat."))
                .allMatch(f -> !f.enabled());

        // 启动校验：中国站子树每个身份都绑定了支付、物流、税；美国站与 B2B 身份不看
        assertThat(violations()).isEmpty();

        // 买家接口 Host 校验（§5.3 第 2 条）
        HttpClient http = HttpClient.newHttpClient();
        assertThat(get(http, "localhost").statusCode()).isEqualTo(200);
        HttpResponse<String> wrong = get(http, "www.vsmall.cc");
        assertThat(wrong.statusCode()).isEqualTo(421);
        assertThat(wrong.body()).contains("COMMON_SITE_HOST_UNKNOWN");
        // 额外主机名（cn-#83）：运行参数 site.extra-hosts 后台改了即时放行，清空后恢复拒绝，不用重新部署
        setExtraHosts("www.vsmall.cc");
        assertThat(get(http, "www.vsmall.cc").statusCode()).isEqualTo(200);
        setExtraHosts("");
        assertThat(get(http, "www.vsmall.cc").statusCode()).isEqualTo(421);
        assertThat(get(http, "localhost").statusCode()).isEqualTo(200);

        // 站点设置接口（§5.10，cn-#26）：站点参数与 site-init 写入的备案号
        HttpResponse<String> settings = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/site/settings"))
                        .header("X-Forwarded-Host", "localhost")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(settings.statusCode()).isEqualTo(200);
        assertThat(settings.body())
                .contains("\"currency\":\"CNY\"")
                .contains("\"locale\":\"zh-CN\"")
                .contains("\"businessZone\":\"Asia/Shanghai\"")
                .contains("\"country\":\"CN\"")
                .contains("\"icpNo\":\"浙ICP备2026000000号-1\"")
                // 营业执照公示（cn-#62）：site-init 写入的统一社会信用代码
                .contains("\"businessLicenseCreditCode\":\"91330106MA2KXXXX0B\"")
                .contains("\"businessLicenseLegalRepresentative\":\"张三\"")
                .contains("\"loginMethods\":[\"password\",\"phone-otp\",\"wechat\",\"alipay\",\"passkey\"]")
                .contains("\"passkeyLogin\":true")
                .contains("\"alipayLogin\":true")
                .contains("\"wechatWebLogin\":true")
                // 没配公众号：微信内置浏览器的登录页不显示“微信登录”（cn-#121）
                .contains("\"wechatBrowserLogin\":false")
                // 人民币没有卡类下限（cn-#29）
                .contains("\"minAmountHints\":{}")
                // 运营主体（C5-2c，cn-#52）：site-init 把迁移预置的美国主体写空
                .doesNotContain("VoyageSeek");
        // 弃购提醒中国站写关（cn-#65）
        assertThat(jdbc.sql(
                                "SELECT config_value FROM sys_config WHERE config_key = 'notification.abandoned-cart.enabled'")
                        .query(String.class)
                        .single())
                .isEqualTo("false");

        // 中文政策页与帮助中心（§5.13，C5-2c，cn-#52）：site-init 把中文正文发布到 CMS，覆盖迁移预置的英文版本；新建电子发票帮助页
        for (String path : List.of("/api/buyer/v1/policies/returns", "/api/buyer/v1/help/articles/invoices")) {
            HttpResponse<String> page = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                            .header("X-Forwarded-Host", "localhost")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).as(path).isEqualTo(200);
            assertThat(page.body()).as(path).containsAnyOf("退货退款政策", "电子发票");
        }

        // 北京时间业务日：UTC 12-02 16:30 在洛杉矶仍是 12-02，在北京已是 12-03
        assertThat(LocalDate.ofInstant(Instant.parse("2026-12-02T16:30:00Z"), SiteContext.businessZone()))
                .isEqualTo(LocalDate.of(2026, 12, 3));

        // 中国地址（§5.5）：行政区划正式数据由迁移种入（V202612229920，民政部 2023 版）
        // 地址表单三级联动读的公开接口（C4-2a，cn-#43）
        HttpResponse<String> districts = http.send(
                HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/geo/regions?parent=330100"))
                        .header("X-Forwarded-Host", "localhost")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(districts.statusCode()).isEqualTo(200);
        assertThat(districts.body()).contains("\"code\":\"330106\"").contains("\"leaf\":true");
        BuyerApi.AddressView saved = buyers.saveAddress(
                990_001L,
                new BuyerApi.SaveAddressCommand(
                        null,
                        new BuyerApi.Address(
                                "张三", "+86 138-0013-8000", "CN", "x", "x", "文三路 1 号", null, null, null, "330106"),
                        false,
                        true,
                        null));
        assertThat(saved.address().region()).isEqualTo("浙江省");
        assertThat(saved.address().city()).isEqualTo("杭州市");
        assertThat(saved.address().district()).isEqualTo("西湖区");
        assertThat(saved.address().phone()).isEqualTo("13800138000");
        BuyerApi.AddressSnapshot snapshot = buyers.addressForOrder(990_001L, saved.id());
        assertThat(snapshot.address().regionCode()).isEqualTo("330106");
        assertThat(snapshot.normalizedHash()).isNotBlank();

        // 地图位置（cn-#170）：存 6 位小数；编辑时不带就清掉；只给一半或落在国外被拒
        long located = addressAt(990_001L, "120.1234567", "30.25");
        BuyerApi.Address at = buyers.addressForOrder(990_001L, located).address();
        assertThat(at.longitude() + "," + at.latitude()).isEqualTo("120.123457,30.250000");
        buyers.saveAddress(
                990_001L,
                new BuyerApi.SaveAddressCommand(
                        located,
                        new BuyerApi.Address(
                                "王五", "13800975012", "CN", null, null, "文三路 9 号", null, null, null, "330106"),
                        true,
                        false,
                        null));
        assertThat(buyers.addressForOrder(990_001L, located).address().longitude())
                .isNull();
        assertThatThrownBy(() -> addressAt(990_001L, "120.1", null))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(String.valueOf(e.details())).contains("location"));
    }

    /** 手机号注册（§5.9 第 1 条，cn-#12、cn-#27、cn-#97）：短信经阿里云短信接入包发出；登录短信不发给未注册的手机号；邮箱验证码在中国站被拒。 */
    @Test
    void phoneCodeSignsUpThroughAliyunSmsAndEmailCodeIsRefused() throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
        // 拿 XSRF Cookie
        http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        HttpResponse<String> email =
                post(http, cookies, "/api/buyer/v1/auth/otp/send", "{\"email\":\"ann@example.test\"}");
        assertThat(email.statusCode()).as(email.body()).isEqualTo(403);
        assertThat(email.body()).contains("AUTH_LOGIN_METHOD_DISABLED");

        HttpResponse<String> bad = post(http, cookies, "/api/buyer/v1/auth/otp/send", "{\"phone\":\"12800138000\"}");
        assertThat(bad.statusCode()).as(bad.body()).isEqualTo(400);

        SMS.clear();
        // 登录短信只发给已注册的手机号（cn-#97）
        HttpResponse<String> notRegistered =
                post(http, cookies, "/api/buyer/v1/auth/otp/send", "{\"phone\":\"13800138001\"}");
        assertThat(notRegistered.body()).contains("AUTH_PHONE_NOT_REGISTERED");
        assertThat(SMS).isEmpty();

        HttpResponse<String> sent =
                post(http, cookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"138 0013 8001\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = field(sent.body(), "challengeId");
        assertThat(SMS).hasSize(1);
        Map<String, String> sms = SMS.getFirst();
        assertThat(sms)
                .containsEntry("Action", "SendSms")
                .containsEntry("PhoneNumbers", "13800138001")
                .containsEntry("SignName", "vsshop")
                .containsEntry("TemplateCode", "SMS_000001")
                .containsEntry("AccessKeyId", "test-key-id");
        Matcher code = Pattern.compile("\"code\":\"(\\d{6})\"").matcher(sms.get("TemplateParam"));
        assertThat(code.find()).as(sms.get("TemplateParam")).isTrue();

        // 注册须勾选协议并确认年满十四周岁（cn-#63）：未勾选 400，不建账号
        HttpResponse<String> noAgreement = post(
                http,
                cookies,
                "/api/buyer/v1/auth/register",
                "{\"challengeId\":\"" + challengeId + "\",\"phone\":\"+8613800138001\",\"code\":\"" + code.group(1)
                        + "\"}");
        assertThat(noAgreement.statusCode()).as(noAgreement.body()).isEqualTo(400);
        assertThat(noAgreement.body())
                .contains("AUTH_SIGNUP_AGREEMENT_REQUIRED")
                .contains("十四周岁");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM `user` WHERE phone = '+8613800138001'")
                        .query(Long.class)
                        .single())
                .isZero();

        HttpResponse<String> verified = post(
                http,
                cookies,
                "/api/buyer/v1/auth/register",
                "{\"challengeId\":\"" + challengeId + "\",\"phone\":\"+8613800138001\",\"code\":\"" + code.group(1)
                        + "\",\"agreementAccepted\":true}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        assertThat(verified.body()).contains("\"newlyRegistered\":true").contains("\"displayName\":\"138****8001\"");
        Map<String, Object> user = jdbc.sql("SELECT email, phone, register_source FROM `user` WHERE phone = :p")
                .param("p", "+8613800138001")
                .query()
                .singleRow();
        assertThat(user.get("email")).isNull();
        assertThat(user.get("register_source")).isEqualTo("SMS");
        // 同意证据：用户协议、隐私政策（中国站版本）与年满十四周岁的确认，带客户端渠道
        assertThat(jdbc.sql("""
                                SELECT r.purpose, r.text_version, r.channel FROM consent_record r
                                  JOIN `user` u ON r.subject_type = 'USER' AND r.subject_id = CAST(u.id AS CHAR)
                                 WHERE u.phone = '+8613800138001' AND r.status = 'GRANTED' ORDER BY r.purpose""")
                        .query((rs, i) -> rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3))
                        .list())
                .containsExactly(
                        "MINIMUM_AGE|cn-2026-12-30|web", "PRIVACY_POLICY|cn-2026-12-30|web", "TERMS|cn-2026-12-30|web");
        assertThat(jdbc.sql("SELECT channel FROM otp_challenge WHERE id = :id")
                        .param("id", Long.parseLong(challengeId))
                        .query(String.class)
                        .single())
                .isEqualTo("SMS");
        HttpResponse<String> session = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/auth/session")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(session.statusCode()).as(session.body()).isEqualTo(200);

        // 已注册的手机号不再发注册短信
        HttpResponse<String> taken =
                post(http, cookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"13800138001\"}");
        assertThat(taken.statusCode()).as(taken.body()).isEqualTo(409);
        assertThat(taken.body()).contains("AUTH_PHONE_REGISTERED");
        assertThat(SMS).hasSize(1);

        // 邀约内测（cn-#108）：没受邀的号码不发短信、已登录但没受邀的账号不能结算；加进名单后立即放行
        String buyNow = "{\"source\":\"FROM_CART\",\"cartItemIds\":[\"1\"]}";
        setConfig("site.invite-only.enabled", "true");
        try {
            HttpResponse<String> refused =
                    post(http, cookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"13800138009\"}");
            assertThat(refused.statusCode()).as(refused.body()).isEqualTo(422);
            assertThat(refused.body()).contains("AUTH_INVITE_ONLY").contains("受邀");
            assertThat(SMS).hasSize(1);
            assertThat(post(http, cookies, "/api/buyer/v1/checkout/sessions", buyNow)
                            .body())
                    .contains("TRADE_INVITE_ONLY");

            setConfig("site.invite-only.phones", "13800138009,13800138001");
            HttpResponse<String> invited =
                    post(http, cookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"13800138009\"}");
            assertThat(invited.statusCode()).as(invited.body()).isEqualTo(200);
            assertThat(SMS).hasSize(2);
            assertThat(post(http, cookies, "/api/buyer/v1/checkout/sessions", buyNow)
                            .body())
                    .doesNotContain("TRADE_INVITE_ONLY");
        } finally {
            setConfig("site.invite-only.enabled", "false");
            setConfig("site.invite-only.phones", "");
        }
    }

    /** 重发后，同一设备先前那条短信验证码仍可用；每条各自最多猜 5 次；用掉一个其余作废；别的设备的挑战不互认（cn-#118）。 */
    @Test
    void anEarlierSmsCodeStillWorksAfterResendingOnTheSameDevice() throws Exception {
        String phone = "13800138055";
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
        CookieManager otherCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient other = HttpClient.newBuilder().cookieHandler(otherCookies).build();
        for (HttpClient c : List.of(http, other)) {
            c.send(
                    HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        SMS.clear();
        String first = registerCode(http, cookies, phone);
        String firstCode = lastSmsCode();
        String second = registerCode(http, cookies, phone);
        String secondCode = lastSmsCode();
        String foreign = registerCode(other, otherCookies, phone);
        assertThat(List.of(first, second, foreign)).doesNotHaveDuplicates();

        // 别的设备拿着自己的挑战，用不了这台设备收到的验证码
        assertThat(register(other, otherCookies, foreign, phone, firstCode)).contains("AUTH_OTP_INVALID");
        // 输错一次：提交的与更早的各记一次，不因同时有效而多出猜测次数
        assertThat(register(http, cookies, second, phone, wrongCode(firstCode, secondCode)))
                .contains("AUTH_OTP_INVALID");
        assertThat(jdbc.sql("SELECT attempts FROM otp_challenge WHERE id IN (:ids) ORDER BY id")
                        .param("ids", List.of(Long.parseLong(first), Long.parseLong(second)))
                        .query(Integer.class)
                        .list())
                .containsExactly(1, 1);

        assertThat(register(http, cookies, second, phone, firstCode)).contains("\"newlyRegistered\":true");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM otp_challenge WHERE id IN (:ids) AND consumed_at IS NULL")
                        .param("ids", List.of(Long.parseLong(first), Long.parseLong(second), Long.parseLong(foreign)))
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** 发注册验证码并返回挑战 id；先清掉 60 秒冷却，免得测试里真等。 */
    private String registerCode(HttpClient http, CookieManager cookies, String phone) throws Exception {
        redisTemplate.delete("otp:cd:" + Hashes.sha256Hex("phone:+86" + phone));
        HttpResponse<String> r =
                post(http, cookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"" + phone + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return field(r.body(), "challengeId");
    }

    private static String wrongCode(String... taken) {
        return List.of("000000", "111111", "222222").stream()
                .filter(c -> !List.of(taken).contains(c))
                .findFirst()
                .orElseThrow();
    }

    private String register(HttpClient http, CookieManager cookies, String challengeId, String phone, String code)
            throws Exception {
        return post(
                        http,
                        cookies,
                        "/api/buyer/v1/auth/register",
                        "{\"challengeId\":\"" + challengeId + "\",\"phone\":\"+86" + phone + "\",\"code\":\"" + code
                                + "\",\"agreementAccepted\":true}")
                .body();
    }

    /** 测试账号（cn-#157）：不收短信建账号、加进邀约名单、能用密码登录；重跑只重设密码；短信登录与找回对它不可用。 */
    @Test
    void testAccountSignsInByPasswordAndNeverGetsATextMessage() throws Exception {
        String number = "14200000001";
        com.yuanyuan.app.site.TestAccountCommand command = new com.yuanyuan.app.site.TestAccountCommand(
                testAccounts, configAdmin, sysConfig, audit, tx, "cn-test");
        setConfig("site.invite-only.enabled", "true");
        setConfig("site.invite-only.phones", "13800138009");
        SMS.clear();
        try {
            var created = command.run(new java.io.BufferedReader(new java.io.StringReader(number + "\nx7k9m2p4\n")));
            assertThat(created.created()).isTrue();
            assertThat(configAdmin.listConfigs().stream()
                            .filter(c -> c.key().equals("site.invite-only.phones"))
                            .findFirst()
                            .orElseThrow()
                            .value())
                    .isEqualTo("13800138009," + number);

            CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            HttpClient http = browser(cookies);
            String login = "/api/buyer/v1/auth/password/login";
            assertThat(post(http, cookies, login, credentials(number, "x7k9m2p4"))
                            .statusCode())
                    .isEqualTo(200);
            assertThat(post(http, cookies, "/api/buyer/v1/auth/password/reset/otp", "{\"phone\":\"" + number + "\"}")
                            .body())
                    .contains("AUTH_OTP_SEND_FAILED");
            assertThat(SMS).isEmpty();

            var again = command.run(new java.io.BufferedReader(new java.io.StringReader(number + "\nh3w8r5t2\n")));
            assertThat(again.created()).isFalse();
            assertThat(again.userId()).isEqualTo(created.userId());
            assertThat(getPath(http, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
            assertThat(post(http, cookies, login, credentials(number, "x7k9m2p4"))
                            .body())
                    .contains("AUTH_PHONE_LOGIN_FAILED");
            assertThat(post(http, cookies, login, credentials(number, "h3w8r5t2"))
                            .statusCode())
                    .isEqualTo(200);
        } finally {
            setConfig("site.invite-only.enabled", "false");
            setConfig("site.invite-only.phones", "");
        }
    }

    /**
     * 密码登录全流程（cn-#97）：设密码（弱密码被拒）→ 另一台设备用密码登录、不发短信、原设备收到站内信 → 改密码须给旧密码并登出其他设备
     * → 忘记密码用短信重置。
     */
    @Test
    void passwordSignInResetAndChangeOnTheChinaSite() throws Exception {
        CookieManager phoneCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient phone = browser(phoneCookies);
        String number = "13800138021";
        SMS.clear();
        String challengeId = field(
                post(phone, phoneCookies, "/api/buyer/v1/auth/register/otp", "{\"phone\":\"" + number + "\"}")
                        .body(),
                "challengeId");
        HttpResponse<String> registered = post(
                phone,
                phoneCookies,
                "/api/buyer/v1/auth/register",
                "{\"challengeId\":\"" + challengeId + "\",\"phone\":\"" + number + "\",\"code\":\"" + lastSmsCode()
                        + "\",\"agreementAccepted\":true}");
        assertThat(registered.statusCode()).as(registered.body()).isEqualTo(200);
        String userId = field(registered.body(), "userId");
        assertThat(getPath(phone, "/api/buyer/v1/auth/password").body())
                .contains("\"available\":true")
                .contains("\"passwordSet\":false");

        HttpResponse<String> weak =
                put(phone, phoneCookies, "/api/buyer/v1/auth/password", "{\"newPassword\":\"abc12345\"}");
        assertThat(weak.statusCode()).as(weak.body()).isEqualTo(400);
        assertThat(weak.body()).contains("AUTH_PASSWORD_RULES").contains("太常见");
        assertThat(put(phone, phoneCookies, "/api/buyer/v1/auth/password", "{\"newPassword\":\"x7k9m2p4\"}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(jdbc.sql("SELECT password_hash FROM `user` WHERE id = :id")
                        .param("id", Long.parseLong(userId))
                        .query(String.class)
                        .single())
                .startsWith("$argon2id$");

        // 另一台设备：密码错误与未注册同一错误；密码正确即登录，全程不发短信
        SMS.clear();
        CookieManager laptopCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient laptop = browser(laptopCookies);
        String login = "/api/buyer/v1/auth/password/login";
        assertThat(post(laptop, laptopCookies, login, credentials(number, "x7k9m2p5"))
                        .body())
                .contains("AUTH_PHONE_LOGIN_FAILED");
        assertThat(post(laptop, laptopCookies, login, credentials("13800138022", "x7k9m2p4"))
                        .body())
                .contains("AUTH_PHONE_LOGIN_FAILED");
        HttpResponse<String> signedIn = post(laptop, laptopCookies, login, credentials(number, "x7k9m2p4"));
        assertThat(signedIn.statusCode()).as(signedIn.body()).isEqualTo(200);
        assertThat(field(signedIn.body(), "userId")).isEqualTo(userId);
        assertThat(SMS).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE recipient_id = :u AND title LIKE '%新设备%'")
                        .param("u", Long.parseLong(userId))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 改密码：旧密码不对被拒；成功后其他设备退出，本机保留
        assertThat(put(
                                laptop,
                                laptopCookies,
                                "/api/buyer/v1/auth/password",
                                "{\"currentPassword\":\"nope\",\"newPassword\":\"h3w8r5t2\"}")
                        .body())
                .contains("AUTH_PASSWORD_INCORRECT");
        assertThat(put(
                                laptop,
                                laptopCookies,
                                "/api/buyer/v1/auth/password",
                                "{\"currentPassword\":\"x7k9m2p4\",\"newPassword\":\"h3w8r5t2\"}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(getPath(phone, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(getPath(laptop, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // 忘记密码：短信验证码 + 新密码，重置后在已登录的浏览器里仍是登录态，旧密码失效
        String reset = field(
                post(laptop, laptopCookies, "/api/buyer/v1/auth/password/reset/otp", "{\"phone\":\"" + number + "\"}")
                        .body(),
                "challengeId");
        HttpResponse<String> done = post(
                laptop,
                laptopCookies,
                "/api/buyer/v1/auth/password/reset",
                "{\"challengeId\":\"" + reset + "\",\"phone\":\"" + number + "\",\"code\":\"" + lastSmsCode()
                        + "\",\"newPassword\":\"q6v4n9c3\"}");
        assertThat(done.statusCode()).as(done.body()).isEqualTo(200);
        assertThat(getPath(laptop, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
        HttpClient other = browser(phoneCookies);
        assertThat(post(other, phoneCookies, login, credentials(number, "h3w8r5t2"))
                        .body())
                .contains("AUTH_PHONE_LOGIN_FAILED");
        assertThat(post(other, phoneCookies, login, credentials(number, "q6v4n9c3"))
                        .statusCode())
                .isEqualTo(200);

        // 小程序用密码登录（cn-#156）：两个微信都能登同一个账号，都不绑定；绑定令牌无效时不验密码
        HttpClient mini = HttpClient.newHttpClient();
        for (String code : List.of("reviewer1", "reviewer2")) {
            HttpResponse<String> first = nativePost(
                    mini,
                    "/api/buyer/v1/auth/wechat/login",
                    "{\"app\":\"miniprogram\",\"code\":\"" + code + "\"}",
                    "1.2.0",
                    null);
            assertThat(first.body()).contains("\"status\":\"PHONE_REQUIRED\"");
            HttpResponse<String> byPassword = nativePost(
                    mini,
                    login,
                    "{\"phone\":\"" + number + "\",\"password\":\"q6v4n9c3\",\"wechatBindToken\":\""
                            + field(first.body(), "bindToken") + "\"}",
                    "1.2.0",
                    null);
            assertThat(byPassword.statusCode()).as(byPassword.body()).isEqualTo(200);
            assertThat(field(byPassword.body(), "userId")).isEqualTo(userId);
            assertThat(nativeGet(mini, "/api/buyer/v1/auth/session", field(byPassword.body(), "sessionToken"), true)
                            .statusCode())
                    .isEqualTo(200);
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM user_wechat_openid WHERE user_id = :u")
                        .param("u", Long.parseLong(userId))
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(nativePost(
                                mini,
                                login,
                                "{\"phone\":\"" + number
                                        + "\",\"password\":\"q6v4n9c3\",\"wechatBindToken\":\"expired\"}",
                                "1.2.0",
                                null)
                        .body())
                .contains("AUTH_SOCIAL_BIND_EXPIRED");
    }

    /**
     * 支付宝登录（cn-#122）：首次登录绑定手机号注册，第二次直接登录、不发短信；已有账号在账户页绑定后也能用支付宝登录；
     * 支付宝属于别的账号时拒绝，解绑后不能再登录。
     */
    @Test
    void alipaySignsInAfterLinkingAPhoneOnceAndCanBeLinkedFromTheAccount() throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = browser(cookies);
        String number = "13800138031";
        String bindPhone = "/api/buyer/v1/auth/alipay/bind-phone";

        // 没有绑定令牌不能绑
        assertThat(post(http, cookies, bindPhone, credentials(number, "x7k9m2p4"))
                        .body())
                .contains("AUTH_SOCIAL_BIND_EXPIRED");

        assertThat(alipayReturns(http, "/api/buyer/v1/auth/alipay/authorize?next=/cart", "AC-1"))
                .isEqualTo("/login?alipay=bind&next=%2Fcart");
        assertThat(getPath(http, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);

        SMS.clear();
        String challengeId = field(
                post(http, cookies, "/api/buyer/v1/auth/otp/send", "{\"phone\":\"" + number + "\",\"wechatBind\":true}")
                        .body(),
                "challengeId");
        String proof = "{\"phone\":\"" + number + "\",\"challengeId\":\"" + challengeId + "\",\"code\":\""
                + lastSmsCode() + "\"";
        assertThat(post(http, cookies, bindPhone, proof + "}").body()).contains("AUTH_SIGNUP_AGREEMENT_REQUIRED");
        HttpResponse<String> bound = post(http, cookies, bindPhone, proof + ",\"agreementAccepted\":true}");
        assertThat(bound.statusCode()).as(bound.body()).isEqualTo(200);
        assertThat(bound.body()).contains("\"newlyRegistered\":true");
        String userId = field(bound.body(), "userId");
        assertThat(jdbc.sql("SELECT register_source FROM `user` WHERE id = :id")
                        .param("id", Long.parseLong(userId))
                        .query(String.class)
                        .single())
                .isEqualTo("ALIPAY");

        // 换一个浏览器再用同一个支付宝：直接登录，不发短信
        SMS.clear();
        HttpClient second = browser(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        assertThat(alipayReturns(second, "/api/buyer/v1/auth/alipay/authorize?next=/orders", "AC-1"))
                .isEqualTo("/orders");
        assertThat(getPath(second, "/api/buyer/v1/auth/session").body()).contains(userId);
        assertThat(SMS).isEmpty();

        // 已登录的账号再绑同一个支付宝幂等；绑另一个支付宝被拒
        String link = "/api/buyer/v1/auth/alipay/link";
        assertThat(alipayReturns(second, link, "AC-1")).isEqualTo("/account?alipay=linked");
        assertThat(alipayReturns(second, link, "AC-2")).isEqualTo("/account?alipay=conflict");
        assertThat(getPath(second, "/api/buyer/v1/auth/social/identities").body())
                .contains("ALIPAY")
                .doesNotContain("openid-");

        // 解绑后同一个支付宝又要绑手机号；绑定只对发起授权的浏览器有效
        assertThat(delete(http, cookies, "/api/buyer/v1/auth/social/identities/ALIPAY")
                        .statusCode())
                .isEqualTo(200);
        assertThat(alipayReturns(second, link, "AC-1")).isEqualTo("/account?alipay=linked");
        String location = getPath(second, "/api/buyer/v1/auth/alipay/authorize")
                .headers()
                .firstValue("Location")
                .orElseThrow();
        assertThat(getPath(http, alipayCallback(location, "AC-1"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .endsWith("/login?alipay=error");
    }

    /**
     * 微信扫码登录（cn-#129）：首次扫码绑定手机号注册，再次扫码直接登录；用密码也能绑到已有账号；账户页可绑定、解绑；
     * 微信与账号已绑的不一致时拒绝。
     */
    @Test
    void wechatScanSignsInAfterLinkingAPhoneOnceAndCanBeLinkedFromTheAccount() throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = browser(cookies);
        String number = "13800138041";
        String authorize = "/api/buyer/v1/auth/wechat/web/authorize";
        String bindPhone = "/api/buyer/v1/auth/wechat/bind-phone";

        assertThat(wechatReturns(http, authorize + "?next=/cart", "W1")).isEqualTo("/login?wechat=bind&next=%2Fcart");
        // 手机号还没有账号：密码确认不注册
        assertThat(post(http, cookies, bindPhone, credentials(number, "x7k9m2p4"))
                        .body())
                .contains("AUTH_PHONE_LOGIN_FAILED");
        SMS.clear();
        String challengeId = field(
                post(http, cookies, "/api/buyer/v1/auth/otp/send", "{\"phone\":\"" + number + "\",\"wechatBind\":true}")
                        .body(),
                "challengeId");
        HttpResponse<String> bound = post(
                http,
                cookies,
                bindPhone,
                "{\"phone\":\"" + number + "\",\"challengeId\":\"" + challengeId + "\",\"code\":\"" + lastSmsCode()
                        + "\",\"agreementAccepted\":true}");
        assertThat(bound.statusCode()).as(bound.body()).isEqualTo(200);
        assertThat(bound.body()).contains("\"newlyRegistered\":true");
        String userId = field(bound.body(), "userId");

        // 换一个浏览器再扫：直接登录，不发短信
        SMS.clear();
        CookieManager secondCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient second = browser(secondCookies);
        assertThat(wechatReturns(second, authorize + "?next=/orders", "W1")).isEqualTo("/orders");
        assertThat(getPath(second, "/api/buyer/v1/auth/session").body()).contains(userId);
        assertThat(SMS).isEmpty();

        // 账户页：再绑同一个幂等，绑另一个被拒；解绑后可以换一个
        String link = "/api/buyer/v1/auth/wechat/web/link";
        assertThat(wechatReturns(second, link, "W1")).isEqualTo("/account?wechat=linked");
        assertThat(wechatReturns(second, link, "W2")).isEqualTo("/account?wechat=conflict");
        assertThat(getPath(second, "/api/buyer/v1/auth/social/identities").body())
                .contains("WECHAT")
                .doesNotContain("union-");
        assertThat(delete(second, secondCookies, "/api/buyer/v1/auth/social/identities/WECHAT")
                        .statusCode())
                .isEqualTo(200);
        HttpClient third = browser(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        assertThat(wechatReturns(third, authorize, "W1")).startsWith("/login?wechat=bind");
        assertThat(wechatReturns(second, link, "W2")).isEqualTo("/account?wechat=linked");
    }

    /** 从站内地址跳微信二维码页，再带 code 回来；返回站点最后跳去的地址。 */
    private String wechatReturns(HttpClient http, String start, String code) throws Exception {
        HttpResponse<String> out = getPath(http, start);
        assertThat(out.statusCode()).as(out.body()).isEqualTo(302);
        String location = out.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("/connect/qrconnect?appid=wxTESTWEB").contains("scope=snsapi_login");
        Matcher m = Pattern.compile("[?&]state=([^&#]+)").matcher(location);
        assertThat(m.find()).isTrue();
        HttpResponse<String> back =
                getPath(http, "/api/buyer/v1/auth/wechat/web/callback?code=" + code + "&state=" + m.group(1));
        assertThat(back.statusCode()).as(back.body()).isEqualTo(302);
        return back.headers().firstValue("Location").orElseThrow().replaceFirst("^https?://[^/]+", "");
    }

    /**
     * 指纹 / 面容登录全流程（cn-#152）：没确认短信不能开通 → 短信确认后开通、收到站内信 → 另一个浏览器不输手机号直接登录、不发短信
     * → 删除后不能再登录。
     */
    @Test
    void passkeySignsInOnAnotherBrowserAfterTheTextCodeConfirmsTheOwner() throws Exception {
        String base = "/api/buyer/v1/auth/passkeys";
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient phone = browser(cookies);
        String number = "13800138077";
        SMS.clear();
        String registered = register(phone, cookies, registerCode(phone, cookies, number), number, lastSmsCode());
        long userId = Long.parseLong(field(registered, "userId"));
        assertThat(getPath(phone, base).body()).contains("\"available\":true").contains("\"items\":[]");

        HttpResponse<String> early = post(phone, cookies, base + "/registration/options", "{}");
        assertThat(early.statusCode()).as(early.body()).isEqualTo(403);
        assertThat(early.body()).contains("AUTH_PASSKEY_VERIFY_REQUIRED").contains("短信验证码");

        HttpResponse<String> sent = post(phone, cookies, base + "/verification", "{}");
        assertThat(sent.body()).contains("138****8077");
        String challengeId = field(sent.body(), "challengeId");
        String code = lastSmsCode();
        // 这个验证码只能用在这里，不能拿去登录
        assertThat(post(
                                phone,
                                cookies,
                                "/api/buyer/v1/auth/otp/verify",
                                "{\"challengeId\":\"" + challengeId + "\",\"phone\":\"" + number + "\",\"code\":\""
                                        + code + "\"}")
                        .body())
                .contains("AUTH_OTP_INVALID");
        assertThat(post(
                                phone,
                                cookies,
                                base + "/verification/confirm",
                                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}")
                        .statusCode())
                .isEqualTo(204);

        SoftAuthenticator device = new SoftAuthenticator("localhost", PASSKEY_ORIGIN);
        String options =
                post(phone, cookies, base + "/registration/options", "{}").body();
        assertThat(options).contains("\"rpId\":\"localhost\"").contains("138****8077");
        String handle = field(options, "userId");
        SoftAuthenticator.Attestation made = device.create(unb64(field(options, "challenge")));
        String body = "{\"clientDataJSON\":\"" + SoftAuthenticator.b64(made.clientDataJson())
                + "\",\"attestationObject\":\"" + SoftAuthenticator.b64(made.attestationObject())
                + "\",\"transports\":[\"internal\"]}";
        HttpResponse<String> added = post(phone, cookies, base, body);
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);
        String passkeyId = field(added.body(), "passkeyId");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE recipient_id = :u AND title LIKE '%指纹或面容%'")
                        .param("u", userId)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 同一台设备重复提交是业务冲突；上限按提交时的数量判定
        assertThat(submitPasskey(phone, cookies, device, () -> {}).body()).contains("AUTH_PASSKEY_EXISTS");
        SoftAuthenticator second = new SoftAuthenticator("localhost", PASSKEY_ORIGIN);
        try {
            assertThat(submitPasskey(phone, cookies, second, () -> passkeyLimit("1"))
                            .body())
                    .contains("AUTH_PASSKEY_LIMIT");
        } finally {
            passkeyLimit("10");
        }

        // 另一个浏览器：不输手机号、不发短信
        SMS.clear();
        CookieManager laptopCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient laptop = browser(laptopCookies);
        String login = passkeyLogin(laptop, laptopCookies, device, handle);
        HttpResponse<String> in = post(laptop, laptopCookies, base + "/login", login);
        assertThat(in.statusCode()).as(in.body()).isEqualTo(200);
        assertThat(field(in.body(), "userId")).isEqualTo(String.valueOf(userId));
        assertThat(getPath(laptop, "/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);
        assertThat(SMS).isEmpty();
        // 列表里的凭证 id 与登录时提交的一致，页面据此认出本机
        assertThat(getPath(laptop, base).body())
                .contains("\"lastUsedAt\":\"")
                .contains("\"credentialId\":\"" + field(login, "credentialId") + "\"");
        // 同一份登录结果不能再用
        assertThat(post(laptop, laptopCookies, base + "/login", login).body()).contains("AUTH_PASSKEY_EXPIRED");
        // 乱填的内容是业务错误，不是 500
        post(laptop, laptopCookies, base + "/login/options", "{}");
        HttpResponse<String> junk = post(
                laptop,
                laptopCookies,
                base + "/login",
                "{\"credentialId\":\"***\",\"clientDataJSON\":\"a\",\"authenticatorData\":\"a\",\"signature\":\"a\"}");
        assertThat(junk.statusCode()).as(junk.body()).isEqualTo(422);

        // 删除：这台新登录的浏览器没确认过短信，不能删；原来的可以，删后不能再登录
        assertThat(delete(laptop, laptopCookies, base + "/" + passkeyId).statusCode())
                .isEqualTo(403);
        assertThat(delete(phone, cookies, base + "/" + passkeyId).statusCode()).isEqualTo(204);
        CookieManager lastCookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient last = browser(lastCookies);
        HttpResponse<String> gone =
                post(last, lastCookies, base + "/login", passkeyLogin(last, lastCookies, device, handle));
        assertThat(gone.body()).contains("AUTH_PASSKEY_FAILED").contains("请换其他方式登录");

        // 注销账号：设备记录一并删除
        assertThat(submitPasskey(phone, cookies, second, () -> {}).statusCode()).isEqualTo(200);
        assertThat(passkeyRows(userId)).isEqualTo(1);
        HttpResponse<String> closed = post(
                phone,
                cookies,
                "/api/buyer/v1/account/close",
                "{\"requestId\":\"close-" + userId + "\",\"confirm\":true}");
        assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(passkeyRows(userId)).isZero());
    }

    private HttpResponse<String> submitPasskey(
            HttpClient http, CookieManager cookies, SoftAuthenticator device, Runnable beforeSubmit) throws Exception {
        String base = "/api/buyer/v1/auth/passkeys";
        String options =
                post(http, cookies, base + "/registration/options", "{}").body();
        SoftAuthenticator.Attestation made = device.create(unb64(field(options, "challenge")));
        beforeSubmit.run();
        return post(
                http,
                cookies,
                base,
                "{\"clientDataJSON\":\"" + SoftAuthenticator.b64(made.clientDataJson()) + "\",\"attestationObject\":\""
                        + SoftAuthenticator.b64(made.attestationObject()) + "\"}");
    }

    private void passkeyLimit(String value) {
        String key = "user.passkey.max-per-account";
        int version = config.listConfigs().stream()
                .filter(c -> c.key().equals(key))
                .findFirst()
                .orElseThrow()
                .version();
        config.updateConfig(new ConfigAdminApi.UpdateConfigCommand(key, value, version, 1L));
    }

    private long passkeyRows(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM user_passkey WHERE user_id = :u")
                .param("u", userId)
                .query(Long.class)
                .single();
    }

    private String passkeyLogin(HttpClient http, CookieManager cookies, SoftAuthenticator device, String handle)
            throws Exception {
        String options = post(http, cookies, "/api/buyer/v1/auth/passkeys/login/options", "{}")
                .body();
        SoftAuthenticator.Assertion a = device.get(unb64(field(options, "challenge")));
        return "{\"credentialId\":\"" + SoftAuthenticator.b64(device.credentialId) + "\",\"userHandle\":\"" + handle
                + "\",\"clientDataJSON\":\"" + SoftAuthenticator.b64(a.clientDataJson())
                + "\",\"authenticatorData\":\"" + SoftAuthenticator.b64(a.authenticatorData())
                + "\",\"signature\":\"" + SoftAuthenticator.b64(a.signature()) + "\"}";
    }

    private static byte[] unb64(String s) {
        return java.util.Base64.getUrlDecoder().decode(s);
    }

    /** 从站内地址跳支付宝授权页，再带授权码回来；返回站点最后跳去的地址。 */
    private String alipayReturns(HttpClient http, String start, String authCode) throws Exception {
        HttpResponse<String> out = getPath(http, start);
        assertThat(out.statusCode()).as(out.body()).isEqualTo(302);
        String location = out.headers().firstValue("Location").orElseThrow();
        assertThat(location).contains("app_id=" + ALIPAY_APP_ID).contains("scope=auth_user");
        HttpResponse<String> back = getPath(http, alipayCallback(location, authCode));
        assertThat(back.statusCode()).as(back.body()).isEqualTo(302);
        return back.headers().firstValue("Location").orElseThrow().replaceFirst("^https?://[^/]+", "");
    }

    private static String alipayCallback(String authorizeUrl, String authCode) {
        Matcher m = Pattern.compile("[?&]state=([^&]+)").matcher(authorizeUrl);
        assertThat(m.find()).isTrue();
        return "/api/buyer/v1/auth/alipay/callback?auth_code=" + authCode + "&app_id=" + ALIPAY_APP_ID
                + "&scope=auth_user&state=" + m.group(1);
    }

    private HttpResponse<String> delete(HttpClient http, CookieManager cookies, String path) throws Exception {
        String xsrf = cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElseThrow();
        return http.send(
                HttpRequest.newBuilder(uri(path))
                        .header("X-XSRF-TOKEN", xsrf)
                        .DELETE()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpClient browser(CookieManager cookies) throws Exception {
        HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
        getPath(http, "/api/buyer/v1/auth/providers"); // 拿 XSRF Cookie
        return http;
    }

    private HttpResponse<String> getPath(HttpClient http, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(HttpClient http, CookieManager cookies, String path, String body)
            throws Exception {
        String xsrf = cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElseThrow();
        return http.send(
                HttpRequest.newBuilder(uri(path))
                        .header("Content-Type", "application/json")
                        .header("X-XSRF-TOKEN", xsrf)
                        .PUT(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String credentials(String phone, String password) {
        return "{\"phone\":\"" + phone + "\",\"password\":\"" + password + "\"}";
    }

    private static String lastSmsCode() {
        Matcher m =
                Pattern.compile("\"code\":\"(\\d{6})\"").matcher(SMS.getLast().get("TemplateParam"));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    /**
     * 小程序微信登录与请求头会话（§5.9 第 2 条、§5.11，cn-#28）：不带 Cookie 与 XSRF，凭 X-Client-Type 写接口；新用户先用手机号组件绑定；
     * 会话 ID 走 X-Session-Token；低于最低版本 426；网页客户端仍要双提交 CSRF；跨源预检不放行。
     */
    @Test
    void miniprogramSignsInWithWechatOverTheSessionTokenHeader() throws Exception {
        HttpClient http = HttpClient.newHttpClient(); // 不存 Cookie，等同小程序
        String mp = "{\"app\":\"miniprogram\",\"code\":\"c9\"}";

        // 最低版本：缺版本号或低于 1.2.0 时 426
        assertThat(nativePost(http, "/api/buyer/v1/auth/wechat/login", mp, null, null)
                        .statusCode())
                .isEqualTo(426);
        HttpResponse<String> old = nativePost(http, "/api/buyer/v1/auth/wechat/login", mp, "1.1.9", null);
        assertThat(old.statusCode()).as(old.body()).isEqualTo(426);
        assertThat(old.body()).contains("COMMON_CLIENT_UPGRADE_REQUIRED");

        // 首次登录：没有账号 → PHONE_REQUIRED + 绑定令牌，不建账号
        HttpResponse<String> first = nativePost(http, "/api/buyer/v1/auth/wechat/login", mp, "1.2.0", null);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).contains("\"status\":\"PHONE_REQUIRED\"");
        String bindToken = field(first.body(), "bindToken");

        // 新注册未勾选协议与年龄（cn-#63）：拒绝，绑定令牌仍可用
        HttpResponse<String> noAgreement = nativePost(
                http,
                "/api/buyer/v1/auth/wechat/bind-phone",
                "{\"bindToken\":\"" + bindToken + "\",\"phoneCode\":\"pc1\"}",
                "1.2.0",
                null);
        assertThat(noAgreement.statusCode()).as(noAgreement.body()).isEqualTo(400);
        assertThat(noAgreement.body()).contains("AUTH_SIGNUP_AGREEMENT_REQUIRED");

        // 手机号快速验证组件：服务端向微信换号，注册来源 WECHAT，返回会话令牌
        HttpResponse<String> bound = nativePost(
                http,
                "/api/buyer/v1/auth/wechat/bind-phone",
                "{\"bindToken\":\"" + bindToken + "\",\"phoneCode\":\"pc1\",\"agreementAccepted\":true}",
                "1.2.0",
                null);
        assertThat(bound.statusCode()).as(bound.body()).isEqualTo(200);
        assertThat(bound.body()).contains("\"newlyRegistered\":true");
        String sessionToken = field(bound.body(), "sessionToken");
        assertThat(bound.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith("SHOP_SID="));
        Map<String, Object> user = jdbc.sql("SELECT id, register_source FROM `user` WHERE phone = :p")
                .param("p", "+8613800138009")
                .query()
                .singleRow();
        assertThat(user.get("register_source")).isEqualTo("WECHAT");
        assertThat(jdbc.sql("SELECT channel FROM consent_record WHERE subject_type = 'USER' AND subject_id = :u"
                                + " AND purpose = 'MINIMUM_AGE'")
                        .param("u", String.valueOf(user.get("id")))
                        .query(String.class)
                        .single())
                .isEqualTo("miniprogram");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM user_wechat_openid WHERE user_id = :u AND app_id = 'wxTESTMP'"
                                + " AND openid = 'o-c9'")
                        .param("u", user.get("id"))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(WECHAT_CALLS).contains("jscode2session", "stable_token", "getuserphonenumber");

        // 令牌已作废
        assertThat(nativePost(
                                http,
                                "/api/buyer/v1/auth/wechat/bind-phone",
                                "{\"bindToken\":\"" + bindToken + "\",\"phoneCode\":\"pc1\"}",
                                "1.2.0",
                                null)
                        .statusCode())
                .isNotEqualTo(200);

        // 请求头会话：带 X-Client-Type 与 X-Session-Token 即登录态；不带 X-Client-Type 时同一令牌无效
        assertThat(nativeGet(http, "/api/buyer/v1/auth/session", sessionToken, true)
                        .statusCode())
                .isEqualTo(200);
        assertThat(nativeGet(http, "/api/buyer/v1/auth/session", sessionToken, false)
                        .statusCode())
                .isEqualTo(401);

        // 再次登录：同一 openid 直接登录
        HttpResponse<String> again = nativePost(http, "/api/buyer/v1/auth/wechat/login", mp, "1.2.0", null);
        assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
        assertThat(again.body()).contains("\"status\":\"LOGGED_IN\"").contains("\"userId\":\"" + user.get("id") + "\"");
        assertThat(field(again.body(), "sessionToken")).isNotBlank();

        // 网页客户端（无 X-Client-Type）不带 XSRF 仍被拒
        HttpResponse<String> web = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/auth/otp/send"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"phone\":\"13800138002\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(web.statusCode()).as(web.body()).isEqualTo(403);

        // 跨源预检：不配置 CORS，响应不带 Access-Control-Allow-Origin
        HttpResponse<String> preflight = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/auth/wechat/login"))
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "x-session-token,x-client-type")
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin"))
                .isEmpty();
    }

    /**
     * 小程序发货信息上传（C3-3d，cn-#36）：小程序内微信支付（JSAPI）付款成功的父单登记后在提交后上传——按商户号 + 商户订单号、付款人 openid
     * 现查、顺丰带掩码联系方式；重复登记不再上传；网页扫码（Native）的父单不登记；微信系统繁忙（-1）按退避重试后成功；没配微信编码的快递公司
     * 不发送、记 FAILED，后台列表可见、重试仍失败。
     */
    @Test
    void miniProgramOrdersUploadShippingInfoOnceWithRetry() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        java.util.function.BiFunction<String, String, com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand> start =
                (parent, openid) -> new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                        parent + ":req",
                        payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                                parent,
                                com.yuanyuan.common.paytoken.PayerType.BUYER,
                                990_201L,
                                com.yuanyuan.common.Money.of("20.00", cny),
                                "NORMAL",
                                Instant.now().plusSeconds(3 * 3600),
                                Instant.now(),
                                null)),
                        com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY,
                        null,
                        false,
                        "1.2.3.4",
                        "sess",
                        "vsshop.2c",
                        openid,
                        openid == null ? "web" : "miniprogram",
                        null);
        java.util.function.Function<String, String> paid = parent -> {
            var txn = payment.startPayment(start.apply(parent, parent.endsWith("N") ? null : "oSHIP9"));
            WECHATPAY.pay(txn.txnNo());
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(10))
                    .untilAsserted(
                            () -> assertThat(payment.syncByParentOrder(parent).status())
                                    .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));
            return txn.txnNo();
        };
        jdbc.sql(
                        "INSERT IGNORE INTO user_wechat_openid (id, user_id, app, app_id, openid, created_at, updated_at)"
                                + " VALUES (990201, 990201, 'miniprogram', 'wxTESTMP', 'oSHIP9', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        var sf = List.of(new com.yuanyuan.payment.api.PaymentShippingApi.ShippingPackage(
                "SF1234567890", "SF", "保温杯*1", "+86-138****1234"));
        java.util.function.Function<String, Map<String, Object>> row = txn -> jdbc.sql(
                        "SELECT status, attempts, last_code, next_retry_at FROM pay_shipping_upload WHERE txn_no = :t")
                .param("t", txn)
                .query()
                .singleRow();

        // 小程序付款：登记即上传一次
        String txn1 = paid.apply("PCNSHIP1");
        // 微信订单跳回小程序只带商户订单号（= 支付流水号）：能换回父单（cn-#124）
        assertThat(payment.parentOrderNoOfTxn(txn1)).contains("PCNSHIP1");
        assertThat(payment.parentOrderNoOfTxn("TXN-NONE")).isEmpty();
        int before = WECHATPAY.uploads().size();
        assertThat(shippingUploads.requestShippingUpload(
                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                                "PCNSHIP1", "EXPRESS", sf)))
                .isEqualTo(com.yuanyuan.payment.api.PaymentShippingApi.RequestOutcome.REQUESTED);
        assertThat(row.apply(txn1).get("status")).isEqualTo("UPLOADED");
        assertThat(WECHATPAY.uploads()).hasSize(before + 1);
        WechatPayStub.Call up = WECHATPAY.uploads().getLast();
        assertThat(up.path()).endsWith("access_token=MPTOKEN");
        assertThat(up.body())
                .contains("\"mchid\":\"1900000001\"")
                .contains("\"out_trade_no\":\"" + txn1 + "\"")
                .contains("\"express_company\":\"SF\"")
                .contains("\"tracking_no\":\"SF1234567890\"")
                .contains("\"receiver_contact\":\"+86-138****1234\"")
                .contains("\"openid\":\"oSHIP9\"")
                .contains("+08:00");
        // 重复登记（另一子单的发货事件）：不再上传
        assertThat(shippingUploads.requestShippingUpload(
                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                                "PCNSHIP1", "EXPRESS", sf)))
                .isEqualTo(com.yuanyuan.payment.api.PaymentShippingApi.RequestOutcome.ALREADY_REQUESTED);
        assertThat(WECHATPAY.uploads()).hasSize(before + 1);

        // 门店自提：按用户自提（logistics_type 4）上传，没有快递公司与运单号（cn-#144）
        String pickedTxn = paid.apply("PCNSHIPPK");
        assertThat(shippingUploads.requestShippingUpload(
                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                                "PCNSHIPPK",
                                "PICKUP",
                                List.of(new com.yuanyuan.payment.api.PaymentShippingApi.ShippingPackage(
                                        null, null, "保温杯*1", null)))))
                .isEqualTo(com.yuanyuan.payment.api.PaymentShippingApi.RequestOutcome.REQUESTED);
        assertThat(row.apply(pickedTxn).get("status")).isEqualTo("UPLOADED");
        assertThat(WECHATPAY.uploads().getLast().body())
                .contains("\"logistics_type\":4")
                .doesNotContain("tracking_no", "express_company");

        // 网页扫码付款：不登记
        paid.apply("PCNSHIP2N");
        assertThat(shippingUploads.requestShippingUpload(
                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                                "PCNSHIP2N", "EXPRESS", sf)))
                .isEqualTo(com.yuanyuan.payment.api.PaymentShippingApi.RequestOutcome.NOT_APPLICABLE);

        // 微信系统繁忙：留在 PENDING 并排到 1 分钟后；到期后定时任务重试成功
        String txn3 = paid.apply("PCNSHIP3");
        WECHATPAY.uploadErrcodes.add(-1L);
        shippingUploads.requestShippingUpload(
                new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest("PCNSHIP3", "EXPRESS", sf));
        assertThat(row.apply(txn3)).containsEntry("status", "PENDING").containsEntry("last_code", "-1");
        jdbc.sql(
                        "UPDATE pay_shipping_upload SET next_retry_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE txn_no = :t")
                .param("t", txn3)
                .update();
        shippingJob.uploadDue();
        assertThat(row.apply(txn3).get("status")).isEqualTo("UPLOADED");
        assertThat(((Number) row.apply(txn3).get("attempts")).intValue()).isEqualTo(2);

        // 德邦没配微信编码：不发送、记 FAILED；后台列表可见，重试仍失败（配好 express-codes 后重试才会成功）
        String txn4 = paid.apply("PCNSHIP4");
        int sent = WECHATPAY.uploads().size();
        shippingUploads.requestShippingUpload(new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                "PCNSHIP4",
                "EXPRESS",
                List.of(new com.yuanyuan.payment.api.PaymentShippingApi.ShippingPackage(
                        "DBL0001", "DBL", "茶杯*2", null))));
        assertThat(row.apply(txn4))
                .containsEntry("status", "FAILED")
                .containsEntry("last_code", "EXPRESS_CODE_MISSING");
        assertThat(WECHATPAY.uploads()).hasSize(sent);
        assertThat(shippingUploads.listShippingUploads("FAILED", 50))
                .extracting(com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadView::txnNo)
                .contains(txn4)
                .doesNotContain(txn1);
        assertThat(shippingUploads.retryShippingUpload(txn4, 1L).status()).isIn("PENDING", "FAILED");
        assertThat(row.apply(txn4).get("status")).isEqualTo("FAILED");
        assertThat(((Number) row.apply(txn4).get("attempts")).intValue()).isEqualTo(2);
    }

    /**
     * 收银台接入微信支付（C3-1c，cn-#31）：经真实接入包与微信支付桩——网页走 Native 下发二维码、同额重复发起复用不再建单；小程序带 openid
     * 走 JSAPI 下发调起参数包；回调丢失时结果页主动查单（syncByParentOrder）推进为已支付；兜底任务覆盖已下发前端动作仍为 CREATED 的尝试，
     * 未支付时只刷新 updated_at。
     */
    @Test
    void wechatPayStartsNativeOrJsapiAndRecoversAMissedCallback() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        java.util.function.BiFunction<String, String, com.yuanyuan.common.paytoken.PayableToken> token =
                (parent, amount) -> payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                        parent,
                        com.yuanyuan.common.paytoken.PayerType.BUYER,
                        990_101L,
                        com.yuanyuan.common.Money.of(amount, cny),
                        "NORMAL",
                        Instant.now().plusSeconds(3 * 3600),
                        Instant.now(),
                        null));
        java.util.function.BiFunction<String, String[], com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand> start =
                (parent, payer) -> new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                        parent + ":req",
                        token.apply(parent, "12.30"),
                        com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY,
                        null,
                        false,
                        "1.2.3.4",
                        "sess",
                        "vsshop.2c",
                        payer[0],
                        payer[1],
                        null);

        // 网页：Native 二维码；金额按分、只请求一次建单
        var web = payment.startPayment(start.apply("PCNWX1", new String[] {null, "web"}));
        assertThat(web.provider()).isEqualTo("wechatpay");
        assertThat(web.frontAction().type()).isEqualTo("QR_CODE");
        assertThat(web.frontAction().value()).isEqualTo("weixin://wxpay/bizpayurl?pr=" + web.txnNo());
        // 只看本测试的父单（同一个桩也服务其他测试）
        assertThat(WECHATPAY.calls)
                .filteredOn(c -> c.path().endsWith("/native") && c.body().contains("订单 PCNWX1\""))
                .singleElement()
                .satisfies(c -> assertThat(c.body())
                        .contains("\"out_trade_no\":\"" + web.txnNo() + "\"")
                        .contains("\"total\":1230")
                        .contains("/webhooks/payment/wechatpay/wechatpay-main"));
        // 买家关掉二维码再点支付：复用同一尝试，不再建单
        var again = payment.startPayment(start.apply("PCNWX1", new String[] {null, "web"}));
        assertThat(again.txnNo()).isEqualTo(web.txnNo());
        assertThat(again.frontAction()).isEqualTo(web.frontAction());
        assertThat(WECHATPAY.calls)
                .filteredOn(c -> c.path().endsWith("/native") && c.body().contains("订单 PCNWX1\""))
                .hasSize(1);

        // 未付款时主动查单不推进；付款后回调丢失，结果页主动查单推进为已支付
        assertThat(payment.syncByParentOrder("PCNWX1").status())
                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.WAIT_PAY);
        WECHATPAY.pay(web.txnNo());
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(payment.syncByParentOrder("PCNWX1").status())
                                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));
        assertThat(jdbc.sql("SELECT status FROM pay_transaction WHERE txn_no = :t")
                        .param("t", web.txnNo())
                        .query(String.class)
                        .single())
                .isEqualTo("SUCCEEDED");

        // 小程序：带 openid 走 JSAPI，参数包含 prepay_id 与商户签名
        var mp = payment.startPayment(start.apply("PCNWX2", new String[] {"oPAYER2", "miniprogram"}));
        assertThat(mp.frontAction().type()).isEqualTo("WECHAT_JSAPI");
        assertThat(mp.frontAction().value())
                .contains("prepay_id=wx" + mp.txnNo())
                .contains("\"signType\":\"RSA\"")
                .contains("paySign");
        assertThat(WECHATPAY.calls)
                .filteredOn(c -> c.path().endsWith("/jsapi") && c.body().contains("订单 PCNWX2\""))
                .singleElement()
                .satisfies(c ->
                        assertThat(c.body()).contains("\"openid\":\"oPAYER2\"").contains("wxTESTMP"));

        // 手机浏览器：H5 支付，带付款人 IP，跳转地址附结果页；再点一次取消旧单另下新单；回调丢失时结果页主动查单推进
        var h5 = payment.startPayment(start.apply("PCNWX4", new String[] {null, "h5"}));
        assertThat(h5.frontAction().type()).isEqualTo("REDIRECT_URL");
        assertThat(h5.frontAction().value())
                .startsWith("https://wx.tenpay.com/checkmweb?prepay_id=wx" + h5.txnNo() + "&redirect_url=")
                .endsWith("checkout%2Fresult%3Fparent%3DPCNWX4");
        assertThat(WECHATPAY.calls)
                .filteredOn(c -> c.path().endsWith("/h5") && c.body().contains("订单 PCNWX4\""))
                .singleElement()
                .satisfies(c -> assertThat(c.body()).contains("\"payer_client_ip\":\"1.2.3.4\""));
        var h5Again = payment.startPayment(start.apply("PCNWX4", new String[] {null, "h5"}));
        assertThat(h5Again.txnNo()).isNotEqualTo(h5.txnNo());
        assertThat(WECHATPAY.state(h5.txnNo())).isEqualTo("CLOSED");
        WECHATPAY.pay(h5Again.txnNo());
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(payment.syncByParentOrder("PCNWX4").status())
                                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));

        // 兜底查询：已下发前端动作仍为 CREATED、上次查询超过阈值的尝试被选中；未支付只刷新 updated_at，已支付按渠道推进
        var stale = payment.startPayment(start.apply("PCNWX3", new String[] {null, "web"}));
        jdbc.sql("UPDATE pay_transaction SET updated_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE txn_no IN (:a, :b)")
                .param("a", mp.txnNo())
                .param("b", stale.txnNo())
                .update();
        WECHATPAY.pay(stale.txnNo());
        compensation.queryStaleTxns(
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(10));
        assertThat(jdbc.sql("SELECT status FROM pay_transaction WHERE txn_no = :t")
                        .param("t", stale.txnNo())
                        .query(String.class)
                        .single())
                .isEqualTo("SUCCEEDED");
        Map<String, Object> pending = jdbc.sql(
                        "SELECT status, updated_at > UTC_TIMESTAMP(3) - INTERVAL 5 MINUTE AS touched FROM pay_transaction"
                                + " WHERE txn_no = :t")
                .param("t", mp.txnNo())
                .query()
                .singleRow();
        assertThat(pending.get("status")).isEqualTo("CREATED");
        assertThat(((Number) pending.get("touched")).intValue()).isEqualTo(1);
    }

    @Autowired
    com.yuanyuan.payment.api.SellerPayoutApi sellerPayouts;

    /**
     * 多商家合单支付（iteration-5 #1071），经真实接入包与微信桩：两个入驻商家一次付款、各进自己的二级商户号；付款后部分退款从冻结的钱出；
     * 按结算单补差、分账、解冻；分账后退款先退回平台分走的部分，商家余额不够时等着重试；支付宝付不了入驻商家的订单。
     */
    @Test
    void marketplaceOrdersArePaidIntoEachSellersAccountThenSplitAndRefunded() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        java.util.function.Function<String, com.yuanyuan.common.Money> yuan = v -> com.yuanyuan.common.Money.of(v, cny);
        jdbc.sql("INSERT INTO pay_seller_account (seller_id, provider, channel_account_id, status, requirements,"
                        + " checked_at, created_at, updated_at) VALUES (990901, 'wechatpay-ecommerce', '1900990901', 'ACTIVE', '',"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)), (990902, 'wechatpay-ecommerce', '1900990902',"
                        + " 'ACTIVE', '', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        java.util.function.BiFunction<
                        String,
                        com.yuanyuan.payment.api.PaymentMethodType,
                        com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand>
                start = (parent, method) -> new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                parent + ":req",
                payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                        parent,
                        com.yuanyuan.common.paytoken.PayerType.BUYER,
                        990_901L,
                        yuan.apply("150.00"),
                        "NORMAL",
                        Instant.now().plusSeconds(3 * 3600),
                        Instant.now(),
                        null)),
                method,
                null,
                false,
                "1.2.3.4",
                "sess",
                "vsshop.2c",
                null,
                "web",
                null);
        var shares = List.of(
                new com.yuanyuan.payment.api.PaymentApi.SellerShare(
                        "SCNMK1", 990_901L, yuan.apply("100.00"), yuan.apply("10.00")),
                new com.yuanyuan.payment.api.PaymentApi.SellerShare(
                        "SCNMK2", 990_902L, yuan.apply("50.00"), yuan.apply("0.00")));

        // 入驻商家的订单只列微信支付；支付宝收的钱到不了商家
        assertThat(payment.paymentOptions(990_901L, yuan.apply("150.00"), true))
                .extracting(com.yuanyuan.payment.api.PaymentApi.PaymentOptionView::provider)
                .containsExactly("wechatpay-ecommerce");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> payment.startPayment(
                        start.apply("PCNMK0", com.yuanyuan.payment.api.PaymentMethodType.ALIPAY), shares))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("PAY_CAPABILITY_UNSUPPORTED"));

        var pay = payment.startPayment(
                start.apply("PCNMK1", com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY), shares);
        assertThat(pay.provider()).isEqualTo("wechatpay-ecommerce");
        assertThat(pay.frontAction().type()).isEqualTo("QR_CODE");
        var stub = WECHATPAY.ecommerce;
        Map<String, String> subNos = stub.subNosByMerchant(pay.txnNo());
        String first = subNos.get("1900990901");
        assertThat(first).isEqualTo(pay.txnNo() + "_01");
        assertThat(stub.sub(first).total).isEqualTo(10_000);
        assertThat(stub.sub(first).maxSubsidy).isEqualTo(1_000);
        assertThat(stub.sub(subNos.get("1900990902")).total).isEqualTo(5_000);
        stub.pay(pay.txnNo());
        eventually(() -> assertThat(payment.syncByParentOrder("PCNMK1").status())
                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));

        java.util.function.BiFunction<String, String, String> refund =
                (biz, amount) -> payment.refund(new com.yuanyuan.payment.api.PaymentApi.RefundRequestCommand(
                                com.yuanyuan.payment.api.RefundBizType.AFTERSALE,
                                biz,
                                pay.payNo(),
                                null,
                                yuan.apply(amount),
                                "7天无理由",
                                "SCNMK1"))
                        .refundNo();
        java.util.function.Function<String, String> refundStatus = no -> {
            var soon = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(1);
            compensation.queryStaleRefunds(soon, soon);
            return jdbc.sql("SELECT status FROM refund_order WHERE refund_no = :n")
                    .param("n", no)
                    .query(String.class)
                    .single();
        };
        // 没说退哪一笔子单、超过这笔子单的金额，都不受理
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> payment.refund(new com.yuanyuan.payment.api.PaymentApi.RefundRequestCommand(
                                com.yuanyuan.payment.api.RefundBizType.AFTERSALE,
                                "ASMK0",
                                pay.payNo(),
                                null,
                                yuan.apply("1.00"),
                                "7天无理由")))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> refund.apply("ASMK0", "100.01"))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
        // 分账前退 20：从冻结的钱出
        String before = refund.apply("ASMK1", "20.00");
        eventually(() -> assertThat(refundStatus.apply(before)).isEqualTo("SUCCEEDED"));
        assertThat(stub.sub(first).refunded).isEqualTo(2_000);
        assertThat(stub.balance("1900990901")).isZero();

        // 分账：剩 80 元货款，补差按剩余比例补 8 元，冻结 79.52 + 8 = 87.52，商家得 78，平台分走 9.52
        var orderShares =
                List.of(new com.yuanyuan.payment.api.SellerPayoutApi.OrderShare("SCNMK1", yuan.apply("78.00")));
        java.util.function.Supplier<String> transfer = () -> sellerPayouts
                .transfer(990_901L, "SBMK1", yuan.apply("78.00"), orderShares, 0L)
                .status();
        eventually(() -> {
            jdbc.sql("UPDATE pay_seller_transfer SET lease_until = NULL WHERE biz_no = 'SBMK1'")
                    .update();
            assertThat(transfer.get()).isEqualTo("DONE");
        });
        assertThat(stub.sub(first).shared).isEqualTo(952);
        assertThat(stub.balance("1900990901")).isEqualTo(7_800);
        assertThat(stub.sub(subNos.get("1900990902")).finished).isFalse();
        assertThat(transfer.get()).isEqualTo("DONE");
        assertThat(stub.balance("1900990901")).isEqualTo(7_800);

        // 分账后退 40（一半）：先退回平台分走的一部分，其余商家承担，记成从结算单撤回
        stub.setBalance("1900990901", 0);
        String after = refund.apply("ASMK2", "40.00");
        eventually(() -> assertThat(jdbc.sql("SELECT give_back_done FROM refund_order WHERE refund_no = :n")
                        .param("n", after)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1));
        assertThat(refundStatus.apply(after)).isEqualTo("PROCESSING"); // 商家余额不够，等着
        long givenBack = stub.balance("1900990901");
        assertThat(givenBack).isEqualTo(476);
        stub.setBalance("1900990901", 100_000);
        eventually(() -> {
            jdbc.sql(
                            "UPDATE refund_attempt SET next_retry_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE refund_no = :n"
                                    + " AND status = 'PROCESSING'")
                    .param("n", after)
                    .update();
            assertThat(refundStatus.apply(after)).isEqualTo("SUCCEEDED");
        });
        assertThat(jdbc.sql(
                                "SELECT amount FROM pay_flow WHERE type = 'SELLER_TRANSFER' AND biz_no = :n AND direction = 1")
                        .param("n", after)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("35.24");
        assertThat(jdbc.sql("SELECT refunded FROM pay_split WHERE split_no = :s")
                        .param("s", first)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("60.00");
    }

    @Autowired
    com.yuanyuan.merchant.api.SellerOnboardingApi onboarding;

    @Autowired
    com.yuanyuan.invoice.api.SellerInvoiceApi sellerInvoices;

    @Autowired
    com.yuanyuan.common.storage.ObjectStorage storage;

    private void upload(HttpClient http, String key, String type) throws Exception {
        byte[] body = "%PDF-1.4".getBytes(StandardCharsets.UTF_8);
        var put = storage.presignPut(key, type, body.length, java.time.Duration.ofMinutes(5));
        var res = http.send(
                HttpRequest.newBuilder(URI.create(put.url()))
                        .header("Content-Type", type)
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
    }

    /**
     * 入驻商家的公示、开票与报送（iteration-5 #1073）：买家能打开商家的营业执照；商家的订单由商家自己开票，开票前退了款就换成最新金额，
     * 开票后退款要商家先红冲；别家商家碰不到；报送的身份信息只有平台入驻商家。
     */
    @Test
    void marketplaceSellersShowTheirLicenseAndIssueTheirOwnInvoices() throws Exception {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(30))
                .until(((com.yuanyuan.common.storage.S3ObjectStorage) storage)::ensureBucket);
        HttpClient http = HttpClient.newHttpClient();
        var mode = com.yuanyuan.common.model.CooperationMode.MARKETPLACE;
        long seller = onboarding
                .invite("茶壶铺", mode, "teapot@example.test", "店长")
                .seller()
                .sellerId();
        long consignment = onboarding
                .invite("供货商", com.yuanyuan.common.model.CooperationMode.CONSIGNMENT, "supplier@example.test", "店长")
                .seller()
                .sellerId();
        for (long s : List.of(seller, consignment)) {
            String license = com.yuanyuan.merchant.api.SellerOnboardingApi.documentPrefix(s)
                    + "0123456789abcdef0123456789abcdef.pdf";
            upload(http, license, "application/pdf");
            var address = new com.yuanyuan.merchant.api.SellerOnboardingApi.SellerAddress(
                    "李四", "13800002222", "文一西路 1 号", null, "杭州市", "浙江省", null, "CN");
            var a = onboarding.submit(
                    s,
                    1L,
                    new com.yuanyuan.merchant.api.SellerOnboardingApi.SellerProfile(
                            "COMPANY",
                            "杭州茶壶有限公司",
                            "茶壶铺" + s,
                            "91330106MA2KXXXX0B",
                            "茶具",
                            "李四",
                            "13800002222",
                            address,
                            address,
                            new com.yuanyuan.merchant.api.SellerOnboardingApi.SellerPayout(
                                    "杭州茶壶有限公司", "招商银行", "杭州支行", "6225880123456789"),
                            List.of(new com.yuanyuan.merchant.api.SellerOnboardingApi.SellerDocument(
                                    "BUSINESS_LICENSE", license, "license.pdf"))));
            assertThat(onboarding.licenseFile(s)).as("not approved yet").isEmpty();
            onboarding.review(a.applicationId(), true, null, 1L);
            assertThat(onboarding.licenseFile(s))
                    .as("only marketplace sellers show their license")
                    .isEqualTo(s == seller ? java.util.Optional.of(license) : java.util.Optional.empty());
        }

        var page = http.send(
                HttpRequest.newBuilder(
                                URI.create("http://localhost:" + port + "/api/buyer/v1/sellers/" + seller + "/license"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).as(page.body()).isEqualTo(302);
        var file = http.send(
                HttpRequest.newBuilder(
                                URI.create(page.headers().firstValue("Location").orElseThrow()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(file.body()).startsWith("%PDF");
        assertThat(http.send(
                                HttpRequest.newBuilder(URI.create(
                                                "http://localhost:" + port + "/api/buyer/v1/sellers/1/license"))
                                        .build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode())
                .isEqualTo(404);

        assertThat(onboarding.marketplaceIdentities())
                .extracting(com.yuanyuan.merchant.api.SellerOnboardingApi.SellerIdentity::sellerId)
                .contains(seller)
                .doesNotContain(consignment);

        // 一笔已完成的入驻商家订单：两件共 40 元，没有税收分类编码也能由商家开票
        long user = 990_311L;
        String order = "OCNSINV1";
        String at = "2026-12-01 02:00:00.000";
        jdbc.sql("INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, biz_code,"
                        + " cooperation_mode, fulfillment_type, split_key, warehouse_id, delivery_by, status, flow_code,"
                        + " order_flow_type, flow_version, stage, stage_entered_at, item_amount, freight_amount, pay_amount,"
                        + " pay_no, paid_at, completed_at, receiver_snapshot, created_at, updated_at) VALUES (990311, ?,"
                        + " 'PCNSINV1', ?, ?, ?, 'self.vsshop.2c', 'MARKETPLACE', 'PHYSICAL', 'g', 1, 'SELLER', 'COMPLETED',"
                        + " 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'COMPLETED', ?, 40.00, 0.00, 40.00, 'PAYSINV1', ?, ?, '{}',"
                        + " ?, ?)")
                .params(order, user, seller, seller, at, at, at, at, at)
                .update();
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title,"
                        + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                        + " item_amount, discount_amount, tax_amount, included_tax_amount, pay_amount, after_sale_policy,"
                        + " created_at, updated_at) VALUES (990311, ?, ?, 1, 1, 'GOODS', '茶壶', '{}', '{}',"
                        + " 20.00, 20.00, 'LIST', 1, 2, 40.00, 0.00, 0.00, 0.00, 40.00, '{}', ?, ?)")
                .params(order, seller, at, at)
                .update();
        var titleA = new com.yuanyuan.invoice.api.InvoiceTitleInput(
                false, false, "王五", null, null, null, null, null, "13800001111", null);
        var titleB = new com.yuanyuan.invoice.api.InvoiceTitleInput(
                false, false, "赵六", null, null, null, null, null, "13800001111", null);
        var all = new com.yuanyuan.common.PageQuery(1, 20);
        java.util.function.Supplier<com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceView> mine =
                () -> sellerInvoices.list(seller, false, order, all).items().getFirst();
        java.util.function.Consumer<String> refunded = refundNo ->
                tx.executeWithoutResult(s -> publisher.publishEvent(new com.yuanyuan.events.trade.OrderRefundRecorded(
                        com.yuanyuan.common.DomainEvent.newEventId(),
                        order,
                        Instant.now(),
                        "PCNSINV1",
                        seller,
                        "AS" + refundNo,
                        refundNo,
                        "self.vsshop.2c")));

        assertThat(invoiceBuyer.apply(user, order, titleA).status())
                .isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUING);
        var first = mine.get().task();
        assertThat(first.amount().amount()).isEqualByComparingTo("40.00");
        assertThat(first.lines())
                .extracting(com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceLine::name)
                .containsExactly("茶壶");
        assertThat(sellerInvoices.list(consignment, false, null, all).items()).isEmpty();
        // 平台的开票任务不碰商家的申请
        invoiceProcessor.processDue();
        assertThat(mine.get().task().recordNo()).isEqualTo(first.recordNo());

        // 商家开票前买家改了抬头、又退了一件：旧的待开作废，按最新内容重来
        invoiceBuyer.apply(user, order, titleB);
        assertThat(mine.get().title().name()).isEqualTo("赵六");
        jdbc.sql("UPDATE order_item SET refunded_amount = 20.00, refunded_quantity = 1 WHERE item_id = 990311")
                .update();
        refunded.accept("RFSINV1");
        eventually(() -> assertThat(mine.get().task().amount().amount()).isEqualByComparingTo("20.00"));
        String record = mine.get().task().recordNo();
        String pdf =
                com.yuanyuan.invoice.api.SellerInvoiceApi.filePrefix(seller) + "0123456789abcdef0123456789abcdef.pdf";
        java.util.function.Function<org.assertj.core.api.ThrowableAssert.ThrowingCallable, String> code = call ->
                org.assertj.core.api.Assertions.catchThrowableOfType(com.yuanyuan.common.BizException.class, call)
                        .code();
        assertThat(code.apply(() -> sellerInvoices.issue(seller, record, "26440000000055550001", pdf, 1L)))
                .as("nothing uploaded")
                .isEqualTo("INVOICE_FILE_INVALID");
        upload(http, pdf, "application/pdf");
        assertThat(code.apply(() -> sellerInvoices.issue(seller, first.recordNo(), "26440000000055550001", pdf, 1L)))
                .isEqualTo("INVOICE_SELLER_TASK_CHANGED");
        assertThat(code.apply(() -> sellerInvoices.confirmRed(consignment, record, "26440000000055550001", 1L)))
                .isEqualTo("INVOICE_NOT_FOUND");

        var done = sellerInvoices.issue(seller, record, "26440000000055550001", pdf, 1L);
        assertThat(done.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUED);
        assertThat(done.task()).isNull();
        assertThat(sellerInvoices.list(seller, true, null, all).total()).isZero();
        var bought = invoiceBuyer.get(user, order);
        assertThat(bought.records()).singleElement().satisfies(r -> {
            assertThat(r.invoiceNo()).isEqualTo("26440000000055550001");
            assertThat(http.send(
                                    HttpRequest.newBuilder(URI.create(r.pdfUrl()))
                                            .build(),
                                    HttpResponse.BodyHandlers.ofString())
                            .body())
                    .startsWith("%PDF");
        });

        // 开票后剩下的也退了：商家登记红字发票，之后不用再开
        jdbc.sql("UPDATE order_item SET refunded_amount = 40.00, refunded_quantity = 2 WHERE item_id = 990311")
                .update();
        refunded.accept("RFSINV2");
        eventually(() -> assertThat(mine.get().status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.RED_MANUAL));
        var red = mine.get().task();
        assertThat(red.red()).isTrue();
        assertThat(sellerInvoices
                        .confirmRed(seller, red.recordNo(), "26440000000055550002", 1L)
                        .status())
                .isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.CANCELED);
    }

    /** 商家开通微信收款（iteration-5 #1072）：图片与资料直接转给微信，被驳回后同一申请号再交，签约后才能收款；平台只留账号后四位。 */
    @Test
    void sellersOpenAWechatPayAccountThroughThePlatform() {
        long seller = 990_905L;
        var stub = WECHATPAY.ecommerce;
        assertThat(applyments.available()).isTrue();
        assertThat(applyments.refreshApplyment(seller)).isEmpty();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        String image = applyments.uploadImage(png);
        assertThat(image).startsWith("media-");
        assertThat(stub.uploads.getLast()).contains("image.png");
        var form = new com.yuanyuan.payment.api.SellerApplymentApi.SellerApplymentForm(
                true,
                "茶杯铺",
                image,
                "91330110MA00000000",
                "杭州茶杯有限公司",
                "杭州市余杭区",
                "2020-01-01",
                "长期",
                "张三",
                "33010019900101123X",
                image,
                image,
                "2020-01-01",
                "2040-01-01",
                true,
                "招商银行",
                "招商银行杭州支行",
                "杭州茶杯有限公司",
                "6225880123456789",
                "13800001234",
                "茶杯铺",
                "https://www.vsshop.test");
        var sent = applyments.submitApplyment(seller, 1L, form);
        assertThat(sent.status()).isEqualTo("REVIEWING");
        assertThat(sent.accountTail()).isEqualTo("6789");
        String no = sent.applymentNo();
        // 证件号、银行账号加密后才发出；库里也没有
        assertThat(stub.applyments.get(no).toString())
                .contains("91330110MA00000000", image)
                .doesNotContain("33010019900101123X", "6225880123456789", "13800001234");
        assertThat(jdbc.sql("SELECT * FROM pay_seller_applyment WHERE seller_id = :s")
                        .param("s", seller)
                        .query()
                        .singleRow()
                        .toString())
                .doesNotContain("33010019900101123X", "6225880123456789");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> applyments.submitApplyment(seller, 1L, form))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("PAY_SELLER_APPLYMENT_IN_PROGRESS"));

        stub.applymentStates.put(
                no,
                Map.of(
                        "applyment_state",
                        "REJECTED",
                        "audit_detail",
                        List.of(Map.of("param_name", "id_card_copy", "reject_reason", "照片模糊"))));
        assertThat(applyments.refreshApplyment(seller).orElseThrow().notes()).containsExactly("id_card_copy：照片模糊");
        assertThat(sellerPayouts.account(seller).orElseThrow().status()).isEqualTo("ONBOARDING");
        stub.applymentStates.remove(no);
        assertThat(applyments.submitApplyment(seller, 1L, form).applymentNo()).isEqualTo(no);

        stub.applymentStates.put(
                no,
                Map.of("applyment_state", "NEED_SIGN", "sign_url", "https://sign.test/1", "sub_mchid", "1900990905"));
        assertThat(applyments.refreshApplyment(seller).orElseThrow().actionUrl())
                .isEqualTo("https://sign.test/1");
        assertThat(sellerPayouts.account(seller).orElseThrow().active()).isFalse();
        stub.applymentStates.put(no, Map.of("applyment_state", "FINISH", "sub_mchid", "1900990905"));
        var account = sellerPayouts.refreshAccount(seller).orElseThrow();
        assertThat(account.active()).isTrue();
        assertThat(account.channelAccountId()).isEqualTo("1900990905");
        stub.applymentStates.put(no, Map.of("applyment_state", "FROZEN"));
        assertThat(sellerPayouts.refreshAccount(seller).orElseThrow().status()).isEqualTo("DISABLED");
    }

    /** 小程序里合单付的款（iteration-5 #1072）：发货后一次上传，每个商家的子单各带自己的包裹。 */
    @Test
    void combinedMiniProgramPaymentsReportShipmentsPerSeller() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        java.util.function.Function<String, com.yuanyuan.common.Money> yuan = v -> com.yuanyuan.common.Money.of(v, cny);
        jdbc.sql("INSERT INTO pay_seller_account (seller_id, provider, channel_account_id, status, requirements,"
                        + " checked_at, created_at, updated_at) VALUES (990911, 'wechatpay-ecommerce', '1900990911', 'ACTIVE', '',"
                        + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)), (990912, 'wechatpay-ecommerce', '1900990912',"
                        + " 'ACTIVE', '', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        jdbc.sql(
                        "INSERT IGNORE INTO user_wechat_openid (id, user_id, app, app_id, openid, created_at, updated_at)"
                                + " VALUES (990911, 990911, 'miniprogram', 'wxTESTMP', 'oMK11', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        var pay = payment.startPayment(
                new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                        "PCNMKS:req",
                        payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                                "PCNMKS",
                                com.yuanyuan.common.paytoken.PayerType.BUYER,
                                990_911L,
                                yuan.apply("30.00"),
                                "NORMAL",
                                Instant.now().plusSeconds(3 * 3600),
                                Instant.now(),
                                null)),
                        com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY,
                        null,
                        false,
                        "1.2.3.4",
                        "sess",
                        "vsshop.2c",
                        "oMK11",
                        "miniprogram",
                        null),
                List.of(
                        new com.yuanyuan.payment.api.PaymentApi.SellerShare(
                                "SCNMKS1", 990_911L, yuan.apply("10.00"), yuan.apply("0.00")),
                        new com.yuanyuan.payment.api.PaymentApi.SellerShare(
                                "SCNMKS2", 990_912L, yuan.apply("20.00"), yuan.apply("0.00"))));
        WECHATPAY.ecommerce.pay(pay.txnNo());
        eventually(() -> assertThat(payment.syncByParentOrder("PCNMKS").status())
                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));

        assertThat(shippingUploads.requestShippingUpload(
                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingUploadRequest(
                                "PCNMKS",
                                "EXPRESS",
                                List.of(
                                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingPackage(
                                                "YT001", "YTO", "茶杯*1", null, "SCNMKS1"),
                                        new com.yuanyuan.payment.api.PaymentShippingApi.ShippingPackage(
                                                "ZT002", "ZTO", "茶壶*1", null, "SCNMKS2")))))
                .isEqualTo(com.yuanyuan.payment.api.PaymentShippingApi.RequestOutcome.REQUESTED);
        assertThat(jdbc.sql("SELECT status FROM pay_shipping_upload WHERE txn_no = :t")
                        .param("t", pay.txnNo())
                        .query(String.class)
                        .single())
                .isEqualTo("UPLOADED");
        WechatPayStub.Call up = WECHATPAY.uploads().getLast();
        assertThat(up.path()).startsWith("/wxa/sec/order/upload_combined_shipping_info");
        Map<String, String> subNos = WECHATPAY.ecommerce.subNosByMerchant(pay.txnNo());
        assertThat(up.body())
                .contains(subNos.get("1900990911"), subNos.get("1900990912"), "YT001", "ZT002", "\"openid\":\"oMK11\"");
    }

    /**
     * 收银台接入支付宝（C3-2，cn-#32）：经真实接入包与网关桩——网页下发电脑网站支付的跳转地址（本地签名、不访问支付宝）；小程序不支持；
     * 再点支付取消旧尝试（买家没打开过的不用关单）另签新地址；回调丢失时结果页主动查单推进为已支付；异步通知是表单，经 web-hook 验签后回 text/plain
     * {@code success}，重放也回 success 且只记一次，签名不对拒收。
     */
    @Test
    void alipayRedirectsToThePagePayAndRecoversAMissedNotice() throws Exception {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        java.util.function.BiFunction<String, String, com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand> start =
                (parent, client) -> new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                        parent + ":req",
                        payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                                parent,
                                com.yuanyuan.common.paytoken.PayerType.BUYER,
                                990_102L,
                                com.yuanyuan.common.Money.of("12.30", cny),
                                "NORMAL",
                                Instant.now().plusSeconds(3 * 3600),
                                Instant.now(),
                                null)),
                        com.yuanyuan.payment.api.PaymentMethodType.ALIPAY,
                        null,
                        false,
                        "1.2.3.4",
                        "sess",
                        "vsshop.2c",
                        null,
                        client,
                        null);

        var first = payment.startPayment(start.apply("PCNAL1", "web"));
        assertThat(first.provider()).isEqualTo("alipay");
        assertThat(first.frontAction().type()).isEqualTo("REDIRECT_URL");
        assertThat(first.frontAction().value())
                .startsWith(ALIPAY.gateway() + "?")
                .contains("method=alipay.trade.page.pay")
                .contains("app_id=" + ALIPAY_APP_ID)
                .contains(java.net.URLEncoder.encode(
                        "\"out_trade_no\":\"" + first.txnNo() + "\"", StandardCharsets.UTF_8))
                .contains(java.net.URLEncoder.encode("/webhooks/payment/alipay/alipay-main", StandardCharsets.UTF_8));
        assertThat(ALIPAY.calls).as("page pay is signed locally").isEmpty();
        // 跳转地址不留密文（不复用）
        assertThat(jdbc.sql(
                                "SELECT front_action_type, client_secret_enc IS NULL FROM pay_transaction WHERE txn_no = :t")
                        .param("t", first.txnNo())
                        .query((rs, i) -> rs.getString(1) + ":" + rs.getInt(2))
                        .single())
                .isEqualTo("REDIRECT_URL:1");

        // 手机浏览器（发起端 h5，cn-#44）：手机网站支付，另带 quit_url
        var wap = payment.startPayment(start.apply("PCNAL2", "h5"));
        assertThat(wap.frontAction().type()).isEqualTo("REDIRECT_URL");
        assertThat(wap.frontAction().value())
                .contains("method=alipay.trade.wap.pay")
                .contains(java.net.URLEncoder.encode("QUICK_WAP_WAY", StandardCharsets.UTF_8))
                .contains(java.net.URLEncoder.encode("\"quit_url\"", StandardCharsets.UTF_8));

        // 小程序里不能用支付宝
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(
                                com.yuanyuan.common.BizException.class,
                                () -> payment.startPayment(start.apply("PCNAL1", "miniprogram")))
                        .code())
                .isEqualTo("PAY_CAPABILITY_UNSUPPORTED");

        // 再点支付：旧尝试取消（买家没打开过，不用关单），另签新地址
        var second = payment.startPayment(start.apply("PCNAL1", "web"));
        assertThat(second.txnNo()).isNotEqualTo(first.txnNo());
        assertThat(ALIPAY.count("alipay.trade.close")).isZero();
        assertThat(jdbc.sql("SELECT status FROM pay_transaction WHERE txn_no = :t")
                        .param("t", first.txnNo())
                        .query(String.class)
                        .single())
                .isEqualTo("CANCELED");

        // 买家打开收银台、未付款：主动查单不推进；付款后通知丢失，结果页主动查单推进为已支付
        ALIPAY.open(second.txnNo());
        assertThat(payment.syncByParentOrder("PCNAL1").status())
                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.WAIT_PAY);
        ALIPAY.pay(second.txnNo());
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(payment.syncByParentOrder("PCNAL1").status())
                                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));

        // 异步通知（另一笔）：表单经 web-hook，回 text/plain success；重放也回 success 且只记一次
        HttpClient http = HttpClient.newHttpClient();
        Map<String, String> notice = new java.util.LinkedHashMap<>();
        notice.put("notify_time", "2026-12-03 10:05:00");
        notice.put("notify_type", "trade_status_sync");
        notice.put("notify_id", "ac05099524730693a8b330c5ecf72da9786");
        notice.put("charset", "utf-8");
        notice.put("version", "1.0");
        notice.put("app_id", ALIPAY_APP_ID);
        notice.put("seller_id", "2088000000000099");
        notice.put("trade_no", "2026120322009");
        notice.put("out_trade_no", "TXN900000000002");
        notice.put("trade_status", "TRADE_SUCCESS");
        notice.put("total_amount", "0.01");
        notice.put("subject", "vsshop 订单 支付宝");
        notice.put("gmt_payment", "2026-12-03 10:04:59");
        HttpResponse<String> ok = alipayPost(http, alipayNotice(notice, ALIPAY_PLATFORM.getPrivate()));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(ok.body()).isEqualTo("success");
        assertThat(ok.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
        assertThat(alipayInbox("TXN900000000002:TRADE_SUCCESS")).isEqualTo(1);
        HttpResponse<String> replay = alipayPost(http, alipayNotice(notice, ALIPAY_PLATFORM.getPrivate()));
        assertThat(replay.body()).isEqualTo("success");
        assertThat(alipayInbox("TXN900000000002:TRADE_SUCCESS")).isEqualTo(1);

        notice.put("out_trade_no", "TXN900000000003");
        HttpResponse<String> forged = alipayPost(http, alipayNotice(notice, ALIPAY_APP.getPrivate()));
        assertThat(forged.statusCode()).isBetween(400, 499);
        assertThat(forged.body()).isNotEqualTo("success");
        assertThat(alipayInbox("TXN900000000003:TRADE_SUCCESS")).isZero();
    }

    private int alipayInbox(String eventId) {
        return jdbc.sql("SELECT COUNT(*) FROM payment_webhook_inbox WHERE provider = 'alipay' AND channel_event_id = :e"
                        + " AND standard_type = 'PAYMENT_SUCCEEDED'")
                .param("e", eventId)
                .query(Integer.class)
                .single();
    }

    /** 按支付宝异步通知的规则签名并编码成表单（除 sign、sign_type 外按名升序拼串）。 */
    private static String alipayNotice(Map<String, String> fields, java.security.PrivateKey key) throws Exception {
        String content = new java.util.TreeMap<>(fields)
                .entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
        java.security.Signature s = java.security.Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(content.getBytes(StandardCharsets.UTF_8));
        Map<String, String> p = new java.util.LinkedHashMap<>(fields);
        p.put("sign_type", "RSA2");
        p.put("sign", java.util.Base64.getEncoder().encodeToString(s.sign()));
        return p.entrySet().stream()
                .map(e -> java.net.URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + java.net.URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    /**
     * 诺诺电子发票（C3-4b，cn-#38）：中国站加载 invoice-nuonuo 接入包，经 channel-tax 的 InvoiceChannelApi 开蓝票——请求按 appSecret 签名、
     * token 只换一次、行税额照传；同一请求号再提交得到同一流水号（诺诺报 E9106 后按订单号查回），不重复开具；按请求号查到已开具的发票；
     * 查无为 NOT_FOUND；诺诺包不声明红冲，红冲为 UNSUPPORTED（转人工）。
     */
    @Test
    void nuonuoIssuesAnInvoiceOnceAndQueriesIt() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        var cmd = new com.yuanyuan.channel.tax.api.InvoiceChannelApi.IssueInvoiceCommand(
                "INVCN0001",
                false,
                new com.yuanyuan.channel.tax.api.InvoiceChannelApi.Title(
                        false, "个人", null, null, null, null, null, "13800001111", null),
                List.of(new com.yuanyuan.channel.tax.api.InvoiceChannelApi.Line(
                        "保温杯",
                        "1070101010100000000",
                        null,
                        "个",
                        java.math.BigDecimal.ONE,
                        com.yuanyuan.common.Money.of("113.00", cny),
                        new java.math.BigDecimal("0.13"),
                        com.yuanyuan.common.Money.of("13.00", cny))),
                "订单 PCN1",
                Instant.parse("2026-12-03T02:00:00Z"));
        int tokensBefore = NUONUO_TOKENS.get();

        var first = invoices.issue(cmd);
        assertThat(first.result()).isEqualTo(com.yuanyuan.channel.tax.api.InvoiceChannelApi.Submission.Result.ACCEPTED);
        assertThat(first.providerSerialNo()).startsWith("NN");
        assertThat(NUONUO_ISSUES.getLast())
                .contains("\"tax\":\"13.00\"")
                .contains("\"taxExcludedAmount\":\"100.00\"")
                .contains("\"salerTaxNum\":\"339902999999789113\"")
                .contains("\"invoiceLine\":\"pc\"");

        var again = invoices.issue(cmd);
        assertThat(again.result()).isEqualTo(com.yuanyuan.channel.tax.api.InvoiceChannelApi.Submission.Result.ACCEPTED);
        assertThat(again.providerSerialNo())
                .as("same request number, same invoice")
                .isEqualTo(first.providerSerialNo());
        // 桩的已开具表与 C3-4c 用例共用（那边用 IVB… 请求号）：只看本用例的 INVCN 请求号（期望值不变：同一请求号只开一张）
        assertThat(NUONUO_SERIALS.keySet().stream().filter(k -> k.startsWith("INVCN")))
                .containsExactly("INVCN0001");

        var found = invoices.query("INVCN0001");
        assertThat(found.found()).isEqualTo(com.yuanyuan.channel.tax.api.InvoiceChannelApi.Lookup.Found.FOUND);
        assertThat(found.invoice().status()).isEqualTo("ISSUED");
        assertThat(found.invoice().invoiceNo()).isEqualTo("26440000000012345678");
        assertThat(found.invoice().total()).isEqualTo(com.yuanyuan.common.Money.of("113.00", cny));
        assertThat(invoices.query("INVCN0404").found())
                .isEqualTo(com.yuanyuan.channel.tax.api.InvoiceChannelApi.Lookup.Found.NOT_FOUND);

        assertThat(invoices.redSupported()).isFalse();
        assertThat(invoices.red(new com.yuanyuan.channel.tax.api.InvoiceChannelApi.RedInvoiceCommand(
                                "INVCN0001R", "INVCN0001", "26440000000012345678", "RETURN", Instant.now()))
                        .result())
                .isEqualTo(com.yuanyuan.channel.tax.api.InvoiceChannelApi.Submission.Result.UNSUPPORTED);

        assertThat(NUONUO_BAD_SIGNS.get())
                .as("every request is signed with the app secret")
                .isZero();
        assertThat(NUONUO_TOKENS.get() - tokensBefore).as("token fetched once").isEqualTo(1);
    }

    /**
     * 电子发票（C3-4c，cn-#39）：买家对未完成的子单申请开票时只登记；子单完成后开蓝票（行税额按净额重算，运费行用运行参数里的运费税码），
     * 经真实诺诺接入包与桩提交、查询到已开具；部分退款后应先红冲——诺诺包不支持红冲，转待人工，运营回填红票号码后按剩余金额重开；
     * 开具后改一次抬头同样红冲重开，第二次改被拒绝。
     */
    private void setExtraHosts(String value) {
        setConfig("site.extra-hosts", value);
    }

    private void setConfig(String key, String value) {
        int version = configAdmin.listConfigs().stream()
                .filter(c -> c.key().equals(key))
                .findFirst()
                .orElseThrow()
                .version();
        configAdmin.updateConfig(
                new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(key, value, version, 1L));
    }

    @Test
    void invoiceIsIssuedAfterCompletionAndReissuedAfterRefundAndTitleChange() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        long user = 990_301L;
        String parent = "PCNINV1";
        String order = "OCNINV1";
        String paidAt = "2026-12-01 02:00:00.000";
        // 运费税码：格式错误在保存时拒绝
        int version = configAdmin.listConfigs().stream()
                .filter(c -> c.key().equals("invoice.freight-tax-code"))
                .findFirst()
                .orElseThrow()
                .version();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> configAdmin.updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                                "invoice.freight-tax-code", "30404", version, 1L)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("CONFIG_VALUE_INVALID"));
        configAdmin.updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                "invoice.freight-tax-code", "3040408020000000000", version, 1L));

        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (990301, ?, ?, 'CART', 113.00, 123.00, 'PAID', 'PAYINV1', ?, ?, 'stINV1', ?, ?)")
                .params(parent, user, paidAt, paidAt, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, biz_code, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, receiver_snapshot,"
                                + " freight_tax_rate, included_freight_tax, created_at, updated_at) VALUES (990301, ?, ?, ?, 1, 1,"
                                + " 'self.vsshop.2c', 'PHYSICAL', 'g', 1, 'PLATFORM', 'SHIPPED', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1,"
                                + " 'SHIPPED', ?, 113.00, 10.00, 123.00, 'PAYINV1', ?, '{}', 0.0900, 0.83, ?, ?)")
                .params(order, parent, user, paidAt, paidAt, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title, tax_code,"
                                + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                                + " item_amount, discount_amount, tax_amount, included_tax_amount, tax_rate, pay_amount, after_sale_policy,"
                                + " created_at, updated_at) VALUES (990301, ?, 1, 1, 1, 'GOODS', '保温杯', '1090511010000000000', '{}', '{}',"
                                + " 56.50, 56.50, 'LIST', 1, 2, 113.00, 0.00, 0.00, 13.00, 0.1300, 113.00, '{}', ?, ?)")
                .params(order, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO order_amount_detail (id, parent_order_no, order_no, item_id, type, amount, bearer, source_id,"
                                + " created_at) VALUES (990301, ?, ?, NULL, 'FREIGHT', 10.00, NULL, '', UTC_TIMESTAMP(3))")
                .params(parent, order)
                .update();
        var personal = new com.yuanyuan.invoice.api.InvoiceTitleInput(
                false, false, "张三", null, null, null, null, null, "13800001111", null);
        java.util.function.Supplier<com.yuanyuan.invoice.api.InvoiceView> admin = () -> invoiceAdmin.get(order);
        Runnable dueNow =
                () -> jdbc.sql("UPDATE invoice_record SET next_retry_at = UTC_TIMESTAMP(3) - INTERVAL 1 SECOND"
                                + " WHERE order_no = :o AND status IN ('SUBMITTING', 'PROCESSING')")
                        .param("o", order)
                        .update();
        java.util.function.Function<String, com.yuanyuan.invoice.api.InvoiceView.RecordView> record =
                no -> admin.get().records().stream()
                        .filter(r -> r.recordNo().equals(no))
                        .findFirst()
                        .orElseThrow();

        // 未完成：只登记，不开具；不是本人的子单 404
        var v = invoiceBuyer.apply(user, order, personal);
        assertThat(v.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.PENDING);
        assertThat(v.records()).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoiceBuyer.apply(user + 1, order, personal))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("INVOICE_ORDER_NOT_FOUND"));

        // 子单完成 → 开蓝票（监听器只建记录，任务提交）
        jdbc.sql("UPDATE trade_order SET status = 'COMPLETED', stage = 'COMPLETED', completed_at = UTC_TIMESTAMP(3)"
                        + " WHERE order_no = :o")
                .param("o", order)
                .update();
        tx.executeWithoutResult(s -> publisher.publishEvent(new com.yuanyuan.events.trade.OrderCompleted(
                com.yuanyuan.common.DomainEvent.newEventId(),
                order,
                Instant.now(),
                parent,
                user,
                1L,
                "AUTO",
                Instant.now(),
                com.yuanyuan.common.model.DeliveryBy.PLATFORM,
                Instant.now(),
                List.of(),
                "self.vsshop.2c")));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(admin.get().status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUING));
        String blue1 = admin.get().records().getFirst().recordNo();
        assertThat(blue1).startsWith("IVB").matches("[A-Za-z0-9_-]{1,40}");
        assertThat(invoiceProcessor.processDue()).isEqualTo(1);
        assertThat(NUONUO_ISSUES.getLast())
                .contains("\"orderNo\":\"" + blue1 + "\"")
                .contains("\"buyerName\":\"张三\"")
                .contains("\"goodsCode\":\"1090511010000000000\"")
                .contains("\"goodsCode\":\"3040408020000000000\"")
                .contains("\"tax\":\"13.00\"")
                .contains("\"tax\":\"0.83\"");
        assertThat(record.apply(blue1).status()).isEqualTo("PROCESSING");
        dueNow.run();
        assertThat(invoiceProcessor.processDue()).isEqualTo(1);
        var issued = invoiceBuyer.get(user, order);
        assertThat(issued.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUED);
        assertThat(issued.titleName()).isEqualTo("张三");
        assertThat(issued.records()).singleElement().satisfies(r -> {
            assertThat(r.invoiceNo()).isEqualTo("26440000000012345678");
            assertThat(r.pdfUrl()).isEqualTo("https://inv.example.cn/a.pdf");
            assertThat(r.amount()).isEqualTo(com.yuanyuan.common.Money.of("123.00", cny));
        });
        assertThat(admin.get().titleName()).as("admin view is masked").isEqualTo("张***");

        // 部分退款（退 1 件）→ 先红冲；诺诺不支持红冲 → 待人工，开具中不能改抬头
        jdbc.sql("UPDATE order_item SET refunded_amount = 56.50, refunded_quantity = 1 WHERE item_id = 990301")
                .update();
        // 交易已把这笔售后退款记入子单（上一行模拟）后发 OrderRefundRecorded，发票据此对账（cn-#53）
        tx.executeWithoutResult(s -> publisher.publishEvent(new com.yuanyuan.events.trade.OrderRefundRecorded(
                com.yuanyuan.common.DomainEvent.newEventId(),
                order,
                Instant.now(),
                parent,
                1L,
                "ASINV1",
                "RFINV1",
                "self.vsshop.2c")));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(admin.get().status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.RED_MANUAL));
        var red1 = admin.get().records().getFirst();
        assertThat(red1.type()).isEqualTo("RED");
        assertThat(red1.status()).isEqualTo("RED_MANUAL");
        assertThat(red1.redReason()).isEqualTo("RETURN");
        assertThat(red1.originalRecordNo()).isEqualTo(blue1);
        assertThat(invoiceAdmin.list(com.yuanyuan.invoice.api.InvoiceStatus.RED_MANUAL, null, 50))
                .extracting(com.yuanyuan.invoice.api.InvoiceView::orderNo)
                .contains(order);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoiceBuyer.apply(
                        user,
                        order,
                        new com.yuanyuan.invoice.api.InvoiceTitleInput(
                                false, false, "李四", null, null, null, null, null, null, null)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("INVOICE_BUSY"));

        // 运营在诺诺后台红冲后回填 → 原蓝票已冲，按剩余 66.50（56.50 + 运费 10）重开
        invoiceAdmin.confirmManualRed(red1.recordNo(), "26440000000099990001", 7L);
        assertThat(record.apply(blue1).status()).isEqualTo("REVERSED");
        assertThat(record.apply(red1.recordNo()).invoiceNo()).isEqualTo("26440000000099990001");
        var blue2 = admin.get().records().getFirst();
        assertThat(blue2.type()).isEqualTo("BLUE");
        assertThat(blue2.amount()).isEqualTo(com.yuanyuan.common.Money.of("66.50", cny));
        assertThat(invoiceProcessor.processDue()).isEqualTo(1);
        assertThat(NUONUO_ISSUES.getLast())
                .contains("\"orderNo\":\"" + blue2.recordNo() + "\"")
                .contains("\"tax\":\"6.50\"");
        dueNow.run();
        invoiceProcessor.processDue();
        assertThat(admin.get().status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUED);

        // 开具后改一次抬头（换单位）→ 红冲（WRONG_ISSUE）重开；第二次改被拒绝
        var company = new com.yuanyuan.invoice.api.InvoiceTitleInput(
                true, false, "某某科技有限公司", "91310000MA1K2L3X4Y", null, null, null, null, null, "fin@example.cn");
        assertThat(invoiceBuyer.apply(user, order, company).status())
                .isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.RED_MANUAL);
        var red2 = admin.get().records().getFirst();
        assertThat(red2.redReason()).isEqualTo("WRONG_ISSUE");
        invoiceAdmin.confirmManualRed(red2.recordNo(), "26440000000099990002", 7L);
        invoiceProcessor.processDue();
        assertThat(NUONUO_ISSUES.getLast())
                .contains("\"buyerName\":\"某某科技有限公司\"")
                .contains("\"buyerTaxNum\":\"91310000MA1K2L3X4Y\"");
        dueNow.run();
        invoiceProcessor.processDue();
        var done = invoiceBuyer.get(user, order);
        assertThat(done.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUED);
        assertThat(done.titleChanges()).isEqualTo(1);
        assertThat(done.records())
                .extracting(com.yuanyuan.invoice.api.InvoiceView.RecordView::status)
                .containsExactly("ISSUED", "ISSUED", "REVERSED", "ISSUED", "REVERSED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoiceBuyer.apply(user, order, personal))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("INVOICE_TITLE_CHANGE_LIMIT"));
        assertThat(NUONUO_BAD_SIGNS.get()).isZero();

        // 结果不明的失败（提交重试用完）：不能换抬头换号重开，后台重试用原请求号重提
        String order2 = "OCNINV2";
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, biz_code, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, completed_at,"
                                + " receiver_snapshot, created_at, updated_at) VALUES (990302, ?, ?, ?, 1, 1, 'self.vsshop.2c', 'PHYSICAL',"
                                + " 'g2', 1, 'PLATFORM', 'COMPLETED', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'COMPLETED', ?, 20.00, 0.00,"
                                + " 20.00, 'PAYINV1', ?, ?, '{}', ?, ?)")
                .params(order2, parent, user, paidAt, paidAt, paidAt, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title, tax_code,"
                                + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                                + " item_amount, discount_amount, tax_amount, included_tax_amount, tax_rate, pay_amount, after_sale_policy,"
                                + " created_at, updated_at) VALUES (990302, ?, 1, 1, 1, 'GOODS', '杯盖', '1090511010000000000', '{}', '{}',"
                                + " 20.00, 20.00, 'LIST', 1, 1, 20.00, 0.00, 0.00, 2.30, 0.1300, 20.00, '{}', ?, ?)")
                .params(order2, paidAt, paidAt)
                .update();
        var pending2 = invoiceBuyer.apply(user, order2, personal);
        assertThat(pending2.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUING);
        String blue21 = invoiceAdmin.get(order2).records().getFirst().recordNo();
        jdbc.sql("UPDATE invoice_record SET status = 'FAILED', reason_code = 'RETRY_EXHAUSTED', next_retry_at = NULL"
                        + " WHERE record_no = :r")
                .param("r", blue21)
                .update();
        jdbc.sql("UPDATE invoice_request SET status = 'FAILED', fail_reason = 'RETRY_EXHAUSTED' WHERE order_no = :o")
                .param("o", order2)
                .update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoiceBuyer.apply(user, order2, company))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("INVOICE_BUSY"));
        var retried = invoiceAdmin.retry(order2, 7L);
        assertThat(retried.status()).isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.ISSUING);
        assertThat(retried.records()).singleElement().satisfies(r -> {
            assertThat(r.recordNo()).isEqualTo(blue21);
            assertThat(r.status()).isEqualTo("SUBMITTING");
        });

        // 未完成就关闭（全额退款）：申请记无需开票
        String order3 = "OCNINV3";
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, biz_code, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, receiver_snapshot,"
                                + " created_at, updated_at) VALUES (990303, ?, ?, ?, 1, 1, 'self.vsshop.2c', 'PHYSICAL', 'g3', 1,"
                                + " 'PLATFORM', 'WAIT_SHIP', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', ?, 20.00, 0.00, 20.00,"
                                + " 'PAYINV1', ?, '{}', ?, ?)")
                .params(order3, parent, user, paidAt, paidAt, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title, tax_code,"
                                + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                                + " item_amount, discount_amount, tax_amount, included_tax_amount, tax_rate, pay_amount, after_sale_policy,"
                                + " created_at, updated_at) VALUES (990303, ?, 1, 1, 1, 'GOODS', '杯垫', '1090511010000000000', '{}', '{}',"
                                + " 20.00, 20.00, 'LIST', 1, 1, 20.00, 0.00, 0.00, 2.30, 0.1300, 20.00, '{}', ?, ?)")
                .params(order3, paidAt, paidAt)
                .update();
        assertThat(invoiceBuyer.apply(user, order3, personal).status())
                .isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.PENDING);
        jdbc.sql("UPDATE order_item SET refunded_amount = 20.00, refunded_quantity = 1 WHERE item_id = 990303")
                .update();
        jdbc.sql(
                        "UPDATE trade_order SET status = 'CLOSED', stage = 'CLOSED', closed_at = UTC_TIMESTAMP(3) WHERE order_no = :o")
                .param("o", order3)
                .update();
        tx.executeWithoutResult(s -> publisher.publishEvent(new com.yuanyuan.events.trade.OrderClosed(
                com.yuanyuan.common.DomainEvent.newEventId(),
                order3,
                Instant.now(),
                parent,
                user,
                1L,
                "REFUNDED",
                true,
                List.of(),
                "self.vsshop.2c")));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(invoiceAdmin.get(order3).status())
                        .isEqualTo(com.yuanyuan.invoice.api.InvoiceStatus.CANCELED));
        assertThat(invoiceAdmin.get(order3).records()).isEmpty();
    }

    /**
     * 快递鸟（C3-3a，cn-#33）：中国站加载 logistics-kdniao 接入包，连接 kdniao-sf——电子面单带省市区与手机号、订单编号由幂等键而来，同一幂等键不再下单；
     * 推送一次两单：按 ApiKey 验签、每单一行收件箱（有轨迹的发布、无轨迹的只记录），回快递鸟要的 JSON；重放只记一次、仍回 JSON；错签拒收。
     */
    @Test
    void kdniaoBuysAnSfWaybillAndAcceptsBatchedPushes() throws Exception {
        var from = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "仓库发货组",
                "远远",
                "观澜大道 1 号",
                null,
                "深圳市",
                "广东省",
                "518000",
                "CN",
                "13800000000",
                null,
                false,
                "龙华区",
                "440309");
        var to = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "张三", null, "文三路 90 号", null, "杭州市", "浙江省", "310000", "CN", "13900000000", null, true, "西湖区", "330106");
        var draft = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft(
                from,
                to,
                new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.Parcel(
                        new java.math.BigDecimal("16"), null, null, null, null),
                com.yuanyuan.channel.logistics.api.ShipmentDirection.OUTBOUND,
                List.of(),
                new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentOptions(
                        false, null, null, false, null));
        var cmd = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand(
                "DCN20261203001#1", draft, null, "PDF", "DCN20261203001");
        var bought = logistics.createShipment("kdniao", cmd);
        assertThat(bought.trackingNo()).isEqualTo("SF7000000000001");
        assertThat(bought.providerShipmentId()).isEqualTo("SF:DCN20261203001-1:SF7000000000001");
        assertThat(bought.labelFormat()).isEqualTo("PDF");
        assertThat(bought.postage().currency().getCurrencyCode()).isEqualTo("CNY");
        // 只数本测试的订单编号（同类其他测试也经桩下单，C3-3b 起）
        java.util.function.Predicate<Map<String, String>> mine = f -> "1007".equals(f.get("RequestType"))
                && f.getOrDefault("RequestData", "").contains("\"OrderCode\":\"DCN20261203001-1\"");
        var sent = KDNIAO_CALLS.stream().filter(mine).toList();
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().get("RequestData"))
                .contains("\"OrderCode\":\"DCN20261203001-1\"")
                .contains("\"ProvinceName\":\"浙江省\"")
                .contains("\"ExpAreaName\":\"西湖区\"")
                .contains("\"Mobile\":\"13900000000\"")
                .contains("\"MonthCode\":\"7550000000\"");
        assertThat(logistics.createShipment("kdniao", cmd).trackingNo()).isEqualTo("SF7000000000001");
        assertThat(KDNIAO_CALLS.stream().filter(mine)).hasSize(1);

        HttpClient http = HttpClient.newHttpClient();
        String push = "{\"PushTime\":\"2026-12-03 10:00:00\",\"EBusinessID\":\"1237100\",\"Count\":\"2\",\"Data\":["
                + "{\"EBusinessID\":\"1237100\",\"OrderCode\":\"DCN20261203001-1\",\"ShipperCode\":\"SF\","
                + "\"LogisticCode\":\"SF7000000000001\",\"Success\":true,\"State\":\"2\",\"StateEx\":\"202\",\"Traces\":["
                + "{\"AcceptTime\":\"2026-12-03 09:30:00\",\"AcceptStation\":\"派送中\",\"Action\":\"202\"}]},"
                + "{\"EBusinessID\":\"1237100\",\"OrderCode\":\"\",\"ShipperCode\":\"ZTO\",\"LogisticCode\":\"7300000000001\","
                + "\"Success\":false,\"Reason\":\"暂无轨迹信息\",\"State\":\"0\",\"Traces\":[]}]}";
        HttpResponse<String> first = kdniaoPost(http, push, KDNIAO_KEY);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
        assertThat(first.body()).startsWith("{\"EBusinessID\":\"1237100\"").contains("\"Success\":true");
        assertThat(kdniaoInbox()).containsExactlyInAnyOrder("PUBLISHED", "IGNORED");
        HttpResponse<String> replay = kdniaoPost(http, push, KDNIAO_KEY);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains("\"Success\":true");
        assertThat(kdniaoInbox()).hasSize(2);

        HttpResponse<String> forged = kdniaoPost(http, push.replace("派送中", "已签收"), "wrong-key");
        assertThat(forged.statusCode()).isBetween(400, 499);
        assertThat(kdniaoInbox()).hasSize(2);
    }

    /** 同城即时配送（cn-#170）：中国站加载 instant-kdniao 接入包，询价、叫骑手、查单走通；推送按连接验签，重复只记一次，错签与不存在的连接拒收。 */
    @Test
    void kdniaoInstantDeliveryDispatchesARiderAndAcceptsPushes() throws Exception {
        var store = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "门店", null, "测试路 1 号", null, "杭州市", "浙江省", null, "CN", "13800000000", null, false, "余杭区", "330110");
        var buyer = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "张三", null, "测试路 90 号", null, "杭州市", "浙江省", null, "CN", "13900000000", null, true, "余杭区", "330110");
        var parcel = new InstantDeliveryApi.Parcel(
                new InstantDeliveryApi.Stop(
                        store, new java.math.BigDecimal("120.01"), new java.math.BigDecimal("30.28")),
                new InstantDeliveryApi.Stop(
                        buyer, new java.math.BigDecimal("120.02"), new java.math.BigDecimal("30.29")),
                List.of(new InstantDeliveryApi.Item(
                        "收纳盒", 1, com.yuanyuan.common.Money.of("19.90", java.util.Currency.getInstance("CNY")))),
                java.math.BigDecimal.ONE,
                null,
                null);
        assertThat(instantDelivery.ready()).isTrue();
        var quotes = instantDelivery.quote(parcel, List.of());
        assertThat(quotes.available()).isTrue();
        assertThat(quotes.quotes().getFirst().courier()).isEqualTo("SF_INTRA_CITY");

        var sent = instantDelivery.dispatch(
                new InstantDeliveryApi.DispatchCommand("ITINSTANT1", parcel, "SF_INTRA_CITY", null, "1234", null));
        assertThat(sent.result()).isEqualTo(InstantDeliveryApi.Dispatched.Result.ACCEPTED);
        assertThat(sent.provider()).isEqualTo("kdniao-instant");
        assertThat(sent.providerOrderNo()).isEqualTo("KDNIT1");
        assertThat(INSTANT_CALLS.getLast())
                .contains("\"orderCode\":\"ITINSTANT1\"", "/webhooks/instant/kdniao-instant/kdniao-instant-main");
        assertThat(instantDelivery.query("KDNIT1").delivery().status()).isEqualTo("PENDING");

        String data =
                "{\"kdnOrderCode\":\"KDNIT1\",\"orderCode\":\"ITINSTANT1\",\"orderStatus\":201,\"requestTime\":1798800000000}";
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> ok = instantPush("kdniao-instant-main", data, KDNIAO_KEY);
            assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
            assertThat(ok.body()).contains("\"resultCode\":100", "\"kdnOrderCode\":\"KDNIT1\"");
        }
        assertThat(instantPush("kdniao-instant-main", data, "wrong").statusCode())
                .isEqualTo(400);
        assertThat(instantPush("no-such-connection", data, KDNIAO_KEY).statusCode())
                .isEqualTo(400);
        assertThat(jdbc.sql("SELECT status FROM logistics_webhook_inbox WHERE provider = 'kdniao-instant'")
                        .query(String.class)
                        .list())
                .containsExactly("PUBLISHED");
    }

    private HttpResponse<String> instantPush(String connection, String data, String key) throws Exception {
        String hex = java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("MD5")
                        .digest((data + key).getBytes(StandardCharsets.UTF_8)));
        String sign = java.util.Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.UTF_8));
        String form = "requestData=" + java.net.URLEncoder.encode(data, StandardCharsets.UTF_8)
                + "&customerCode=1237100&interfaceType=103&dataSign="
                + java.net.URLEncoder.encode(sign, StandardCharsets.UTF_8);
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/webhooks/instant/kdniao-instant/" + connection))
                                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                                .POST(HttpRequest.BodyPublishers.ofString(form))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 按省运费、按省份选仓与快递公司字典（C3-3c，cn-#35）：site-init 已把按省份就近排进自营规则链；两个仓配了到省份的时效，新疆地址选成都仓、
     * 浙江地址选默认仓（预演与真实选仓同口径）；运费模板按省份加价、西藏不配送；买家自寄退货的快递公司只列中国站的，商家发货也只能选中国站的。
     */
    @Test
    void provinceFreightSourcingAndCarriers() throws Exception {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        long seller = 1L;
        long offer = 97401L;
        // site-init 对齐：NEAREST_PROVINCE 紧跟 WHOLE_ORDER，美国站的规则原样保留
        assertThat(jdbc.sql("SELECT rule_code FROM sourcing_rule_config WHERE seller_id = 1 ORDER BY sort_order")
                        .query(String.class)
                        .list())
                .startsWith("WHOLE_ORDER", "NEAREST_PROVINCE")
                .contains("NEAREST_ZONE", "CUTOFF", "COVERAGE_DAYS", "WAREHOUSE_PRIORITY")
                .hasSize(6);

        // 第二个仓（成都）与两仓到省份的时效：默认仓到浙江 1 天、到新疆 5 天；成都仓到浙江 3 天、到新疆 2 天
        jdbc.sql(
                        "INSERT INTO warehouse (id, seller_id, code, name, type, operator_type, country, state, city, postal_code,"
                                + " address_line1, timezone, cutoff_time, handling_days, capabilities, priority, is_default, status,"
                                + " created_at, updated_at) VALUES (97402, 1, 'CTU1', '成都仓', 'SELF_OPERATED', 'PLATFORM', 'CN',"
                                + " '四川', '成都市', '610000', '天府大道 1 号', 'Asia/Shanghai', '23:59:59', 1, '[]', 100, 0,"
                                + " 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        jdbc.sql(
                        "INSERT INTO warehouse_province_transit (warehouse_id, province_code, transit_days, updated_by, updated_at)"
                                + " VALUES (1, '33', 1, 0, UTC_TIMESTAMP(3)), (1, '65', 5, 0, UTC_TIMESTAMP(3)),"
                                + " (97402, '33', 3, 0, UTC_TIMESTAMP(3)), (97402, '65', 2, 0, UTC_TIMESTAMP(3))")
                .update();
        for (long wh : new long[] {1L, 97402L}) {
            jdbc.sql(
                            "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed,"
                                    + " defective, safety_stock, in_stock, version, created_at, updated_at) VALUES (:id, 1, :o, 87401,"
                                    + " :w, 20, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                    .param("id", 97_400_000L + wh)
                    .param("o", offer)
                    .param("w", wh)
                    .update();
        }
        java.util.function.Function<String, Long> preview =
                region -> stock.previewSourcing(new com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery(
                                seller,
                                region.startsWith("65") ? "830000" : "310000",
                                List.of(new com.yuanyuan.inventory.api.StockApi.PreviewLine(
                                        offer, com.yuanyuan.common.Quantity.ONE, null)),
                                region))
                        .allocations()
                        .getFirst()
                        .warehouseId();
        assertThat(preview.apply("650102")).isEqualTo(97402L);
        assertThat(preview.apply("330106")).isEqualTo(1L);
        // 真实选仓（下单）同口径：新疆收货从成都仓锁库存，选仓日志记 NEAREST_PROVINCE
        stock.sourceAndLock(new com.yuanyuan.inventory.api.StockApi.SourceAndLockCommand(
                "PCNP1",
                seller,
                new com.yuanyuan.inventory.api.StockApi.ShipToDto("830000", "新疆维吾尔自治区", "CN", "650102"),
                List.of(new com.yuanyuan.inventory.api.StockApi.LockLine(
                        "OCNP1",
                        5401L,
                        "GOODS",
                        null,
                        offer,
                        87401L,
                        com.yuanyuan.common.Quantity.ONE,
                        com.yuanyuan.common.Money.of("50.00", cny),
                        java.util.Set.of(),
                        null))));
        assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = :o AND warehouse_id = 97402")
                        .param("o", offer)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("1");

        // 预计送达按“仓到省份时效”（cn-#99）：周三 10:00 截单前、备货 1 天 → 周四发；默认仓到浙江 1–2 天，没配时效的广东按缺省 2–5 天
        java.util.function.Function<String, com.yuanyuan.fulfillment.api.FulfillmentApi.DeliveryEstimate> eta =
                region -> fulfillment.estimateDelivery(
                        new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateDeliveryQuery(
                                List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse(
                                        1L, "310000", "Asia/Shanghai", java.time.LocalTime.of(16, 0), 1)),
                                null,
                                "STANDARD",
                                java.time.Instant.parse("2026-12-23T02:00:00Z"),
                                region));
        assertThat(eta.apply("330000").earliest()).isEqualTo(java.time.LocalDate.of(2026, 12, 25));
        assertThat(eta.apply("330106").latest()).isEqualTo(java.time.LocalDate.of(2026, 12, 26));
        assertThat(eta.apply("440000").earliest()).isEqualTo(java.time.LocalDate.of(2026, 12, 26));
        assertThat(eta.apply("440000").latest()).isEqualTo(java.time.LocalDate.of(2026, 12, 29));

        // 当前物流提供方是快递鸟：它不能查预计送达，仍按时效表，也不会去问已启用的顺丰（cn-#126）
        var current =
                fulfillment.estimateDelivery(new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateDeliveryQuery(
                        List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse(
                                1L, "310000", "Asia/Shanghai", java.time.LocalTime.of(16, 0), 1, true, null)),
                        null,
                        "STANDARD",
                        java.time.Instant.parse("2026-12-23T02:00:00Z"),
                        "330106"));
        assertThat(logistics.siteProvider()).isEqualTo("kdniao");
        assertThat(logistics.estimatesDeliveryTime("kdniao")).isFalse();
        assertThat(current.carrierCode()).isNull();
        assertThat(current.latest()).isEqualTo(java.time.LocalDate.of(2026, 12, 26));
        assertThat(SF_CALLS).isEmpty();
        // 顺丰的连接与接入包可用（切换后用）
        assertThat(logistics.estimatesDeliveryTime("sf")).isTrue();
        var sf = logistics
                .estimateDeliveryTime(
                        "sf",
                        new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.DeliveryTimeQuery(
                                "浙江省",
                                "杭州市",
                                "上海市",
                                "上海市",
                                java.time.Instant.parse("2026-12-24T10:00:00Z"),
                                new java.math.BigDecimal("35.27")))
                .orElseThrow();
        assertThat(sf.carrierCode()).isEqualTo("SF");
        assertThat(sf.latest()).isEqualTo(java.time.Instant.parse("2026-12-25T04:00:00Z"));
        assertThat(SF_CALLS).singleElement().asString().contains("EXP_RECE_QUERY_DELIVERTM");
        // 切换当前提供方（cn-#126）：两家都列出；参数页改不了这个键；切到顺丰后立即用它的日期，部署缺省不变，切回后恢复
        assertThat(sellerFulfillment.listLogisticsProviders())
                .extracting(p -> p.code() + ":" + p.current() + ":" + p.reason())
                .containsExactly("kdniao:true:null", "sf:false:null");
        String providerKey = com.yuanyuan.config.api.ConfigAdminApi.LOGISTICS_PROVIDER;
        assertThatThrownBy(() -> configAdmin.updateConfig(
                        new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(providerKey, "sf", 0, 1L)))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
        for (String code : List.of("sf", "kdniao")) {
            configAdmin.updateDedicatedConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                    providerKey, code, configAdmin.dedicatedConfig(providerKey).version(), 1L));
            assertThat(logistics.siteProvider()).isEqualTo(code);
            assertThat(logistics.defaultProvider()).isEqualTo("kdniao");
            var switched =
                    fulfillment.estimateDelivery(new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateDeliveryQuery(
                            List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse(
                                    1L, "310000", "Asia/Shanghai", java.time.LocalTime.of(16, 0), 1, true, null)),
                            null,
                            "STANDARD",
                            java.time.Instant.parse("2026-12-23T02:00:00Z"),
                            "330106"));
            assertThat(switched.carrierCode()).isEqualTo("sf".equals(code) ? "SF" : null);
        }

        // 顺丰下单、取面单、取消（cn-#126）：同一幂等键只下一次单
        var party = (java.util.function.Function<
                        String, com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress>)
                name -> new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                        name,
                        null,
                        "测试路 1 号",
                        null,
                        "上海市",
                        "上海市",
                        "200000",
                        "CN",
                        "13800000000",
                        null,
                        true,
                        "黄浦区",
                        "310101");
        var order = new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand(
                "DLSFIT1#1",
                new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft(
                        party.apply("发货组"),
                        party.apply("测试收件人"),
                        new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.Parcel(
                                new java.math.BigDecimal("16"), null, null, null, null),
                        com.yuanyuan.channel.logistics.api.ShipmentDirection.OUTBOUND,
                        List.of(),
                        new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentOptions(
                                false, null, null, false, null, false)),
                null,
                "PDF",
                "DLSFIT1");
        SF_CALLS.clear();
        var bought = logistics.createShipment("sf", order);
        assertThat(logistics.createShipment("sf", order).trackingNo()).isEqualTo(SF_WAYBILL);
        assertThat(bought.trackingNo()).isEqualTo(SF_WAYBILL);
        assertThat(SF_CALLS).singleElement().asString().contains("EXP_RECE_CREATE_ORDER");
        assertThat(logistics.fetchLabel("sf", bought.labelUrl())).startsWith("%PDF".getBytes(StandardCharsets.UTF_8));
        assertThat(logistics.voidShipment("sf", bought.providerShipmentId()).status())
                .isEqualTo(com.yuanyuan.channel.logistics.api.VoidStatus.REFUNDED);
        // 推送：地址里的密钥不对或缺失 → 400，也不会去回查；对的 → 回查后按顺丰的格式应答，重复推送只处理一次
        String pushed = "{\"Body\":{\"WaybillRoute\":[{\"mailno\":\"" + SF_WAYBILL + "\",\"orderid\":\""
                + bought.providerShipmentId().split(":")[0] + "\",\"opCode\":\"54\"}]}}";
        SF_CALLS.clear();
        for (String path : List.of("", "/wrong-key-wrong-key-wrong-key")) {
            assertThat(sfPush(path, pushed).statusCode()).as(path).isEqualTo(400);
        }
        assertThat(SF_CALLS).isEmpty();
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> ok = sfPush("/" + SF_PUSH_KEY, pushed);
            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(ok.body()).contains("\"return_code\":\"0000\"");
        }
        assertThat(SF_CALLS).allSatisfy(c -> assertThat(c).contains("EXP_RECE_SEARCH_ROUTES"));
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM logistics_webhook_inbox WHERE provider = 'sf' AND status = 'PUBLISHED'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        // 实际运费入账（cn-#126）：开关关着不查；打开后差额进调整并记账一次；没有这项能力的快递鸟不查
        for (String provider : List.of("sf", "kdniao")) {
            jdbc.sql(
                            "INSERT INTO `package` (id, package_no, direction, biz_no, order_no, biz_code, seq, seller_id, carrier_code,"
                                    + " tracking_no, provider, postage_cost, currency, status, idempotency_key, picked_up_at, created_at,"
                                    + " updated_at) VALUES (?, ?, 'OUTBOUND', 'DLCOST', 'POCOST-1', 'vsshop.2c', 1, 1, 'SF', ?, ?, 0, 'CNY',"
                                    + " 'OUTBOUND', ?, UTC_TIMESTAMP(3) - INTERVAL 2 DAY, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                    .params(
                            "sf".equals(provider) ? 990001L : 990002L,
                            "PKCOST" + provider,
                            "sf".equals(provider) ? SF_WAYBILL : "SFKD1",
                            provider,
                            "DLCOST#" + provider)
                    .update();
        }
        var fulfillmentJobs = com.yuanyuan.TestJobs.create(
                applicationContext, com.yuanyuan.fulfillment.application.FulfillmentJobs.class);
        SF_CALLS.clear();
        fulfillmentJobs.actualShippingCost();
        assertThat(SF_CALLS).isEmpty();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'fulfillment.actual-shipping-cost'")
                .update();
        featureFlags.invalidate();
        fulfillmentJobs.actualShippingCost();
        fulfillmentJobs.actualShippingCost();
        assertThat(SF_CALLS).singleElement().asString().contains("EXP_RECE_QUERY_SFWAYBILL");
        assertThat(jdbc.sql("SELECT CONCAT(cost_adjustment, '/', actual_cost, '/', charged_weight_oz) FROM `package`"
                                + " WHERE package_no = 'PKCOSTsf'")
                        .query(String.class)
                        .single())
                .isEqualTo("18.50/18.50/52.91");
        assertThat(jdbc.sql("SELECT cost_query_attempts FROM `package` WHERE package_no = 'PKCOSTkdniao'")
                        .query(Integer.class)
                        .single())
                .isZero();
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT p.amount FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no"
                                                + " WHERE j.biz_no = 'PKCOSTsf' AND p.account_code = 'SELF_LOGISTICS_COST'"
                                                + " AND p.direction = 'D'")
                                .query(java.math.BigDecimal.class)
                                .list())
                        .containsExactly(new java.math.BigDecimal("18.50")));

        // 试算接口游客可用；商品不存在时给中文原因，参数写错 400；支付方式接口不需要登录
        HttpClient guest = HttpClient.newHttpClient();
        HttpResponse<String> unknown =
                getPath(guest, "/api/buyer/v1/offers/shipping-estimate?regionCode=330000&items=999999999:1");
        assertThat(unknown.statusCode()).isEqualTo(200);
        assertThat(unknown.body()).contains("\"deliverable\":false").contains("OFFER_UNAVAILABLE");
        assertThat(getPath(guest, "/api/buyer/v1/offers/shipping-estimate?regionCode=94105&items=97401:1")
                        .statusCode())
                .isEqualTo(400);
        assertThat(getPath(guest, "/api/buyer/v1/offers/shipping-estimate?regionCode=330000&items=97401")
                        .statusCode())
                .isEqualTo(400);
        assertThat(getPath(guest, "/api/buyer/v1/site/payment-methods").statusCode())
                .isEqualTo(200);

        // 运费模板按省份：新疆、青海加价，西藏不配送，其余按全国
        var money = (java.util.function.Function<String, com.yuanyuan.common.Money>)
                v -> com.yuanyuan.common.Money.of(v, cny);
        long template = sellerFulfillment.saveFreightTemplate(
                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto(
                        null,
                        seller,
                        "全国（偏远加价）",
                        "BY_WEIGHT",
                        true,
                        List.of(
                                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                        "STANDARD",
                                        "PROVINCE",
                                        List.of("65", "63"),
                                        false,
                                        new java.math.BigDecimal("16"),
                                        money.apply("18.00"),
                                        new java.math.BigDecimal("16"),
                                        money.apply("6.00"),
                                        1),
                                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                        "STANDARD",
                                        "PROVINCE",
                                        List.of("54"),
                                        true,
                                        new java.math.BigDecimal("16"),
                                        money.apply("0"),
                                        null,
                                        money.apply("0"),
                                        2),
                                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                        "STANDARD",
                                        "ALL",
                                        null,
                                        false,
                                        new java.math.BigDecimal("16"),
                                        money.apply("8.00"),
                                        new java.math.BigDecimal("16"),
                                        money.apply("2.00"),
                                        10)),
                        null,
                        null,
                        1L));
        java.util.function.BiFunction<String, String, com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuote>
                freight = (province, region) -> fulfillment
                .calculateFreight(List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuery(
                        "q",
                        seller,
                        com.yuanyuan.common.model.DeliveryBy.PLATFORM,
                        province,
                        null,
                        "STANDARD",
                        List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.FreightLine(
                                offer,
                                com.yuanyuan.common.Quantity.of(2),
                                new java.math.BigDecimal("16"),
                                null,
                                template)),
                        region)))
                .getFirst();
        assertThat(freight.apply("新疆维吾尔自治区", "650102").freight()).isEqualTo(money.apply("24.00"));
        assertThat(freight.apply("浙江省", "330106").freight()).isEqualTo(money.apply("10.00"));
        var tibet = freight.apply("西藏自治区", "540102");
        assertThat(tibet.deliverable()).isFalse();
        assertThat(tibet.undeliverableCode())
                .isEqualTo(com.yuanyuan.fulfillment.api.FulfillmentApi.UndeliverableReason.REGION_RESTRICTED);
        // 整公斤商品不多收一档续重（cn-#74）：后台录 1 公斤 → 35.27 oz，商品 1 公斤 → 2.205 lb（35.28 oz），按克比较
        long perKilogram = sellerFulfillment.saveFreightTemplate(
                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto(
                        null,
                        seller,
                        "按公斤",
                        "BY_WEIGHT",
                        false,
                        List.of(new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                "STANDARD",
                                "ALL",
                                null,
                                false,
                                new java.math.BigDecimal("35.27"),
                                money.apply("8.00"),
                                new java.math.BigDecimal("35.27"),
                                money.apply("3.00"),
                                1)),
                        null,
                        null,
                        1L));
        java.util.function.IntFunction<com.yuanyuan.common.Money> kilograms = quantity -> fulfillment
                .calculateFreight(List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuery(
                        "kg",
                        seller,
                        com.yuanyuan.common.model.DeliveryBy.PLATFORM,
                        "浙江省",
                        null,
                        "STANDARD",
                        List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.FreightLine(
                                offer,
                                com.yuanyuan.common.Quantity.of(quantity),
                                null,
                                new java.math.BigDecimal("2.205"),
                                perKilogram)),
                        "330106")))
                .getFirst()
                .freight();
        assertThat(kilograms.apply(1)).isEqualTo(money.apply("8.00"));
        assertThat(kilograms.apply(5)).isEqualTo(money.apply("20.00"));
        // 区划代码写错位数：PROVINCE 规则拒绝保存
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sellerFulfillment.saveFreightTemplate(
                        new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightTemplateDto(
                                null,
                                seller,
                                "错代码",
                                "FIXED",
                                false,
                                List.of(
                                        new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                                "STANDARD",
                                                "PROVINCE",
                                                List.of("650102"),
                                                false,
                                                java.math.BigDecimal.ZERO,
                                                money.apply("5.00"),
                                                null,
                                                money.apply("0"),
                                                1),
                                        new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FreightRuleDto(
                                                "STANDARD",
                                                "ALL",
                                                null,
                                                false,
                                                java.math.BigDecimal.ZERO,
                                                money.apply("5.00"),
                                                null,
                                                money.apply("0"),
                                                10)),
                                null,
                                null,
                                1L)))
                .isInstanceOf(com.yuanyuan.common.BizException.class);

        // 快递公司字典：公开接口只列中国站的（按 sort_order，顺丰第一、为缺省选中；不含 OTHER）；商家发货列表不含美国承运商
        HttpResponse<String> carriers = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/carriers"))
                                .header("X-Forwarded-Host", "localhost")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(carriers.statusCode()).isEqualTo(200);
        assertThat(carriers.headers().firstValue("Cache-Control"))
                .hasValueSatisfying(v -> assertThat(v).contains("max-age=3600"));
        assertThat(carriers.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith("XSRF-TOKEN"));
        assertThat(carriers.body())
                .startsWith("[{\"code\":\"SF\",\"name\":\"顺丰速运\"")
                .contains("\"code\":\"JTSD\"")
                .doesNotContain("USPS", "\"OTHER\"");
        assertThat(sellerFulfillment.listSellerCarriers())
                .extracting(com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CarrierOptionView::carrierCode)
                .contains("SF", "ZTO", "OTHER")
                .doesNotContain("USPS", "FEDEX");
    }

    /**
     * 履约改用站点物流提供方（C3-3b，cn-#34）：中国站下单 → 履约建发货单 → 打单走快递鸟（不询价，寄件人取发货地址的省市区与手机号）→
     * 出库扫描 → 签收推送 → 发货单已签收；退货件也走快递鸟，收寄件人对调并通知快递员上门取件，买家看不到面单下载地址只看运单号。
     * 快递鸟邮资 0 元（月结），面单计费事件照常发、事件登记无未完成项。买家改为自寄时订阅走增值版轨迹并带手机号后四位（C3-3e，cn-#49）。
     */
    @Test
    void fulfillmentBuysSfWaybillsThroughKdniaoAndReturnsArePickedUp() throws Exception {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        long seller = 1L;
        long offer = 97301L;
        long product = 87301L;
        long itemId = 5301L;
        String orderNo = "OCNF1";
        String parent = "PCNF1";
        // 发货地址（也是退货收件地址）：中国地址带区县、区划代码与手机号（迁移 V202612229680）
        jdbc.sql("UPDATE ship_from_address SET name = '仓库发货组', company = '远远', street1 = '观澜大道 1 号', street2 = NULL,"
                        + " city = '深圳市', district = '龙华区', region_code = '440309', state = '广东省', zip = '518000',"
                        + " country = 'CN', phone = '13800000000' WHERE warehouse_id = 1")
                .update();

        tx.executeWithoutResult(t -> publisher.publishEvent(new com.yuanyuan.events.product.OfferChanged(
                com.yuanyuan.common.DomainEvent.newEventId(),
                String.valueOf(offer),
                Instant.now(),
                offer,
                product,
                seller,
                com.yuanyuan.events.product.OfferChangeType.CREATED,
                "GOODS",
                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                false,
                java.util.Set.of(),
                1,
                null)));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = :o")
                                .param("o", offer)
                                .query(Long.class)
                                .single()
                        == 1);
        String adj = stockManage.submitAdjustment(new com.yuanyuan.inventory.api.StockManageApi.AdjustmentCommand(
                "cn-ful-inbound",
                seller,
                1L,
                "INBOUND",
                List.of(new com.yuanyuan.inventory.api.StockManageApi.AdjustmentLine(
                        offer, java.math.BigDecimal.valueOf(50), java.math.BigDecimal.ONE)),
                null,
                null,
                null,
                null,
                1));
        stockManage.confirmAdjustment(seller, adj, 1);
        // 首次入库建的成本行记站点币种（全局 review H2：不能落到列缺省值 USD）
        assertThat(jdbc.sql("SELECT currency FROM offer_cost WHERE offer_id = :o")
                        .param("o", offer)
                        .query(String.class)
                        .single())
                .isEqualTo("CNY");
        stock.sourceAndLock(new com.yuanyuan.inventory.api.StockApi.SourceAndLockCommand(
                parent,
                seller,
                new com.yuanyuan.inventory.api.StockApi.ShipToDto("310000", "浙江省", "CN"),
                List.of(new com.yuanyuan.inventory.api.StockApi.LockLine(
                        orderNo,
                        itemId,
                        "GOODS",
                        null,
                        offer,
                        product,
                        com.yuanyuan.common.Quantity.of(2),
                        com.yuanyuan.common.Money.of("99.00", cny),
                        java.util.Set.of(),
                        null))));
        stock.deduct(new com.yuanyuan.inventory.api.StockApi.DeductCommand(orderNo));
        var buyerAddress = new com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto(
                "张三", null, "文三路 90 号", null, "杭州市", "浙江省", "310000", "CN", "13900000000", "西湖区", "330106");
        var fulfilled = fulfillment.fulfill(new com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand(
                orderNo,
                parent,
                0,
                seller,
                990_301L,
                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                com.yuanyuan.common.model.DeliveryBy.PLATFORM,
                List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto(
                        itemId,
                        offer,
                        product,
                        "GOODS",
                        null,
                        "保温杯",
                        com.yuanyuan.common.Quantity.of(2),
                        com.yuanyuan.common.Money.of("99.00", cny),
                        new java.math.BigDecimal("0.5"),
                        null,
                        Map.of())),
                null,
                "13900000000",
                buyerAddress,
                1,
                Instant.now(),
                null,
                null,
                Map.of(),
                "self.vsshop.2c",
                null,
                null));
        String deliveryNo = fulfilled.deliveryNos().getFirst();

        // 发货设置“打单时通知快递员上门取件”缺省关；打开后发货单也带 IsNotice = 0 与取件时段（cn-#119）
        assertThat(sellerFulfillment.getSetting(seller).courierPickupEnabled()).isFalse();
        saveCourierPickup(seller, true);
        // 打单：站点提供方 kdniao，不询价，直接 1007 下单
        int before = KDNIAO_CALLS.size();
        var labeled = sellerFulfillment.batchCreateLabels(
                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.BatchLabelCommand(
                        seller, List.of(deliveryNo), null, 1L));
        assertThat(labeled.outcomes())
                .singleElement()
                .satisfies(o -> assertThat(o.success())
                        .as(String.valueOf(o.failReason()))
                        .isTrue());
        // 不带这个字段（旧页面）保存时保持原值，再关掉，不影响其他测试
        saveCourierPickup(seller, null);
        assertThat(sellerFulfillment.getSetting(seller).courierPickupEnabled()).isTrue();
        saveCourierPickup(seller, false);
        String tracking = labeled.outcomes().getFirst().trackingNo();
        Map<String, Object> pkg = jdbc.sql("SELECT provider, carrier_code, label_format, postage_cost, currency"
                        + " FROM package WHERE tracking_no = :t")
                .param("t", tracking)
                .query()
                .singleRow();
        assertThat(pkg.get("provider")).isEqualTo("kdniao");
        assertThat(pkg.get("carrier_code")).isEqualTo("SF");
        assertThat(pkg.get("label_format")).isEqualTo("PDF");
        assertThat(pkg.get("currency")).isEqualTo("CNY");
        List<Map<String, String>> calls = KDNIAO_CALLS.subList(before, KDNIAO_CALLS.size());
        assertThat(calls).extracting(f -> f.get("RequestType")).containsExactly("1007", "1157");
        String outbound = calls.getFirst().get("RequestData");
        assertThat(outbound)
                .contains("\"Sender\":{")
                .contains("\"ProvinceName\":\"广东省\"")
                .contains("\"ExpAreaName\":\"龙华区\"")
                .contains("\"Mobile\":\"13800000000\"")
                .contains("\"ProvinceName\":\"浙江省\"")
                .contains("\"ExpAreaName\":\"西湖区\"")
                .contains("\"Mobile\":\"13900000000\"")
                .contains("\"IsNotice\":0")
                .contains("\"StartDate\":")
                .contains("\"EndDate\":");

        assertThat(outbound).contains("\"LogisticsRouteCode\":\"OPEN\"");

        // 打单后面单文件已取回加密保存：打印不再调快递鸟（1157 只在下单后 24 小时内有效，cn-#93）
        String packageNo = labeled.outcomes().getFirst().packageNo();
        byte[] sealed = jdbc.sql("SELECT content FROM package_label_file WHERE package_no = :p")
                .param("p", packageNo)
                .query(byte[].class)
                .single();
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("%PDF");
        int beforePrint = KDNIAO_CALLS.size();
        // 自动打印队列：领取、读面单、回报后不再出现；人工打印过的也不再排（cn-#165）
        assertThat(labelPrint.claimNext(seller))
                .contains(new com.yuanyuan.fulfillment.api.LabelPrintApi.PrintJob(packageNo, deliveryNo));
        assertThat(labelPrint.claimNext(seller)).isEmpty();
        assertThat(new String(labelPrint.label(seller, packageNo), StandardCharsets.ISO_8859_1))
                .startsWith("%PDF");
        labelPrint.failed(seller, packageNo);
        assertThat(labelPrint.claimNext(seller)).isPresent();
        labelPrint.printed(seller, packageNo);
        assertThat(labelPrint.claimNext(seller)).isEmpty();
        jdbc.sql(
                        "UPDATE package SET printed_at = NULL, print_claimed_at = NULL, print_attempts = 0 WHERE package_no = :p")
                .param("p", packageNo)
                .update();
        String batchNo = sellerFulfillment.mergeLabelsPdf(seller, List.of(packageNo));
        assertThat(labelPrint.claimNext(seller)).isEmpty();
        assertThat(KDNIAO_CALLS).hasSize(beforePrint);
        try (var merged = org.apache.pdfbox.Loader.loadPDF(sellerFulfillment.downloadLabelBatch(seller, batchNo))) {
            assertThat(merged.getNumberOfPages()).isEqualTo(2);
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(merged))
                    .contains("拣货单")
                    .contains(tracking);
        }
        // 只打面单、只打拣货单各一页（cn-#161）
        String labelOnly = sellerFulfillment.mergeLabelsPdf(
                seller, List.of(packageNo), com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PrintContent.LABEL);
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(sellerFulfillment.downloadLabelBatch(seller, labelOnly))) {
            assertThat(pdf.getNumberOfPages()).isEqualTo(1);
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf))
                    .doesNotContain("拣货单");
        }
        String pickOnly = sellerFulfillment.mergeLabelsPdf(
                seller, List.of(packageNo), com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PrintContent.PICK_LIST);
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(sellerFulfillment.downloadLabelBatch(seller, pickOnly))) {
            assertThat(pdf.getNumberOfPages()).isEqualTo(1);
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf))
                    .contains("拣货单");
        }

        // 出库扫描 → 签收推送 → 发货单已签收
        sellerFulfillment.confirmOutbound(
                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ScanOutboundCommand(seller, tracking, 1L));
        Matcher oc = Pattern.compile("\"OrderCode\":\"([^\"]+)\"").matcher(outbound);
        assertThat(oc.find()).isTrue();
        String push = "{\"PushTime\":\"2026-12-04 18:00:00\",\"EBusinessID\":\"1237100\",\"Count\":\"1\",\"Data\":["
                + "{\"EBusinessID\":\"1237100\",\"OrderCode\":\"" + oc.group(1) + "\",\"ShipperCode\":\"SF\","
                + "\"LogisticCode\":\"" + tracking + "\",\"Success\":true,\"State\":\"3\",\"StateEx\":\"301\","
                + "\"Traces\":[{\"AcceptTime\":\"2026-12-04 09:00:00\",\"AcceptStation\":\"已揽收\",\"Action\":\"1\"},"
                + "{\"AcceptTime\":\"2026-12-04 17:30:00\",\"AcceptStation\":\"已签收\",\"Action\":\"301\"}]}]}";
        HttpResponse<String> pushed = kdniaoPost(HttpClient.newHttpClient(), push, KDNIAO_KEY);
        assertThat(pushed.statusCode()).as(pushed.body()).isEqualTo(200);
        assertThat(pushed.body()).contains("\"Success\":true");
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT track_status FROM package WHERE tracking_no = :t")
                                .param("t", tracking)
                                .query(String.class)
                                .single())
                        .isEqualTo("DELIVERED"));

        // 退货件：快递鸟收寄件人对调（买家寄回仓库），通知快递员上门取件；买家与后台看不到面单下载地址
        int beforeReturn = KDNIAO_CALLS.size();
        var ret =
                fulfillment.createReturnLabel(new com.yuanyuan.fulfillment.api.FulfillmentApi.CreateReturnLabelCommand(
                        "ASCN1",
                        orderNo,
                        1L,
                        List.of(new com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLineDto(
                                itemId, com.yuanyuan.common.Quantity.of(1))),
                        false));
        assertThat(ret.trackingNo()).startsWith("SF").isNotEqualTo(tracking);
        assertThat(ret.carrierCode()).isEqualTo("SF");
        assertThat(ret.fee().currency().getCurrencyCode()).isEqualTo("CNY");
        String returned = KDNIAO_CALLS.get(beforeReturn).get("RequestData");
        assertThat(returned)
                .contains("\"IsNotice\":0")
                .contains("\"StartDate\":\"")
                .contains("\"EndDate\":\"");
        assertThat(returned.indexOf("\"Sender\":{"))
                .isLessThan(returned.indexOf("\"ProvinceName\":\"浙江省\""))
                .isLessThan(returned.indexOf("\"Receiver\":{"));
        assertThat(returned.indexOf("\"ProvinceName\":\"广东省\"")).isGreaterThan(returned.indexOf("\"Receiver\":{"));
        assertThat(jdbc.sql("SELECT provider FROM package WHERE tracking_no = :t")
                        .param("t", ret.trackingNo())
                        .query(String.class)
                        .single())
                .isEqualTo("kdniao");

        // 揽收后先行退款（cn-#64）：上门取件的退货件首个揽收轨迹（State 1）→ 履约发 ReturnShipmentScanned（带售后单号）→ 售后判定首扫即退
        String pickup = "{\"PushTime\":\"2026-12-05 10:00:00\",\"EBusinessID\":\"1237100\",\"Count\":\"1\",\"Data\":["
                + "{\"EBusinessID\":\"1237100\",\"ShipperCode\":\"SF\",\"LogisticCode\":\"" + ret.trackingNo() + "\","
                + "\"Success\":true,\"State\":\"1\",\"StateEx\":\"1\","
                + "\"Traces\":[{\"AcceptTime\":\"2026-12-05 09:40:00\",\"AcceptStation\":\"顺丰速运已收取快件\",\"Action\":\"1\"}]}]}";
        HttpResponse<String> picked = kdniaoPost(HttpClient.newHttpClient(), pickup, KDNIAO_KEY);
        assertThat(picked.statusCode()).as(picked.body()).isEqualTo(200);
        awaitReturnScanned("ASCN1");

        // 买家改为自寄（C3-3e，cn-#49）：订阅走增值版 8008，顺丰带手机号后四位（取原订单收货人，即寄件的买家）
        int beforeSelf = KDNIAO_CALLS.size();
        fulfillment.trackReturn(new com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand(
                "ASCN1", "SF", "SF7900000000001", null, null));
        assertThat(KDNIAO_CALLS.subList(beforeSelf, KDNIAO_CALLS.size()))
                .filteredOn(f -> "8008".equals(f.get("RequestType")))
                .singleElement()
                .satisfies(f -> assertThat(f.get("RequestData"))
                        .contains("\"LogisticCode\":\"SF7900000000001\"")
                        .contains("\"CustomerName\":\"0000\"")
                        .doesNotContain("13900000000"));

        // 没有预付面单、直接自寄（cn-#64）：包裹 order_no 记售后单号，订阅改按售后带来的原子单号取买家手机号后四位；
        // 首个揽收轨迹同样发出 ReturnShipmentScanned
        int beforeDirect = KDNIAO_CALLS.size();
        fulfillment.trackReturn(new com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand(
                "ASCN2", "SF", "SF7900000000002", null, orderNo));
        assertThat(KDNIAO_CALLS.subList(beforeDirect, KDNIAO_CALLS.size()))
                .filteredOn(f -> "8008".equals(f.get("RequestType")))
                .singleElement()
                .satisfies(f -> assertThat(f.get("RequestData"))
                        .contains("\"LogisticCode\":\"SF7900000000002\"")
                        .contains("\"CustomerName\":\"0000\""));
        String selfPickup = pickup.replace(ret.trackingNo(), "SF7900000000002");
        HttpResponse<String> selfPicked = kdniaoPost(HttpClient.newHttpClient(), selfPickup, KDNIAO_KEY);
        assertThat(selfPicked.statusCode()).as(selfPicked.body()).isEqualTo(200);
        awaitReturnScanned("ASCN2");

        // 0 元面单计费事件被消费（月结邮资，事件登记无未完成项）
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND event_type LIKE '%ShippingLabelCharged%'")
                                        .query(Long.class)
                                        .single())
                                .isZero());
    }

    /** 退货件首扫事件已发布（事件登记里有带该售后单号的 ReturnShipmentScanned）。 */
    private void awaitReturnScanned(String aftersaleNo) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM EVENT_PUBLICATION"
                                                + " WHERE event_type LIKE '%ReturnShipmentScanned%' AND serialized_event LIKE :n")
                                .param("n", "%\"" + aftersaleNo + "\"%")
                                .query(Long.class)
                                .single())
                        .isPositive());
    }

    private List<String> kdniaoInbox() {
        // 只看本测试推送的两张运单（同类其他测试也有快递鸟推送，C3-3b 起）
        return jdbc.sql(
                        "SELECT status FROM logistics_webhook_inbox WHERE provider = 'kdniao'"
                                + " AND (provider_event_id LIKE 'SF:SF7000000000001:%' OR provider_event_id LIKE 'ZTO:7300000000001:%')")
                .query(String.class)
                .list();
    }

    private HttpResponse<String> kdniaoPost(HttpClient http, String requestData, String key) throws Exception {
        java.security.MessageDigest md5 = java.security.MessageDigest.getInstance("MD5");
        String hex =
                java.util.HexFormat.of().formatHex(md5.digest((requestData + key).getBytes(StandardCharsets.UTF_8)));
        String sign = java.util.Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.UTF_8));
        String form = "RequestData=" + java.net.URLEncoder.encode(requestData, StandardCharsets.UTF_8) + "&DataSign="
                + java.net.URLEncoder.encode(sign, StandardCharsets.UTF_8) + "&RequestType=101";
        return http.send(
                HttpRequest.newBuilder(uri("/webhooks/logistics/kdniao/kdniao-sf"))
                        .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                        .POST(HttpRequest.BodyPublishers.ofString(form))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> sfPush(String key, String json) throws Exception {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/webhooks/logistics/sf/sf-open" + key))
                                .header("Content-Type", "application/json; charset=utf-8")
                                .POST(HttpRequest.BodyPublishers.ofString(json))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> alipayPost(HttpClient http, String form) throws Exception {
        return http.send(
                HttpRequest.newBuilder(uri("/webhooks/payment/alipay/alipay-main"))
                        .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                        .POST(HttpRequest.BodyPublishers.ofString(form))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 价内含税（C3-4a，cn-#37）：profile cn 的税务只走平台默认实现 cn-inclusive——应付税 0、不是估算、没有 calculationId（不提交、不补算），
     * 按运行参数 tax.cn-inclusive.rates 拆出价内税额；税码或运费没配税率拒绝结算。
     */
    @Test
    void inclusiveTaxSplitsTaxOutOfCnyPrices() {
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        var money = (java.util.function.Function<String, com.yuanyuan.common.Money>)
                v -> com.yuanyuan.common.Money.of(v, cny);
        java.util.function.BiFunction<String, String, com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest> request =
                (taxCode, freight) -> new com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest(
                        "SUBMIT",
                        "CNY",
                        new com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress(
                                "文三路 1 号", null, "杭州市", "浙江省", "310000", "CN"),
                        List.of(new com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup(
                                "OCNT1",
                                null,
                                List.of(new com.yuanyuan.channel.tax.api.TaxProvider.TaxLine(
                                        "L1",
                                        com.yuanyuan.common.Quantity.ONE,
                                        money.apply("113.00"),
                                        money.apply("0"),
                                        taxCode)),
                                money.apply(freight))));
        // 经后台运行参数接口保存：格式错误在保存时拒绝（税务与上架判定不会读到坏值），正确的立即生效
        int version = configAdmin.listConfigs().stream()
                .filter(c -> c.key().equals("tax.cn-inclusive.rates"))
                .findFirst()
                .orElseThrow()
                .version();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> configAdmin.updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                                "tax.cn-inclusive.rates", "1090511010000000000=13%", version, 1L)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("CONFIG_VALUE_INVALID"));
        configAdmin.updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                "tax.cn-inclusive.rates", "1090511010000000000=0.13,SHIPPING=0.09", version, 1L));

        var q = taxes.quote(request.apply("1090511010000000000", "10.00"));
        assertThat(q.provider()).isEqualTo("CN_INCLUSIVE");
        assertThat(q.estimated()).isFalse();
        var g = q.groups().getFirst();
        assertThat(g.calculationId()).isNull();
        assertThat(g.taxByLine().get("L1").isZero()).isTrue();
        assertThat(g.freightTax().isZero()).isTrue();
        assertThat(g.regulatoryFees()).isEmpty();
        assertThat(g.inclusive().taxByLine()).containsEntry("L1", money.apply("13.00"));
        assertThat(g.inclusive().rateByLine().get("L1")).isEqualByComparingTo("0.13");
        assertThat(g.inclusive().freightTax()).isEqualTo(money.apply("0.83"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> taxes.quote(request.apply("3040201000000000000", "0")))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("CHANNEL_TAX_RATE_MISSING"));
    }

    /**
     * 微信支付回调（C3-1b，cn-#30）：中国站加载 payment-wechatpay 接入包，连接 wechatpay-main 按微信支付公钥验签、APIv3 密钥解密，
     * 进收件箱并发布 PAYMENT_SUCCEEDED；同一事件重放只记一次；签名不对拒收、不落库。
     */
    @Test
    void wechatPayCallbacksAreVerifiedDecryptedAndInboxedOnce() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String resource = "{\"mchid\":\"1900000001\",\"appid\":\"wxTESTMP\",\"out_trade_no\":\"TXN900000000001\","
                + "\"transaction_id\":\"4200000099\",\"trade_state\":\"SUCCESS\",\"success_time\":\"2026-12-03T10:00:05+08:00\","
                + "\"amount\":{\"total\":1,\"payer_total\":1,\"currency\":\"CNY\"}}";
        String body = wechatPayCallback("EV-CN-1", resource);

        HttpResponse<String> first = wechatPayPost(http, body, true);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).contains("PUBLISHED");
        assertThat(wechatPayInbox("EV-CN-1")).isEqualTo(1);
        HttpResponse<String> replay = wechatPayPost(http, body, true);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains("DUPLICATE");
        assertThat(wechatPayInbox("EV-CN-1")).isEqualTo(1);

        HttpResponse<String> forged = wechatPayPost(http, wechatPayCallback("EV-CN-2", resource), false);
        assertThat(forged.statusCode()).isBetween(400, 499);
        assertThat(wechatPayInbox("EV-CN-2")).isZero();
    }

    private int wechatPayInbox(String eventId) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM payment_webhook_inbox WHERE provider = 'wechatpay' AND channel_event_id = :e"
                                + " AND standard_type = 'PAYMENT_SUCCEEDED'")
                .param("e", eventId)
                .query(Integer.class)
                .single();
    }

    private static String wechatPayCallback(String id, String resource) throws Exception {
        String nonce = "cn-nonce-123";
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(
                javax.crypto.Cipher.ENCRYPT_MODE,
                new javax.crypto.spec.SecretKeySpec(WECHATPAY_API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        c.updateAAD("transaction".getBytes(StandardCharsets.UTF_8));
        String cipher =
                java.util.Base64.getEncoder().encodeToString(c.doFinal(resource.getBytes(StandardCharsets.UTF_8)));
        return "{\"id\":\"" + id
                + "\",\"create_time\":\"2026-12-03T10:00:06+08:00\",\"resource_type\":\"encrypt-resource\","
                + "\"event_type\":\"TRANSACTION.SUCCESS\",\"summary\":\"支付成功\",\"resource\":{\"original_type\":\"transaction\","
                + "\"algorithm\":\"AEAD_AES_256_GCM\",\"ciphertext\":\"" + cipher
                + "\",\"associated_data\":\"transaction\","
                + "\"nonce\":\"" + nonce + "\"}}";
    }

    private HttpResponse<String> wechatPayPost(HttpClient http, String body, boolean validSignature) throws Exception {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String nonce = "hdr-" + ts;
        java.security.Signature s = java.security.Signature.getInstance("SHA256withRSA");
        s.initSign(validSignature ? WECHATPAY_PLATFORM.getPrivate() : WECHATPAY_MERCHANT.getPrivate());
        s.update((ts + "\n" + nonce + "\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
        return http.send(
                HttpRequest.newBuilder(uri("/webhooks/payment/wechatpay/wechatpay-main"))
                        .header("Content-Type", "application/json")
                        .header("Wechatpay-Timestamp", ts)
                        .header("Wechatpay-Nonce", nonce)
                        .header(
                                "Wechatpay-Signature",
                                java.util.Base64.getEncoder().encodeToString(s.sign()))
                        .header("Wechatpay-Serial", "PUB_KEY_ID_CN")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> nativePost(HttpClient http, String path, String body, String version, String token)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .header("X-Client-Type", "miniprogram")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (version != null) {
            b.header("X-App-Version", version);
        }
        if (token != null) {
            b.header("X-Session-Token", token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> nativeGet(HttpClient http, String path, String token, boolean nativeClient)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("X-Session-Token", token)
                .GET();
        if (nativeClient) {
            b.header("X-Client-Type", "miniprogram").header("X-App-Version", "1.2.0");
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> post(HttpClient http, CookieManager cookies, String path, String body)
            throws Exception {
        String xsrf = cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElseThrow();
        return http.send(
                HttpRequest.newBuilder(uri(path))
                        .header("Content-Type", "application/json")
                        .header("X-XSRF-TOKEN", xsrf)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"([^\"]+)\"").matcher(json);
        assertThat(m.find()).as(json).isTrue();
        return m.group(1);
    }

    private List<String> violations() {
        List<SiteIdentityCheck.Identity> registered = identities.list().stream()
                .map(v -> new SiteIdentityCheck.Identity(v.code(), v.active()))
                .toList();
        return SiteIdentityCheck.violations(
                environment.getProperty("shop.biz.site-identity"),
                SiteIdentity.code(),
                registered,
                spiBizConfig.current(),
                connections);
    }

    private HttpResponse<String> get(HttpClient http, String host) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/geo/regions?parent="))
                .header("X-Forwarded-Host", host)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 确认收货与七天无理由（§5.11 第 2、3 条，C4-1a，cn-#40）：site-init 写入七天、不顺延、签收后 10 天自动确认；已发货的实物子单买家可确认收货，
     * 售后暂停中不能确认；确认后 COMPLETED（BUYER_CONFIRMED）并记日志，重复确认幂等，别人的订单 404。
     */
    @Test
    void buyerConfirmsReceiptUnlessAfterSalesHoldsIt() {
        Map<String, String> cfg = configAdmin.listConfigs().stream()
                .collect(Collectors.toMap(c -> c.key(), c -> c.value() == null ? "" : c.value()));
        assertThat(cfg)
                .containsEntry("aftersale.return-window-days", "7")
                .containsEntry("aftersale.return-window-min-days", "7")
                .containsEntry("aftersale.holiday-extension", "false")
                .containsEntry("trade.auto-complete.after-delivered", "P10D")
                // 人民币初始阈值（变更 iteration-5 #820）
                .containsEntry("aftersale.returnless-threshold", "20.00")
                .containsEntry("aftersale.fast-refund-max", "300.00")
                .containsEntry("cs.compensation.max-amount", "20000.00")
                .containsEntry("fulfillment.signature-threshold", "3000");

        long user = 990_401L;
        String parent = "PCNRCV1";
        String order = "OCNRCV1";
        String paidAt = "2026-12-01 02:00:00.000";
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (990401, ?, ?, 'CART', 56.50, 56.50, 'PAID', 'PAYRCV1', ?, ?, 'stRCV1', ?, ?)")
                .params(parent, user, paidAt, paidAt, paidAt, paidAt)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, biz_code, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, outbound_at, shipped_at,"
                                + " auto_complete_at, receiver_snapshot, created_at, updated_at) VALUES (990401, ?, ?, ?, 1, 1,"
                                + " 'self.vsshop.2c', 'PHYSICAL', 'g', 1, 'PLATFORM', 'SHIPPED', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1,"
                                + " 'SHIPPED', ?, 56.50, 0.00, 56.50, 'PAYRCV1', ?, ?, ?, '2026-12-20 00:00:00.000', ?, ?, ?)")
                .params(
                        order,
                        parent,
                        user,
                        paidAt,
                        paidAt,
                        paidAt,
                        paidAt,
                        "{\"name\":\"张三\",\"phone\":\"13900000000\",\"line1\":\"文三路 90 号\",\"city\":\"杭州市\","
                                + "\"state\":\"浙江省\",\"zip\":\"310000\",\"country\":\"CN\",\"verified\":true,\"poBox\":false,"
                                + "\"military\":false,\"district\":\"西湖区\",\"regionCode\":\"330106\"}",
                        paidAt,
                        paidAt)
                .update();
        jdbc.sql("INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, item_type, title,"
                        + " product_snapshot, offer_snapshot, unit_price, regular_price, price_source, price_version, quantity,"
                        + " item_amount, discount_amount, tax_amount, pay_amount, after_sale_policy, created_at, updated_at)"
                        + " VALUES (990401, ?, 1, 1, 1, 'GOODS', '保温杯', '{}', '{}', 56.50, 56.50, 'LIST', 1, 1, 56.50, 0.00,"
                        + " 0.00, 56.50, '{}', ?, ?)")
                .params(order, paidAt, paidAt)
                .update();
        java.util.function.Supplier<com.yuanyuan.trade.api.ActionView> action =
                () -> buyerOrders.detail(user, order).actions().stream()
                        .filter(a -> a.code().equals(com.yuanyuan.trade.api.OrderActionCodes.CONFIRM_RECEIPT))
                        .findFirst()
                        .orElseThrow();
        assertThat(action.get().enabled()).isTrue();
        assertThat(action.get().deadline()).isEqualTo(Instant.parse("2026-12-20T00:00:00Z"));

        // 别人的订单 404
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> buyerOrders.confirmReceipt(user + 1, order))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));

        // 售后进行中（自动完成暂停）：不能确认收货，展示与执行同一判定
        tx.executeWithoutResult(t ->
                completion.pause(order, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-RCV1", "SYSTEM"));
        assertThat(action.get().enabled()).isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> buyerOrders.confirmReceipt(user, order))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("TRADE_ACTION_NOT_ALLOWED"));
        tx.executeWithoutResult(t ->
                completion.resume(order, com.yuanyuan.trade.api.AutoCompleteHoldReason.AFTERSALE, "AS-RCV1", "SYSTEM"));

        buyerOrders.confirmReceipt(user, order);
        Map<String, Object> row = jdbc.sql(
                        "SELECT status, complete_type, completed_at FROM trade_order WHERE order_no = :o")
                .param("o", order)
                .query()
                .singleRow();
        assertThat(row).containsEntry("status", "COMPLETED").containsEntry("complete_type", "BUYER_CONFIRMED");
        assertThat(row.get("completed_at")).isNotNull();
        assertThat(jdbc.sql(
                                "SELECT operator_type FROM order_log WHERE order_no = :o AND event = 'BUYER_CONFIRM_RECEIPT'")
                        .param("o", order)
                        .query(String.class)
                        .list())
                .containsExactly("BUYER");
        // 幂等：已完成直接返回，不再记日志
        buyerOrders.confirmReceipt(user, order);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_log WHERE order_no = :o AND event = 'BUYER_CONFIRM_RECEIPT'")
                        .param("o", order)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(buyerOrders.detail(user, order).actions())
                .noneMatch(a -> a.code().equals(com.yuanyuan.trade.api.OrderActionCodes.CONFIRM_RECEIPT));

        deleteOrderHidesItFromTheBuyerOnly(user, parent, order);
    }

    /** 买家删除订单（iteration-5 #1057）：售后中拒绝；删除后买家侧列表、计数、详情都没有，客服与导出口径、订单数据仍在。 */
    private void deleteOrderHidesItFromTheBuyerOnly(long user, String parent, String order) {
        com.yuanyuan.common.PageQuery page = new com.yuanyuan.common.PageQuery(1, 10);
        String setAftersale = "UPDATE trade_order SET aftersale_status = :s WHERE order_no = :o";
        jdbc.sql(setAftersale).param("s", "IN_PROGRESS").param("o", order).update();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> buyerOrders.delete(user, order))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("TRADE_ACTION_NOT_ALLOWED"));
        assertThat(buyerOrders.counts(user).aftersaleInProgress()).isEqualTo(1);
        // 处理完的售后仍算在售后页签里，但不算处理中（cn-#130）
        jdbc.sql(setAftersale).param("s", "PARTIAL_REFUNDED").param("o", order).update();
        assertThat(buyerOrders.counts(user).aftersale()).isEqualTo(1);
        assertThat(buyerOrders.counts(user).aftersaleInProgress()).isZero();
        jdbc.sql(setAftersale).param("s", "NONE").param("o", order).update();
        assertThat(buyerOrders
                        .list(user, com.yuanyuan.trade.api.BuyerOrderTab.COMPLETED, page)
                        .items())
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.actions())
                            .anyMatch(a ->
                                    a.code().equals(com.yuanyuan.trade.api.OrderActionCodes.DELETE) && a.enabled());
                    assertThat(c.parentOrderCount()).isEqualTo(1);
                    assertThat(c.parentPayAmount()).isEqualTo(c.payAmount());
                    assertThat(c.cancelRequested()).isFalse();
                });
        assertThat(buyerOrders.deletedOrderNos(user, List.of(order))).isEmpty();

        Instant deletedAt = buyerOrders.delete(user, order).deletedAt();
        assertThat(buyerOrders.delete(user, order).deletedAt()).isEqualTo(deletedAt);

        assertThat(buyerOrders
                        .list(user, com.yuanyuan.trade.api.BuyerOrderTab.ALL, page)
                        .total())
                .isZero();
        assertThat(buyerOrders.counts(user).completed()).isZero();
        assertThat(buyerOrders.subOrderNos(user, parent)).isEmpty();
        assertThat(buyerOrders.deletedOrderNos(user, List.of(order))).containsExactly(order);
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable call :
                List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                        () -> buyerOrders.detail(user, order),
                        () -> buyerOrders.requireNotDeleted(user, order),
                        () -> buyerOrders.rebuy(user, order),
                        () -> buyerOrders.receipt(user, parent))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(call)
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        }
        assertThat(buyerOrders.detailIncludingDeleted(user, order).orderNo()).isEqualTo(order);
        assertThat(buyerOrders.listIncludingDeleted(user, page).total()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_log WHERE order_no = :o AND event = 'BUYER_DELETE'")
                        .param("o", order)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 按父单删除整张卡：先撤回删除标记再删，结果与按子单删除一致；重复删除返回同一结果
        jdbc.sql("UPDATE trade_order SET buyer_deleted_at = NULL WHERE order_no = :o")
                .param("o", order)
                .update();
        for (int i = 0; i < 2; i++) {
            com.yuanyuan.trade.api.BuyerOrderApi.DeletedParentOrderView v = buyerOrders.deleteByParent(user, parent);
            assertThat(v.deletedOrderNos()).containsExactly(order);
            assertThat(v.remainingOrderNos()).isEmpty();
        }
        assertThat(buyerOrders.deletedOrderNos(user, List.of(order))).containsExactly(order);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> buyerOrders.deleteByParent(user + 1, parent))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
    }

    /** 活动详情（§5.11 第 4 条，C4-1b，cn-#41）：公开接口给生效活动的阶梯与中文标签（人民币符号），未生效 404。 */
    @Test
    void promotionDetailIsPublicAndLabelledInChinese() throws Exception {
        String scope = "{\"fulfillmentTypes\":[],\"categoryIds\":[],\"brandIds\":[],\"productIds\":[],\"offerIds\":[],"
                + "\"excludeProductIds\":[],\"excludeOfferIds\":[],\"tagCodes\":[],\"excludeTagCodes\":[],"
                + "\"includeServices\":false,\"subscriptionFirstPeriodOnly\":true}";
        String rules =
                "{\"tiers\":[{\"threshold\":{\"amount\":300,\"currency\":\"CNY\"},\"discount\":{\"amount\":30,\"currency\":\"CNY\"}},"
                        + "{\"threshold\":{\"amount\":150,\"currency\":\"CNY\"},\"discount\":{\"amount\":10,\"currency\":\"CNY\"}}]}";
        for (Object[] row : new Object[][] {{990_501L, "ACTIVE"}, {990_502L, "PAUSED"}}) {
            jdbc.sql(
                            "INSERT INTO promotion (id, seller_id, type, name, scope, rules, include_sale_price, start_at, end_at, currency,"
                                    + " bearer, budget, status, created_by, created_at, updated_at) VALUES (?, 1, 'ORDER_THRESHOLD', '内部名称',"
                                    + " ?, ?, 0, UTC_TIMESTAMP(3) - INTERVAL 1 DAY, NULL, 'CNY', 'SELLER', NULL, ?, 1, UTC_TIMESTAMP(3),"
                                    + " UTC_TIMESTAMP(3))")
                    .params(row[0], scope, rules, row[1])
                    .update();
        }
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> ok = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/promotions/990501"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(ok.body())
                .contains("\"label\":\"满¥150减¥10，满¥300减¥30\"")
                .contains("\"currency\":\"CNY\"")
                .contains("\"allItems\":true")
                .contains("\"qualifyingItemsPath\":\"/search?promotion=990501\"")
                .doesNotContain("内部名称");
        assertThat(ok.headers().firstValue("Cache-Control").orElse("")).contains("max-age=60");
        HttpResponse<String> paused = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/promotions/990502"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(paused.statusCode()).as(paused.body()).isEqualTo(404);
        assertThat(paused.body()).contains("PROMO_PROMOTION_NOT_FOUND");
    }

    /**
     * 站内信中文（cn-#57）：只有手机号的买家解析不到收件人，按站点语言选 zh-CN 模板；INBOX 模板都有 zh-CN 版本。
     */
    @Test
    void inboxMessagesUseChineseTemplatesOnTheChinaSite(
            @Autowired com.yuanyuan.notification.api.NotificationSendApi notifications) {
        long buyer = 990_777L;
        notifications.sendNow(new com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand(
                "cn57-refund",
                "REFUND_ISSUED",
                "INBOX",
                "BUYER",
                buyer,
                null,
                Map.of("orderNo", "S990777", "refundAmount", "¥64.95", "link", "/returns/AS1")));
        Map<String, Object> row = jdbc.sql(
                        "SELECT title, body FROM inbox_message WHERE recipient_type = 'BUYER' AND recipient_id = ?")
                .param(buyer)
                .query()
                .singleRow();
        assertThat(row.get("title")).isEqualTo("退款已发起：¥64.95");
        assertThat((String) row.get("body")).contains("订单 S990777 的退款 ¥64.95 已发起，将原路退回");
        List<String> missing = jdbc.sql(
                        "SELECT DISTINCT e.template_code FROM notification_template e WHERE e.channel = 'INBOX'"
                                + " AND e.status = 'ACTIVE' AND e.locale = 'en-US' AND NOT EXISTS (SELECT 1 FROM notification_template z"
                                + " WHERE z.template_code = e.template_code AND z.channel = 'INBOX' AND z.locale = 'zh-CN' AND z.status = 'ACTIVE')")
                .query(String.class)
                .list();
        assertThat(missing).as("INBOX 模板缺 zh-CN 版本").isEmpty();
    }

    /** 中国仓地址、发货地址与仓到省份时效（C4-2d2，cn-#47）：省市区以区划代码为准，邮编选填；美国地址在中国站被拒。 */
    @Test
    void chinaWarehouseAddressShipFromAndProvinceTransit() {
        var cn = new com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto(
                "文三路 1 号", null, "杭州市", "浙江省", "", "CN", "西湖区", "330106");
        long id = warehouseAdmin.createWarehouse(warehouseCommand("HZ47", cn));
        var view = warehouseAdmin.listWarehouses(1L).stream()
                .filter(w -> w.id() == id)
                .findFirst()
                .orElseThrow();
        assertThat(view.address().state()).isEqualTo("浙江省");
        assertThat(view.address().district()).isEqualTo("西湖区");
        assertThat(view.address().regionCode()).isEqualTo("330106");
        assertThat(view.address().country()).isEqualTo("CN");

        var us = new com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto(
                "1 Main St", null, "Oakland", "CA", "94607", null);
        assertThatThrownBy(() -> warehouseAdmin.createWarehouse(warehouseCommand("HZ48", us)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey())
                                .isEqualTo("COMMON_INVALID_ARGUMENT.inventory.warehouseAddressCn"));
        var usCountry = new com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto(
                "1 Main St", null, "Oakland", "CA", "94607", "US");
        assertThatThrownBy(() -> warehouseAdmin.createWarehouse(warehouseCommand("HZ49", usCountry)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey())
                                .isEqualTo("COMMON_INVALID_ARGUMENT.inventory.warehouseCountryCn"));

        sellerFulfillment.saveShipFrom(
                1L,
                new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ShipFromDto(
                        id, "张三", "远远商贸", "文三路 1 号", null, "杭州市", "西湖区", "浙江省", null, null, "330106", "13800138000"),
                7L);
        var shipFrom = sellerFulfillment.getShipFrom(1L, id).orElseThrow();
        assertThat(shipFrom.country()).isEqualTo("CN");
        assertThat(shipFrom.regionCode()).isEqualTo("330106");
        assertThat(shipFrom.zip()).isEmpty();

        warehouseAdmin.replaceProvinceTransit(
                1L,
                id,
                List.of(
                        new com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto("54", 6),
                        new com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto("33", 1)),
                7L);
        assertThat(warehouseAdmin.listProvinceTransit(1L, id))
                .containsExactly(
                        new com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto("33", 1),
                        new com.yuanyuan.inventory.api.WarehouseAdminApi.ProvinceTransitDto("54", 6));
    }

    private static com.yuanyuan.common.Money cny(String v) {
        return com.yuanyuan.common.Money.of(new java.math.BigDecimal(v), java.util.Currency.getInstance("CNY"));
    }

    /** 门店自提设置（cn-#144）：中国地址、营业时间与发货点入库读回；可清空的字段能清空；不带自提设置的保存不改它；一个发货点只属于一家门店。 */
    @Test
    void chinaStoreKeepsPickupSettings(@Autowired com.yuanyuan.merchant.api.MerchantApi merchants) {
        var hours = new com.yuanyuan.merchant.api.OpeningHours(
                Map.of(
                        java.time.DayOfWeek.MONDAY,
                        List.of(new com.yuanyuan.merchant.api.OpeningHours.Range(
                                java.time.LocalTime.of(9, 0), java.time.LocalTime.of(18, 0)))),
                java.util.Set.of(java.time.LocalDate.parse("2027-02-06")));
        long warehouse = 990144L;
        var on = new com.yuanyuan.merchant.api.MerchantApi.PickupSettings(
                hours,
                null,
                warehouse,
                true,
                true,
                90,
                "进门左手边货架",
                null,
                null,
                new com.yuanyuan.merchant.api.MerchantApi.StorePlace(
                        new java.math.BigDecimal("119.978"),
                        new java.math.BigDecimal("30.247"),
                        List.of("product/2026/12/1.jpg")));
        var saved = merchants.saveStore(storeCommand(null, null, "0571-88888888", on));
        assertThat(saved.displayAddress()).isEqualTo("浙江省杭州市余杭区文一西路 1 号");
        assertThat(merchants.getStores(List.of(saved.id())).getFirst().pickup()).isEqualTo(on);

        var renamed = merchants.saveStore(storeCommand(saved.id(), saved.version(), "0571-1", null));
        assertThat(renamed.pickup()).isEqualTo(on);
        assertThat(renamed.phone()).isEqualTo("0571-1");

        assertThatThrownBy(() -> merchants.saveStore(storeCommand(null, null, "0571-2", on)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey())
                                .isEqualTo("COMMON_INVALID_ARGUMENT.merchant.storeWarehouseTaken"));

        // 即时配送设置（cn-#170）：入库读回；不带它的保存不改它
        var instant = new com.yuanyuan.merchant.api.MerchantApi.InstantSettings(
                true,
                List.of(
                        new com.yuanyuan.merchant.api.MerchantApi.InstantTier(3000, cny("5")),
                        new com.yuanyuan.merchant.api.MerchantApi.InstantTier(8000, cny("8.50"))),
                cny("30"),
                20);
        var c = storeCommand(saved.id(), renamed.version(), "0571-1", on);
        renamed = merchants.saveStore(new com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand(
                c.id(),
                c.sellerId(),
                c.name(),
                c.address(),
                c.city(),
                c.state(),
                c.zip(),
                c.timezone(),
                c.status(),
                c.expectedVersion(),
                c.district(),
                c.regionCode(),
                c.phone(),
                c.pickup(),
                instant));
        assertThat(merchants.getStores(List.of(saved.id())).getFirst().instant())
                .isEqualTo(instant);
        renamed = merchants.saveStore(storeCommand(saved.id(), renamed.version(), "0571-1", null));
        assertThat(renamed.instant()).isEqualTo(instant);

        var off = com.yuanyuan.merchant.api.MerchantApi.PickupSettings.off();
        var cleared = merchants.saveStore(storeCommand(saved.id(), renamed.version(), null, off));
        assertThat(cleared.pickup()).isEqualTo(off);
        assertThat(cleared.phone()).isNull();
    }

    /**
     * 到店自提结算与落单（cn-#144）：总开关关时不出现；门店发货点不够不能选；选了以后运费为 0、不要收货地址但要取货人、只在门店发货点锁库存；
     * 切回快递恢复原样；落单记门店、收货快照是取货人加门店地址且不带地址哈希。
     */
    @Test
    void pickupCheckoutLocksTheStoreWarehouseAndNeedsAContact(
            @Autowired com.yuanyuan.merchant.api.MerchantApi merchants,
            @Autowired com.yuanyuan.trade.api.CheckoutApi checkout,
            @Autowired com.yuanyuan.product.api.CatalogAdminApi catalog,
            @Autowired com.yuanyuan.product.api.OfferSellerApi offers,
            @Autowired com.yuanyuan.product.api.PriceSellerApi prices,
            @Autowired com.yuanyuan.product.api.EntityTagApi tags)
            throws Exception {
        long user = 97_501L;
        jdbc.sql("INSERT INTO `user` (id, phone, register_source, created_at, updated_at)"
                        + " VALUES (:u, '+8613800975010', 'SMS', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .param("u", user)
                .update();
        var rates = configAdmin.listConfigs().stream()
                .filter(c -> c.key().equals("tax.cn-inclusive.rates"))
                .findFirst()
                .orElseThrow();
        configAdmin.updateConfig(new com.yuanyuan.config.api.ConfigAdminApi.UpdateConfigCommand(
                rates.key(), "1090511010000000000=0.13,SHIPPING=0.09", rates.version(), 1L));

        // 商品：只在默认仓（20 件）与门店发货点（1 件）有货
        long offer = pickupOffer(catalog, offers, prices);
        long storeWarehouse = 97_502L;
        jdbc.sql(
                        "INSERT INTO warehouse (id, seller_id, code, name, type, operator_type, country, state, city, postal_code,"
                                + " address_line1, timezone, cutoff_time, handling_days, capabilities, priority, is_default, status,"
                                + " created_at, updated_at) VALUES (:w, 1, 'YH1', '余杭店', 'SELF_OPERATED', 'PLATFORM', 'CN',"
                                + " '浙江省', '杭州市', '310000', '文一西路 1 号', 'Asia/Shanghai', '23:59:59', 1, '[]', 1, 0,"
                                + " 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .param("w", storeWarehouse)
                .update();
        jdbc.sql("UPDATE stock SET available = 20, in_stock = 1 WHERE offer_id = :o AND warehouse_id = 1")
                .param("o", offer)
                .update();
        jdbc.sql("INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed,"
                        + " defective, safety_stock, in_stock, version, created_at, updated_at) SELECT 97503, 1, offer_id,"
                        + " product_id, :w, 1, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3) FROM stock"
                        + " WHERE offer_id = :o AND warehouse_id = 1")
                .param("w", storeWarehouse)
                .param("o", offer)
                .update();
        Map<java.time.DayOfWeek, List<com.yuanyuan.merchant.api.OpeningHours.Range>> week =
                new java.util.EnumMap<>(java.time.DayOfWeek.class);
        for (var d : java.time.DayOfWeek.values()) {
            week.put(
                    d,
                    List.of(new com.yuanyuan.merchant.api.OpeningHours.Range(
                            java.time.LocalTime.of(9, 0), java.time.LocalTime.of(21, 0))));
        }
        var pickupSettings = new com.yuanyuan.merchant.api.MerchantApi.PickupSettings(
                new com.yuanyuan.merchant.api.OpeningHours(week, java.util.Set.of()),
                null,
                storeWarehouse,
                true,
                true,
                30,
                null,
                null,
                null,
                new com.yuanyuan.merchant.api.MerchantApi.StorePlace(
                        new java.math.BigDecimal("119.978"),
                        new java.math.BigDecimal("30.247"),
                        List.of("product/2026/12/9.jpg")));

        java.util.function.IntFunction<com.yuanyuan.trade.api.CheckoutApi.CheckoutResult> buy =
                n -> checkout.createSession(new com.yuanyuan.trade.api.CheckoutApi.CreateSessionCommand(
                        user,
                        com.yuanyuan.trade.api.CheckoutSource.BUY_NOW,
                        List.of(),
                        List.of(new com.yuanyuan.trade.api.CheckoutApi.BuyNowLine(
                                offer, null, List.of(), com.yuanyuan.common.Quantity.of(String.valueOf(n)), Map.of())),
                        null,
                        null,
                        "dev-pickup",
                        "127.0.0.1"));
        java.util.function.BiFunction<
                        com.yuanyuan.trade.api.CheckoutApi.CheckoutResult,
                        com.yuanyuan.trade.api.CheckoutAction,
                        com.yuanyuan.trade.api.CheckoutApi.CheckoutResult>
                act = (r, a) -> checkout.applyActions(new com.yuanyuan.trade.api.CheckoutApi.ApplyActionsCommand(
                user, r.sid(), r.version(), List.of(a), 1, "dev-pickup", "127.0.0.1"));
        var first = instantCheckoutChargesByDistance(user, merchants, pickupSettings, checkout, buy, act);
        var store = merchants.saveStore(storeCommand(first.id(), first.version(), "0571-3", pickupSettings));
        var toPickup = new com.yuanyuan.trade.api.CheckoutAction.SetFulfillMode("PICKUP", store.id());

        assertThat(buy.apply(1).pickup()).as("flag off").isNull();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'fulfillment.pickup'")
                .update();
        featureFlags.invalidate();
        try {
            var two = buy.apply(2);
            assertThat(two.pickup().reason()).isEqualTo("STOCK_SHORT");
            assertThat(two.pickup().shortLineKeys()).hasSize(1);
            assertThatThrownBy(() -> act.apply(two, toPickup))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CHECKOUT_ACTION_INVALID"));

            var delivery = buy.apply(1);
            assertThat(delivery.pickup().selected()).isFalse();
            assertThat(delivery.pickup().reason()).isNull();
            assertThat(delivery.pickup().selfService()).isTrue();
            // 门店地图位置与照片随门店资料给买家（cn-#151）
            var place = delivery.pickup().store().place();
            assertThat(place.longitude() + "," + place.latitude()).isEqualTo("119.978000,30.247000");
            assertThat(place.photos()).singleElement().asString().endsWith("product/2026/12/9.jpg");
            assertThat(delivery.warnings()).anyMatch(w -> w.code().equals("ADDRESS_REQUIRED"));

            // 商品打了“不支持自提”标签：不能选；撤标后恢复
            tags.tag(new com.yuanyuan.product.api.EntityTagApi.TagCommand(
                    "OFFER", offer, "plat.no_pickup", "", "OPS", "test", null, 1L));
            var excluded = buy.apply(1);
            assertThat(excluded.pickup().reason()).isEqualTo("ITEM_EXCLUDED");
            assertThat(excluded.pickup().shortLineKeys()).hasSize(1);
            tags.untag(new com.yuanyuan.product.api.EntityTagApi.UntagCommand("OFFER", offer, "plat.no_pickup", 1L));

            var picked = act.apply(delivery, toPickup);
            assertThat(picked.groups()).singleElement().satisfies(g -> {
                assertThat(g.shippingMethod()).isEqualTo("PICKUP");
                assertThat(g.shippingMethodOptions()).isEmpty();
                assertThat(g.deliveryEstimate()).isNull();
            });
            assertThat(picked.price().freight().isZero()).isTrue();
            // 群选提交前按会话现在的选择检查配送方式（cn-#169）；别人的会话、不存在的会话为空
            assertThat(checkout.fulfillMode(user, picked.sid())).contains("PICKUP");
            assertThat(checkout.fulfillMode(user + 1, picked.sid())).isEmpty();
            assertThat(checkout.fulfillMode(user, "nosuchsid")).isEmpty();
            assertThat(picked.warnings())
                    .extracting(com.yuanyuan.pricing.core.PriceWarning::code)
                    .contains("PICKUP_CONTACT_REQUIRED")
                    .doesNotContain("ADDRESS_REQUIRED", "UNDELIVERABLE");

            // 切回快递与原来一样
            var back = act.apply(picked, new com.yuanyuan.trade.api.CheckoutAction.SetFulfillMode("DELIVERY", null));
            assertThat(back.groups().getFirst().shippingMethod()).isEqualTo("STANDARD");
            assertThat(checkout.fulfillMode(user, back.sid())).contains("DELIVERY");
            assertThat(back.groups().getFirst().groupKey())
                    .isEqualTo(delivery.groups().getFirst().groupKey());

            var ready = act.apply(
                    act.apply(back, toPickup),
                    new com.yuanyuan.trade.api.CheckoutAction.SetPickupContact("李四", "138 0097 5011"));
            assertThat(ready.pickup().contactName()).isEqualTo("李四");
            assertThat(ready.warnings()).noneMatch(com.yuanyuan.pricing.core.PriceWarning::blocking);
            var terms = new java.util.concurrent.atomic.AtomicReference<>(
                    List.of(com.yuanyuan.trade.api.CheckoutApi.PICKUP_TERMS));
            java.util.function.Function<
                            com.yuanyuan.trade.api.CheckoutApi.CheckoutResult,
                            com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView>
                    submit = r -> checkout.submit(new com.yuanyuan.trade.api.CheckoutApi.SubmitOrderCommand(
                    user,
                    r.sid(),
                    r.version(),
                    r.submitToken(),
                    r.price().payAmount(),
                    terms.get(),
                    null,
                    false,
                    null,
                    "dev-pickup",
                    "127.0.0.1",
                    null));
            // 选好以后门店停用：提交被拒，不改成快递发货；恢复后可以下单
            var stopped = merchants.saveStore(new com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand(
                    store.id(),
                    1L,
                    "余杭店",
                    "文一西路 1 号",
                    "杭州市",
                    "浙江省",
                    null,
                    null,
                    "DISABLED",
                    store.version(),
                    "余杭区",
                    "330110",
                    "0571-3",
                    null));
            assertThatThrownBy(() -> submit.apply(ready))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isIn("TRADE_SUBMIT_BLOCKED", "TRADE_PRICE_CHANGED"));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM trade_order WHERE user_id = :u AND ship_mode = 'PICKUP'")
                            .param("u", user)
                            .query(Long.class)
                            .single())
                    .isZero();
            merchants.saveStore(storeCommand(store.id(), stopped.version(), "0571-3", null));
            // 没有同意“逾期未取不退款”：提交被拒；同意后可以下单，并随订单保存
            terms.set(List.of());
            assertThatThrownBy(() -> submit.apply(checkout.getSession(user, ready.sid())))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("TRADE_PICKUP_TERMS_REQUIRED"));
            terms.set(List.of(com.yuanyuan.trade.api.CheckoutApi.PICKUP_TERMS));
            var placed = submit.apply(checkout.getSession(user, ready.sid()));
            assertThat(jdbc.sql(
                                    "SELECT JSON_UNQUOTE(JSON_EXTRACT(ext_attrs, '$.\"plat.pickup_terms\"')) FROM trade_order"
                                            + " WHERE parent_order_no = :p")
                            .param("p", placed.parentOrderNo())
                            .query(String.class)
                            .single())
                    .isEqualTo("PICKUP_NO_REFUND_V2");
            Map<String, Object> row = jdbc.sql("SELECT ship_mode, shipping_method, warehouse_id, pickup_store_id,"
                            + " pickup_store_name, freight_amount, receiver_snapshot FROM trade_order"
                            + " WHERE parent_order_no = :p")
                    .param("p", placed.parentOrderNo())
                    .query()
                    .singleRow();
            assertThat(row)
                    .containsEntry("ship_mode", "PICKUP")
                    .containsEntry("shipping_method", "PICKUP")
                    .containsEntry("warehouse_id", storeWarehouse)
                    .containsEntry("pickup_store_id", store.id())
                    .containsEntry("pickup_store_name", "余杭店");
            assertThat(String.valueOf(row.get("receiver_snapshot"))).contains("李四", "文一西路 1 号");
            assertThat(jdbc.sql("SELECT locked FROM stock WHERE offer_id = :o AND warehouse_id = :w")
                            .param("o", offer)
                            .param("w", storeWarehouse)
                            .query(java.math.BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("1");

            // 门店那一件已被占：默认仓还有货，也不能再自提
            assertThat(buy.apply(1).pickup().reason()).isEqualTo("STOCK_SHORT");

            // 付款后的备货、交货、退款（P3）；每次先给门店补一件货，走真实结算与微信支付桩
            var beforePay = new java.util.concurrent.atomic.AtomicReference<Runnable>(() -> {});
            java.util.function.Supplier<String> paid = () -> {
                jdbc.sql("UPDATE stock SET available = available + 1, in_stock = 1 WHERE offer_id = :o"
                                + " AND warehouse_id = :w")
                        .param("o", offer)
                        .param("w", storeWarehouse)
                        .update();
                var chosen = act.apply(
                        act.apply(buy.apply(1), toPickup),
                        new com.yuanyuan.trade.api.CheckoutAction.SetPickupContact("李四", "13800975011"));
                String parent = submit.apply(chosen).parentOrderNo();
                beforePay.getAndSet(() -> {}).run();
                return payForPickup(user, parent, chosen.price().payAmount());
            };
            pickupIsPreparedHandedOverOrRefunded(user, offer, storeWarehouse, store.id(), paid);
            pickupKeepsWorkingAfterTheStoreChanges(store.id(), paid, beforePay);
            pickupDeskOverHttp(store.id(), paid);
            buyerPicksUpWithCodeOrScan(user, store.id(), paid);
            pickupLocksCancellationAndClosesUncollected(user, offer, storeWarehouse, store.id(), paid);
            freshProduceIsRefundOnlyWithinHours(user, offer, store.id(), catalog, offers, buy, paid);
            // 生鲜只能到店自提（cn-#147）：没选自提时提交被拦，选了以后不能换回快递；自提关着时直接写明不能买
            var fresh = buy.apply(1);
            assertThat(fresh.pickup().pickupOnly()).isTrue();
            assertThat(fresh.warnings()).anyMatch(w -> w.code().equals("PICKUP_ONLY") && w.blocking());
            jdbc.sql("UPDATE stock SET available = available + 1, in_stock = 1 WHERE offer_id = :o"
                            + " AND warehouse_id = :w")
                    .param("o", offer)
                    .param("w", storeWarehouse)
                    .update();
            var chosenFresh = act.apply(buy.apply(1), toPickup);
            assertThat(chosenFresh.warnings()).noneMatch(w -> w.code().equals("PICKUP_ONLY"));
            assertThatThrownBy(() -> act.apply(
                            chosenFresh, new com.yuanyuan.trade.api.CheckoutAction.SetFulfillMode("DELIVERY", null)))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CHECKOUT_ACTION_INVALID"));
            jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'fulfillment.pickup'")
                    .update();
            featureFlags.invalidate();
            assertThat(buy.apply(1).warnings()).anyMatch(w -> w.code().equals("PICKUP_ONLY") && w.blocking());
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'fulfillment.pickup'")
                    .update();
            featureFlags.invalidate();
        }
    }

    /** 付款并等履约建好自提单；返回发货单号。 */
    /** 自提单不能被打快递面单：没有自动打单时间，批量打单也不生成包裹。 */
    private void noCarrierLabel(String deliveryNo) {
        assertThat(jdbc.sql("SELECT COUNT(*) FROM delivery_order WHERE delivery_no = :d AND auto_label_at IS NULL")
                        .param("d", deliveryNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        sellerFulfillment.batchCreateLabels(new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.BatchLabelCommand(
                1L, List.of(deliveryNo), List.of(), 7L));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM package WHERE biz_no = :d")
                        .param("d", deliveryNo)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** 付款前或待取货时门店改了设置：备好后加停业日会顺延；关闭自提、清空营业时间并停用门店，已下的单照常备货与交货。 */
    private void pickupKeepsWorkingAfterTheStoreChanges(
            long store,
            java.util.function.Supplier<String> paid,
            java.util.concurrent.atomic.AtomicReference<Runnable> beforePay) {
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.PickupDeskApi.class);
        java.util.function.Function<String, com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand> cmd =
                no -> new com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand(1L, no, 7L);
        Map<String, Object> was = jdbc.sql(
                        "SELECT business_hours, staffed_hours, pickup_enabled, status FROM store" + " WHERE id = :s")
                .param("s", store)
                .query()
                .singleRow();

        String closing = paid.get();
        desk.markReady(cmd.apply(closing), 1, null);
        // 保留期本来刚到；之后三天临时停业，应顺延而不是提醒或退款
        var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        jdbc.sql("UPDATE store SET business_hours = JSON_SET(business_hours, '$.closedDates', CAST(:c AS JSON))"
                        + " WHERE id = :s")
                .param(
                        "c",
                        java.util.stream.IntStream.rangeClosed(-3, 3)
                                .mapToObj(i -> "\"" + today.plusDays(i) + "\"")
                                .collect(java.util.stream.Collectors.joining(",", "[", "]")))
                .param("s", store)
                .update();
        jdbc.sql("UPDATE pickup_order SET hold_from = UTC_TIMESTAMP(3) - INTERVAL 1 DAY,"
                        + " hold_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE delivery_no = :d")
                .param("d", closing)
                .update();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(desk, "scan", 50);
        assertThat(pickupRow(closing))
                .containsEntry("reminded_at", null)
                .containsEntry("expire_pending_at", null)
                .containsEntry("refund_requested_at", null);
        assertThat((java.time.LocalDateTime) pickupRow(closing).get("hold_until"))
                .isAfter(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(3));

        beforePay.set(() -> jdbc.sql("UPDATE store SET business_hours = NULL, staffed_hours = NULL,"
                        + " pickup_enabled = 0, status = 'DISABLED' WHERE id = :s")
                .param("s", store)
                .update());
        String orphan = paid.get();
        assertThat(pickupRow(orphan).get("expected_ready_at")).isNull();
        assertThat(desk.markReady(cmd.apply(orphan), 1, null).holdUntil())
                .isAfter(Instant.now().plus(java.time.Duration.ofHours(23)));
        for (String no : List.of(closing, orphan)) {
            desk.handOver(
                    new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(1L, no, store, "STAFF_CODE", 7L, null));
            assertThat(pickupRow(no)).containsEntry("status", "DELIVERED");
        }
        jdbc.sql("UPDATE store SET business_hours = :b, staffed_hours = :f, pickup_enabled = :p, status = :st"
                        + " WHERE id = :s")
                .param("b", was.get("business_hours"))
                .param("f", was.get("staffed_hours"))
                .param("p", was.get("pickup_enabled"))
                .param("st", was.get("status"))
                .param("s", store)
                .update();
    }

    /** 后台登录后的会话：绑定二次验证只能做一次，同一用例里共用。 */
    private HttpClient staff;

    private CookieManager staffCookies;

    private void signInStaff() throws Exception {
        if (staff != null) {
            return;
        }
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient admin = browser(cookies);
        var first = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(post(
                                admin,
                                cookies,
                                "/api/admin/v1/auth/login",
                                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}")
                        .body());
        String totp = (String) Class.forName("com.yuanyuan.user.domain.Totp")
                .getMethod("code", String.class, long.class)
                .invoke(null, first.get("totpSecret").asString(), Instant.now().getEpochSecond() / 30);
        HttpResponse<String> enrolled = post(
                admin,
                cookies,
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\"" + totp + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        staff = admin;
        staffCookies = cookies;
    }

    /** 后台接口：未登录拒绝；各页签（含空）能打开；按订单号与取货号能搜到；备好留操作日志；备货超时进待办。 */
    private void pickupDeskOverHttp(long store, java.util.function.Supplier<String> paid) throws Exception {
        String desk = "/api/admin/v1/fulfillment/pickups";
        assertThat(getPath(browser(new CookieManager()), desk).statusCode()).isEqualTo(401);
        signInStaff();
        HttpClient admin = staff;
        CookieManager cookies = staffCookies;

        String no = paid.get();
        String order = String.valueOf(pickupRow(no).get("order_no"));
        jdbc.sql(
                        "UPDATE pickup_order SET expected_ready_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE delivery_no = :d")
                .param("d", no)
                .update();
        // 自提单只能从买家选的门店出货：不能改派
        HttpResponse<String> moved = post(
                admin,
                cookies,
                "/api/admin/v1/inventory/allocations/reallocate",
                "{\"requestId\":\"re-pickup\",\"orderNo\":\"" + order + "\",\"itemId\":\"1\",\"toWarehouseId\":\"1\"}");
        assertThat(moved.body()).contains("FUL_PICKUP_NOT_ALLOWED");
        assertThat(fulfillmentTodo("PICKUP_PREP_OVERDUE")).isEqualTo(1L);
        assertThat(fulfillmentTodo("PICKUP_TO_PREPARE")).isEqualTo(1L);
        assertThat(fulfillmentTodo("PICKUP_TO_CONFIRM")).isZero();
        java.util.function.Function<String, String> get = q -> {
            try {
                HttpResponse<String> r = getPath(admin, desk + q);
                assertThat(r.statusCode()).as(q + " " + r.body()).isEqualTo(200);
                return r.body();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        assertThat(get.apply("/stores")).contains("余杭店");
        assertThat(get.apply("?tab=PREPARING&storeId=" + store)).contains(no);
        assertThat(get.apply("?tab=READY")).doesNotContain(no);
        assertThat(get.apply("?tab=TO_CONFIRM")).contains("\"total\":0");
        assertThat(get.apply("?tab=DONE")).contains("余杭店").doesNotContain(no);
        HttpResponse<String> ready = post(admin, cookies, desk + "/" + no + "/ready", "{\"packageCount\":1}");
        assertThat(ready.statusCode()).as(ready.body()).isEqualTo(200);
        assertThat(ready.body()).contains("/pickup/");
        String pickupNo = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(ready.body())
                .get("pickupNo")
                .asString();
        assertThat(get.apply("?tab=ALL&keyword=" + order)).contains(no).doesNotContain("13800975011");
        assertThat(get.apply("?tab=READY&keyword=" + pickupNo)).contains(no);
        // 店员要打电话催领：点开才给完整号码，并记审计（不含号码）；不存在的、已交货的单不给
        HttpResponse<String> contact = post(admin, cookies, desk + "/" + no + "/contact/reveal", "{}");
        assertThat(contact.statusCode()).as(contact.body()).isEqualTo(200);
        assertThat(contact.body()).contains("13800975011", "李四");
        eventually(() -> assertThat(getPath(admin, "/api/admin/v1/system/audit-logs?action=fulfillment:pickup:contact")
                        .body())
                .contains(no)
                .doesNotContain("13800975011"));
        assertThat(post(admin, cookies, desk + "/NOPE/contact/reveal", "{}").body())
                .contains("FUL_PICKUP_NOT_FOUND");
        String handed = jdbc.sql("SELECT delivery_no FROM pickup_order WHERE handed_over_at IS NOT NULL LIMIT 1")
                .query(String.class)
                .single();
        assertThat(post(admin, cookies, desk + "/" + handed + "/contact/reveal", "{}")
                        .body())
                .contains("FUL_PICKUP_NOT_ALLOWED")
                .doesNotContain("13800975011");
        eventually(() -> assertThat(getPath(admin, "/api/admin/v1/system/audit-logs?action=fulfillment:pickup:ready")
                        .body())
                .contains(no));
    }

    /** 买家侧（P4）：订单页的自提信息与取货码、扫标签自助取走、别人的包裹、各种不能自助的原因、通知与退货地址。 */
    private void buyerPicksUpWithCodeOrScan(long user, long store, java.util.function.Supplier<String> paid)
            throws Exception {
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.PickupDeskApi.class);
        var pickups = applicationContext.getBean(com.yuanyuan.fulfillment.api.BuyerPickupApi.class);
        java.util.function.Function<String, com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand> cmd =
                n -> new com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand(1L, n, 7L);
        java.util.function.BiConsumer<org.assertj.core.api.ThrowableAssert.ThrowingCallable, String> refused =
                (call, key) -> assertThatThrownBy(call)
                        .isInstanceOfSatisfying(
                                com.yuanyuan.common.BizException.class,
                                e -> assertThat(e.messageKey()).isEqualTo(key));
        java.util.function.BiConsumer<String, Object> setStore =
                (col, v) -> jdbc.sql("UPDATE store SET " + col + " = :v WHERE id = :s")
                        .param("v", v)
                        .param("s", store)
                        .update();
        java.util.function.Function<String, List<String>> inboxTitles = order -> jdbc.sql(
                        "SELECT title FROM inbox_message WHERE recipient_type = 'BUYER' AND recipient_id = :u AND CONCAT(title, link) LIKE :o")
                .param("u", user)
                .param("o", "%" + order + "%")
                .query(String.class)
                .list();
        Map<java.time.DayOfWeek, List<com.yuanyuan.merchant.api.OpeningHours.Range>> always =
                new java.util.EnumMap<>(java.time.DayOfWeek.class);
        for (var d : java.time.DayOfWeek.values()) {
            always.put(
                    d,
                    List.of(new com.yuanyuan.merchant.api.OpeningHours.Range(
                            java.time.LocalTime.MIN, java.time.LocalTime.MAX)));
        }
        String allDay = com.yuanyuan.merchant.infrastructure.OpeningHoursJson.write(
                new com.yuanyuan.merchant.api.OpeningHours(always, java.util.Set.of()));
        Object hours = jdbc.sql("SELECT business_hours FROM store WHERE id = :s")
                .param("s", store)
                .query(String.class)
                .single();

        String no = paid.get();
        String order = String.valueOf(pickupRow(no).get("order_no"));

        // ---- 备货中：看得到门店，拿不到取货码；订单动作没有改地址、物流与确认收货
        var preparing = pickups.info(user, order, store);
        assertThat(preparing.status()).isEqualTo("PENDING_PICKUP_PREP");
        assertThat(preparing.storeName()).isEqualTo("余杭店");
        assertThat(preparing.storeAddress()).contains("文一西路 1 号");
        assertThat(preparing.pickupNo()).isNull();
        assertThat(preparing.cancelNeedsStoreCheck()).isFalse();
        assertThat(pickups.info(user + 1, order, store).status()).isNull();
        refused.accept(() -> pickups.code(user, order), "FUL_PICKUP_NOT_ALLOWED.notReady");
        refused.accept(() -> pickups.code(user + 1, order), "FUL_PICKUP_NOT_FOUND");
        var waiting = buyerOrders.detail(user, order);
        assertThat(waiting.pickupStoreId()).isEqualTo(store);
        assertThat(waiting.statusText()).isEqualTo("待自提");
        assertThat(waiting.actions())
                .extracting(com.yuanyuan.trade.api.ActionView::code)
                .contains("CANCEL_AFTER_PAY")
                .doesNotContain("MODIFY_ADDRESS", "VIEW_LOGISTICS", "CONFIRM_RECEIPT");

        // ---- 备好：站内信不带取货码；取货码与后台核对的是同一个
        String token = desk.markReady(cmd.apply(no), 1, null).token();
        eventually(() -> assertThat(inboxTitles.apply(order)).contains("订单 " + order + " 可以取货了"));
        var code = pickups.code(user, order);
        assertThat(code.code()).matches("\\d{8}");
        assertThat(code.expiresAt()).isAfter(Instant.now());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE CONCAT(title, body) LIKE :c")
                        .param("c", "%" + code.code() + "%")
                        .query(Long.class)
                        .single())
                .isZero();
        CookieManager jar = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = browser(jar);
        assertThat(getPath(http, "/api/buyer/v1/orders/" + order + "/pickup-code")
                        .statusCode())
                .isEqualTo(401);
        assertThat(getPath(http, "/api/buyer/v1/pickups/" + token).statusCode()).isEqualTo(401);
        SMS.clear();
        String challenge = field(
                post(http, jar, "/api/buyer/v1/auth/otp/send", "{\"phone\":\"13800975010\"}")
                        .body(),
                "challengeId");
        HttpResponse<String> in = post(
                http,
                jar,
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challenge + "\",\"phone\":\"13800975010\",\"code\":\"" + lastSmsCode() + "\"}");
        assertThat(in.statusCode()).as(in.body()).isEqualTo(200);
        assertThat(getPath(http, "/api/buyer/v1/orders/" + order).body())
                .contains("\"status\":\"READY_FOR_PICKUP\"")
                .contains("余杭店")
                .doesNotContain(code.code());
        HttpResponse<String> overHttp = getPath(http, "/api/buyer/v1/orders/" + order + "/pickup-code");
        assertThat(overHttp.body()).contains("\"code\":\"" + code.code() + "\"");
        assertThat(overHttp.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(getPath(http, "/api/buyer/v1/pickups/" + token).body()).contains("\"orderNo\":\"" + order + "\"");
        assertThat(getPath(http, "/api/buyer/v1/pickups/nope").statusCode()).isEqualTo(404);
        assertThat(desk.lookup(new com.yuanyuan.fulfillment.api.PickupDeskApi.PickupLookup(
                                1L, store, code.token(), null, null))
                        .deliveryNo())
                .isEqualTo(no);

        // ---- 扫标签：别人的、失效的标签都不给信息；不能自助时说明原因，也不能硬确认
        refused.accept(() -> pickups.scan(user + 1, token), "FUL_PICKUP_NOT_YOURS");
        refused.accept(() -> pickups.confirm(user + 1, token, "web"), "FUL_PICKUP_NOT_YOURS");
        refused.accept(() -> pickups.scan(user, "nope"), "FUL_PICKUP_LABEL_INVALID");
        Object selfWas = jdbc.sql("SELECT self_pickup_enabled FROM store WHERE id = :s")
                .param("s", store)
                .query(Boolean.class)
                .single();
        try {
            setStore.accept("self_pickup_enabled", false);
            assertThat(pickups.scan(user, token).block()).isEqualTo("SELF_OFF");
            refused.accept(() -> pickups.confirm(user, token, "web"), "FUL_PICKUP_NOT_ALLOWED.self.SELF_OFF");
            setStore.accept("self_pickup_enabled", true);
            setConfig("fulfillment.pickup.self-max-amount", "0.01");
            assertThat(pickups.scan(user, token).block()).isEqualTo("OVER_LIMIT");
            // 超过自助上限的订单，备好后取消同样要等店员确认（按门店判定，与金额无关）
            assertThat(pickups.info(user, order, store))
                    .satisfies(i -> assertThat(i.selfService()).isFalse())
                    .satisfies(i -> assertThat(i.cancelNeedsStoreCheck()).isTrue());
            setConfig("fulfillment.pickup.self-max-amount", "500");
            setStore.accept("business_hours", null);
            assertThat(pickups.scan(user, token).block()).isEqualTo("STORE_CLOSED");
            refused.accept(() -> pickups.confirm(user, token, "web"), "FUL_PICKUP_NOT_ALLOWED.self.STORE_CLOSED");
            assertThat(pickupRow(no)).containsEntry("status", "READY_FOR_PICKUP");

            // ---- 可以自助：查看不出库，确认后出库并完成交货，重复确认结果相同
            setStore.accept("business_hours", allDay);
            var seen = pickups.scan(user, token);
            assertThat(seen.block()).isNull();
            assertThat(seen.pickedUpAt()).isNull();
            assertThat(seen.items()).hasSize(1);
            assertThat(pickupRow(no)).containsEntry("status", "READY_FOR_PICKUP");
            // 微信内置浏览器的标识很长，不能因此取不了货
            HttpResponse<String> taken = http.send(
                    HttpRequest.newBuilder(uri("/api/buyer/v1/pickups/" + token + "/confirm"))
                            .header("Content-Type", "application/json")
                            .header("User-Agent", "Mozilla/5.0 MicroMessenger/8.0.50 " + "x".repeat(330))
                            .header(
                                    "X-XSRF-TOKEN",
                                    jar.getCookieStore().getCookies().stream()
                                            .filter(c -> c.getName().equals("XSRF-TOKEN"))
                                            .findFirst()
                                            .orElseThrow()
                                            .getValue())
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(taken.statusCode()).as(taken.body()).isEqualTo(200);
            assertThat(taken.body()).contains("\"pickedUpAt\":\"");
            assertThat(String.valueOf(pickupRow(no).get("handed_note"))).contains("MicroMessenger");
            var done = pickups.scan(user, token);
            assertThat(done.pickedUpAt()).isNotNull();
            assertThat(pickups.confirm(user, token, "web test").pickedUpAt()).isEqualTo(done.pickedUpAt());
            assertThat(pickupRow(no)).containsEntry("status", "DELIVERED").containsEntry("handed_method", "SELF_SCAN");
        } finally {
            setConfig("fulfillment.pickup.self-max-amount", "500");
            setStore.accept("self_pickup_enabled", selfWas);
            setStore.accept("business_hours", hours);
        }
        refused.accept(() -> pickups.code(user, order), "FUL_PICKUP_NOT_ALLOWED.notReady");
        eventually(
                () -> assertThat(buyerOrders.detail(user, order).statusText()).isEqualTo("已取货"));
        assertThat(buyerOrders.detail(user, order).actions())
                .extracting(com.yuanyuan.trade.api.ActionView::code)
                .doesNotContain("VIEW_LOGISTICS", "CONFIRM_RECEIPT");
        eventually(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE COMPLETION_DATE IS NULL"
                                + " AND SERIALIZED_EVENT LIKE :o")
                        .param("o", "%" + order + "%")
                        .query(Long.class)
                        .single())
                .isZero());
        // 前面的流程里有过到期提醒、逾期未取与无法备货：各有一封站内信（设计 24 页 §5.7）
        eventually(() -> assertThat(jdbc.sql("SELECT title FROM inbox_message WHERE recipient_id = :u")
                        .param("u", user)
                        .query(String.class)
                        .list())
                .anyMatch(t -> t.endsWith("快到最晚取货时间"))
                .anyMatch(t -> t.endsWith("已过取货时间"))
                .anyMatch(t -> t.endsWith("已由门店取消")));
        // 只有“可以取货了”与付款确认，没有“已发货”“已签收”
        assertThat(inboxTitles.apply(order))
                .isNotEmpty()
                .noneMatch(t -> t.contains("发货") || t.contains("签收") || t.contains("送达"));

        // ---- 退货：不提供补发；快递上门取件要另选地址，寄件人是买家填的地址而不是门店
        var aftersales = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleBuyerApi.class);
        long item = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = :o")
                .param("o", order)
                .query(Long.class)
                .single();
        var can = aftersales.checkEligibility(
                new com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityQuery(user, order, item));
        assertThat(can.pickupAddressRequired()).isTrue();
        assertThat(can.allowedTypes())
                .contains(com.yuanyuan.aftersale.api.AftersaleType.RETURN_REFUND)
                .doesNotContain(com.yuanyuan.aftersale.api.AftersaleType.RESHIP);
        java.util.function.BiFunction<
                        com.yuanyuan.aftersale.api.AftersaleType,
                        com.yuanyuan.aftersale.api.AftersaleBuyerApi.RedeliveryAddress,
                        com.yuanyuan.aftersale.api.AftersaleBuyerApi.ApplyAftersaleCommand>
                ask = (type, from) -> new com.yuanyuan.aftersale.api.AftersaleBuyerApi.ApplyAftersaleCommand(
                null,
                user,
                order,
                type,
                List.of(new com.yuanyuan.aftersale.api.ItemApply(item, com.yuanyuan.common.Quantity.ONE, null, null)),
                List.of(),
                type == com.yuanyuan.aftersale.api.AftersaleType.RESHIP ? "WRONG_ITEM" : "NO_LONGER_NEEDED",
                null,
                List.of(),
                com.yuanyuan.aftersale.api.ReturnMethod.PREPAID_LABEL,
                from);
        refused.accept(
                () -> aftersales.apply(ask.apply(com.yuanyuan.aftersale.api.AftersaleType.RESHIP, null)),
                "AFTERSALE_NOT_ELIGIBLE.pickupNoReship");
        refused.accept(
                () -> aftersales.apply(ask.apply(com.yuanyuan.aftersale.api.AftersaleType.RETURN_REFUND, null)),
                "COMMON_INVALID_ARGUMENT.aftersale.returnPickupAddressRequired");
        int calls = KDNIAO_CALLS.size();
        aftersales.apply(ask.apply(
                com.yuanyuan.aftersale.api.AftersaleType.RETURN_REFUND,
                new com.yuanyuan.aftersale.api.AftersaleBuyerApi.RedeliveryAddress(
                        "王五", "莫干山路 9 号", null, "杭州市", "浙江省", "310005", "CN", "13700000009", "拱墅区", "330105")));
        eventually(() -> assertThat(KDNIAO_CALLS.subList(calls, KDNIAO_CALLS.size()))
                .anySatisfy(c -> {
                    String data = c.get("RequestData");
                    assertThat(data).contains("莫干山路 9 号", "拱墅区", "13700000009");
                    assertThat(data.indexOf("莫干山路 9 号")).isLessThan(data.indexOf("\"Receiver\":{"));
                }));

        // ---- 客服代建的退货没有取件地址：按买家自己寄回处理，不叫快递去门店取
        String second = paid.get();
        String secondOrder = String.valueOf(pickupRow(second).get("order_no"));
        desk.markReady(cmd.apply(second), 1, null);
        desk.handOver(
                new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(1L, second, store, "STAFF_CODE", 7L, null));
        eventually(() ->
                assertThat(buyerOrders.detail(user, secondOrder).statusText()).isEqualTo("已取货"));
        var admin = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleAdminApi.class);
        var byStaff = admin.createOnBehalf(new com.yuanyuan.aftersale.api.AftersaleAdminApi.PlatformAftersaleCommand(
                "pickup-staff-return",
                1L,
                secondOrder,
                com.yuanyuan.aftersale.api.AftersaleType.RETURN_REFUND,
                List.of(new com.yuanyuan.aftersale.api.ItemApply(
                        jdbc.sql("SELECT item_id FROM order_item WHERE order_no = :o")
                                .param("o", secondOrder)
                                .query(Long.class)
                                .single(),
                        com.yuanyuan.common.Quantity.ONE,
                        null)),
                "NO_LONGER_NEEDED",
                null,
                null,
                true));
        assertThat(jdbc.sql("SELECT method FROM return_shipment WHERE aftersale_no = :a")
                        .param("a", byStaff.aftersaleNo())
                        .query(String.class)
                        .single())
                .isEqualTo("BUYER_SELF");
    }

    /** 生鲜（cn-#145）：中国站可售，但退货政策须是生鲜口径；自提交货后 48 小时内只能凭照片仅退款，之后不能申请。 */
    private void freshProduceIsRefundOnlyWithinHours(
            long user,
            long offer,
            long store,
            com.yuanyuan.product.api.CatalogAdminApi catalog,
            com.yuanyuan.product.api.OfferSellerApi offers,
            java.util.function.IntFunction<com.yuanyuan.trade.api.CheckoutApi.CheckoutResult> buy,
            java.util.function.Supplier<String> paid) {
        long category = jdbc.sql(
                        "SELECT category_id FROM product WHERE id = (SELECT product_id FROM offer WHERE id = :o)")
                .param("o", offer)
                .query(Long.class)
                .single();
        var fresh = new com.yuanyuan.product.api.ReturnPolicy(false, 0, false, "v2", 48);
        java.util.function.Consumer<com.yuanyuan.product.api.RestrictedType> restrict =
                type -> catalog.saveCategory(new com.yuanyuan.product.api.CatalogAdminApi.SaveCategoryCommand(
                        category, 0, "自提测试类目", 0, "1090511010000000000", fresh, 1, List.of(), null, type));
        java.util.function.LongSupplier family =
                () -> catalog.saveFamily(new com.yuanyuan.product.api.CatalogAdminApi.SaveFamilyCommand(
                        null, null, category, null, "桃子", null, List.of(), List.of(), 1));
        restrict.accept(com.yuanyuan.product.api.RestrictedType.FOOD);
        assertThatThrownBy(family::getAsLong)
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("PRODUCT_CATEGORY_NOT_ALLOWED"));
        restrict.accept(com.yuanyuan.product.api.RestrictedType.PERISHABLE);
        assertThat(family.getAsLong()).isPositive();

        // 原来的“7 天可退”政策不能用于生鲜；改成生鲜口径后不再拦
        java.util.function.Supplier<List<String>> blocked = () -> offers.getOfferForEdit(1L, offer).blockers().stream()
                .map(com.yuanyuan.product.api.ShelfBlocker::field)
                .toList();
        java.util.function.Consumer<String> status = v -> jdbc.sql("UPDATE offer SET status = :s WHERE id = :o")
                .param("s", v)
                .param("o", offer)
                .update();
        status.accept("OFF_SHELF");
        assertThat(blocked.get()).contains("returnPolicy.qualityHours");
        java.util.function.Function<
                        com.yuanyuan.product.api.ReturnPolicy, com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand>
                save = policy -> new com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand(
                "pk-fresh-" + policy.qualityHours(),
                offer,
                offers.getOfferForEdit(1L, offer).version(),
                null,
                null,
                "PK-1",
                com.yuanyuan.product.api.ItemCondition.NEW,
                com.yuanyuan.product.api.SaleMode.IN_STOCK,
                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                Map.of(),
                List.of(com.yuanyuan.common.model.DeliveryBy.PLATFORM),
                null,
                1,
                null,
                policy,
                false,
                null,
                com.yuanyuan.product.api.CreatedVia.FORM,
                false,
                true);
        assertThatThrownBy(() -> offers.saveOffer(
                        1L, save.apply(new com.yuanyuan.product.api.ReturnPolicy(true, 7, false, "v2", 24))))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.product.qualityHours"));
        offers.saveOffer(1L, save.apply(fresh));
        assertThat(blocked.get()).doesNotContain("returnPolicy.qualityHours");
        // 在售后改回普通退货政策：保存被拒
        status.accept("ON_SHELF");
        assertThatThrownBy(() -> offers.saveOffer(
                        1L, save.apply(new com.yuanyuan.product.api.ReturnPolicy(true, 7, false, "v2"))))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.product.perishablePolicy"));
        // 不支持七天无理由必须有法定理由，支持的不能少于七天（cn-#167）
        assertThatThrownBy(() -> offers.saveOffer(
                        1L, save.apply(new com.yuanyuan.product.api.ReturnPolicy(false, 0, false, "v2"))))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey())
                                .isEqualTo("COMMON_INVALID_ARGUMENT.product.exemptReasonRequired"));
        assertThatThrownBy(() -> offers.saveOffer(
                        1L, save.apply(new com.yuanyuan.product.api.ReturnPolicy(true, 3, false, "v2"))))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.product.returnDaysMin"));
        assertThat(offers.getOfferForEdit(1L, offer).returnPolicy().exemptReason())
                .isEqualTo(com.yuanyuan.product.api.ReturnExemptReason.PERISHABLE);

        // 下单前写明时限，随订单保存
        assertThat(buy.apply(1).groups().getFirst().lines().getFirst()).satisfies(l -> {
            assertThat(l.returnable()).isFalse();
            assertThat(l.qualityHours()).isEqualTo(48);
        });
        String no = paid.get();
        String order = String.valueOf(pickupRow(no).get("order_no"));
        long item = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = :o")
                .param("o", order)
                .query(Long.class)
                .single();
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.PickupDeskApi.class);
        desk.markReady(new com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand(1L, no, 7L), 1, null);
        desk.handOver(new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(1L, no, store, "STAFF_CODE", 7L, null));
        eventually(
                () -> assertThat(buyerOrders.detail(user, order).statusText()).isEqualTo("已取货"));

        var aftersales = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleBuyerApi.class);
        java.util.function.Supplier<com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityView> check =
                () -> aftersales.checkEligibility(
                        new com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityQuery(user, order, item));
        java.util.function.Supplier<Instant> handed =
                () -> jdbc.sql("SELECT signed_at FROM order_item WHERE item_id = :i")
                        .param("i", item)
                        .query(java.time.LocalDateTime.class)
                        .single()
                        .toInstant(java.time.ZoneOffset.UTC);
        eventually(() -> assertThat(check.get().deadline()).isNotNull());
        var open = check.get();
        assertThat(open.allowedTypes()).containsExactly(com.yuanyuan.aftersale.api.AftersaleType.REFUND_ONLY_SHIPPED);
        assertThat(open.deadline()).isEqualTo(handed.get().plus(java.time.Duration.ofHours(48)));
        assertThat(open.qualityHours()).isEqualTo(48);
        assertThat(open.reasons())
                .extracting(com.yuanyuan.aftersale.api.AftersaleBuyerApi.ReasonOption::code)
                .contains("DEFECTIVE")
                .doesNotContain("NO_LONGER_NEEDED");

        jdbc.sql("UPDATE order_item SET signed_at = signed_at - INTERVAL 49 HOUR WHERE item_id = :i")
                .param("i", item)
                .update();
        assertThat(check.get().allowedTypes()).isEmpty();
    }

    private long fulfillmentTodo(String type) {
        return ((com.yuanyuan.common.todo.TodoCountApi) applicationContext.getBean("fulfillmentTodoCounts"))
                .countTodo(com.yuanyuan.common.todo.TodoScope.OPS, 1L, List.of(type))
                .get(type);
    }

    private String payForPickup(long user, String parent, com.yuanyuan.common.Money amount) {
        return payAndWait(user, parent, amount, "PENDING_PICKUP_PREP");
    }

    private String payAndWait(long user, String parent, com.yuanyuan.common.Money amount, String prep) {
        var pay = payment.startPayment(new com.yuanyuan.payment.api.PaymentApi.StartPaymentCommand(
                parent + ":req",
                payTokenSigner.signed(new com.yuanyuan.common.paytoken.PayableToken(
                        parent,
                        com.yuanyuan.common.paytoken.PayerType.BUYER,
                        user,
                        amount,
                        "NORMAL",
                        Instant.now().plusSeconds(1800),
                        Instant.now(),
                        null)),
                com.yuanyuan.payment.api.PaymentMethodType.WECHAT_PAY,
                null,
                false,
                "1.2.3.4",
                "sess",
                "vsshop.2c",
                null,
                "web",
                null));
        WECHATPAY.pay(pay.txnNo());
        eventually(() -> assertThat(payment.syncByParentOrder(parent).status())
                .isEqualTo(com.yuanyuan.payment.api.PayOrderStatus.PAID));
        eventually(() -> assertThat(jdbc.sql("SELECT status FROM delivery_order WHERE parent_order_no = :p")
                        .param("p", parent)
                        .query(String.class)
                        .list())
                .containsExactly(prep));
        return jdbc.sql("SELECT delivery_no FROM delivery_order WHERE parent_order_no = :p")
                .param("p", parent)
                .query(String.class)
                .single();
    }

    private static void eventually(org.awaitility.core.ThrowingRunnable assertion) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(30))
                .untilAsserted(assertion);
    }

    private Map<String, Object> pickupRow(String deliveryNo) {
        return jdbc.sql("SELECT d.status, d.order_no, p.* FROM delivery_order d JOIN pickup_order p"
                        + " ON p.delivery_no = d.delivery_no WHERE d.delivery_no = :d")
                .param("d", deliveryNo)
                .query()
                .singleRow();
    }

    private Map<String, Object> stockRow(long offer, long warehouse) {
        return jdbc.sql("SELECT available, committed, defective FROM stock WHERE offer_id = :o AND warehouse_id = :w")
                .param("o", offer)
                .param("w", warehouse)
                .query()
                .singleRow();
    }

    /** 截单后买家不能自己取消（cn-#148），门店超时没备好时放开，客服不受限；逾期未取由店员结案，不退款、货不回库（cn-#149）。 */
    private void pickupLocksCancellationAndClosesUncollected(
            long user, long offer, long warehouse, long store, java.util.function.Supplier<String> paid) {
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.PickupDeskApi.class);
        var pickups = applicationContext.getBean(com.yuanyuan.fulfillment.api.BuyerPickupApi.class);
        var ops = applicationContext.getBean(com.yuanyuan.trade.api.OpsOrderApi.class);
        var aftersales = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleBuyerApi.class);
        var admin = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleAdminApi.class);
        java.util.function.BiConsumer<org.assertj.core.api.ThrowableAssert.ThrowingCallable, String> refused =
                (call, key) -> assertThatThrownBy(call)
                        .isInstanceOfSatisfying(
                                com.yuanyuan.common.BizException.class,
                                e -> assertThat(e.messageKey()).isEqualTo(key));
        java.util.function.BiConsumer<String, String> set =
                (no, cols) -> jdbc.sql("UPDATE pickup_order SET " + cols + " WHERE delivery_no = :d")
                        .param("d", no)
                        .update();
        java.util.function.Function<String, com.yuanyuan.trade.api.ActionView> cancel =
                order -> buyerOrders.detail(user, order).actions().stream()
                        .filter(a -> a.code().equals("CANCEL_AFTER_PAY"))
                        .findFirst()
                        .orElseThrow();
        java.util.function.Function<String, List<com.yuanyuan.aftersale.api.AftersaleType>> types = order -> aftersales
                .checkEligibility(
                        new com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityQuery(user, order, itemOf(order)))
                .allowedTypes();

        // 门店没设截单：随时可以取消
        String no = paid.get();
        String order = String.valueOf(pickupRow(no).get("order_no"));
        assertThat(pickupRow(no).get("cancel_until")).isNull();
        assertThat(cancel.apply(order).enabled()).isTrue();
        // 截单时刻早于冷静期末：按截单写时限；过了以后取消与“未发货退款”都不行
        set.accept(
                no,
                "cancel_until = UTC_TIMESTAMP(3) + INTERVAL 5 MINUTE,"
                        + " expected_ready_at = UTC_TIMESTAMP(3) + INTERVAL 1 DAY");
        assertThat(cancel.apply(order).deadline()).isBefore(Instant.now().plus(java.time.Duration.ofMinutes(6)));
        set.accept(no, "cancel_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR");
        assertThat(cancel.apply(order).enabled()).isFalse();
        assertThat(cancel.apply(order).reasonKey()).isEqualTo("TRADE_ACTION_NOT_ALLOWED.pickupCutoff");
        assertThatThrownBy(() -> buyerOrders.cancel(user, order, null))
                .isInstanceOf(com.yuanyuan.common.BizException.class);
        assertThat(types.apply(order)).isEmpty();
        // 门店过了预计时间还没备好：重新放开；客服任何时候都能取消
        set.accept(no, "expected_ready_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE");
        assertThat(cancel.apply(order).enabled()).isTrue();
        assertThat(types.apply(order)).isNotEmpty();
        set.accept(no, "expected_ready_at = UTC_TIMESTAMP(3) + INTERVAL 1 DAY");
        assertThat(cancel.apply(order).enabled()).isFalse();
        ops.cancelByOps(1L, order, "买家来电");
        eventually(() -> assertThat(pickupRow(no)).containsEntry("status", "INTERCEPTED"));

        // 逾期未取
        String late = paid.get();
        String lateOrder = String.valueOf(pickupRow(late).get("order_no"));
        var cmd = new com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand(1L, late, 7L);
        desk.markReady(cmd, 1, null);
        refused.accept(() -> desk.closeUncollected(cmd, "没来"), "FUL_PICKUP_NOT_ALLOWED.notOverdue");
        set.accept(
                late,
                "hold_from = UTC_TIMESTAMP(3) - INTERVAL 40 DAY, hold_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR");
        assertThat(cancel.apply(lateOrder).reasonKey()).isEqualTo("TRADE_ACTION_NOT_ALLOWED.pickupOverdue");
        assertThat(types.apply(lateOrder)).isEmpty();
        Map<String, Object> before = stockRow(offer, warehouse);
        desk.closeUncollected(cmd, "电话三次未接");
        assertThat(pickupRow(late))
                .containsEntry("status", "DELIVERED")
                .containsEntry("handed_method", "UNCOLLECTED")
                .containsEntry("handed_note", "电话三次未接")
                .containsEntry("refund_requested_at", null);
        Map<String, Object> after = stockRow(offer, warehouse);
        assertThat((java.math.BigDecimal) after.get("available"))
                .isEqualByComparingTo((java.math.BigDecimal) before.get("available"));
        assertThat((java.math.BigDecimal) after.get("committed"))
                .isEqualByComparingTo(
                        ((java.math.BigDecimal) before.get("committed")).subtract(java.math.BigDecimal.ONE));
        // 结案后不能再当作交货成功
        refused.accept(
                () -> desk.handOver(new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(
                        1L, late, store, "STAFF_CODE", 7L, null)),
                "FUL_PICKUP_NOT_ALLOWED.closed");
        eventually(() -> {
            var seen = buyerOrders.detail(user, lateOrder);
            assertThat(seen.statusText()).isEqualTo("逾期未取，已结案");
            assertThat(seen.timeline()).anyMatch(t -> t.label().equals("Not picked up"));
        });
        var info = pickups.info(user, lateOrder, store);
        assertThat(info.pickedUpAt()).isNull();
        assertThat(info.closedUncollectedAt()).isNotNull();
        eventually(() -> assertThat(jdbc.sql("SELECT signed_at FROM order_item WHERE order_no = :o")
                        .param("o", lateOrder)
                        .query(java.time.LocalDateTime.class)
                        .optional())
                .isPresent());
        assertThat(applicationContext
                        .getBean(com.yuanyuan.aftersale.api.AftersaleQueryApi.class)
                        .orderEntries(lateOrder))
                .isEmpty();
        assertThat(types.apply(lateOrder)).isEmpty();
        assertThatThrownBy(() -> admin.refundPickupDifference(
                        new com.yuanyuan.aftersale.api.AftersaleAdminApi.PickupDifferenceCommand(
                                "diff-late",
                                1L,
                                7L,
                                lateOrder,
                                itemOf(lateOrder),
                                com.yuanyuan.common.Money.of("1.00", com.yuanyuan.common.site.SiteContext.currency()))))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.messageKey()).isEqualTo("AFTERSALE_NOT_ELIGIBLE.pickupUncollected"));
        // 完成后不邀请评价：没有拿到货
        ops.completeByOps(1L, lateOrder, "测试");
        eventually(() -> assertThat(jdbc.sql("SELECT serialized_event FROM EVENT_PUBLICATION"
                                + " WHERE event_type LIKE '%OrderCompleted' AND serialized_event LIKE :o")
                        .param("o", "%" + lateOrder + "%")
                        .query(String.class)
                        .list())
                .isNotEmpty()
                .allMatch(e -> e.contains("UNCOLLECTED")));
    }

    private long itemOf(String order) {
        return jdbc.sql("SELECT item_id FROM order_item WHERE order_no = :o")
                .param("o", order)
                .query(Long.class)
                .single();
    }

    /** 系统退款单已建、货已拦下并回库。 */
    private void pickupRefunded(String deliveryNo, String trigger) {
        eventually(() -> {
            assertThat(pickupRow(deliveryNo))
                    .containsEntry("status", "INTERCEPTED")
                    .containsEntry("active_seq", null);
            assertThat(jdbc.sql("SELECT system_trigger FROM aftersale_order WHERE order_no = :o")
                            .param("o", pickupRow(deliveryNo).get("order_no"))
                            .query(String.class)
                            .list())
                    .containsExactly(trigger);
            assertThat(jdbc.sql("SELECT i.restocked FROM aftersale_item i JOIN aftersale_order a"
                                    + " ON a.aftersale_no = i.aftersale_no WHERE a.order_no = :o")
                            .param("o", pickupRow(deliveryNo).get("order_no"))
                            .query(Boolean.class)
                            .list())
                    .containsExactly(true);
        });
    }

    private void pickupIsPreparedHandedOverOrRefunded(
            long user, long offer, long warehouse, long store, java.util.function.Supplier<String> paid) {
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.PickupDeskApi.class);
        Object keys = applicationContext.getBean("virtualStore");
        java.util.function.Function<String, com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand> cmd =
                no -> new com.yuanyuan.fulfillment.api.PickupDeskApi.DeskCommand(1L, no, 7L);
        java.util.function.BiFunction<String, Long, com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver> hand =
                (no, st) -> new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(1L, no, st, "STAFF_CODE", 7L, null);
        Runnable scan = () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(desk, "scan", 50);
        java.util.function.BiConsumer<org.assertj.core.api.ThrowableAssert.ThrowingCallable, String> refused =
                (call, code) -> assertThatThrownBy(call)
                        .isInstanceOfSatisfying(
                                com.yuanyuan.common.BizException.class,
                                e -> assertThat(e.code()).isEqualTo(code));

        // ---- 备好 → 凭码交货
        String no = paid.get();
        String order = String.valueOf(pickupRow(no).get("order_no"));
        noCarrierLabel(no);
        refused.accept(() -> desk.handOver(hand.apply(no, store)), "FUL_PICKUP_NOT_ALLOWED");
        var label = desk.markReady(cmd.apply(no), 2, null);
        assertThat(label.pickupNo()).isEqualTo("A-001");
        assertThat(label.holdUntil()).isBetween(Instant.now(), Instant.now().plus(java.time.Duration.ofDays(4)));
        Map<String, Object> ready = pickupRow(no);
        assertThat(ready).containsEntry("status", "READY_FOR_PICKUP").containsEntry("package_count", 2);
        noCarrierLabel(no);
        assertThat(ready.get("label_token_hash")).isEqualTo(Hashes.sha256Hex(label.token()));
        refused.accept(() -> desk.markReady(cmd.apply(no), 1, null), "FUL_PICKUP_NOT_ALLOWED");
        assertThat(desk.reissueLabel(cmd.apply(no)).token()).isNotEqualTo(label.token());
        String code = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                keys, "decrypt", (Object) ready.get("code_cipher"));
        java.util.function.BiFunction<String, String, com.yuanyuan.fulfillment.api.PickupDeskApi.PickupRow> look =
                (c, last4) -> desk.lookup(
                        new com.yuanyuan.fulfillment.api.PickupDeskApi.PickupLookup(1L, store, null, c, last4));
        assertThat(look.apply(code, "5011")).satisfies(r -> {
            assertThat(r.deliveryNo()).isEqualTo(no);
            assertThat(r.block()).isNull();
            assertThat(r.contactName()).isEqualTo("李四");
            assertThat(r.phoneMasked()).doesNotContain("13800975011");
        });
        refused.accept(() -> look.apply(code, "0000"), "FUL_PICKUP_CODE_INVALID");
        refused.accept(() -> desk.handOver(hand.apply(no, store + 1)), "FUL_PICKUP_NOT_ALLOWED");
        assertThat(((Number) stockRow(offer, warehouse).get("committed")).intValue())
                .isEqualTo(1);
        desk.handOver(hand.apply(no, store));
        desk.handOver(hand.apply(no, store)); // 重复点击
        assertThat(pickupRow(no))
                .containsEntry("status", "DELIVERED")
                .containsEntry("handed_method", "STAFF_CODE")
                .containsEntry("active_seq", null);
        assertThat(((Number) stockRow(offer, warehouse).get("committed")).intValue())
                .isZero();
        refused.accept(() -> buyerOrders.cancel(user, order, null), "TRADE_CANCEL_NOT_ALLOWED");
        // 出库与签收同时发生：不论哪个事件先到，自动完成都按签收后 10 天
        eventually(() -> assertThat(jdbc.sql("SELECT CONCAT(status, ':', TIMESTAMPDIFF(HOUR, delivered_at,"
                                + " auto_complete_at)) FROM trade_order WHERE order_no = :o")
                        .param("o", order)
                        .query(String.class)
                        .single())
                .isEqualTo("SHIPPED:240"));

        // ---- 无法备货：整单退款，损坏的不回可售
        String broken = paid.get();
        Map<String, Object> before = stockRow(offer, warehouse);
        long item = jdbc.sql("SELECT item_id FROM delivery_item WHERE delivery_no = :d")
                .param("d", broken)
                .query(Long.class)
                .single();
        refused.accept(() -> desk.cannotPrepare(cmd.apply(broken), List.of(), " "), "COMMON_INVALID_ARGUMENT");
        desk.cannotPrepare(cmd.apply(broken), List.of(item), "外壳破损");
        refused.accept(() -> desk.markReady(cmd.apply(broken), 1, null), "FUL_PICKUP_NOT_ALLOWED");
        pickupRefunded(broken, "PICKUP_UNAVAILABLE");
        assertThat(stockRow(offer, warehouse).get("available")).isEqualTo(before.get("available"));
        assertThat(((java.math.BigDecimal) stockRow(offer, warehouse).get("defective"))
                        .subtract((java.math.BigDecimal) before.get("defective")))
                .isEqualByComparingTo("1");

        // ---- 到期：不退款，进待处理并通知买家；可以延长；逾期后店员仍能交货
        String late = paid.get();
        jdbc.sql("UPDATE event_template_mapping SET enabled = 1 WHERE id = 5834")
                .update();
        desk.markReady(cmd.apply(late), 1, null);
        refused.accept(() -> desk.confirmOnShelf(cmd.apply(late)), "FUL_PICKUP_NOT_ALLOWED");
        refused.accept(() -> desk.extend(cmd.apply(late), 8), "FUL_PICKUP_NOT_ALLOWED");
        Runnable overdue = () -> jdbc.sql("UPDATE pickup_order SET hold_from = UTC_TIMESTAMP(3) - INTERVAL 40 DAY,"
                        + " hold_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE delivery_no = :d")
                .param("d", late)
                .update();
        overdue.run();
        scan.run();
        assertThat(pickupRow(late).get("expire_pending_at")).isNotNull();
        assertThat(pickupRow(late).get("refund_requested_at")).isNull();
        refused.accept(() -> desk.extend(cmd.apply(late), 3), "FUL_PICKUP_NOT_ALLOWED"); // 延长后仍早于现在
        jdbc.sql("UPDATE pickup_order SET hold_from = UTC_TIMESTAMP(3) - INTERVAL 2 DAY WHERE delivery_no = :d")
                .param("d", late)
                .update();
        assertThat(desk.extend(cmd.apply(late), 3)).isAfter(Instant.now());
        assertThat(pickupRow(late).get("expire_pending_at")).isNull();
        overdue.run();
        scan.run();
        refused.accept(() -> desk.confirmOnShelf(cmd.apply(late)), "FUL_PICKUP_NOT_ALLOWED");
        assertThat(desk.list(new com.yuanyuan.fulfillment.api.PickupDeskApi.PickupQuery(
                                1L, store, "TO_CONFIRM", null, null))
                        .items())
                .filteredOn(x -> x.deliveryNo().equals(late))
                .singleElement()
                .satisfies(x -> assertThat(x.overdue()).isTrue())
                .satisfies(x -> assertThat(x.block()).isNull());
        eventually(() -> assertThat(jdbc.sql("SELECT body FROM inbox_message WHERE recipient_id = :u AND title LIKE :t")
                        .param("u", user)
                        .param("t", "%" + pickupRow(late).get("order_no") + " 已过取货时间%")
                        .query(String.class)
                        .list())
                .isNotEmpty()
                .allSatisfy(x -> assertThat(x).contains("不退款")));
        eventually(() -> assertThat(SMS)
                .filteredOn(x -> "SMS_000002".equals(x.get("TemplateCode"))
                        && x.get("TemplateParam")
                                .contains(String.valueOf(pickupRow(late).get("order_no"))))
                .isNotEmpty());
        jdbc.sql("UPDATE event_template_mapping SET enabled = 0 WHERE id = 5834")
                .update();
        desk.handOver(hand.apply(late, store));
        assertThat(pickupRow(late)).containsEntry("status", "DELIVERED").containsEntry("refund_requested_at", null);

        // ---- 自助门店备好后买家取消：先等店员确认包裹还在，确认后退款；查实已取走则补记交货，不退款
        for (boolean taken : new boolean[] {false, true}) {
            String asked = paid.get();
            String askedOrder = String.valueOf(pickupRow(asked).get("order_no"));
            desk.markReady(cmd.apply(asked), 1, null);
            buyerOrders.cancel(user, askedOrder, null);
            eventually(() ->
                    assertThat(pickupRow(asked).get("cancel_requested_at")).isNotNull());
            assertThat(pickupRow(asked)).containsEntry("status", "READY_FOR_PICKUP");
            assertThat(fulfillmentTodo("PICKUP_TO_CONFIRM")).isEqualTo(1L);
            assertThat(desk.list(new com.yuanyuan.fulfillment.api.PickupDeskApi.PickupQuery(
                                    1L, store, "TO_CONFIRM", null, null))
                            .items())
                    .singleElement()
                    .satisfies(r -> assertThat(r.block()).isEqualTo("CANCEL_REQUESTED"));
            refused.accept(() -> desk.handOver(hand.apply(asked, store)), "FUL_AFTERSALE_HOLD");
            if (taken) {
                desk.recordHandedOver(cmd.apply(asked), "监控显示已取走");
            } else {
                desk.confirmOnShelf(cmd.apply(asked));
            }
            eventually(() -> assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE order_no = :o")
                            .param("o", askedOrder)
                            .query(String.class)
                            .list())
                    .containsExactly(taken ? "CLOSED" : "REFUNDED"));
            assertThat(pickupRow(asked))
                    .containsEntry("status", taken ? "DELIVERED" : "INTERCEPTED")
                    .containsEntry("cancel_requested_at", null);
        }

        // ---- 实际偏重：登记差价后不能自助取走，店员确认已收才交货
        var buyerPickups = applicationContext.getBean(com.yuanyuan.fulfillment.api.BuyerPickupApi.class);
        var yuan = com.yuanyuan.common.site.SiteContext.currency();
        String heavy = paid.get();
        refused.accept(
                () -> desk.markReady(cmd.apply(heavy), 1, com.yuanyuan.common.Money.of("50.01", yuan)),
                "COMMON_INVALID_ARGUMENT");
        String heavyToken = desk.markReady(cmd.apply(heavy), 1, com.yuanyuan.common.Money.of("3.20", yuan))
                .token();
        assertThat(buyerPickups.scan(user, heavyToken).block()).isEqualTo("PRICE_DUE");
        refused.accept(() -> buyerPickups.confirm(user, heavyToken, "test"), "FUL_PICKUP_NOT_ALLOWED");
        assertThat(buyerPickups
                        .info(user, String.valueOf(pickupRow(heavy).get("order_no")), store)
                        .due())
                .isEqualTo(com.yuanyuan.common.Money.of("3.20", yuan));
        refused.accept(() -> desk.handOver(hand.apply(heavy, store)), "FUL_PICKUP_NOT_ALLOWED");
        desk.handOver(new com.yuanyuan.fulfillment.api.PickupDeskApi.HandOver(
                1L, heavy, store, "STAFF_CODE", 7L, null, true));
        assertThat(pickupRow(heavy)).containsEntry("status", "DELIVERED");

        // ---- 实际偏轻：交货后店员退差价，累计有上限，不回库存，重复提交只退一次
        var diff = applicationContext.getBean(com.yuanyuan.aftersale.api.AftersaleAdminApi.class);
        String lightOrder = String.valueOf(pickupRow(heavy).get("order_no"));
        long lightItem = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = :o")
                .param("o", lightOrder)
                .query(Long.class)
                .single();
        java.util.function.BiFunction<String, String, com.yuanyuan.aftersale.api.AftersaleView> refundDiff =
                (key, amount) -> diff.refundPickupDifference(
                        new com.yuanyuan.aftersale.api.AftersaleAdminApi.PickupDifferenceCommand(
                                key, 1L, 7L, lightOrder, lightItem, com.yuanyuan.common.Money.of(amount, yuan)));
        eventually(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = :o")
                        .param("o", lightOrder)
                        .query(String.class)
                        .single())
                .isNotEqualTo("WAIT_SHIP"));
        var stockBefore = stockRow(offer, warehouse);
        setConfig("fulfillment.pickup.refund-max-amount", "5");
        String diffNo = refundDiff.apply("k1", "3.20").aftersaleNo();
        assertThat(refundDiff.apply("k1", "3.20").aftersaleNo()).isEqualTo(diffNo);
        refused.accept(() -> refundDiff.apply("k2", "2.00"), "AFTERSALE_AMOUNT_EXCEEDED");
        setConfig("fulfillment.pickup.refund-max-amount", "50");
        eventually(() -> assertThat(jdbc.sql(
                                "SELECT status, refund_total, reason_code FROM aftersale_order WHERE aftersale_no = :n")
                        .param("n", diffNo)
                        .query()
                        .singleRow())
                .containsEntry("status", "REFUNDED")
                .containsEntry("refund_total", new java.math.BigDecimal("3.20"))
                .containsEntry("reason_code", "SHORT_WEIGHT"));
        assertThat(stockRow(offer, warehouse)).isEqualTo(stockBefore);
        assertThat(pickupRow(heavy)).containsEntry("status", "DELIVERED");

        // ---- 门店关了自助：到期前提醒一次；售后暂停期间不计，解除后重新起算；到期同样不退款
        jdbc.sql("UPDATE store SET self_pickup_enabled = 0 WHERE id = :s")
                .param("s", store)
                .update();
        String plain = paid.get();
        desk.markReady(cmd.apply(plain), 1, null);
        java.util.function.Consumer<String> set =
                v -> jdbc.sql("UPDATE pickup_order p JOIN delivery_order d ON d.delivery_no = p.delivery_no SET " + v
                                + " WHERE p.delivery_no = :d")
                        .param("d", plain)
                        .update();
        set.accept(
                "p.hold_from = UTC_TIMESTAMP(3) - INTERVAL 40 DAY, p.hold_until = UTC_TIMESTAMP(3) + INTERVAL 5 HOUR");
        scan.run();
        Object reminded = pickupRow(plain).get("reminded_at");
        assertThat(reminded).isNotNull();
        scan.run();
        assertThat(pickupRow(plain).get("reminded_at")).isEqualTo(reminded);
        set.accept("p.hold_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR, d.aftersale_hold = 'AS-PK1'");
        scan.run();
        assertThat(pickupRow(plain).get("refund_requested_at")).isNull();
        refused.accept(() -> desk.handOver(hand.apply(plain, store)), "FUL_AFTERSALE_HOLD");
        tx.executeWithoutResult(t -> fulfillment.releaseDelivery(
                "AS-PK1", String.valueOf(pickupRow(plain).get("order_no"))));
        assertThat((java.time.LocalDateTime) pickupRow(plain).get("hold_until"))
                .isAfter(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusHours(1));
        assertThat(pickupRow(plain).get("reminded_at")).isNull();
        noCarrierLabel(plain); // 售后结束后也不会被排去打面单
        set.accept(
                "p.hold_from = UTC_TIMESTAMP(3) - INTERVAL 40 DAY, p.hold_until = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR");
        scan.run();
        assertThat(pickupRow(plain).get("expire_pending_at")).isNotNull();
        assertThat(pickupRow(plain))
                .containsEntry("status", "READY_FOR_PICKUP")
                .containsEntry("refund_requested_at", null);
        desk.handOver(hand.apply(plain, store));

        // ---- 交货与退款同时发生：只有一个成功
        for (int i = 0; i < 3; i++) {
            String race = paid.get();
            desk.markReady(cmd.apply(race), 1, null);
            var go = new java.util.concurrent.CountDownLatch(1);
            java.util.function.Function<Runnable, java.util.concurrent.CompletableFuture<Boolean>> run =
                    r -> java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        try {
                            go.await();
                            r.run();
                            return true;
                        } catch (com.yuanyuan.common.BizException e) {
                            return false;
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    });
            var handed = run.apply(() -> desk.recordHandedOver(cmd.apply(race), "买家已取走"));
            var refunded = run.apply(() -> desk.cannotPrepare(cmd.apply(race), List.of(), "找不到包裹"));
            go.countDown();
            assertThat(handed.join() ^ refunded.join()).isTrue();
            if (handed.join()) {
                assertThat(pickupRow(race)).containsEntry("status", "DELIVERED");
            } else {
                pickupRefunded(race, "PICKUP_UNAVAILABLE");
            }
        }

        // ---- 买家取消与交货同时发生：要么已交货且不退款，要么已拦下并退款
        String cancelled = paid.get();
        String cancelledOrder = String.valueOf(pickupRow(cancelled).get("order_no"));
        desk.markReady(cmd.apply(cancelled), 1, null);
        var cancel = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                buyerOrders.cancel(user, cancelledOrder, null);
            } catch (com.yuanyuan.common.BizException e) {
                assertThat(e.code()).isEqualTo("TRADE_CANCEL_NOT_ALLOWED");
            }
        });
        try {
            desk.handOver(hand.apply(cancelled, store));
        } catch (com.yuanyuan.common.BizException e) {
            assertThat(e.code()).startsWith("FUL_");
        }
        cancel.join();
        eventually(() -> assertThat(pickupRow(cancelled).get("status")).isIn("DELIVERED", "INTERCEPTED"));
        boolean gone = "DELIVERED".equals(pickupRow(cancelled).get("status"));
        eventually(() -> assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM aftersale_order WHERE order_no = :o" + " AND status = 'REFUNDED'")
                        .param("o", cancelledOrder)
                        .query(Long.class)
                        .single())
                .isEqualTo(gone ? 0L : 1L));
    }

    /**
     * 同城即时配送结算与落单（cn-#170）：总开关关时不出现；地址没标位置、太远、没到起送价时写原因且不能选；选了以后收门店按距离定的配送费、
     * 只在门店发货点锁库存；落单记门店与距离。测完门店即时配送关掉，订单取消、地址删除，不影响后面的自提检查。
     */
    private com.yuanyuan.merchant.api.MerchantApi.StoreView instantCheckoutChargesByDistance(
            long user,
            com.yuanyuan.merchant.api.MerchantApi merchants,
            com.yuanyuan.merchant.api.MerchantApi.PickupSettings p,
            com.yuanyuan.trade.api.CheckoutApi checkout,
            java.util.function.IntFunction<com.yuanyuan.trade.api.CheckoutApi.CheckoutResult> buy,
            java.util.function.BiFunction<
                            com.yuanyuan.trade.api.CheckoutApi.CheckoutResult,
                            com.yuanyuan.trade.api.CheckoutAction,
                            com.yuanyuan.trade.api.CheckoutApi.CheckoutResult>
                    act) {
        // 全天营业，备货 1 分钟：不受跑测试的时刻影响
        Map<java.time.DayOfWeek, List<com.yuanyuan.merchant.api.OpeningHours.Range>> allDay =
                new java.util.EnumMap<>(java.time.DayOfWeek.class);
        for (var d : java.time.DayOfWeek.values()) {
            allDay.put(
                    d,
                    List.of(new com.yuanyuan.merchant.api.OpeningHours.Range(
                            java.time.LocalTime.MIN, java.time.LocalTime.MAX)));
        }
        var open = new com.yuanyuan.merchant.api.MerchantApi.PickupSettings(
                new com.yuanyuan.merchant.api.OpeningHours(allDay, java.util.Set.of()),
                null,
                p.warehouseId(),
                true,
                true,
                30,
                null,
                null,
                null,
                p.place());
        java.util.function.BiFunction<
                        com.yuanyuan.merchant.api.MerchantApi.StoreView,
                        com.yuanyuan.merchant.api.MerchantApi.InstantSettings,
                        com.yuanyuan.merchant.api.MerchantApi.StoreView>
                save = (old, i) -> {
                    var c = storeCommand(
                            old == null ? null : old.id(), old == null ? null : old.version(), "0571-3", open);
                    return merchants.saveStore(new com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand(
                            c.id(),
                            c.sellerId(),
                            c.name(),
                            c.address(),
                            c.city(),
                            c.state(),
                            c.zip(),
                            c.timezone(),
                            c.status(),
                            c.expectedVersion(),
                            c.district(),
                            c.regionCode(),
                            c.phone(),
                            c.pickup(),
                            i));
                };
        var tiers = List.of(
                new com.yuanyuan.merchant.api.MerchantApi.InstantTier(3000, cny("5")),
                new com.yuanyuan.merchant.api.MerchantApi.InstantTier(8000, cny("8")));
        var store = save.apply(
                null, new com.yuanyuan.merchant.api.MerchantApi.InstantSettings(true, tiers, cny("9999"), 1));
        var toInstant = new com.yuanyuan.trade.api.CheckoutAction.SetFulfillMode("INSTANT", null);

        assertThat(buy.apply(1).instant()).as("flag off").isNull();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'fulfillment.instant'")
                .update();
        featureFlags.invalidate();
        List<Long> addresses = new java.util.ArrayList<>();
        try {
            assertThat(buy.apply(1).instant().reason()).isEqualTo("NO_ADDRESS");
            addresses.add(addressAt(user, null, null));
            var noPoint = buy.apply(1);
            assertThat(noPoint.instant().reason()).isEqualTo("NO_LOCATION");
            assertThatThrownBy(() -> act.apply(noPoint, toInstant))
                    .isInstanceOfSatisfying(
                            com.yuanyuan.common.BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CHECKOUT_ACTION_INVALID"));
            addresses.add(addressAt(user, "120.200", "30.247"));
            long far = addresses.getLast();
            assertThat(buy.apply(1).instant().reason()).isEqualTo("OUT_OF_RANGE");
            // 往北约 4 公里：第二档
            addresses.add(addressAt(user, "119.978", "30.283"));
            assertThat(buy.apply(1).instant().reason()).isEqualTo("BELOW_MINIMUM");
            store = save.apply(store, new com.yuanyuan.merchant.api.MerchantApi.InstantSettings(true, tiers, null, 1));
            assertThat(buy.apply(2).instant().reason()).isEqualTo("STOCK_SHORT");

            var express = buy.apply(1);
            assertThat(express.instant().selected()).isFalse();
            assertThat(express.instant().distanceMeters()).isBetween(3900, 4100);
            var chosen = act.apply(express, toInstant);
            assertThat(chosen.groups()).singleElement().satisfies(g -> {
                assertThat(g.shippingMethod()).isEqualTo("INSTANT");
                assertThat(g.shippingMethodOptions()).isEmpty();
            });
            assertThat(chosen.price().freight()).isEqualTo(cny("8.00"));
            assertThat(chosen.warnings()).noneMatch(com.yuanyuan.pricing.core.PriceWarning::blocking);
            assertThat(checkout.fulfillMode(user, chosen.sid())).contains("INSTANT");

            // 选好后换成太远的地址：阻断，不悄悄改成快递；切回快递照常
            var moved = act.apply(chosen, new com.yuanyuan.trade.api.CheckoutAction.SetAddress(far, null));
            assertThat(moved.instant().reason()).isEqualTo("OUT_OF_RANGE");
            assertThat(moved.warnings()).anyMatch(w -> w.code().equals("INSTANT_UNAVAILABLE") && w.blocking());
            assertThat(act.apply(moved, new com.yuanyuan.trade.api.CheckoutAction.SetFulfillMode("DELIVERY", null))
                            .groups()
                            .getFirst()
                            .shippingMethod())
                    .isEqualTo("STANDARD");

            var ready = act.apply(buy.apply(1), toInstant);
            var placed = checkout.submit(new com.yuanyuan.trade.api.CheckoutApi.SubmitOrderCommand(
                    user,
                    ready.sid(),
                    ready.version(),
                    ready.submitToken(),
                    ready.price().payAmount(),
                    List.of(),
                    null,
                    false,
                    null,
                    "dev-pickup",
                    "127.0.0.1",
                    null));
            Map<String, Object> row = jdbc.sql("SELECT order_no, ship_mode, warehouse_id, pickup_store_id,"
                            + " instant_snapshot, receiver_snapshot FROM trade_order WHERE parent_order_no = :p")
                    .param("p", placed.parentOrderNo())
                    .query()
                    .singleRow();
            assertThat(row)
                    .containsEntry("ship_mode", "INSTANT")
                    .containsEntry("warehouse_id", p.warehouseId())
                    .containsEntry("pickup_store_id", null);
            assertThat(String.valueOf(row.get("instant_snapshot"))).contains("余杭店", "distanceMeters");
            assertThat(String.valueOf(row.get("receiver_snapshot"))).contains("30.283");
            instantOrderIsCarriedByARider(
                    user, placed.parentOrderNo(), ready.price().payAmount(), () -> {
                        jdbc.sql("UPDATE stock SET available = available + 1, in_stock = 1 WHERE offer_id = :o"
                                        + " AND warehouse_id = :w")
                                .param(
                                        "o",
                                        jdbc.sql("SELECT offer_id FROM order_item WHERE order_no = :o")
                                                .param("o", row.get("order_no"))
                                                .query(Long.class)
                                                .single())
                                .param("w", p.warehouseId())
                                .update();
                        var again = act.apply(buy.apply(1), toInstant);
                        return checkout.submit(new com.yuanyuan.trade.api.CheckoutApi.SubmitOrderCommand(
                                        user,
                                        again.sid(),
                                        again.version(),
                                        again.submitToken(),
                                        again.price().payAmount(),
                                        List.of(),
                                        null,
                                        false,
                                        null,
                                        "dev-pickup",
                                        "127.0.0.1",
                                        null))
                                .parentOrderNo();
                    });
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'fulfillment.instant'")
                    .update();
            featureFlags.invalidate();
        }
        addresses.forEach(a -> buyers.deleteAddress(user, a));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM user_address WHERE id IN (:ids) AND longitude IS NOT NULL")
                        .param("ids", addresses)
                        .query(Long.class)
                        .single())
                .as("删除地址时地图位置一并清掉")
                .isZero();
        return save.apply(store, com.yuanyuan.merchant.api.MerchantApi.InstantSettings.OFF);
    }

    /**
     * 即时配送履约（cn-#170）：备好后才叫骑手、带门店与收货坐标；骑手取货即发货、送到即签收，实际运费记物流成本；买家在骑手取货前取消，先撤回骑手再退款。
     */
    private void instantOrderIsCarriedByARider(
            long user, String parent, com.yuanyuan.common.Money amount, java.util.function.Supplier<String> another) {
        var desk = applicationContext.getBean(com.yuanyuan.fulfillment.api.InstantDeskApi.class);
        Object riders = applicationContext.getBean("instantRiders");
        Runnable work = () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(riders, "run", 50);
        java.util.function.Function<String, com.yuanyuan.fulfillment.api.InstantDeskApi.DeskCommand> cmd =
                no -> new com.yuanyuan.fulfillment.api.InstantDeskApi.DeskCommand(1L, no, 7L);
        java.util.function.BiConsumer<String, String> push = (no, rest) -> {
            try {
                assertThat(instantPush(
                                        "kdniao-instant-main",
                                        "{\"kdnOrderCode\":\"KDNIT1\",\"orderCode\":\"" + no + "-1\"," + rest
                                                + ",\"requestTime\":" + (System.currentTimeMillis() + 1000) + "}",
                                        KDNIAO_KEY)
                                .statusCode())
                        .isEqualTo(200);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };

        String no = payAndWait(user, parent, amount, "PENDING_INSTANT_PREP");
        String order = String.valueOf(instantRow(no).get("order_no"));
        noCarrierLabel(no);
        assertThat(buyerOrders.detail(user, order).actions())
                .noneMatch(a -> a.code().equals("MODIFY_ADDRESS"))
                .anyMatch(a -> a.code().equals("CANCEL_AFTER_PAY"));
        int calls = INSTANT_CALLS.size();
        work.run();
        assertThat(INSTANT_CALLS).as("not ready yet").hasSize(calls);
        try {
            signInStaff();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        String http = "/api/admin/v1/fulfillment/instant";
        java.util.function.BiFunction<String, String, HttpResponse<String>> call = (path, body) -> {
            try {
                return body == null ? getPath(staff, http + path) : post(staff, staffCookies, http + path, body);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        assertThat(fulfillmentTodo("INSTANT_TO_PREPARE")).isEqualTo(1L);
        assertThat(call.apply("/stores", null).body()).contains("余杭店");
        assertThat(call.apply("?tab=PREPARING", null).body()).contains(no).doesNotContain("13800975012");
        for (String tab : List.of("WAITING", "DELIVERING", "ATTENTION", "DONE")) {
            assertThat(call.apply("?tab=" + tab, null).body()).as(tab).doesNotContain(no);
        }
        assertThat(call.apply("/" + no + "/ready", "{\"packageCount\":1}").statusCode())
                .isBetween(200, 204);
        desk.markReady(cmd.apply(no), 1); // 重复点击只叫一次
        assertThat(call.apply("/" + no + "/contact/reveal", "{}").body()).contains("13800975012", "文一西路 2 号");
        assertThat(call.apply("/" + no + "/rider/reveal", "{}").body()).contains("\"found\":false");
        assertThat(call.apply("/" + no + "/confirm-no-rider", "{\"reason\":\"x\"}")
                        .body())
                .contains("FUL_INSTANT_NOT_ALLOWED");
        try {
            assertThat(post(
                                    staff,
                                    staffCookies,
                                    "/api/admin/v1/inventory/allocations/reallocate",
                                    "{\"requestId\":\"re-instant\",\"orderNo\":\"" + order
                                            + "\",\"itemId\":\"1\",\"toWarehouseId\":\"1\"}")
                            .body())
                    .contains("FUL_INSTANT_NOT_ALLOWED");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertThat(call.apply("/" + no + "/undeliverable", "{\"unsellableItemIds\":[\"x\"]}")
                        .statusCode())
                .isEqualTo(400);
        work.run();
        assertThat(instantRow(no))
                .containsEntry("status", "READY_FOR_RIDER")
                .containsEntry("rider_status", "PENDING")
                .containsEntry("dispatch_no", no + "-1");
        assertThat(INSTANT_CALLS.subList(calls, INSTANT_CALLS.size()))
                .filteredOn(c -> c.contains("interfaceType=2202"))
                .singleElement()
                .asString()
                .contains("\"orderCode\":\"" + no + "-1\"", "119.978", "30.283", "SFTC");
        var mine = applicationContext.getBean(com.yuanyuan.fulfillment.api.BuyerInstantApi.class);
        assertThat(buyerOrders.detail(user, order).instant()).isTrue();
        assertThat(mine.info(user, order)).satisfies(i -> {
            assertThat(i.stage()).isEqualTo(com.yuanyuan.fulfillment.api.BuyerInstantApi.Stage.FINDING_RIDER);
            assertThat(i.storeName()).isEqualTo("余杭店");
        });
        assertThat(mine.rider(user, order)).as("no rider before accepted").isNull();
        push.accept(no, "\"orderStatus\":300,\"intraCode\":\"SFTC\"");
        eventually(() -> assertThat(instantRow(no)).containsEntry("status", "SHIPPED"));
        eventually(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = :o")
                        .param("o", order)
                        .query(String.class)
                        .single())
                .isEqualTo("SHIPPED"));
        push.accept(no, "\"orderStatus\":401,\"intraCode\":\"SFTC\",\"actualTotalFee\":12.5");
        eventually(() -> assertThat(instantRow(no))
                .containsEntry("status", "DELIVERED")
                .containsEntry("rider_status", "DELIVERED"));
        assertThat(jdbc.sql("SELECT booked_cost FROM instant_dispatch WHERE delivery_no = :d")
                        .param("d", no)
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("12.5");

        // 骑手接单后买家取消：先撤回骑手，成功后才拦下发货单并退款
        String second = payAndWait(user, another.get(), amount, "PENDING_INSTANT_PREP");
        desk.markReady(cmd.apply(second), 1);
        work.run();
        push.accept(second, "\"orderStatus\":201,\"intraCode\":\"SFTC\"");
        eventually(() -> assertThat(instantRow(second)).containsEntry("rider_status", "ACCEPTED"));
        buyerOrders.cancel(user, String.valueOf(instantRow(second).get("order_no")), null);
        eventually(
                () -> assertThat(instantRow(second).get("cancel_aftersale_no")).isNotNull());
        assertThat(instantRow(second)).containsEntry("status", "READY_FOR_RIDER");
        assertThatThrownBy(() -> desk.redial(cmd.apply(second)))
                .isInstanceOfSatisfying(
                        com.yuanyuan.common.BizException.class,
                        e -> assertThat(e.code()).isEqualTo("FUL_INSTANT_NOT_ALLOWED"));
        work.run();
        assertThat(INSTANT_CALLS).anyMatch(c -> c.contains("interfaceType=2204"));
        eventually(() -> assertThat(instantRow(second))
                .containsEntry("status", "INTERCEPTED")
                .containsEntry("rider_status", "CANCELLED"));
        eventually(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = :o")
                        .param("o", instantRow(second).get("order_no"))
                        .query(String.class)
                        .single())
                .isEqualTo("CLOSED"));
        assertThat(desk.list(new com.yuanyuan.fulfillment.api.InstantDeskApi.InstantQuery(
                                1L, null, "ALL", null, new com.yuanyuan.common.PageQuery(1, 20)))
                        .items())
                .filteredOn(r -> r.deliveryNo().equals(no))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.cost()).isEqualTo(cny("12.50"));
                    assertThat(r.phoneMasked()).doesNotContain("13800975012");
                });
    }

    private Map<String, Object> instantRow(String deliveryNo) {
        return jdbc.sql("SELECT d.status, i.* FROM delivery_order d JOIN instant_order i"
                        + " ON i.delivery_no = d.delivery_no WHERE d.delivery_no = :d")
                .param("d", deliveryNo)
                .query()
                .singleRow();
    }

    /** 新建并设为默认地址；坐标为空表示没标地图位置。 */
    private long addressAt(long user, String longitude, String latitude) {
        return buyers.saveAddress(
                        user,
                        new BuyerApi.SaveAddressCommand(
                                null,
                                new BuyerApi.Address(
                                        "王五",
                                        "13800975012",
                                        "CN",
                                        null,
                                        null,
                                        "文一西路 2 号",
                                        null,
                                        null,
                                        null,
                                        "330110",
                                        longitude == null ? null : new java.math.BigDecimal(longitude),
                                        latitude == null ? null : new java.math.BigDecimal(latitude)),
                                true,
                                true,
                                null))
                .id();
    }

    private long pickupOffer(
            com.yuanyuan.product.api.CatalogAdminApi catalog,
            com.yuanyuan.product.api.OfferSellerApi offers,
            com.yuanyuan.product.api.PriceSellerApi prices) {
        var returns = new com.yuanyuan.product.api.ReturnPolicy(true, 7, true, "v1");
        long category = catalog.saveCategory(new com.yuanyuan.product.api.CatalogAdminApi.SaveCategoryCommand(
                null, 0, "自提测试类目", 0, "1090511010000000000", returns, 1, List.of(), null, null));
        long family = catalog.saveFamily(new com.yuanyuan.product.api.CatalogAdminApi.SaveFamilyCommand(
                null, null, category, null, "自提测试商品", null, List.of(), List.of(), 1));
        long product = catalog.saveProduct(new com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand(
                        null,
                        null,
                        null,
                        family,
                        com.yuanyuan.product.api.ProductType.GOODS,
                        null,
                        null,
                        "PK-1",
                        "自提测试商品",
                        List.of(),
                        List.of(),
                        "https://static.example.test/pk/1.jpg",
                        List.of(),
                        null,
                        "1090511010000000000",
                        new java.math.BigDecimal("1"),
                        null,
                        null,
                        null,
                        com.yuanyuan.product.api.DataSource.PLATFORM,
                        List.of(),
                        List.of(),
                        null,
                        1))
                .productId();
        long offer = offers.saveOffer(
                        1L,
                        new com.yuanyuan.product.api.OfferSellerApi.SaveOfferCommand(
                                "pk-offer",
                                null,
                                null,
                                product,
                                null,
                                "PK-1",
                                com.yuanyuan.product.api.ItemCondition.NEW,
                                com.yuanyuan.product.api.SaleMode.IN_STOCK,
                                com.yuanyuan.common.model.FulfillmentType.PHYSICAL,
                                Map.of(),
                                List.of(com.yuanyuan.common.model.DeliveryBy.PLATFORM),
                                null,
                                1,
                                null,
                                returns,
                                false,
                                null,
                                com.yuanyuan.product.api.CreatedVia.FORM,
                                false,
                                true))
                .offerId();
        catalog.reviewOfferContent(offer, true, null, 2L);
        prices.changePrices(
                1L,
                new com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand(
                        "pk-price",
                        com.yuanyuan.product.api.ChangeSource.FORM,
                        "test",
                        List.of(new com.yuanyuan.product.api.PriceSellerApi.PriceItem(
                                offer,
                                com.yuanyuan.product.api.PriceType.REGULAR,
                                com.yuanyuan.common.Money.of("50.00", java.util.Currency.getInstance("CNY")),
                                null,
                                null)),
                        1L));
        // 库存监听 OfferChanged 在默认仓建 0 库存行
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = :o AND warehouse_id = 1")
                                .param("o", offer)
                                .query(Long.class)
                                .single()
                        > 0);
        jdbc.sql("UPDATE offer SET status = 'ON_SHELF' WHERE id = :o")
                .param("o", offer)
                .update();
        return offer;
    }

    /** 发货期限（cn-#166）：快到期、超期各提醒一次运营，不自动顺延也不通知买家；登记了新日期才通知并顺延。 */
    @Test
    void shipDeadlineAlertsOpsAndOnlyExtendsWhenANewDateIsRegistered() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC);
        insertUnshipped(98_166_001L, "DLCN166A", now.plusHours(20));
        insertUnshipped(98_166_002L, "DLCN166B", now.minusHours(1));
        var jobs = com.yuanyuan.TestJobs.create(
                applicationContext, com.yuanyuan.fulfillment.application.FulfillmentJobs.class);
        jobs.shipOverdue();
        jobs.shipOverdue();
        for (String no : List.of("DLCN166A", "DLCN166B")) {
            eventually(() -> assertThat(shipAlerts(no)).isEqualTo(1));
            assertThat(delayNotices(no)).isZero();
        }
        assertThat(jdbc.sql("SELECT overdue_flag FROM delivery_order WHERE delivery_no = 'DLCN166B'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        java.time.LocalDate newDate =
                java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(3);
        jdbc.sql("UPDATE delivery_order SET registered_new_ship_by = :d WHERE delivery_no = 'DLCN166B'")
                .param("d", newDate)
                .update();
        jobs.shipOverdue();
        assertThat(delayNotices("DLCN166B")).isEqualTo(1);
        assertThat(delayNotices("DLCN166A")).isZero();
        assertThat(jdbc.sql("SELECT CONCAT(overdue_flag, ':', ship_reminded, ':', current_ship_by > UTC_TIMESTAMP(3))"
                                + " FROM delivery_order WHERE delivery_no = 'DLCN166B'")
                        .query(String.class)
                        .single())
                .isEqualTo("0:0:1");
        jdbc.sql("UPDATE delivery_order SET status = 'CANCELLED' WHERE delivery_no IN ('DLCN166A', 'DLCN166B')")
                .update();
    }

    private void insertUnshipped(long id, String deliveryNo, java.time.LocalDateTime shipBy) {
        jdbc.sql(
                        "INSERT INTO delivery_order (id, delivery_no, fulfillment_no, order_no, parent_order_no, biz_code, seller_id,"
                                + " buyer_id, warehouse_id, status, receiver_snapshot, receiver_zip, receiver_state, promised_ship_by,"
                                + " current_ship_by, created_at, updated_at) VALUES (:id, :no, :no, :no, :no, 'self.vsshop.2c', 1, 0, 1,"
                                + " 'PENDING_LABEL', X'00', '310000', '', :by, :by, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .param("id", id)
                .param("no", deliveryNo)
                .param("by", shipBy)
                .update();
    }

    /** 已登记的提醒事件数（事件发布登记表，含已完成）。 */
    private long shipAlerts(String deliveryNo) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE event_type LIKE '%ShipDeadlineAlert'"
                        + " AND serialized_event LIKE :no")
                .param("no", "%\"" + deliveryNo + "\"%")
                .query(Long.class)
                .single();
    }

    private long delayNotices(String deliveryNo) {
        return jdbc.sql("SELECT COUNT(*) FROM delivery_delay_notice WHERE delivery_no = :no")
                .param("no", deliveryNo)
                .query(Long.class)
                .single();
    }

    private static com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand storeCommand(
            Long id, Integer version, String phone, com.yuanyuan.merchant.api.MerchantApi.PickupSettings pickup) {
        return new com.yuanyuan.merchant.api.MerchantApi.SaveStoreCommand(
                id, 1L, "余杭店", "文一西路 1 号", "杭州市", "浙江省", null, null, "ACTIVE", version, "余杭区", "330110", phone, pickup);
    }

    private static com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand warehouseCommand(
            String code, com.yuanyuan.inventory.api.WarehouseAdminApi.AddressDto address) {
        return new com.yuanyuan.inventory.api.WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                code,
                "杭州仓",
                "SELF_OPERATED",
                "PLATFORM",
                address,
                "Asia/Shanghai",
                java.time.LocalTime.of(16, 0),
                1,
                java.util.Set.of(),
                100,
                false,
                7L);
    }

    private void saveCourierPickup(long seller, Boolean enabled) {
        var d = sellerFulfillment.getSetting(seller);
        sellerFulfillment.saveSetting(new com.yuanyuan.fulfillment.api.SellerFulfillmentApi.FulfillmentSettingDto(
                seller,
                d.autoLabelEnabled(),
                d.coolingMinutes(),
                d.labelMode(),
                d.shipTrigger(),
                d.showTrackingBeforePickup(),
                enabled,
                d.expectedVersion(),
                1L));
    }
}
