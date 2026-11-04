package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.CredentialViewed;
import com.yuanyuan.events.fulfillment.FulfillmentFailed;
import com.yuanyuan.events.fulfillment.FulfillmentSucceeded;
import com.yuanyuan.events.fulfillment.VoucherExpired;
import com.yuanyuan.events.fulfillment.VoucherRedeemed;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCompleted;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 服务券与数字凭证全链路（迭代 5 切片 5A；MySQL + Redis + stripe-mock + Mailpit，真实 HTTP，不用替身）：
 *
 * <ol>
 *   <li>后台建门店、服务券商品（4 次、30 天、过期自动退）与数字凭证商品（库存池），导入凭证
 *   <li>服务券：下单付款 → 发券（子单 SHIPPED / Ready to use、发券邮件）→ 买家动态核销码 → 核销台查券、核销（requestId 幂等）、撤销、
 *       备用码查券 → 买家申请退剩余次数（政策内自动同意、先冻结再退款）→ stripe-mock 退款 → 券 USED_UP、子单按权益终态完成
 *   <li>服务券未核销全额退款：子单关闭（交付后、获得价值前）
 *   <li>数字凭证：发放 → 二次验证（邮箱验证码）→ 查看凭证（首次查看即完成子单）→ 已查看不可无理由退
 *   <li>数字凭证未查看退款：凭证与池记录作废、子单关闭；凭证池不足时发放失败进入异常队列，补货后人工重试成功
 *   <li>服务券到期：过期自动退策略由售后建系统退款
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VirtualGoodsChainIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final String BUYER_EMAIL = "voucher.buyer@example.test";

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>("stripe/stripe-mock:v0.206.0")
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort());

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.31.6")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        MAILPIT.start();
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }

        @Bean
        VirtualEvents virtualEvents() {
            return new VirtualEvents();
        }
    }

    static class VirtualEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(FulfillmentSucceeded e) {
            received.add(e);
        }

        @EventListener
        public void on(FulfillmentFailed e) {
            received.add(e);
        }

        @EventListener
        public void on(VoucherRedeemed e) {
            received.add(e);
        }

        @EventListener
        public void on(VoucherExpired e) {
            received.add(e);
        }

        @EventListener
        public void on(CredentialViewed e) {
            received.add(e);
        }

        @EventListener
        public void on(OrderCompleted e) {
            received.add(e);
        }

        @EventListener
        public void on(OrderClosed e) {
            received.add(e);
        }

        @EventListener
        public void on(com.yuanyuan.events.fulfillment.CredentialPoolLow e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    VirtualEvents events;

    @Autowired
    ApplicationContext ctx;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    Browser buyer;
    String addressId;
    String store;
    String voucherOffer;
    String credentialOffer;

    // ---------------------------------------------------------------- 0. 后台准备

    @Test
    @Order(0)
    void adminSetsUpStoreVoucherAndCodeItems() throws Exception {
        admin = new Browser();
        adminLogin(admin);
        store = adminOk(
                        "POST",
                        "/api/admin/v1/merchant/stores",
                        Map.of(
                                "name", "Wash Center " + tag,
                                "address", "500 Broadway",
                                "city", "Oakland",
                                "state", "CA",
                                "zip", "94607",
                                "timezone", "America/Los_Angeles"))
                .get("id")
                .asString();
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Services " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Car wash " + tag, "taxCode", "txcd_20030000"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Washbrand " + tag))
                .get("id")
                .asString();
        Map<String, Object> voucherCfg = new LinkedHashMap<>();
        voucherCfg.put("totalUses", 4);
        voucherCfg.put("validDays", 30);
        voucherCfg.put("storeIds", List.of(Long.parseLong(store)));
        voucherCfg.put("maxUsesPerRedemption", 2);
        voucherCfg.put("refundPolicy", "EXPIRE_AUTO_REFUND");
        voucherOffer = offer(leaf, brand, "WASH", "4-Wash Pass " + tag, "VOUCHER", voucherCfg, "40.00");
        Map<String, Object> codeCfg = new LinkedHashMap<>();
        codeCfg.put("source", "POOL");
        codeCfg.put("lowStockThreshold", 1);
        credentialOffer = offer(leaf, brand, "CODE", "Game Key " + tag, "CREDENTIAL", codeCfg, "20.00");

        JsonNode imported = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/credentials/imports",
                Map.of(
                        "offerId",
                        credentialOffer,
                        "batchNo",
                        "B1-" + tag,
                        "codes",
                        "KEY-AAA-" + tag + "\nKEY-BBB-" + tag + "\n\nKEY-AAA-" + tag + "\n"));
        assertThat(imported.get("imported").asInt()).isEqualTo(2);
        assertThat(imported.get("duplicates").asInt()).isEqualTo(1);
        // 同一批次号重复导入：返回原结果，不重复入库
        assertThat(adminOk(
                                "POST",
                                "/api/admin/v1/fulfillment/credentials/imports",
                                Map.of("offerId", credentialOffer, "batchNo", "B1-" + tag, "codes", "OTHER"))
                        .get("imported")
                        .asInt())
                .isEqualTo(2);
        // 库里只有密文：明文不落库
        assertThat(jdbc.sql("SELECT COUNT(*) FROM credential_pool WHERE offer_id = ? AND CAST(secret_cipher AS CHAR)"
                                + " LIKE '%KEY-%'")
                        .param(Long.parseLong(credentialOffer))
                        .query(Long.class)
                        .single())
                .isZero();
        JsonNode pools = adminOk("GET", "/api/admin/v1/fulfillment/credentials", null);
        assertThat(pools.toString()).contains(credentialOffer);

        buyer = new Browser();
        login(buyer, BUYER_EMAIL);
        addressId = createAddress(buyer);
    }

    // ---------------------------------------------------------------- 1. 服务券：发券 → 核销 → 退剩余次数

    @Test
    @Order(1)
    void voucherIsIssuedRedeemedAndRemainingUsesAreRefunded() throws Exception {
        String orderNo = placeAndPay(voucherOffer, 1, "ctoken_vc_1");
        awaitStatus(orderNo, "SHIPPED");
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.toString())
                .contains("Ready to use")
                .contains("VIEW_CODE")
                .doesNotContain("MODIFY_ADDRESS");
        // 发券即交付：结算按发券时点由合同负债转收入
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT recognized_at FROM ledger_revenue_recognition WHERE order_no = ?")
                                        .param(orderNo)
                                        .query()
                                        .singleRow()
                                        .get("recognized_at"))
                        .isNotNull());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mails(BUYER_EMAIL)).anyMatch(s -> s.contains("vouchers for order")));

        JsonNode list = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/vouchers"));
        assertThat(list).hasSize(1);
        String voucherNo = list.get(0).get("voucherNo").asString();
        assertThat(list.get(0).get("remainingUses").asInt()).isEqualTo(4);
        JsonNode mine = body(buyer.get("/api/buyer/v1/vouchers?tab=ACTIVE"));
        assertThat(mine.get("items").toString()).contains(voucherNo);

        HttpResponse<String> tok = buyer.post("/api/buyer/v1/vouchers/" + voucherNo + "/redeem-token", "{}");
        assertThat(tok.statusCode()).as(tok.body()).isEqualTo(200);
        assertThat(tok.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String token = body(tok).get("token").asString();
        String backup = body(tok).get("backupCode").asString();
        assertThat(token).doesNotContain(voucherNo);
        assertThat(backup).matches("\\d{8}");

        JsonNode lookup = adminOk(
                "POST", "/api/admin/v1/fulfillment/vouchers/lookup", Map.of("storeId", store, "redeemToken", token));
        assertThat(lookup.get("voucherNo").asString()).isEqualTo(voucherNo);
        assertThat(lookup.get("redeemable").asBoolean()).isTrue();
        assertThat(lookup.get("remainingUses").asInt()).isEqualTo(4);
        // 篡改的令牌被拒绝
        HttpResponse<String> forged = admin.send(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/lookup",
                json.writeValueAsString(Map.of("storeId", store, "redeemToken", token + "x")),
                true);
        assertThat(forged.statusCode()).isEqualTo(400);
        assertThat(forged.body()).contains("FUL_REDEEM_CODE_INVALID");

        String req = "rq-" + tag;
        JsonNode r1 = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redeem",
                Map.of("requestId", req, "voucherNo", voucherNo, "storeId", store, "uses", 1));
        JsonNode again = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redeem",
                Map.of("requestId", req, "voucherNo", voucherNo, "storeId", store, "uses", 1));
        assertThat(again.get("redemptionNo").asString())
                .isEqualTo(r1.get("redemptionNo").asString());
        // 单次上限 2：3 次被拒
        HttpResponse<String> tooMany = admin.send(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redeem",
                json.writeValueAsString(
                        Map.of("requestId", req + "b", "voucherNo", voucherNo, "storeId", store, "uses", 3)),
                true);
        assertThat(tooMany.body()).contains("FUL_VOUCHER_NOT_REDEEMABLE");
        // 撤销后再核销
        JsonNode r2 = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redeem",
                Map.of("requestId", req + "c", "voucherNo", voucherNo, "storeId", store, "uses", 1));
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redemptions/"
                        + r2.get("redemptionNo").asString() + "/reverse",
                null);
        assertThat(voucherRow(voucherNo).get("used_uses")).isEqualTo(1);
        // 备用码查券（下单地址有手机号：须核对后 4 位）
        JsonNode byBackup = adminOk(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/lookup",
                Map.of("storeId", store, "backupCode", backup, "phoneLast4", "0100"));
        assertThat(byBackup.get("remainingUses").asInt()).isEqualTo(3);
        HttpResponse<String> wrongPhone = admin.send(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/lookup",
                json.writeValueAsString(Map.of("storeId", store, "backupCode", backup, "phoneLast4", "9999")),
                true);
        assertThat(wrongPhone.statusCode()).isEqualTo(400);
        assertThat(events.of(VoucherRedeemed.class))
                .anySatisfy(e -> assertThat(e.firstRedemption()).isTrue());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mails(BUYER_EMAIL)).anyMatch(s -> s.contains("voucher was used")));

        // 买家退剩余 3 次：可退 = 行实付 − floor(行实付 × 1 / 4)
        long itemId = itemId(orderNo);
        BigDecimal linePay = linePay(itemId);
        BigDecimal expected = linePay.subtract(linePay.divide(BigDecimal.valueOf(4), 2, RoundingMode.DOWN));
        JsonNode el = body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + orderNo + "&itemId=" + itemId));
        assertThat(el.get("allowedTypes").toString()).contains("REFUND_ONLY_SHIPPED");
        assertThat(el.get("virtual").get("maxUses").asInt()).isEqualTo(3);
        assertThat(new BigDecimal(el.get("virtual").get("amount").get("amount").asString()))
                .isEqualByComparingTo(expected);
        assertThat(el.get("reasons").toString()).contains("UNUSED_VOUCHER").doesNotContain("NO_LONGER_NEEDED");
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        "afs-" + tag,
                        "orderNo",
                        orderNo,
                        "type",
                        "REFUND_ONLY_SHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(itemId))),
                        "reasonCode",
                        "UNUSED_VOUCHER")));
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        String afs = body(applied).get("aftersaleNo").asString();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(aftersaleStatus(afs)).isEqualTo("REFUNDED"));
        Map<String, Object> v = voucherRow(voucherNo);
        assertThat(v.get("status")).isEqualTo("USED_UP");
        assertThat(v.get("refunded_uses")).isEqualTo(3);
        assertThat(v.get("frozen_uses")).isEqualTo(0);
        assertThat((BigDecimal) v.get("refunded_amount")).isEqualByComparingTo(expected);
        assertThat(jdbc.sql("SELECT refund_total FROM aftersale_order WHERE aftersale_no = ?")
                        .param(afs)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(expected);
        // 权益到终态：子单完成（VIRTUAL_SETTLED），refund_status PARTIAL
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t = order(orderNo);
            assertThat(t.get("status")).isEqualTo("COMPLETED");
            assertThat(t.get("complete_type")).isEqualTo("VIRTUAL_SETTLED");
            assertThat(t.get("refund_status")).isEqualTo("PARTIAL");
        });
        // 退完后不能再核销
        HttpResponse<String> after = admin.send(
                "POST",
                "/api/admin/v1/fulfillment/vouchers/redeem",
                json.writeValueAsString(
                        Map.of("requestId", req + "d", "voucherNo", voucherNo, "storeId", store, "uses", 1)),
                true);
        assertThat(after.body()).contains("FUL_VOUCHER_NOT_REDEEMABLE");
        JsonNode redemptions =
                adminOk("GET", "/api/admin/v1/fulfillment/vouchers/redemptions?voucherNo=" + voucherNo, null);
        assertThat(redemptions.get("items")).hasSize(2);
    }

    // ---------------------------------------------------------------- 2. 服务券未核销全额退款 → 关单

    @Test
    @Order(2)
    void unusedVoucherFullRefundClosesTheOrder() throws Exception {
        String orderNo = placeAndPay(voucherOffer, 1, "ctoken_vc_2");
        awaitStatus(orderNo, "SHIPPED");
        long itemId = itemId(orderNo);
        BigDecimal paid = jdbc.sql("SELECT pay_amount FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(BigDecimal.class)
                .single();
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        "afs2-" + tag,
                        "orderNo",
                        orderNo,
                        "type",
                        "REFUND_ONLY_SHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(itemId))),
                        "reasonCode",
                        "UNUSED_VOUCHER")));
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t = order(orderNo);
            assertThat(t.get("status")).isEqualTo("CLOSED");
            assertThat(t.get("refund_status")).isEqualTo("FULL");
            assertThat((BigDecimal) t.get("refunded_amount")).isEqualByComparingTo(paid);
        });
        String voucherNo = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/vouchers"))
                .get(0)
                .get("voucherNo")
                .asString();
        assertThat(voucherRow(voucherNo).get("status")).isEqualTo("REFUNDED");
        assertThat(jdbc.sql("SELECT status FROM fulfillment_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("REVOKED");
    }

    // ---------------------------------------------------------------- 3. 数字凭证：二次验证查看 → 完成；已查看不可无理由退

    @Test
    @Order(3)
    void codeIsViewedAfterStepUpAndViewedCodeNeedsReview() throws Exception {
        String orderNo = placeAndPay(credentialOffer, 1, "ctoken_cd_1");
        awaitStatus(orderNo, "SHIPPED");
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo)).toString())
                .contains("Code issued");
        JsonNode creds = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/credentials"));
        assertThat(creds).hasSize(1);
        assertThat(creds.toString()).doesNotContain("KEY-");
        String deliveryNo = creds.get(0).get("deliveryNo").asString();
        // 自动完成截止 = 发放 + 3 天
        assertThat(order(orderNo).get("auto_complete_at")).isNotNull();

        HttpResponse<String> noToken =
                buyer.post("/api/buyer/v1/credentials/" + deliveryNo + "/view", "{\"verificationToken\":\"x\"}");
        assertThat(noToken.statusCode()).isEqualTo(403);
        assertThat(noToken.body()).contains("FUL_CREDENTIAL_VERIFY_REQUIRED");
        String verification = stepUp();
        HttpResponse<String> viewed = buyer.post(
                "/api/buyer/v1/credentials/" + deliveryNo + "/view",
                "{\"verificationToken\":\"" + verification + "\"}");
        assertThat(viewed.statusCode()).as(viewed.body()).isEqualTo(200);
        assertThat(body(viewed).get("secret").asString()).startsWith("KEY-").endsWith(tag);
        assertThat(viewed.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t = order(orderNo);
            assertThat(t.get("status")).isEqualTo("COMPLETED");
            assertThat(t.get("complete_type")).isEqualTo("VIRTUAL_SETTLED");
        });
        long itemId = itemId(orderNo);
        JsonNode el = body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + orderNo + "&itemId=" + itemId));
        assertThat(el.get("virtual").get("block").asString()).isEqualTo("CREDENTIAL_VIEWED");
        assertThat(el.get("reasons").toString()).contains("CODE_INVALID").doesNotContain("CODE_NOT_NEEDED");
        HttpResponse<String> notAllowed = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        "afs3a-" + tag,
                        "orderNo",
                        orderNo,
                        "type",
                        "REFUND_ONLY_SHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(itemId))),
                        "reasonCode",
                        "CODE_NOT_NEEDED")));
        // 已查看：无理由也只能转客服核实（政策外待审核）
        assertThat(notAllowed.statusCode()).as(notAllowed.body()).isEqualTo(200);
        assertThat(body(notAllowed).get("status").asString()).isEqualTo("WAIT_SELLER_AUDIT");
        assertThat(jdbc.sql("SELECT status FROM credential_delivery WHERE delivery_no = ?")
                        .param(deliveryNo)
                        .query(String.class)
                        .single())
                .isEqualTo("VIEWED");
    }

    // ---------------------------------------------------------------- 4. 数字凭证：未查看退款作废；池不足进异常队列

    @Test
    @Order(4)
    void unviewedCodeRefundVoidsItAndEmptyPoolGoesToManualQueue() throws Exception {
        String orderNo = placeAndPay(credentialOffer, 1, "ctoken_cd_2");
        awaitStatus(orderNo, "SHIPPED");
        String deliveryNo = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/credentials"))
                .get(0)
                .get("deliveryNo")
                .asString();
        long itemId = itemId(orderNo);
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        "afs4-" + tag,
                        "orderNo",
                        orderNo,
                        "type",
                        "REFUND_ONLY_SHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(itemId))),
                        "reasonCode",
                        "CODE_NOT_NEEDED")));
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(order(orderNo).get("status")).isEqualTo("CLOSED"));
        assertThat(jdbc.sql("SELECT d.status AS d, p.status AS p FROM credential_delivery d JOIN credential_pool p"
                                + " ON p.id = CAST(d.credential_ref AS UNSIGNED) WHERE d.delivery_no = ?")
                        .param(deliveryNo)
                        .query()
                        .singleRow())
                .containsEntry("d", "VOIDED")
                .containsEntry("p", "VOIDED");

        // 低库存提醒每个商品每天一次（阈值 1：两次分配后只提醒一次）
        assertThat(events.of(com.yuanyuan.events.fulfillment.CredentialPoolLow.class).stream()
                        .filter(e -> e.offerId() == Long.parseLong(credentialOffer)))
                .hasSize(1);
        // 池已空：结算页阻断（OUT_OF_STOCK）；绕过结算直接改池后下单失败的子单进入异常队列，补货后人工重试
        String parentBlocked = tryCheckout(credentialOffer, 1);
        assertThat(parentBlocked).contains("OUT_OF_STOCK");
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/credentials/imports",
                Map.of("offerId", credentialOffer, "batchNo", "B2-" + tag, "codes", "KEY-CCC-" + tag));
        String pending = placeAndPayKeepingPool(credentialOffer, "ctoken_cd_3");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.of(FulfillmentFailed.class))
                        .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(pending)));
        JsonNode failures = adminOk("GET", "/api/admin/v1/fulfillment/credentials/failures", null);
        assertThat(failures.toString()).contains(pending);
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/credentials/imports",
                Map.of("offerId", credentialOffer, "batchNo", "B3-" + tag, "codes", "KEY-DDD-" + tag));
        adminOk("POST", "/api/admin/v1/fulfillment/credentials/failures/" + pending + "/retry", null);
        awaitStatus(pending, "SHIPPED");
    }

    // ---------------------------------------------------------------- 5. 服务券到期：过期自动退

    @Test
    @Order(5)
    void expiredVoucherIsRefundedAutomatically() throws Exception {
        String orderNo = placeAndPay(voucherOffer, 1, "ctoken_vc_3");
        awaitStatus(orderNo, "SHIPPED");
        String voucherNo = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/vouchers"))
                .get(0)
                .get("voucherNo")
                .asString();
        jdbc.sql("UPDATE voucher SET valid_to = ? WHERE voucher_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), voucherNo)
                .update();
        Object lifecycle = ctx.getBean("virtualLifecycle");
        Method expire = lifecycle.getClass().getDeclaredMethod("expireDue", int.class);
        expire.setAccessible(true);
        assertThat((int) expire.invoke(lifecycle, 100)).isPositive();
        assertThat(events.of(VoucherExpired.class)).anySatisfy(e -> {
            assertThat(e.voucherNo()).isEqualTo(voucherNo);
            assertThat(e.autoRefund()).isTrue();
            assertThat(e.unusedUses()).isEqualTo(4);
        });
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> v = voucherRow(voucherNo);
            assertThat(v.get("status")).isEqualTo("EXPIRED");
            assertThat(v.get("refunded_uses")).isEqualTo(4);
        });
        assertThat(jdbc.sql("SELECT system_trigger FROM aftersale_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("VOUCHER_EXPIRED");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(order(orderNo).get("status")).isEqualTo("CLOSED"));
    }

    // ---------------------------------------------------------------- 工具

    String stepUp() throws Exception {
        int before = mails(BUYER_EMAIL).size();
        HttpResponse<String> started = buyer.post("/api/buyer/v1/auth/step-up/start", "{}");
        assertThat(started.statusCode()).as(started.body()).isEqualTo(200);
        String challengeId = body(started).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> {
                            List<String> all = mailBodies(BUYER_EMAIL);
                            if (all.size() <= before) {
                                return null;
                            }
                            Matcher mm = Pattern.compile("(\\d{6})").matcher(all.getFirst());
                            return mm.find() ? mm.group(1) : null;
                        },
                        c -> c != null);
        HttpResponse<String> verified = buyer.post(
                "/api/buyer/v1/auth/step-up/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("verificationToken").asString();
    }

    Map<String, Object> voucherRow(String voucherNo) {
        return jdbc.sql("SELECT * FROM voucher WHERE voucher_no = ?")
                .param(voucherNo)
                .query()
                .singleRow();
    }

    Map<String, Object> order(String orderNo) {
        return jdbc.sql("SELECT * FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query()
                .singleRow();
    }

    String aftersaleStatus(String no) {
        return jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                .param(no)
                .query(String.class)
                .single();
    }

    long itemId(String orderNo) {
        return jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ?")
                .param(orderNo)
                .query(Long.class)
                .single();
    }

    BigDecimal linePay(long itemId) {
        return jdbc.sql("SELECT pay_amount FROM order_item WHERE item_id = ?")
                .param(itemId)
                .query(BigDecimal.class)
                .single();
    }

    void awaitStatus(String orderNo, String status) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(order(orderNo).get("status")).isEqualTo(status));
    }

    String offer(
            String category, String brand, String sku, String title, String type, Map<String, Object> cfg, String price)
            throws Exception {
        String family = adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of("categoryId", category, "brandId", brand, "name", title, "variantAttrIds", List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "vg-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "VIRTUAL");
        product.put("modelNumber", "VG-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "VG-" + tag + "-" + sku);
        o.put("productId", productId);
        o.put("fulfillmentType", type);
        o.put("fulfillmentConfig", cfg);
        o.put(
                "returnPolicy",
                Map.of("returnable", false, "returnDays", 0, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        o.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", o).get("offerId").asString();
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        adminOk(
                "POST",
                "/api/admin/v1/prices/changes",
                Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "reason", "virtual chain",
                        "items",
                                List.of(Map.of(
                                        "offerId",
                                        offerId,
                                        "type",
                                        "REGULAR",
                                        "amount",
                                        Map.of("amount", price, "currency", "USD")))));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + offerId, null)
                                .get("status")
                                .asString())
                        .as(() -> {
                            try {
                                return adminOk("GET", "/api/admin/v1/offers/" + offerId, null)
                                        .toString();
                            } catch (Exception e) {
                                return e.toString();
                            }
                        })
                        .isEqualTo("ON_SHELF"));
        return offerId;
    }

    /** 结算页：返回阻断警告文本（不提交）。 */
    String tryCheckout(String offerId, int qty) throws Exception {
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + offerId + "\",\"quantity\":\"" + qty
                        + "\"}],\"addressId\":\"" + addressId + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        return created.body();
    }

    /** 结算后、提交前把池里的可用凭证暂时作废，模拟并发售罄：付款后发放失败。 */
    String placeAndPayKeepingPool(String offerId, String confirmationToken) throws Exception {
        return placeAndPay(
                offerId,
                1,
                confirmationToken,
                () -> jdbc.sql(
                                "UPDATE credential_pool SET status = 'VOIDED' WHERE offer_id = ? AND status = 'AVAILABLE'")
                        .param(Long.parseLong(offerId))
                        .update());
    }

    String placeAndPay(String offerId, int qty, String confirmationToken) throws Exception {
        return placeAndPay(offerId, qty, confirmationToken, null);
    }

    String placeAndPay(String offerId, int qty, String confirmationToken, Runnable beforePay) throws Exception {
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + offerId + "\",\"quantity\":\"" + qty
                        + "\"}],\"addressId\":\"" + addressId + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created);
        String sid = page.get("sid").asString();
        JsonNode comps = page.get("components");
        String token = comps.get("submitBar").get("data").get("submitToken").asString();
        String pay =
                comps.get("summary").get("data").get("payAmount").get("amount").asString();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + confirmationToken
                        + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String parent = body(r).get("parentOrderNo").asString();
        String orderNo = body(r).get("orderNos").get(0).asString();
        if (beforePay != null) {
            beforePay.run();
        }
        long cents = new BigDecimal(pay).movePointRight(2).longValueExact();
        String pi = paymentIntentOf(parent);
        HttpResponse<String> hook = webhook("{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\","
                + "\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + cents + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_" + tag + confirmationToken
                + "\",\"metadata\":{}}}}");
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(order(orderNo).get("status")).isNotEqualTo("WAIT_PAY"));
        return orderNo;
    }

    void adminLogin(Browser b) throws Exception {
        JsonNode first = body(b.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = b.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    JsonNode adminOk(String method, String path, Object payload) throws Exception {
        String text = payload == null ? null : json.writeValueAsString(payload);
        HttpResponse<String> r = admin.send(method, path, text, !"GET".equals(method));
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(s -> {
                                    Matcher mm = Pattern.compile("(\\d{6})").matcher(s);
                                    return mm.find() ? mm.group(1) : null;
                                })
                                .filter(c -> c != null)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    String createAddress(Browser b) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Voucher Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
                        + "\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"1600 Glenarm Pl\",\"postalCode\":\"80202\"},"
                        + "\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    /** 邮件主题（新到旧）。 */
    List<String> mails(String to) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode m : searchMails(to)) {
            out.add(m.get("Subject").asString());
        }
        return out;
    }

    /** 邮件正文摘要（新到旧）。 */
    List<String> mailBodies(String to) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode m : searchMails(to)) {
            out.add(m.get("Subject").asString() + " " + m.path("Snippet").asString(""));
        }
        return out;
    }

    JsonNode searchMails(String to) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                                        + MAILPIT.getMappedPort(8025) + "/api/v1/search?query=" + q))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return json.readTree(r.body()).path("messages");
    }

    String paymentIntentOf(String parent) {
        return jdbc.sql("SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
    }

    HttpResponse<String> webhook(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                                .header("Content-Type", "application/json")
                                .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, false);
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                http.send(
                        HttpRequest.newBuilder(uri("/api/admin/v1/session"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (withCsrf) {
                b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name) && !c.getValue().isEmpty())
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
