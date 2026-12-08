package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.fulfillment.application.FulfillmentJobs;
import com.yuanyuan.fulfillment.application.ServiceJobs;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 送装与安装全链路（迭代 6 切片 6A；MySQL + Redis + stripe-mock，真实 HTTP，不用替身）：
 *
 * <ol>
 *   <li>后台建服务方（资质审核后启用）、区域、产能、到仓提货能力、服务产品与搭配绑定
 *   <li>送装一体：未选时段阻断 → HOLD_SLOT → 提交续期 → 付款转预订、自动派单、PROVIDER_DELIVERY → 提货出库 → 代录开工、完工 → 签收、解除 SERVICE_PENDING
 *   <li>未付款关单释放时段
 *   <li>签收后安装：签收前不可约 → 预约与改约 → 第一次爽约回待预约 → 第二次爽约 FAILED → 系统退服务费，商品不动
 *   <li>买家取消未开工的服务：工单取消、只退服务费
 *   <li>主商品退款：工单暂停 → 退款成功后联动单退服务费、取消工单，子单关闭
 *   <li>已完工服务的质量问题：redoService 免费返工；返工完成后再申请可同意退款
 *   <li>超 60 天未预约：履约取消、售后退服务费
 * </ol>
 *
 * 切片 W2F 补测（MinIO + easypost-mock，变更 iteration-5 #286–#289）：真实签收开放预约、改地址、未提货转快递、旧机回收、INCLUDED、技师爽约换服务方、
 * 已完工与部分件数联动、6 个定时任务入口、完工照片上传与隐私、12 个通知模板、弃购邮件（真实购物车）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ServiceAppointmentChainIntegrationTest {

    /** 隐私任务经异步事件派发到各模块再汇总回执，门禁并行、机器负载高时 30 秒不够（曾偶发 ConditionTimeout）。 */
    private static final Duration PRIVACY_WAIT = Duration.ofSeconds(90);

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final String BUYER_EMAIL = "install.buyer@example.test";
    static final String OPS_EMAIL = "ops.team@example.test";
    static final String EASYPOST_SECRET = "easypost_whsec_test_local_only";
    static final byte[] PHOTO = "fake-jpeg-bytes".getBytes(StandardCharsets.UTF_8);

    @SuppressWarnings("resource")
    static final GenericContainer<?> MINIO = SharedContainers.minio();

    @SuppressWarnings("resource")
    static final GenericContainer<?> EASYPOST = SharedContainers.easyPostMock();

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        MAILPIT.start();
        MINIO.start();
        EASYPOST.start();
        String s3 = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> s3);
        r.add("shop.storage.s3.public-endpoint", () -> s3);
        r.add("shop.storage.s3.access-key", () -> "minio-test");
        r.add("shop.storage.s3.secret-key", () -> "minio-test-secret");
        r.add("shop.storage.s3.bucket", () -> "service-chain");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
        r.add(
                "shop.channel.easypost.base-url",
                () -> "http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112));
        r.add("shop.notification.ops-email", () -> OPS_EMAIL);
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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    javax.sql.DataSource dataSource;

    @Autowired
    org.springframework.modulith.events.IncompleteEventPublications incomplete;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    Browser buyer;
    String addressId;
    String provider;
    String goods;
    String deliveryInstall;
    String install;
    int payCounter;
    long wh;
    String leaf;
    String brand;

    // ---------------------------------------------------------------- 0. 后台准备

    @Test
    @Order(0)
    void adminSetsUpProviderCapacityAndServices() throws Exception {
        admin = new Browser();
        adminLogin(admin);
        wh = warehouse();
        provider = adminOk(
                        "POST",
                        "/api/admin/v1/service/providers",
                        Map.of(
                                "providerCode", "SELF-" + tag,
                                "providerType", "SELF",
                                "name", "Install Team " + tag,
                                "contactPhone", "+14155550100",
                                "contactEmail", "team@example.test",
                                "integrationMode", "MANUAL"))
                .get("id")
                .asString();
        // 基础资质未审核：不能启用
        HttpResponse<String> early = admin.post("/api/admin/v1/service/providers/" + provider + "/resume", "{}");
        assertThat(early.statusCode()).as(early.body()).isEqualTo(422);
        for (String type : List.of("GENERAL_LIABILITY", "WORKERS_COMP")) {
            String lid = adminOk(
                            "POST",
                            "/api/admin/v1/service/providers/" + provider + "/licenses",
                            Map.of(
                                    "licenseType",
                                    type,
                                    "licenseNo",
                                    type + "-" + tag,
                                    "validFrom",
                                    LocalDate.now().minusDays(1).toString(),
                                    "validTo",
                                    LocalDate.now().plusYears(1).toString()))
                    .get("id")
                    .asString();
            adminOk("POST", "/api/admin/v1/service/licenses/" + lid + "/review", Map.of("approved", true));
        }
        adminOk("POST", "/api/admin/v1/service/providers/" + provider + "/resume", Map.of());
        adminPut(
                "/api/admin/v1/service/providers/" + provider + "/areas",
                List.of(
                        Map.of(
                                "zipPrefix",
                                "946",
                                "serviceType",
                                "DELIVERY_INSTALL",
                                "timeZone",
                                "America/Los_Angeles",
                                "leadDays",
                                0),
                        Map.of(
                                "zipPrefix",
                                "946",
                                "serviceType",
                                "INSTALL",
                                "timeZone",
                                "America/Los_Angeles",
                                "leadDays",
                                0)));
        adminPut(
                "/api/admin/v1/service/providers/" + provider + "/capacity",
                Map.of(
                        "from", LocalDate.now().plusDays(3).toString(),
                        "to", LocalDate.now().plusDays(10).toString(),
                        "windows",
                                List.of(
                                        Map.of("windowCode", "AM", "start", "08:00", "end", "12:00", "capacity", 5),
                                        Map.of("windowCode", "PM", "start", "16:00", "end", "20:00", "capacity", 5))));
        adminPut(
                "/api/admin/v1/inventory/warehouses/" + wh + "/service-capabilities",
                Map.of(
                        "capabilities",
                        List.of(Map.of(
                                "serviceType",
                                "DELIVERY_INSTALL",
                                "providerId",
                                provider,
                                "zipPrefixes",
                                List.of("946"),
                                "enabled",
                                true))));
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Home " + tag))
                .get("id")
                .asString();
        leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "AC " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Cool " + tag))
                .get("id")
                .asString();
        goods = goodsOffer(leaf, brand, "G");
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(goods, "300.00"));
        inbound(wh, goods, 50);
        deliveryInstall = serviceOffer(leaf, brand, "DI", "DELIVERY_INSTALL", "120.00");
        install = serviceOffer(leaf, brand, "IN", "INSTALL", "80.00");
        adminPut(
                "/api/admin/v1/offers/" + goods + "/services",
                List.of(
                        Map.of(
                                "serviceOfferId",
                                deliveryInstall,
                                "mode",
                                "OPTIONAL",
                                "exclusiveGroup",
                                "INSTALL",
                                "requiresOnSite",
                                false,
                                "sortOrder",
                                1),
                        Map.of(
                                "serviceOfferId",
                                install,
                                "mode",
                                "OPTIONAL",
                                "exclusiveGroup",
                                "INSTALL",
                                "requiresOnSite",
                                false,
                                "sortOrder",
                                2)));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + goods, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Chain flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10},{\"serviceLevel\":\"EXPEDITED\",\"regionType\":\"ALL\",\"undeliverable\":false,"
                                + "\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"14.99\",\"currency\":\"USD\"},\"priority\":10}]}"));
        buyer = new Browser();
        login(buyer, BUYER_EMAIL);
        addressId = createAddress(buyer);
        // 商品页服务卡片：按邮编校验覆盖
        JsonNode card = body(buyer.get("/api/buyer/v1/offers/" + goods + "/services?zip=94607"));
        assertThat(card).hasSize(2);
        assertThat(card.get(0).get("covered").asBoolean()).isTrue();
        JsonNode far = body(buyer.get("/api/buyer/v1/offers/" + goods + "/services?zip=10001"));
        assertThat(far.get(0).get("covered").asBoolean()).isFalse();
        // 服务 offer 不能单独加购
        HttpResponse<String> alone =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + install + "\",\"quantity\":\"1\"}");
        assertThat(alone.statusCode()).as(alone.body()).isGreaterThanOrEqualTo(400);
    }

    // ---------------------------------------------------------------- 1. 送装一体

    @Test
    @Order(1)
    void deliveryInstallHoldsSlotDispatchesPicksUpAndCompletes() throws Exception {
        JsonNode page = session(deliveryInstall);
        JsonNode services = page.get("components").get("services").get("data");
        assertThat(services.get("slotPickers")).hasSize(1);
        // 未选时段：提交被阻断
        assertThat(blockCodes(page)).contains("SLOT_REQUIRED");
        // 运费不收：服务方配送
        JsonNode picker = services.get("slotPickers").get(0);
        String slotId = picker.get("slots").get(0).get("slotId").asString();
        String key = picker.get("serviceLineKey").asString();
        page = hold(page, key, slotId);
        assertThat(blockCodes(page)).doesNotContain("SLOT_REQUIRED");
        assertThat(slot(slotId, "held")).isEqualTo(1);
        // 同键再选同一时段：原地续期，不重复占
        page = hold(page, key, slotId);
        assertThat(slot(slotId, "held")).isEqualTo(1);
        assertThat(new BigDecimal(page.get("components")
                                .get("summary")
                                .get("data")
                                .get("freight")
                                .get("amount")
                                .asString())
                        .signum())
                .isZero();

        Placed p = submit(page);
        Map<String, Object> o = order(p.orderNo);
        assertThat(o.get("order_flow_type")).isEqualTo("PHYSICAL_WITH_INSTALL");
        assertThat(o.get("ship_mode")).isEqualTo("PROVIDER_DELIVERY");
        assertThat(jdbc.sql("SELECT parent_order_no FROM slot_hold WHERE slot_id = ? AND status = 'HELD'")
                        .param(Long.parseLong(slotId))
                        .query(String.class)
                        .single())
                .isEqualTo(p.parent);
        pay(p);

        // 付款后：占用转预订、工单自动派单、暂停自动完成
        String wo =
                await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(p.orderNo, "DISPATCHED"), v -> v != null);
        assertThat(slot(slotId, "held")).isZero();
        assertThat(slot(slotId, "booked")).isEqualTo(1);
        Map<String, Object> d = delivery(p.orderNo);
        assertThat(d.get("ship_mode")).isEqualTo("PROVIDER_DELIVERY");
        assertThat(d.get("status")).isEqualTo("PENDING_PROVIDER_PICKUP");
        await().atMost(Duration.ofSeconds(20)).until(() -> holds(p.orderNo) == 1);

        // 提货出库
        adminOk("POST", "/api/admin/v1/service/deliveries/" + d.get("delivery_no") + "/pickup", Map.of());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(order(p.orderNo).get("status")).isEqualTo("SHIPPED"));

        adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo + "/record",
                Map.of("requestId", "s-" + wo, "status", "STARTED"));
        // 完工必须附凭证
        HttpResponse<String> noProof = admin.post(
                "/api/admin/v1/service/work-orders/" + wo + "/record",
                "{\"requestId\":\"c0-" + wo + "\",\"status\":\"COMPLETED\"}");
        assertThat(noProof.statusCode()).as(noProof.body()).isEqualTo(422);
        adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo + "/record",
                Map.of("requestId", "c-" + wo, "status", "COMPLETED", "fileKeys", List.of(uploadedProof(wo))));
        // 完工 = 发货单签收，解除 SERVICE_PENDING，开始计自动完成
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Map<String, Object> done = order(p.orderNo);
            assertThat(done.get("delivered_at")).isNotNull();
            assertThat(holds(p.orderNo)).isZero();
            assertThat(done.get("auto_complete_at")).isNotNull();
        });
        assertThat(delivery(p.orderNo).get("status")).isEqualTo("DELIVERED");
        assertNoStuckListeners();
    }

    // ---------------------------------------------------------------- 2. 未付款关单释放时段

    @Test
    @Order(2)
    void cancelingUnpaidOrderReleasesTheSlot() throws Exception {
        JsonNode page = session(deliveryInstall);
        JsonNode picker = page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        String slotId = picker.get("slots").get(1).get("slotId").asString();
        page = hold(page, picker.get("serviceLineKey").asString(), slotId);
        Placed p = submit(page);
        assertThat(slot(slotId, "held")).isEqualTo(1);
        HttpResponse<String> c = buyer.post("/api/buyer/v1/orders/" + p.orderNo + "/cancel", "{}");
        assertThat(c.statusCode()).as(c.body()).isBetween(200, 204);
        assertThat(slot(slotId, "held")).isZero();
    }

    // ---------------------------------------------------------------- 3. 签收后安装、爽约

    @Test
    @Order(3)
    void installIsBookedAfterDeliveryAndSecondNoShowRefundsTheFee() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        JsonNode before = body(buyer.get("/api/buyer/v1/service-orders/" + wo));
        assertThat(before.get("workOrder").get("bookable").asBoolean()).isFalse();
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(body(buyer.get("/api/buyer/v1/service-orders/" + wo))
                                .get("workOrder")
                                .get("bookable")
                                .asBoolean())
                        .isTrue());
        // 订单动作：BOOK_SERVICE 挂在服务行
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + p.orderNo)).toString())
                .contains("BOOK_SERVICE:");

        JsonNode slots = body(buyer.get("/api/buyer/v1/service-orders/" + wo + "/slots"));
        String first = slots.get(0).get("slotId").asString();
        String second = slots.get(1).get("slotId").asString();
        JsonNode booked = schedule(wo, first);
        assertThat(booked.get("status").asString()).isEqualTo("DISPATCHED");
        assertThat(booked.get("reschedulable").asBoolean()).isTrue();
        int firstBooked = slot(first, "booked");
        JsonNode moved = schedule(wo, second);
        assertThat(moved.get("scheduledDate").asString()).isNotNull();
        assertThat(slot(first, "booked")).isEqualTo(firstBooked - 1);

        // 距上门不足 24 小时：不可自助改约
        jdbc.sql(
                        "UPDATE service_work_order SET window_start = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 2 HOUR) WHERE work_order_no = ?")
                .param(wo)
                .update();
        HttpResponse<String> late =
                buyer.post("/api/buyer/v1/service-orders/" + wo + "/schedule", "{\"slotId\":\"" + first + "\"}");
        assertThat(late.statusCode()).as(late.body()).isEqualTo(422);
        assertThat(late.body()).contains("FUL_RESCHEDULE_TOO_LATE");

        record(wo, "BUYER_NO_SHOW", null);
        assertThat(status(wo)).isEqualTo("PENDING_SCHEDULE");
        schedule(wo, first);
        record(wo, "BUYER_NO_SHOW", null);
        assertThat(status(wo)).isEqualTo("FAILED");
        // 系统退服务费，商品不退
        long serviceItem = serviceItem(p.orderNo);
        try {
            // 本类只有 web 角色、没有 worker：负载高时监听器拿不到连接（Hikari 等 3 秒）就只能靠补投，这里按 worker 的做法补投
            // 轮询放慢到 5 秒：每次补投都重投全部未完成事件，频繁补投本身就会抢连接
            await().atMost(Duration.ofSeconds(60))
                    .pollInterval(Duration.ofSeconds(5))
                    .untilAsserted(() -> {
                        incomplete.resubmitIncompletePublicationsOlderThan(Duration.ofSeconds(15));
                        assertThat(aftersale(serviceItem))
                                .containsEntry("status", "REFUNDED")
                                .containsEntry("system_trigger", "WORK_ORDER_FAILED");
                    });
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            // 全量运行时偶发（变更 iteration-5 #306）：把现场带进失败信息，日志不保留时也能判断是哪一环
            throw new AssertionError("refund aftersale not reached: " + eventDiagnostics(p.orderNo, serviceItem), e);
        }
        assertThat(order(p.orderNo).get("status")).isNotEqualTo("CLOSED");
        await().atMost(Duration.ofSeconds(20)).until(() -> holds(p.orderNo) == 0);
    }

    // ---------------------------------------------------------------- 4. 买家取消未开工的服务

    @Test
    @Order(4)
    void buyerCancelsUnstartedServiceAndOnlyTheFeeIsRefunded() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        long item = serviceItem(p.orderNo);
        JsonNode eligibility =
                body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + p.orderNo + "&itemId=" + item));
        assertThat(eligibility.toString()).contains("SERVICE_NOT_NEEDED");
        applyService(p.orderNo, item, "REFUND_ONLY_UNSHIPPED", "SERVICE_NOT_NEEDED", "cancel-" + wo);
        assertThat(status(wo)).isEqualTo("CANCELLED");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(aftersale(item)).containsEntry("status", "REFUNDED"));
        assertThat(order(p.orderNo).get("status")).isNotEqualTo("CLOSED");
    }

    // ---------------------------------------------------------------- 5. 主商品退款联动

    @Test
    @Order(5)
    void mainItemRefundCancelsWorkOrderAndRefundsServiceThenClosesOrder() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        long item = serviceItem(p.orderNo);
        await().atMost(Duration.ofSeconds(20)).until(() -> delivery(p.orderNo) != null);
        HttpResponse<String> c = buyer.post("/api/buyer/v1/orders/" + p.orderNo + "/cancel", "{}");
        assertThat(c.statusCode()).as(c.body()).isBetween(200, 204);
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() -> {
            assertThat(status(wo)).isEqualTo("CANCELLED");
            assertThat(aftersale(item))
                    .containsEntry("status", "REFUNDED")
                    .containsEntry("system_trigger", "LINKED_SERVICE");
            assertThat(aftersale(item).get("linked_aftersale_no")).isNotNull();
            assertThat(order(p.orderNo).get("status")).isEqualTo("CLOSED");
            // 主商品售后单的运费全退，不因服务行未退而漏
            assertThat(order(p.orderNo).get("refund_status")).isEqualTo("FULL");
        });
        assertNoStuckListeners();
    }

    // ---------------------------------------------------------------- 6. 质量问题：返工与退款

    @Test
    @Order(6)
    void completedServiceQualityIssueIsRedoneThenRefunded() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(body(buyer.get("/api/buyer/v1/service-orders/" + wo))
                                .get("workOrder")
                                .get("bookable")
                                .asBoolean())
                        .isTrue());
        JsonNode slots = body(buyer.get("/api/buyer/v1/service-orders/" + wo + "/slots"));
        schedule(wo, slots.get(0).get("slotId").asString());
        record(wo, "STARTED", null);
        record(wo, "COMPLETED", List.of(uploadedProof(wo)));
        long item = serviceItem(p.orderNo);
        // 未完工前的取消已不可用；完工后走质量问题
        String no = applyService(p.orderNo, item, "REFUND_ONLY_SHIPPED", "INSTALL_QUALITY", "q1-" + wo);
        assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                        .param(no)
                        .query(String.class)
                        .single())
                .isEqualTo("WAIT_SELLER_AUDIT");
        adminOk("POST", "/api/admin/v1/aftersales/" + no + "/redo-service", Map.of("reason", "Fix leak"));
        Map<String, Object> closed = jdbc.sql("SELECT status, close_reason FROM aftersale_order WHERE aftersale_no = ?")
                .param(no)
                .query()
                .singleRow();
        assertThat(closed).containsEntry("status", "CLOSED").containsEntry("close_reason", "SERVICE_REDONE");
        String redo = jdbc.sql("SELECT work_order_no FROM service_work_order WHERE redo_of = ?")
                .param(wo)
                .query(String.class)
                .single();
        assertThat(status(redo)).isEqualTo("PENDING_SCHEDULE");
        assertThat(status(wo)).isEqualTo("COMPLETED");
        schedule(redo, slots.get(1).get("slotId").asString());
        record(redo, "STARTED", null);
        record(redo, "COMPLETED", List.of(uploadedProof(redo)));
        String again = applyService(p.orderNo, item, "REFUND_ONLY_SHIPPED", "INSTALL_QUALITY", "q2-" + wo);
        adminOk("POST", "/api/admin/v1/aftersales/" + again + "/approve", Map.of());
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                                .param(again)
                                .query(String.class)
                                .single())
                        .isEqualTo("REFUNDED"));
    }

    // ---------------------------------------------------------------- 7. 60 天未预约

    @Autowired
    org.springframework.context.ApplicationContext ctx;

    @Test
    @Order(7)
    void unbookedServiceExpiresAfterSixtyDaysAndFeeIsRefunded() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT expire_at FROM service_work_order WHERE work_order_no = ?")
                                .param(wo)
                                .query()
                                .singleRow()
                                .get("expire_at")
                        != null);
        jdbc.sql(
                        "UPDATE service_work_order SET expire_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 DAY) WHERE work_order_no = ?")
                .param(wo)
                .update();
        // 任务只在 worker 配置下注册；直接调用同一入口
        var api = ctx.getBean(com.yuanyuan.fulfillment.api.ServiceAppointmentApi.class);
        var expire = org.springframework.aop.support.AopUtils.getTargetClass(api)
                .getDeclaredMethod("expireOne", String.class);
        expire.setAccessible(true);
        // 经代理调用才有事务（模块事件在提交后投递）
        expire.invoke(api, wo);
        assertThat(status(wo)).isEqualTo("CANCELLED");
        long item = serviceItem(p.orderNo);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(aftersale(item))
                        .containsEntry("status", "REFUNDED")
                        .containsEntry("system_trigger", "SCHEDULE_EXPIRED"));
        await().atMost(Duration.ofSeconds(20)).until(() -> holds(p.orderNo) == 0);
    }

    // ---------------------------------------------------------------- 8. 购物车与结算的服务操作

    @Test
    @Order(8)
    void cartChangeServicesAndCheckoutToggleKeepOnePerExclusiveGroup() throws Exception {
        HttpResponse<String> added = buyer.post(
                "/api/buyer/v1/cart/items",
                "{\"offerId\":\"" + goods + "\",\"quantity\":\"1\",\"serviceOfferIds\":[\"" + install + "\"]}");
        assertThat(added.statusCode()).as(added.body()).isBetween(200, 201);
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        JsonNode line = null;
        for (JsonNode c : cart.get("components")) {
            if ("line".equals(c.path("type").asString())) {
                line = c.get("data");
            }
        }
        assertThat(line).isNotNull();
        assertThat(line.get("services").toString()).contains(install);
        // 小计含服务费（300 + 80）
        assertThat(new BigDecimal(cart.get("components")
                        .get("summary")
                        .get("data")
                        .get("itemAmount")
                        .get("amount")
                        .asString()))
                .isEqualByComparingTo("380.00");
        // 互斥组：传两个只留后者；不属于该商品的被去掉并提示
        HttpResponse<String> changed = buyer.post(
                "/api/buyer/v1/cart/actions",
                "{\"expectVersion\":" + cart.get("version").asLong()
                        + ",\"requestSeq\":1,\"actions\":[{\"type\":\"CHANGE_SERVICES\",\"lineKey\":\""
                        + line.get("lineKey").asString() + "\",\"serviceOfferIds\":[\"" + install + "\",\""
                        + deliveryInstall + "\",\"123\"]}]}");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(changed.body()).contains("SERVICE_DROPPED");
        // 去掉全部服务：清空要真正写库（回归：updateById 跳过 null，刷新后服务又回来了，变更 iteration-5 #413）；再选回来
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/actions",
                                "{\"expectVersion\":0,\"requestSeq\":2,\"actions\":[{\"type\":\"CHANGE_SERVICES\",\"lineKey\":\""
                                        + line.get("lineKey").asString() + "\",\"serviceOfferIds\":[]}]}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(jdbc.sql("SELECT service_offer_ids FROM cart_item WHERE id = ?")
                        .param(Long.parseLong(line.get("cartItemId").asString()))
                        .query((rs, i) -> java.util.Optional.ofNullable(rs.getString(1)))
                        .single())
                .isEmpty();
        assertThat(buyer.post(
                                "/api/buyer/v1/cart/actions",
                                "{\"expectVersion\":0,\"requestSeq\":3,\"actions\":[{\"type\":\"CHANGE_SERVICES\",\"lineKey\":\""
                                        + line.get("lineKey").asString() + "\",\"serviceOfferIds\":[\""
                                        + deliveryInstall
                                        + "\"]}]}")
                        .statusCode())
                .isEqualTo(200);
        // 购物车带服务进结算；TOGGLE_SERVICE 换成安装后，送装时段选择消失
        JsonNode session = body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[\""
                        + line.get("cartItemId").asString() + "\"],\"addressId\":\"" + addressId + "\"}"));
        assertThat(session.get("components").get("services").get("data").get("slotPickers"))
                .hasSize(1);
        JsonNode picker = session.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        String slotId = picker.get("slots").get(2).get("slotId").asString();
        session = hold(session, picker.get("serviceLineKey").asString(), slotId);
        int held = slot(slotId, "held");
        HttpResponse<String> toggled = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + session.get("sid").asString() + "/actions",
                "{\"expectVersion\":" + session.get("version").asLong() + ",\"requestSeq\":" + (++payCounter)
                        + ",\"actions\":[{\"type\":\"TOGGLE_SERVICE\",\"lineKey\":\""
                        + line.get("lineKey").asString()
                        + "\",\"serviceOfferId\":\"" + install + "\",\"selected\":true}]}");
        assertThat(toggled.statusCode()).as(toggled.body()).isEqualTo(200);
        assertThat(body(toggled).get("components").get("services").get("data").get("slotPickers"))
                .isEmpty();
        // 换掉送装一体：占用立即释放，不等 15 分钟
        assertThat(slot(slotId, "held")).isEqualTo(held - 1);
    }

    // ---------------------------------------------------------------- 9. 后台看板、技师端、改派、定时任务入口

    Object job(String method, Object... args) throws Exception {
        var api = ctx.getBean(com.yuanyuan.fulfillment.api.ServiceAppointmentApi.class);
        for (var m :
                org.springframework.aop.support.AopUtils.getTargetClass(api).getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(api, args);
            }
        }
        throw new IllegalArgumentException(method);
    }

    @SuppressWarnings("unchecked")
    List<String> dues(String method) throws Exception {
        return (List<String>) job(method, 100);
    }

    String deliveredBookable(String serviceOffer, Placed[] out) throws Exception {
        Placed p = placeAndPay(serviceOffer);
        out[0] = p;
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().until(() -> bookable(wo));
        return wo;
    }

    @Test
    @Order(9)
    void technicianCompletesWithProofAndOpsBoardsAndJobsWork() throws Exception {
        long accountId = Long.parseLong(
                body(admin.get("/api/admin/v1/session")).get("staffId").asString());
        String tech = adminOk(
                        "POST",
                        "/api/admin/v1/service/providers/" + provider + "/technicians",
                        Map.of(
                                "name",
                                "Sam Tech",
                                "phone",
                                "+14155550155",
                                "userId",
                                String.valueOf(accountId),
                                "skills",
                                List.of("INSTALL"),
                                "homeZip",
                                "94607",
                                "dailyCapacity",
                                4))
                .get("id")
                .asString();
        JsonNode provDetail = adminOk("GET", "/api/admin/v1/service/providers/" + provider, null);
        assertThat(provDetail.get("technicians").toString())
                .contains("Sam Tech")
                .doesNotContain("4155550155");
        assertThat(provDetail.get("contactMasked").asString()).doesNotContain("team@example.test");
        assertThat(adminOk("GET", "/api/admin/v1/service/providers", null).toString())
                .contains(provider);
        assertThat(adminOk("GET", "/api/admin/v1/service/providers/" + provider + "/capacity", null))
                .isNotEmpty();

        Placed[] holder = new Placed[1];
        String wo = deliveredBookable(install, holder);
        Placed p = holder[0];
        // 派单前地址不下发
        assertThat(adminOk("GET", "/api/admin/v1/service/work-orders/" + wo, null)
                        .path("addressLine")
                        .isNull())
                .isTrue();
        // 待预约提醒任务
        jdbc.sql(
                        "UPDATE service_work_order SET schedule_due_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 HOUR) WHERE work_order_no = ?")
                .param(wo)
                .update();
        assertThat(dues("dueReminders")).contains(wo);
        job("remindOne", wo);
        assertThat(dues("dueReminders")).doesNotContain(wo);
        // 运营代约、手工派单给技师
        JsonNode slots = adminOk("GET", "/api/admin/v1/service/work-orders/" + wo + "/slots", null);
        adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo + "/schedule",
                Map.of("slotId", slots.get(0).get("slotId").asString(), "requestId", "ops-" + wo));
        adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo + "/dispatch",
                Map.of("providerId", provider, "technicianId", tech));
        assertThat(adminOk("GET", "/api/admin/v1/service/work-orders?orderNo=" + p.orderNo, null)
                        .get("items")
                        .get(0)
                        .get("technicianId")
                        .asString())
                .isEqualTo(tech);
        assertThat(adminOk("GET", "/api/admin/v1/service/work-orders/" + wo, null)
                        .get("addressLine")
                        .asString())
                .contains("Oakland");
        for (String q : List.of("PENDING_DISPATCH", "OVERDUE_SCHEDULE", "EXCEPTION", "TODAY")) {
            adminOk("GET", "/api/admin/v1/service/work-orders?queue=" + q, null);
        }
        // 上门前一天提醒
        jdbc.sql(
                        "UPDATE service_work_order SET window_start = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 3 HOUR) WHERE work_order_no = ?")
                .param(wo)
                .update();
        assertThat(dues("dueVisitReminders")).contains(wo);
        job("visitRemindOne", wo);
        assertThat(dues("dueVisitReminders")).doesNotContain(wo);
        // 技师端：看到工单、开工、无凭证不能完工、凭证齐全完工
        assertThat(adminOk("GET", "/api/admin/v1/service/technician/work-orders", null)
                        .toString())
                .contains(wo);
        assertThat(adminOk("GET", "/api/admin/v1/service/technician/work-orders/" + wo, null)
                        .get("addressLine")
                        .asString())
                .contains("Oakland");
        adminOk("POST", "/api/admin/v1/service/technician/work-orders/" + wo + "/start", Map.of());
        HttpResponse<String> noProof = admin.post(
                "/api/admin/v1/service/technician/work-orders/" + wo + "/complete",
                "{\"requestId\":\"t0-" + wo + "\"}");
        assertThat(noProof.statusCode()).as(noProof.body()).isEqualTo(422);
        for (String proofType : List.of("AFTER_PHOTO", "SIGNATURE")) {
            JsonNode ticket = adminOk(
                    "POST",
                    "/api/admin/v1/service/technician/work-orders/" + wo + "/proof-uploads",
                    Map.of("contentType", "image/jpeg", "contentLength", PHOTO.length));
            put(ticket);
            adminOk(
                    "POST",
                    "/api/admin/v1/service/technician/work-orders/" + wo + "/proofs",
                    Map.of(
                            "proofType",
                            proofType,
                            "fileKey",
                            ticket.get("fileKey").asString()));
        }
        adminOk(
                "POST",
                "/api/admin/v1/service/technician/work-orders/" + wo + "/complete",
                Map.of("serialNo", "SN1", "requestId", "t1-" + wo));
        assertThat(status(wo)).isEqualTo("COMPLETED");
        assertThat(body(buyer.get("/api/buyer/v1/service-orders/" + wo))
                        .get("proofs")
                        .toString())
                .contains("AFTER_PHOTO");

        // 现场不具备条件须附照片；技师上报失败
        String wo2 = deliveredBookable(install, holder);
        schedule(
                wo2,
                body(buyer.get("/api/buyer/v1/service-orders/" + wo2 + "/slots"))
                        .get(0)
                        .get("slotId")
                        .asString());
        adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo2 + "/dispatch",
                Map.of("providerId", provider, "technicianId", tech));
        HttpResponse<String> noPhoto = admin.post(
                "/api/admin/v1/service/technician/work-orders/" + wo2 + "/exception",
                "{\"type\":\"SITE_NOT_READY\",\"fileKeys\":[],\"requestId\":\"e0-" + wo2 + "\"}");
        assertThat(noPhoto.statusCode()).as(noPhoto.body()).isEqualTo(422);
        adminOk(
                "POST",
                "/api/admin/v1/service/technician/work-orders/" + wo2 + "/exception",
                Map.of(
                        "type",
                        "SITE_NOT_READY",
                        "fileKeys",
                        List.of(uploadedProof(wo2)),
                        "remark",
                        "No outlet",
                        "requestId",
                        "e1-" + wo2));
        assertThat(status(wo2)).isEqualTo("FAILED");

        // 暂停服务方：已派未开工转人工改派；恢复；资质到期扫描停派
        String wo3 = deliveredBookable(install, holder);
        schedule(
                wo3,
                body(buyer.get("/api/buyer/v1/service-orders/" + wo3 + "/slots"))
                        .get(0)
                        .get("slotId")
                        .asString());
        assertThat(adminOk(
                                "POST",
                                "/api/admin/v1/service/providers/" + provider + "/suspend",
                                Map.of("reason", "QUALITY"))
                        .get("count")
                        .asInt())
                .isGreaterThanOrEqualTo(1);
        assertThat(status(wo3)).isEqualTo("SCHEDULED");
        assertThat(jdbc.sql("SELECT provider_id FROM service_work_order WHERE work_order_no = ?")
                        .param(wo3)
                        .query()
                        .singleRow()
                        .get("provider_id"))
                .isNull();
        assertThat(dues("dueDispatch")).doesNotContain(wo3);
        adminOk("POST", "/api/admin/v1/service/providers/" + provider + "/resume", Map.of());
        String sid0 = slots.get(0).get("slotId").asString();
        adminOk("POST", "/api/admin/v1/service/slots/" + sid0 + "/open", Map.of("open", false));
        adminOk("POST", "/api/admin/v1/service/slots/" + sid0 + "/open", Map.of("open", true));
        long pid = Long.parseLong(provider);
        jdbc.sql("UPDATE provider_license SET valid_to = ? WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                .params(LocalDate.now().plusDays(10), pid)
                .update();
        job("scanLicenses");
        assertThat(jdbc.sql(
                                "SELECT status FROM provider_license WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                        .param(pid)
                        .query(String.class)
                        .single())
                .isEqualTo("EXPIRING");
        jdbc.sql("UPDATE provider_license SET valid_to = ? WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                // 过期判定按站点业务日（#835）：测试机时区的“昨天”可能正是站点的今天，取前天才稳定过期
                .params(LocalDate.now().minusDays(2), pid)
                .update();
        job("scanLicenses");
        assertThat(adminOk("GET", "/api/admin/v1/service/providers/" + provider, null)
                        .get("provider")
                        .get("status")
                        .asString())
                .isEqualTo("SUSPENDED");
        assertThat(adminOk("GET", "/api/admin/v1/offers/" + goods + "/services", null))
                .hasSize(2);
        // 占用到期释放
        jdbc.sql(
                        "UPDATE provider_license SET valid_to = ?, status = 'VALID' WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                .params(LocalDate.now().plusYears(1), pid)
                .update();
        adminOk("POST", "/api/admin/v1/service/providers/" + provider + "/resume", Map.of());
        JsonNode page = session(deliveryInstall);
        JsonNode picker = page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        String slotId = picker.get("slots").get(3).get("slotId").asString();
        int held = slot(slotId, "held");
        hold(page, picker.get("serviceLineKey").asString(), slotId);
        assertThat(slot(slotId, "held")).isEqualTo(held + 1);
        jdbc.sql(
                        "UPDATE slot_hold SET expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE) WHERE slot_id = ? AND status = 'HELD'")
                .param(Long.parseLong(slotId))
                .update();
        for (String no : dues("dueHolds")) {
            job("expireHold", no);
        }
        assertThat(slot(slotId, "held")).isEqualTo(held);
    }

    // ================================================================ 补测（切片 W2F，变更 iteration-5 #286–#289）

    String goodsHaul;
    String goodsIncluded;
    String haul;
    String includedInstall;
    FulfillmentJobs carrierJobs;
    ServiceJobs serviceJobs;

    @Test
    @Order(10)
    void edgeScenarioSetup() throws Exception {
        adminPut(
                "/api/admin/v1/service/providers/" + provider + "/areas",
                List.of(area("DELIVERY_INSTALL"), area("INSTALL"), area("HAUL_AWAY")));
        // 前面的用例已占满部分时段
        adminPut(
                "/api/admin/v1/service/providers/" + provider + "/capacity",
                Map.of(
                        "from", LocalDate.now().plusDays(3).toString(),
                        "to", LocalDate.now().plusDays(10).toString(),
                        "windows",
                                List.of(
                                        Map.of("windowCode", "AM", "start", "08:00", "end", "12:00", "capacity", 60),
                                        Map.of("windowCode", "PM", "start", "16:00", "end", "20:00", "capacity", 60))));
        haul = serviceOffer(leaf, brand, "HA", "HAUL_AWAY", "30.00");
        includedInstall = serviceOffer(leaf, brand, "FREE", "INSTALL", "50.00");
        goodsHaul = goodsOffer(leaf, brand, "H");
        goodsIncluded = goodsOffer(leaf, brand, "I");
        for (String g : List.of(goodsHaul, goodsIncluded)) {
            adminOk("POST", "/api/admin/v1/prices/changes", priceChange(g, "200.00"));
            inbound(wh, g, 30);
        }
        adminPut(
                "/api/admin/v1/offers/" + goodsHaul + "/services",
                List.of(
                        Map.of(
                                "serviceOfferId",
                                install,
                                "mode",
                                "OPTIONAL",
                                "exclusiveGroup",
                                "INSTALL",
                                "requiresOnSite",
                                false,
                                "sortOrder",
                                1),
                        Map.of("serviceOfferId", haul, "mode", "OPTIONAL", "requiresOnSite", true, "sortOrder", 2)));
        adminPut(
                "/api/admin/v1/offers/" + goodsIncluded + "/services",
                List.of(Map.of(
                        "serviceOfferId",
                        includedInstall,
                        "mode",
                        "INCLUDED",
                        "requiresOnSite",
                        false,
                        "sortOrder",
                        1)));
        for (String g : List.of(goodsHaul, goodsIncluded)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + g, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }
        JsonNode setting = adminOk("GET", "/api/admin/v1/fulfillment/settings", null);
        admin.send(
                "PUT",
                "/api/admin/v1/fulfillment/settings",
                "{\"autoLabelEnabled\":" + setting.get("autoLabelEnabled").asBoolean() + ",\"coolingMinutes\":0"
                        + ",\"labelMode\":\"" + setting.get("labelMode").asString() + "\",\"shipTrigger\":\""
                        + setting.get("shipTrigger").asString() + "\",\"showTrackingBeforePickup\":"
                        + setting.get("showTrackingBeforePickup").asBoolean() + ",\"version\":"
                        + setting.get("version").asInt()
                        + "}",
                true);
        assertThat(adminOk("GET", "/api/admin/v1/fulfillment/settings", null)
                        .get("coolingMinutes")
                        .asInt())
                .isZero();
        carrierJobs = ctx.getAutowireCapableBeanFactory().createBean(FulfillmentJobs.class);
        serviceJobs = ctx.getAutowireCapableBeanFactory().createBean(ServiceJobs.class);
    }

    static Map<String, Object> area(String type) {
        return Map.of("zipPrefix", "946", "serviceType", type, "timeZone", "America/Los_Angeles", "leadDays", 0);
    }

    /** 真实发货：自动打单任务（easypost-mock 面单）→ 后台扫码出库，返回运单号。 */
    String shipViaCarrier(String orderNo) throws Exception {
        await().atMost(Duration.ofSeconds(20)).until(() -> delivery(orderNo) != null);
        carrierJobs.autoLabel();
        String tracking = jdbc.sql("SELECT tracking_no FROM package WHERE order_no = ? AND direction = 'OUTBOUND'")
                .param(orderNo)
                .query(String.class)
                .single();
        adminOk("POST", "/api/admin/v1/fulfillment/outbound/scan", Map.of("trackingNo", tracking));
        return tracking;
    }

    /** 推进模拟服务的轨迹并包成 EasyPost Event 自签投递到 webhook 入口。 */
    void advance(String tracking, String trackStatus) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> adv = http.send(
                HttpRequest.newBuilder(URI.create("http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112)
                                + "/_mock/trackers/" + tracking + "/advance?status=" + trackStatus))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(adv.statusCode()).as(adv.body()).isEqualTo(200);
        String event = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"tracker.updated\",\"result\":"
                + json.writeValueAsString(json.readTree(adv.body()).get("tracker")) + "}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                java.text.Normalizer.normalize(EASYPOST_SECRET, java.text.Normalizer.Form.NFKD)
                        .getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        HttpResponse<String> hook = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/logistics/easypost"))
                        .header("Content-Type", "application/json")
                        .header(
                                "X-Hmac-Signature",
                                "hmac-sha256-hex="
                                        + HexFormat.of().formatHex(mac.doFinal(event.getBytes(StandardCharsets.UTF_8))))
                        .POST(HttpRequest.BodyPublishers.ofString(event))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
    }

    Map<String, Object> workOrderRow(String wo) {
        return jdbc.sql("SELECT * FROM service_work_order WHERE work_order_no = ?")
                .param(wo)
                .query()
                .singleRow();
    }

    long workOrderItem(String wo) {
        return ((Number) workOrderRow(wo).get("item_id")).longValue();
    }

    long goodsItem(String orderNo) {
        return jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ? AND item_type = 'GOODS'")
                .param(orderNo)
                .query(Long.class)
                .single();
    }

    boolean bookable(String wo) throws Exception {
        return body(buyer.get("/api/buyer/v1/service-orders/" + wo))
                .get("workOrder")
                .get("bookable")
                .asBoolean();
    }

    Placed placeDeliveryInstall() throws Exception {
        JsonNode page = session(deliveryInstall);
        JsonNode picker = page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        String slotId = picker.get("slots").get(0).get("slotId").asString();
        page = hold(page, picker.get("serviceLineKey").asString(), slotId);
        Placed p = submit(page);
        pay(p);
        return p;
    }

    // ---------------------------------------------------------------- 真实签收 → 开放预约

    @Test
    @Order(11)
    void realCarrierDeliveryOpensBookingAndStartsTheClock() throws Exception {
        Placed p = placeAndPay(install);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        assertThat(bookable(wo)).isFalse();
        String tracking = shipViaCarrier(p.orderNo);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(order(p.orderNo).get("status")).isEqualTo("SHIPPED"));
        assertThat(bookable(wo)).as("发货不等于签收").isFalse();
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().until(() -> bookable(wo));
        Map<String, Object> row = workOrderRow(wo);
        assertThat(row.get("goods_delivered_at")).isNotNull();
        assertThat(row.get("schedule_due_at")).isNotNull();
        assertThat(row.get("expire_at")).isNotNull();
        // 签收后“请预约”第一封
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        !mails(BUYER_EMAIL, "Book your service appointment").isEmpty());
        assertThat(holds(p.orderNo)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 改地址

    String addressAt(String street, String city, String state, String zip) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Install Buyer\",\"phone\":\"+14155550123\",\"country\":\"US\","
                        + "\"region\":\"" + state + "\",\"city\":\"" + city + "\",\"line1\":\"" + street
                        + "\",\"postalCode\":\"" + zip + "\"},\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    @Test
    @Order(12)
    void changingTheAddressChecksCoverageAndZipChangeReturnsToPendingSchedule() throws Exception {
        Placed p = placeDeliveryInstall();
        String wo =
                await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(p.orderNo, "DISPATCHED"), v -> v != null);
        String slotId = String.valueOf(workOrderRow(wo).get("slot_id"));
        int booked = slot(slotId, "booked");
        String base = "/api/buyer/v1/orders/parents/" + p.parent + "/address-change";

        // 没有服务方覆盖：预览不可改、提交拒绝、工单不动
        String far = addressAt("1 Broadway", "New York", "NY", "10001");
        JsonNode preview = body(buyer.get(base + "/preview?addressId=" + far));
        assertThat(preview.get("modifiable").asBoolean()).isFalse();
        assertThat(preview.get("reasonCode").asString()).isEqualTo("SERVICE_NOT_COVERED");
        HttpResponse<String> rejected = buyer.post(base, "{\"addressId\":\"" + far + "\",\"expectedVersion\":1}");
        assertThat(rejected.statusCode()).as(rejected.body()).isGreaterThanOrEqualTo(400);
        assertThat(status(wo)).isEqualTo("DISPATCHED");

        // 同邮编换街道：工单地址更新，时段不动
        String sameZip = addressAt("9 Clay St", "Oakland", "CA", "94607");
        HttpResponse<String> moved = buyer.post(base, "{\"addressId\":\"" + sameZip + "\",\"expectedVersion\":1}");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        assertThat(status(wo)).isEqualTo("DISPATCHED");
        assertThat(slot(slotId, "booked")).isEqualTo(booked);
        assertThat(body(buyer.get("/api/buyer/v1/service-orders/" + wo))
                        .get("addressLine")
                        .asString())
                .contains("9 Clay St");

        // 邮编变化：释放时段、清服务方、回待预约，买家重新选（送装一体不等签收）
        String newZip = addressAt("5 Hollis St", "Emeryville", "CA", "94608");
        HttpResponse<String> rezoned = buyer.post(base, "{\"addressId\":\"" + newZip + "\",\"expectedVersion\":2}");
        assertThat(rezoned.statusCode()).as(rezoned.body()).isEqualTo(200);
        Map<String, Object> row = workOrderRow(wo);
        assertThat(row.get("status")).isEqualTo("PENDING_SCHEDULE");
        assertThat(row.get("provider_id")).isNull();
        assertThat(row.get("slot_id")).isNull();
        assertThat(row.get("service_zip")).isEqualTo("94608");
        assertThat(row.get("schedule_due_at")).isNotNull();
        assertThat(slot(slotId, "booked")).isEqualTo(booked - 1);
        assertThat(bookable(wo)).isTrue();
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        !mails(BUYER_EMAIL, "News about your service visit").isEmpty());
        JsonNode slots = body(buyer.get("/api/buyer/v1/service-orders/" + wo + "/slots"));
        assertThat(schedule(wo, slots.get(0).get("slotId").asString())
                        .get("status")
                        .asString())
                .isEqualTo("DISPATCHED");
        // 恢复默认地址之外的改动不影响后续：其余用例用 addressId
    }

    // ---------------------------------------------------------------- #124 未提货转快递

    @Test
    @Order(13)
    void cancelledDeliveryInstallBeforePickupConvertsToCarrierAndShips() throws Exception {
        Placed p = placeDeliveryInstall();
        String wo =
                await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(p.orderNo, "DISPATCHED"), v -> v != null);
        assertThat(delivery(p.orderNo).get("status")).isEqualTo("PENDING_PROVIDER_PICKUP");
        long item = serviceItem(p.orderNo);
        applyService(p.orderNo, item, "REFUND_ONLY_UNSHIPPED", "SERVICE_NOT_NEEDED", "c124-" + wo);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(status(wo)).isEqualTo("CANCELLED");
            assertThat(aftersale(item)).containsEntry("status", "REFUNDED");
            assertThat(holds(p.orderNo)).isZero();
        });
        Map<String, Object> d = delivery(p.orderNo);
        assertThat(d.get("ship_mode")).isEqualTo("CARRIER");
        assertThat(d.get("status")).isEqualTo("PENDING_LABEL");
        // 商品照常经快递到买家：自动打单、出库、签收
        String tracking = shipViaCarrier(p.orderNo);
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(order(p.orderNo).get("delivered_at")).isNotNull());
        assertThat(order(p.orderNo).get("status")).isNotEqualTo("CLOSED");
        assertNoStuckListeners();
    }

    // ---------------------------------------------------------------- 旧机回收合并上门

    @Test
    @Order(14)
    void haulAwayFollowsThePrimaryVisitAndIsRefundedWhenItIsCancelled() throws Exception {
        Placed p = submit(sessionFor(goodsHaul, 1, install, haul));
        pay(p);
        await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE") != null);
        String primary = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'INSTALL'")
                .param(p.orderNo)
                .query(String.class)
                .single();
        String companion = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'HAUL_AWAY'")
                .param(p.orderNo)
                .query(String.class)
                .single();
        assertThat(workOrderRow(companion).get("combined_with")).isEqualTo(primary);
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().until(() -> bookable(primary));
        assertThat(bookable(companion)).as("从属工单不单独预约").isFalse();
        assertThat(workOrderRow(companion).get("schedule_due_at")).as("提醒只对主工单").isNull();

        String slotId = firstSlot(primary);
        int booked = slot(slotId, "booked");
        schedule(primary, slotId);
        assertThat(slot(slotId, "booked")).as("回收不占产能").isEqualTo(booked + 1);
        Map<String, Object> c = workOrderRow(companion);
        assertThat(c.get("status")).isEqualTo("DISPATCHED");
        assertThat(c.get("scheduled_date")).isEqualTo(workOrderRow(primary).get("scheduled_date"));
        assertThat(c.get("provider_id")).isEqualTo(workOrderRow(primary).get("provider_id"));

        record(primary, "STARTED", null);
        assertThat(status(companion)).isEqualTo("IN_PROGRESS");
        record(primary, "COMPLETED", List.of(uploadedProof(primary)));
        assertThat(status(primary)).isEqualTo("COMPLETED");
        assertThat(status(companion)).isEqualTo("COMPLETED");
        await().atMost(Duration.ofSeconds(20)).until(() -> holds(p.orderNo) == 0);

        // 主工单取消：回收一并取消并退费
        Placed q = submit(sessionFor(goodsHaul, 1, install, haul));
        pay(q);
        await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(q.orderNo, "PENDING_SCHEDULE") != null);
        String primary2 = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'INSTALL'")
                .param(q.orderNo)
                .query(String.class)
                .single();
        String companion2 = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'HAUL_AWAY'")
                .param(q.orderNo)
                .query(String.class)
                .single();
        applyService(
                q.orderNo, workOrderItem(primary2), "REFUND_ONLY_UNSHIPPED", "SERVICE_NOT_NEEDED", "h-" + primary2);
        long haulItem = workOrderItem(companion2);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(status(companion2)).isEqualTo("CANCELLED");
            assertThat(workOrderRow(companion2).get("cancel_reason")).isEqualTo("COMBINED_CANCELLED");
            assertThat(aftersale(haulItem))
                    .containsEntry("status", "REFUNDED")
                    .containsEntry("system_trigger", "LINKED_SERVICE");
        });

        // 按主行取消：主工单先带走回收工单，循环里回收工单的旧行不再撞版本冲突（变更 iteration-5 #849）
        Placed r = submit(sessionFor(goodsHaul, 1, install, haul));
        pay(r);
        await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(r.orderNo, "PENDING_SCHEDULE") != null);
        String primary3 = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'INSTALL'")
                .param(r.orderNo)
                .query(String.class)
                .single();
        String companion3 = jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND service_type = 'HAUL_AWAY'")
                .param(r.orderNo)
                .query(String.class)
                .single();
        long parentItem = ((Number) workOrderRow(primary3).get("parent_item_id")).longValue();
        assertThat(((Number) workOrderRow(companion3).get("parent_item_id")).longValue())
                .isEqualTo(parentItem);
        var api = ctx.getBean(com.yuanyuan.fulfillment.api.ServiceAppointmentApi.class);
        var cancelled =
                api.cancelWorkOrders(new com.yuanyuan.fulfillment.api.ServiceAppointmentApi.CancelWorkOrdersCommand(
                        r.orderNo, parentItem, "SERVICE_NOT_NEEDED", "cw-" + primary3));
        assertThat(cancelled)
                .extracting(com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView::workOrderNo)
                .containsExactlyInAnyOrder(primary3, companion3);
        assertThat(status(primary3)).isEqualTo("CANCELLED");
        assertThat(status(companion3)).isEqualTo("CANCELLED");
        assertThat(workOrderRow(companion3).get("cancel_reason")).isEqualTo("COMBINED_CANCELLED");
        assertNoStuckListeners();
    }

    // ---------------------------------------------------------------- INCLUDED 服务

    @Test
    @Order(15)
    void includedServiceHasNoRefundButFailureAndMainRefundStillEndTheWorkOrder() throws Exception {
        Placed p = submit(sessionFor(goodsIncluded, 1));
        pay(p);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        long item = serviceItem(p.orderNo);
        assertThat(new BigDecimal(jdbc.sql("SELECT pay_amount FROM order_item WHERE item_id = ?")
                                .param(item)
                                .query(String.class)
                                .single())
                        .signum())
                .isZero();
        delivered(p.orderNo);
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().until(() -> bookable(wo));
        schedule(wo, firstSlot(wo));
        record(wo, "SITE_NOT_READY", List.of(uploadedProof(wo)));
        assertThat(status(wo)).isEqualTo("FAILED");
        // 没有钱可退：不建售后单；暂停解除，主商品不受影响
        await().atMost(Duration.ofSeconds(20)).until(() -> holds(p.orderNo) == 0);
        assertNoStuckListeners();
        assertThat(aftersale(item)).isEmpty();
        assertThat(order(p.orderNo).get("status")).isNotEqualTo("CLOSED");

        // 主商品全额退款：直接取消工单，子单关闭
        Placed q = submit(sessionFor(goodsIncluded, 1));
        pay(q);
        String wo2 = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(q.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        await().atMost(Duration.ofSeconds(20)).until(() -> delivery(q.orderNo) != null);
        HttpResponse<String> c = buyer.post("/api/buyer/v1/orders/" + q.orderNo + "/cancel", "{}");
        assertThat(c.statusCode()).as(c.body()).isBetween(200, 204);
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() -> {
            assertThat(status(wo2)).isEqualTo("CANCELLED");
            assertThat(order(q.orderNo).get("status")).isEqualTo("CLOSED");
            assertThat(order(q.orderNo).get("refund_status")).isEqualTo("FULL");
        });
        assertThat(aftersale(serviceItem(q.orderNo))).isEmpty();
    }

    // ---------------------------------------------------------------- 技师爽约换服务方

    String createProvider(String code) throws Exception {
        String id = adminOk(
                        "POST",
                        "/api/admin/v1/service/providers",
                        Map.of(
                                "providerCode", code + "-" + tag,
                                "providerType", "THIRD_PARTY",
                                "name", "Backup " + code,
                                "contactPhone", "+14155550101",
                                "contactEmail", "backup@example.test",
                                "integrationMode", "MANUAL",
                                "priority", 50))
                .get("id")
                .asString();
        for (String type : List.of("GENERAL_LIABILITY", "WORKERS_COMP")) {
            String lid = adminOk(
                            "POST",
                            "/api/admin/v1/service/providers/" + id + "/licenses",
                            Map.of(
                                    "licenseType",
                                    type,
                                    "licenseNo",
                                    type + "-" + code,
                                    "validFrom",
                                    LocalDate.now().minusDays(1).toString(),
                                    "validTo",
                                    LocalDate.now().plusYears(1).toString()))
                    .get("id")
                    .asString();
            adminOk("POST", "/api/admin/v1/service/licenses/" + lid + "/review", Map.of("approved", true));
        }
        adminOk("POST", "/api/admin/v1/service/providers/" + id + "/resume", Map.of());
        adminPut("/api/admin/v1/service/providers/" + id + "/areas", List.of(area("INSTALL")));
        return id;
    }

    /** 服务方 B 的 AM 时段 09:30–13:30（与 A 的 08:00–12:00 不同），容量可调。 */
    void capacityOfBackup(String id, LocalDate date, int capacity) throws Exception {
        adminPut(
                "/api/admin/v1/service/providers/" + id + "/capacity",
                Map.of(
                        "from",
                        date.toString(),
                        "to",
                        date.toString(),
                        "windows",
                        List.of(Map.of("windowCode", "AM", "start", "09:30", "end", "13:30", "capacity", capacity))));
    }

    static java.time.LocalDateTime utcOf(LocalDate date, String time) {
        return date.atTime(java.time.LocalTime.parse(time))
                .atZone(java.time.ZoneId.of("America/Los_Angeles"))
                .withZoneSameInstant(java.time.ZoneOffset.UTC)
                .toLocalDateTime();
    }

    /** 买家选 A 的 AM 时段。 */
    String bookWithPrimary(String wo, LocalDate date) throws Exception {
        String slotId = jdbc.sql(
                        "SELECT id FROM service_capacity_slot WHERE provider_id = ? AND service_date = ? AND window_code = 'AM'")
                .params(Long.parseLong(provider), date)
                .query(String.class)
                .single();
        schedule(wo, slotId);
        return slotId;
    }

    /** 第一个还有余量的时段。 */
    String firstSlot(String wo) throws Exception {
        for (JsonNode s : body(buyer.get("/api/buyer/v1/service-orders/" + wo + "/slots"))) {
            if (s.path("available").asBoolean(true)) {
                return s.get("slotId").asString();
            }
        }
        throw new AssertionError("no slot left for " + wo);
    }

    @Test
    @Order(16)
    void technicianNoShowMovesToAnotherProviderOrToManualQueue() throws Exception {
        String backup = createProvider("BK");
        LocalDate date = LocalDate.now().plusDays(9);
        capacityOfBackup(backup, date, 1);
        int backupBooked = 0;
        Placed[] h = new Placed[1];

        // 有余量：换到 B，时间窗口按 B 的时段（不能还显示 A 的时间）
        String wo = deliveredBookable(install, h);
        String slotA = bookWithPrimary(wo, date);
        int aBooked = slot(slotA, "booked");
        record(wo, "TECHNICIAN_NO_SHOW", null);
        Map<String, Object> row = workOrderRow(wo);
        assertThat(row.get("status")).isEqualTo("DISPATCHED");
        assertThat(String.valueOf(row.get("provider_id"))).isEqualTo(backup);
        assertThat(((Number) row.get("reassign_count")).intValue()).isEqualTo(1);
        assertThat(slot(slotA, "booked")).isEqualTo(aBooked - 1);
        String slotB = String.valueOf(row.get("slot_id"));
        assertThat(slot(slotB, "booked")).isEqualTo(++backupBooked);
        assertThat(row.get("window_start")).isEqualTo(utcOf(date, "09:30"));
        assertThat(row.get("window_end")).isEqualTo(utcOf(date, "13:30"));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        !mails(BUYER_EMAIL, "News about your service visit").isEmpty());

        // B 满：转人工（清服务方，留在 SCHEDULED，不进重试派单），运营指派回 A
        String wo2 = deliveredBookable(install, h);
        String slotA2 = bookWithPrimary(wo2, date);
        record(wo2, "TECHNICIAN_NO_SHOW", null);
        Map<String, Object> manual = workOrderRow(wo2);
        assertThat(manual.get("status")).isEqualTo("SCHEDULED");
        assertThat(manual.get("provider_id")).isNull();
        assertThat(dues("dueDispatch")).doesNotContain(wo2);
        assertThat(slot(slotA2, "booked")).isEqualTo(aBooked - 1);
        adminOk("POST", "/api/admin/v1/service/work-orders/" + wo2 + "/dispatch", Map.of("providerId", provider));
        assertThat(status(wo2)).isEqualTo("DISPATCHED");
        assertThat(slot(slotA2, "booked")).isEqualTo(aBooked);
        assertThat(workOrderRow(wo2).get("window_start")).isEqualTo(utcOf(date, "08:00"));

        // 运营手工改派到时段不同的 B：时间窗口跟着换
        capacityOfBackup(backup, date, 2);
        adminOk("POST", "/api/admin/v1/service/work-orders/" + wo2 + "/dispatch", Map.of("providerId", backup));
        assertThat(workOrderRow(wo2).get("window_start")).isEqualTo(utcOf(date, "09:30"));
        assertThat(slot(slotB, "booked")).isEqualTo(2);

        // 后面的用例只用 A
        adminOk("POST", "/api/admin/v1/service/providers/" + backup + "/suspend", Map.of("reason", "TEST_DONE"));
    }

    /** 结算页选中的时段：本人占满最后一个名额后仍是选中且可选，不被其他服务方同窗口的时段替换（变更 iteration-5 #430）。 */
    @Test
    @Order(20)
    void heldSlotStaysSelectedWhenItFillsUpAndAnotherProviderHasTheSameWindow() throws Exception {
        String backup = createProvider("HB");
        adminPut("/api/admin/v1/service/providers/" + backup + "/areas", List.of(area("DELIVERY_INSTALL")));
        LocalDate date = LocalDate.now().plusDays(15);
        adminPut(
                "/api/admin/v1/service/providers/" + provider + "/capacity",
                Map.of(
                        "from",
                        date.toString(),
                        "to",
                        date.toString(),
                        "windows",
                        List.of(Map.of("windowCode", "AM", "start", "08:00", "end", "12:00", "capacity", 1))));
        capacityOfBackup(backup, date, 1);

        // 第一位买家会话：占第一家的最后一个名额，第二家同窗口还有余量
        JsonNode page = session(deliveryInstall);
        JsonNode shown = amSlot(page, date);
        String first = shown.get("slotId").asString();
        page = hold(page, key(page), first);
        assertThat(slot(first, "held")).isEqualTo(1);
        JsonNode afterHold = page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        assertThat(afterHold.get("selectedSlotId").asString()).isEqualTo(first);
        assertThat(amSlot(page, date).get("slotId").asString()).isEqualTo(first);
        assertThat(amSlot(page, date).get("available").asBoolean()).isTrue();

        // 另一个会话看到的是第二家的时段；占满后本人同样选中且可选
        JsonNode other = session(deliveryInstall);
        JsonNode otherShown = amSlot(other, date);
        String second = otherShown.get("slotId").asString();
        assertThat(second).isNotEqualTo(first);
        assertThat(otherShown.get("available").asBoolean()).isTrue();
        other = hold(other, key(other), second);
        assertThat(amSlot(other, date).get("slotId").asString()).isEqualTo(second);
        assertThat(amSlot(other, date).get("available").asBoolean()).isTrue();

        // 第三个会话没有占用：都满，不可选
        assertThat(amSlot(session(deliveryInstall), date).get("available").asBoolean())
                .isFalse();

        adminOk("POST", "/api/admin/v1/service/providers/" + backup + "/suspend", Map.of("reason", "TEST_DONE"));
    }

    static String key(JsonNode page) {
        return page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0)
                .get("serviceLineKey")
                .asString();
    }

    static JsonNode amSlot(JsonNode page, LocalDate date) {
        for (JsonNode s : page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0)
                .get("slots")) {
            if (date.toString().equals(s.get("date").asString())
                    && "AM".equals(s.get("windowCode").asString())) {
                return s;
            }
        }
        throw new AssertionError("no AM slot on " + date + " in " + page);
    }

    // ---------------------------------------------------------------- 已完工服务费联动、部分件数联动

    @Test
    @Order(17)
    void sellerFaultRefundOfTheMainItemAlsoRefundsACompletedService() throws Exception {
        Placed[] h = new Placed[1];
        String wo = deliveredBookable(install, h);
        Placed p = h[0];
        schedule(wo, firstSlot(wo));
        record(wo, "STARTED", null);
        record(wo, "COMPLETED", List.of(uploadedProof(wo)));
        long service = serviceItem(p.orderNo);
        adminOk(
                "POST",
                "/api/admin/v1/aftersales/on-behalf",
                Map.of(
                        "orderNo",
                        p.orderNo,
                        "type",
                        "REFUND_ONLY_SHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(goodsItem(p.orderNo)), "quantity", "1")),
                        "reasonCode",
                        "DEFECTIVE",
                        "description",
                        "Unit arrived broken",
                        "force",
                        true));
        await().atMost(Duration.ofSeconds(40))
                .untilAsserted(() -> assertThat(aftersale(service))
                        .containsEntry("status", "REFUNDED")
                        .containsEntry("system_trigger", "LINKED_SERVICE"));
        assertThat(aftersale(service).get("linked_aftersale_no")).isNotNull();
        assertThat(status(wo)).as("工单保持完工").isEqualTo("COMPLETED");
        assertNoStuckListeners();
    }

    @Test
    @Order(18)
    void partialRefundOfTheMainItemRefundsThatShareAndKeepsTheVisitForTheRest() throws Exception {
        Placed p = submit(sessionFor(goods, 2, install));
        pay(p);
        String wo = await().atMost(Duration.ofSeconds(30))
                .until(() -> workOrder(p.orderNo, "PENDING_SCHEDULE"), v -> v != null);
        assertThat(((Number) workOrderRow(wo).get("quantity")).intValue()).isEqualTo(2);
        await().atMost(Duration.ofSeconds(20)).until(() -> delivery(p.orderNo) != null);
        long service = serviceItem(p.orderNo);
        BigDecimal servicePaid = new BigDecimal(jdbc.sql("SELECT pay_amount FROM order_item WHERE item_id = ?")
                .param(service)
                .query(String.class)
                .single());
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        "part-" + wo,
                        "orderNo",
                        p.orderNo,
                        "type",
                        "REFUND_ONLY_UNSHIPPED",
                        "items",
                        List.of(Map.of("itemId", String.valueOf(goodsItem(p.orderNo)), "quantity", "1")),
                        "reasonCode",
                        "CHANGED_MIND",
                        "description",
                        "Only need one",
                        "evidenceKeys",
                        List.of())));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(40))
                .untilAsserted(() -> assertThat(aftersale(service))
                        .containsEntry("status", "REFUNDED")
                        .containsEntry("system_trigger", "LINKED_SERVICE"));
        BigDecimal refunded =
                jdbc.sql("""
                        SELECT a.refund_total FROM aftersale_order a JOIN aftersale_item i ON i.aftersale_no = a.aftersale_no
                         WHERE i.item_id = ? ORDER BY a.id DESC LIMIT 1""").param(service).query(BigDecimal.class).single();
        assertThat(refunded).isEqualByComparingTo(servicePaid.divide(BigDecimal.valueOf(2)));
        // 工单不取消、不再暂停，上门件数减为剩下的 1 件
        Map<String, Object> row = workOrderRow(wo);
        assertThat(row.get("status")).isEqualTo("PENDING_SCHEDULE");
        assertThat(row.get("hold_biz_no")).isNull();
        assertThat(((Number) row.get("quantity")).intValue()).isEqualTo(1);
        assertNoStuckListeners();
    }

    // ---------------------------------------------------------------- 定时任务入口

    @Test
    @Order(19)
    void everyServiceJobRunsThroughItsScheduledEntryPoint() throws Exception {
        // 派单重试：付款前资质失效 → 留在 SCHEDULED（有服务方）→ 恢复后任务派出
        long pid = Long.parseLong(provider);
        JsonNode page = session(deliveryInstall);
        JsonNode picker = page.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        page = hold(
                page,
                picker.get("serviceLineKey").asString(),
                picker.get("slots").get(0).get("slotId").asString());
        Placed p = submit(page);
        jdbc.sql("UPDATE provider_license SET valid_to = ? WHERE provider_id = ?")
                // 过期判定按站点业务日（#835）：测试机时区的“昨天”可能正是站点的今天，取前天才稳定过期
                .params(LocalDate.now().minusDays(2), pid)
                .update();
        pay(p);
        String wo =
                await().atMost(Duration.ofSeconds(30)).until(() -> workOrder(p.orderNo, "SCHEDULED"), v -> v != null);
        assertThat(workOrderRow(wo).get("provider_id")).isNotNull();
        serviceJobs.dispatch();
        assertThat(status(wo)).as("资质失效不派").isEqualTo("SCHEDULED");
        jdbc.sql("UPDATE provider_license SET valid_to = ? WHERE provider_id = ?")
                .params(LocalDate.now().plusYears(1), pid)
                .update();
        serviceJobs.dispatch();
        assertThat(status(wo)).isEqualTo("DISPATCHED");

        // 待预约提醒与 60 天到期
        Placed[] h = new Placed[1];
        String remind = deliveredBookable(install, h);
        String expire = deliveredBookable(install, h);
        long expireItem = workOrderItem(expire);
        jdbc.sql(
                        "UPDATE service_work_order SET schedule_due_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 HOUR) WHERE work_order_no = ?")
                .param(remind)
                .update();
        jdbc.sql(
                        "UPDATE service_work_order SET expire_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 HOUR) WHERE work_order_no = ?")
                .param(expire)
                .update();
        Object before = workOrderRow(remind).get("schedule_due_at");
        serviceJobs.schedule();
        assertThat(workOrderRow(remind).get("schedule_due_at")).isNotEqualTo(before);
        assertThat(status(expire)).isEqualTo("CANCELLED");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(aftersale(expireItem)).containsEntry("system_trigger", "SCHEDULE_EXPIRED"));

        // 上门前一天提醒
        String visit = deliveredBookable(install, h);
        schedule(visit, firstSlot(visit));
        jdbc.sql(
                        "UPDATE service_work_order SET window_start = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 3 HOUR) WHERE work_order_no = ?")
                .param(visit)
                .update();
        serviceJobs.visitReminders();
        assertThat(workOrderRow(visit).get("visit_reminded_at")).isNotNull();

        // 时段占用到期
        JsonNode holdPage = session(deliveryInstall);
        JsonNode holdPicker = holdPage.get("components")
                .get("services")
                .get("data")
                .get("slotPickers")
                .get(0);
        String holdSlot = holdPicker.get("slots").get(4).get("slotId").asString();
        int held = slot(holdSlot, "held");
        hold(holdPage, holdPicker.get("serviceLineKey").asString(), holdSlot);
        assertThat(slot(holdSlot, "held")).isEqualTo(held + 1);
        jdbc.sql(
                        "UPDATE slot_hold SET expires_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 MINUTE) WHERE slot_id = ? AND status = 'HELD'")
                .param(Long.parseLong(holdSlot))
                .update();
        serviceJobs.expireHolds();
        assertThat(slot(holdSlot, "held")).isEqualTo(held);

        // 资质扫描：30 天内到期标记并提醒运营
        jdbc.sql(
                        "UPDATE provider_license SET valid_to = ?, status = 'VALID' WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                .params(LocalDate.now().plusDays(10), pid)
                .update();
        serviceJobs.licenses();
        assertThat(jdbc.sql(
                                "SELECT status FROM provider_license WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                        .param(pid)
                        .query(String.class)
                        .single())
                .isEqualTo("EXPIRING");
        jdbc.sql(
                        "UPDATE provider_license SET valid_to = ?, status = 'VALID' WHERE provider_id = ? AND license_type = 'WORKERS_COMP'")
                .params(LocalDate.now().plusYears(1), pid)
                .update();
    }

    // ---------------------------------------------------------------- 完工照片：上传、校验、隐私

    /** 走运营上传接口：签发 → 直传 MinIO，返回文件键。 */
    String uploadedProof(String wo) throws Exception {
        JsonNode t = adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + wo + "/proof-uploads",
                Map.of("contentType", "image/jpeg", "contentLength", PHOTO.length));
        put(t);
        return t.get("fileKey").asString();
    }

    void put(JsonNode ticket) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ticket.get("putUrl").asString()))
                                .header(
                                        "Content-Type",
                                        ticket.get("contentType").asString())
                                .PUT(HttpRequest.BodyPublishers.ofByteArray(PHOTO))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    int httpGet(String url) throws Exception {
        return HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    String completedInstallWithProof(Placed[] h) throws Exception {
        String wo = deliveredBookable(install, h);
        schedule(wo, firstSlot(wo));
        record(wo, "STARTED", null);
        record(wo, "COMPLETED", List.of(uploadedProof(wo)));
        return wo;
    }

    @Test
    @Order(30)
    void proofUploadsOnlyAcceptKeysIssuedForThatWorkOrder() throws Exception {
        Placed[] h = new Placed[1];
        String a = deliveredBookable(install, h);
        String b = deliveredBookable(install, h);
        String slotsOf = firstSlot(a);
        schedule(a, slotsOf);
        schedule(b, slotsOf);
        record(a, "STARTED", null);
        // 不支持的类型、超大文件
        assertThat(admin.post(
                                "/api/admin/v1/service/work-orders/" + a + "/proof-uploads",
                                "{\"contentType\":\"application/pdf\",\"contentLength\":10}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(admin.post(
                                "/api/admin/v1/service/work-orders/" + a + "/proof-uploads",
                                "{\"contentType\":\"image/jpeg\",\"contentLength\":99999999}")
                        .statusCode())
                .isEqualTo(400);
        // 手填的键、别的工单签发的键、签发了但没传上去的键一律拒绝
        String foreign = uploadedProof(b);
        JsonNode notUploaded = adminOk(
                "POST",
                "/api/admin/v1/service/work-orders/" + a + "/proof-uploads",
                Map.of("contentType", "image/png", "contentLength", 5));
        for (String bad : List.of(
                "s/after.jpg",
                "product/2026/1.jpg",
                foreign,
                notUploaded.get("fileKey").asString())) {
            Map<String, Object> m = new HashMap<>();
            m.put("requestId", UUID.randomUUID().toString());
            m.put("status", "COMPLETED");
            m.put("fileKeys", List.of(bad));
            HttpResponse<String> rejected =
                    admin.post("/api/admin/v1/service/work-orders/" + a + "/record", json.writeValueAsString(m));
            assertThat(rejected.statusCode()).as(bad).isEqualTo(400);
            assertThat(rejected.body()).contains("FUL_PROOF_FILE_INVALID");
        }
        assertThat(status(a)).isEqualTo("IN_PROGRESS");
        // 匿名读不到；签名地址读得到；买家详情带完工照片地址
        String key = uploadedProof(a);
        record(a, "COMPLETED", List.of(key));
        JsonNode proof = body(buyer.get("/api/buyer/v1/service-orders/" + a))
                .get("proofs")
                .get(0);
        assertThat(proof.get("proofType").asString()).isEqualTo("AFTER_PHOTO");
        assertThat(httpGet(proof.get("url").asString())).isEqualTo(200);
        assertThat(httpGet("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/service-chain/" + key))
                .isEqualTo(403);
        // 已结束的工单不再签发
        assertThat(admin.post(
                                "/api/admin/v1/service/work-orders/" + a + "/proof-uploads",
                                "{\"contentType\":\"image/jpeg\",\"contentLength\":10}")
                        .statusCode())
                .isEqualTo(409);
    }

    @Test
    @Order(31)
    void proofsAreDeletedTwoYearsAfterTheVisitEndsUnlessHeld() throws Exception {
        Placed[] h = new Placed[1];
        String expired = completedInstallWithProof(h);
        jdbc.sql(
                        "INSERT INTO work_order_proof (id, work_order_no, proof_type, content, operator_type, operator_id, created_at)"
                                + " VALUES (?, ?, 'SERIAL_NO', 'SN-KEEP', 'OPS', '1', UTC_TIMESTAMP(3))")
                .params(System.nanoTime(), expired)
                .update();
        String recent = completedInstallWithProof(h);
        String held = completedInstallWithProof(h);
        String heldOrder = String.valueOf(workOrderRow(held).get("order_no"));
        for (String wo : List.of(expired, held)) {
            jdbc.sql(
                            "UPDATE service_work_order SET completed_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 731 DAY) WHERE work_order_no = ?")
                    .param(wo)
                    .update();
        }
        String expiredKey = jdbc.sql(
                        "SELECT file_key FROM work_order_proof WHERE work_order_no = ? AND proof_type = 'AFTER_PHOTO'")
                .param(expired)
                .query(String.class)
                .single();
        String expiredUrl = photoUrl(expired);
        assertThat(httpGet(expiredUrl)).isEqualTo(200);
        JsonNode hold = adminOk(
                "POST",
                "/api/admin/v1/privacy/holds",
                Map.of("scopeType", "ORDER", "scopeId", heldOrder, "reason", "Dispute"));
        serviceJobs.proofRetention();
        assertThat(proofTypes(expired)).containsExactly("SERIAL_NO");
        assertThat(httpGet(expiredUrl)).as(expiredKey).isEqualTo(404);
        assertThat(proofTypes(recent)).contains("AFTER_PHOTO");
        assertThat(proofTypes(held)).as("法律保留跳过").contains("AFTER_PHOTO");
        adminOk(
                "POST",
                "/api/admin/v1/privacy/holds/" + hold.get("holdNo").asString() + "/release",
                Map.of("reason", "Closed"));
        serviceJobs.proofRetention();
        assertThat(proofTypes(held)).isEmpty();
    }

    String photoUrl(String wo) throws Exception {
        for (JsonNode p : body(buyer.get("/api/buyer/v1/service-orders/" + wo)).get("proofs")) {
            if ("AFTER_PHOTO".equals(p.get("proofType").asString())) {
                return p.get("url").asString();
            }
        }
        throw new AssertionError("no completion photo on " + wo);
    }

    List<String> proofTypes(String wo) {
        return jdbc.sql("SELECT proof_type FROM work_order_proof WHERE work_order_no = ?")
                .param(wo)
                .query(String.class)
                .list();
    }

    @Test
    @Order(32)
    void privacyRequestsExportAndDeleteCompletionPhotosButKeepActiveOnes() throws Exception {
        Browser original = buyer;
        String originalAddress = addressId;
        buyer = new Browser();
        String email = "proof." + tag + "@example.test";
        long uid = Long.parseLong(login(buyer, email));
        addressId = createAddress(buyer);
        try {
            Placed[] h = new Placed[1];
            String done = completedInstallWithProof(h);
            String url = photoUrl(done);
            String active = deliveredBookable(install, h);
            schedule(active, firstSlot(active));
            record(active, "STARTED", null);
            adminOk(
                    "POST",
                    "/api/admin/v1/service/work-orders/" + active + "/record",
                    Map.of("requestId", "site-" + active, "status", "BUYER_NO_SHOW"));
            jdbc.sql(
                            "INSERT INTO work_order_proof (id, work_order_no, proof_type, file_key, operator_type, operator_id, created_at)"
                                    + " VALUES (?, ?, 'BEFORE_PHOTO', 'service/legacy-key.jpg', 'OPS', '1', UTC_TIMESTAMP(3))")
                    .params(System.nanoTime(), active)
                    .update();

            // 访问请求：回执条数；导出带凭证（类型与签名地址）
            String access = "acc-" + tag;
            String accessNo = body(buyer.post(
                            "/api/buyer/v1/privacy/requests", "{\"requestId\":\"" + access + "\",\"type\":\"ACCESS\"}"))
                    .get("requestNo")
                    .asString();
            await().atMost(PRIVACY_WAIT)
                    .until(() -> "DONE"
                            .equals(jdbc.sql(
                                            "SELECT status FROM privacy_task WHERE request_no = ? AND module = 'fulfillment'")
                                    .param(accessNo)
                                    .query(String.class)
                                    .single()));
            await().atMost(PRIVACY_WAIT)
                    .until(() -> "COMPLETED"
                            .equals(jdbc.sql("SELECT status FROM privacy_request WHERE request_no = ?")
                                    .param(accessNo)
                                    .query(String.class)
                                    .single()));
            JsonNode exported = body(buyer.get("/api/buyer/v1/privacy/requests/" + accessNo + "/export"));
            assertThat(exported.get("serviceProofs").toString()).contains(done).contains("AFTER_PHOTO");

            // 删除请求须订单都已完结（ClosureGuard）；订单完成后仍可能有进行中的工单（返工）
            jdbc.sql("UPDATE trade_order SET status = 'COMPLETED' WHERE user_id = ?")
                    .param(uid)
                    .update();
            // 删除请求：已结束工单的照片删除（对象也删）；进行中的保留并写进回执；订单记录保留
            String deleteNo = body(buyer.post(
                            "/api/buyer/v1/privacy/requests",
                            "{\"requestId\":\"del-" + tag + "\",\"type\":\"DELETE\"}"))
                    .get("requestNo")
                    .asString();
            await().atMost(PRIVACY_WAIT)
                    .until(() -> "COMPLETED"
                            .equals(jdbc.sql("SELECT status FROM privacy_request WHERE request_no = ?")
                                    .param(deleteNo)
                                    .query(String.class)
                                    .single()));
            assertThat(proofTypes(done)).isEmpty();
            assertThat(httpGet(url)).isEqualTo(404);
            assertThat(proofTypes(active)).contains("BEFORE_PHOTO");
            assertThat(jdbc.sql("SELECT completion_note FROM privacy_request WHERE request_no = ?")
                            .param(deleteNo)
                            .query(String.class)
                            .single())
                    .contains("Shipping and service records kept")
                    .contains("Service photos needed for a visit in progress");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM service_work_order WHERE work_order_no = ?")
                            .param(done)
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
        } finally {
            buyer = original;
            addressId = originalAddress;
        }
    }

    // ---------------------------------------------------------------- 12 个通知模板的内容（真实 SMTP）

    JsonNode mails(String to, String subject) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        String query =
                java.net.URLEncoder.encode("to:\"" + to + "\" subject:\"" + subject + "\"", StandardCharsets.UTF_8);
        return json.readTree(HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(URI.create(base + "/api/v1/search?query=" + query))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .body())
                .get("messages");
    }

    String mailText(String id) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        return json.readTree(HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(URI.create(base + "/api/v1/message/" + id))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .body())
                .get("Text")
                .asString();
    }

    @Test
    @Order(40)
    void everyServiceTemplateRendersForItsRecipient() throws Exception {
        // 模板编码 → 主题 → 正文必须出现的文字（变量都已替换，不含 {{，不含地址与电话）
        Map<String, String> buyerMails = new java.util.LinkedHashMap<>();
        buyerMails.put("Your service appointment is booked", "is booked for");
        buyerMails.put("Your service appointment was changed", "is now");
        buyerMails.put("Your service visit is tomorrow", "someone 18 or older");
        buyerMails.put("Your service visit has been assigned", "A service provider has been assigned");
        buyerMails.put("News about your service visit", "change the service provider or time");
        buyerMails.put("Your service is complete", "request a free fix or a refund");
        buyerMails.put("Book your service appointment", "within 60 days");
        buyerMails.put("Your service was canceled", "not booked within 60 days");
        buyerMails.put("We missed you", "A second missed visit");
        buyerMails.put("We could not complete your service", "could not be completed");
        for (Map.Entry<String, String> m : buyerMails.entrySet()) {
            await().atMost(Duration.ofSeconds(30))
                    .alias(m.getKey())
                    .until(() -> !mails(BUYER_EMAIL, m.getKey()).isEmpty());
            String text =
                    mailText(mails(BUYER_EMAIL, m.getKey()).get(0).get("ID").asString());
            assertThat(text)
                    .as(m.getKey())
                    .contains(m.getValue())
                    .containsPattern("order \\S+")
                    .contains("/account/services/WO")
                    .doesNotContain("{{")
                    .doesNotContain("Market St")
                    .doesNotContain("Clay St")
                    .doesNotContain("4155550123");
        }
        assertThat(mailText(mails(BUYER_EMAIL, "Your service appointment is booked")
                        .get(0)
                        .get("ID")
                        .asString()))
                .containsPattern("\\d{4}-\\d{2}-\\d{2} \\((AM|PM)\\)");
        // 待预约提醒不能对还没收到货的送装单说“已送达”（爽约、改地址也会回到待预约）
        assertThat(mailText(mails(BUYER_EMAIL, "Book your service appointment")
                        .get(0)
                        .get("ID")
                        .asString()))
                .doesNotContain("has been delivered");

        Map<String, String> opsMails = Map.of(
                "[Ops] Service provider license expiring", "Jobs stop being assigned",
                "[Ops] Service provider suspended", "work order(s) need reassigning");
        for (Map.Entry<String, String> m : opsMails.entrySet()) {
            await().atMost(Duration.ofSeconds(30))
                    .alias(m.getKey())
                    .until(() -> !mails(OPS_EMAIL, m.getKey()).isEmpty());
            assertThat(mailText(mails(OPS_EMAIL, m.getKey()).get(0).get("ID").asString()))
                    .contains(m.getValue())
                    .contains("/fulfillment/")
                    .doesNotContain("{{");
        }
    }

    // ---------------------------------------------------------------- 弃购：真实购物车行到邮件

    @Test
    @Order(41)
    void abandonedCartMailListsRealCartLinesFromTheRealCart() throws Exception {
        Browser b = new Browser();
        String email = "cart." + tag + "@example.test";
        String uid = login(b, email);
        HttpResponse<String> opted = b.send(
                "PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_EMAIL", "{\"optedIn\":true}", true);
        assertThat(opted.statusCode()).as(opted.body()).isBetween(200, 204);
        HttpResponse<String> added =
                b.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + goods + "\",\"quantity\":\"2\"}");
        assertThat(added.statusCode()).as(added.body()).isBetween(200, 201);
        // 把购物车推到提醒窗口（4–28 小时前）；读购物车不能改变“最近更新”
        jdbc.sql("UPDATE cart_meta SET updated_at = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 5 HOUR) WHERE user_id = ?")
                .param(Long.parseLong(uid))
                .update();
        Object updatedAt = jdbc.sql("SELECT updated_at FROM cart_meta WHERE user_id = ?")
                .param(Long.parseLong(uid))
                .query()
                .singleRow()
                .get("updated_at");
        assertThat(b.get("/api/buyer/v1/cart").statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT updated_at FROM cart_meta WHERE user_id = ?")
                        .param(Long.parseLong(uid))
                        .query()
                        .singleRow()
                        .get("updated_at"))
                .isEqualTo(updatedAt);
        config("notification.abandoned-cart.enabled", "true");
        config("site.legal.address", "30 N Gould St Ste N, Sheridan, WY 82801");
        try {
            Object service = ctx.getBean(Class.forName("com.yuanyuan.notification.application.AbandonedCartService"));
            var run = org.springframework.aop.support.AopUtils.getTargetClass(service)
                    .getDeclaredMethod("run");
            run.setAccessible(true);
            run.invoke(service);
            await().atMost(Duration.ofSeconds(20))
                    .until(() -> !mails(email, "left items in your cart").isEmpty());
            String id = mails(email, "left items in your cart").get(0).get("ID").asString();
            assertThat(mailText(id))
                    .contains("Window AC " + tag)
                    .contains("utm_campaign=abandoned_cart")
                    .contains("Sheridan, WY")
                    .doesNotContain("$");
            String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
            String headers = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(URI.create(base + "/api/v1/message/" + id + "/headers"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body();
            assertThat(headers).contains("List-Unsubscribe-Post").contains("One-Click");
            // 同一轮再跑不重发
            run.invoke(service);
            assertThat(mails(email, "left items in your cart")).hasSize(1);
        } finally {
            config("notification.abandoned-cart.enabled", "false");
        }
    }

    void config(String key, String value) throws Exception {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        var c = ctx.getBean(com.yuanyuan.common.config.SysConfig.class);
        c.getClass().getMethod("invalidate").invoke(c);
    }

    // ---------------------------------------------------------------- 辅助

    record Placed(String parent, String orderNo, String pay) {}

    JsonNode session(String serviceOffer) throws Exception {
        return sessionFor(goods, 1, serviceOffer);
    }

    JsonNode sessionFor(String offer, int quantity, String... services) throws Exception {
        String chosen = String.join("\",\"", services);
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + offer + "\",\"quantity\":\"" + quantity
                        + "\",\"serviceOfferIds\":[" + (services.length == 0 ? "" : "\"" + chosen + "\"")
                        + "]}],\"addressId\":\""
                        + addressId + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        return body(created);
    }

    JsonNode hold(JsonNode page, String key, String slotId) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/actions",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"requestSeq\":" + (++payCounter)
                        + ",\"actions\":[{\"type\":\"HOLD_SLOT\",\"serviceLineKey\":\"" + key + "\",\"slotId\":\""
                        + slotId
                        + "\"}]}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    List<String> blockCodes(JsonNode page) {
        List<String> out = new ArrayList<>();
        JsonNode m = page.get("messages");
        if (m != null) {
            m.forEach(x -> {
                if ("BLOCK".equals(x.get("level").asString())) {
                    out.add(x.get("code").asString());
                }
            });
        }
        return out;
    }

    Placed submit(JsonNode page) throws Exception {
        JsonNode comps = page.get("components");
        String token = comps.get("submitBar").get("data").get("submitToken").asString();
        String pay =
                comps.get("summary").get("data").get("payAmount").get("amount").asString();
        String ref = "pm_" + tag + (++payCounter);
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + ref + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return new Placed(
                body(r).get("parentOrderNo").asString(),
                body(r).get("orderNos").get(0).asString(),
                pay);
    }

    void pay(Placed p) throws Exception {
        long cents = new BigDecimal(p.pay).movePointRight(2).longValueExact();
        String pi = jdbc.sql(
                        "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                                + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(p.parent)
                .query(String.class)
                .single();
        String payload = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\","
                + "\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + cents + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_" + p.orderNo
                + "\",\"metadata\":{}}}}";
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        HttpResponse<String> hook = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                                .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(order(p.orderNo).get("status")).isNotEqualTo("WAIT_PAY"));
    }

    Placed placeAndPay(String serviceOffer) throws Exception {
        Placed p = submit(session(serviceOffer));
        pay(p);
        return p;
    }

    /** 主商品签收：本测试没有承运商模拟，按履约事件驱动（与承运商轨迹签收同一入口之后的路径）。 */
    void delivered(String orderNo) {
        Instant now = Instant.now();
        Map<String, Object> o = order(orderNo);
        jdbc.sql("UPDATE trade_order SET status = 'SHIPPED', shipped_at = UTC_TIMESTAMP(3) WHERE order_no = ?")
                .param(orderNo)
                .update();
        tx.executeWithoutResult(st -> publisher.publishEvent(new OrderDelivered(
                DomainEvent.newEventId(),
                orderNo,
                now,
                orderNo,
                (String) o.get("parent_order_no"),
                ((Number) o.get("user_id")).longValue(),
                ((Number) o.get("seller_id")).longValue(),
                now,
                "self.vsmall.2c")));
    }

    JsonNode schedule(String wo, String slotId) throws Exception {
        HttpResponse<String> r =
                buyer.post("/api/buyer/v1/service-orders/" + wo + "/schedule", "{\"slotId\":\"" + slotId + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    void record(String wo, String recordStatus, List<String> files) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("requestId", UUID.randomUUID().toString());
        m.put("status", recordStatus);
        if (files != null) {
            m.put("fileKeys", files);
        }
        adminOk("POST", "/api/admin/v1/service/work-orders/" + wo + "/record", m);
    }

    String applyService(String orderNo, long item, String type, String reason, String requestId) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/aftersales",
                json.writeValueAsString(Map.of(
                        "requestId",
                        requestId,
                        "orderNo",
                        orderNo,
                        "type",
                        type,
                        "items",
                        List.of(Map.of("itemId", String.valueOf(item))),
                        "reasonCode",
                        reason,
                        "description",
                        "service",
                        "evidenceKeys",
                        List.of())));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r).get("aftersaleNo").asString();
    }

    String workOrder(String orderNo, String st) {
        return jdbc.sql(
                        "SELECT work_order_no FROM service_work_order WHERE order_no = ? AND status = ? ORDER BY id DESC LIMIT 1")
                .params(orderNo, st)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    String status(String wo) {
        return jdbc.sql("SELECT status FROM service_work_order WHERE work_order_no = ?")
                .param(wo)
                .query(String.class)
                .single();
    }

    int slot(String slotId, String col) {
        return jdbc.sql("SELECT " + col + " FROM service_capacity_slot WHERE id = ?")
                .param(Long.parseLong(slotId))
                .query(Integer.class)
                .single();
    }

    Map<String, Object> order(String orderNo) {
        return jdbc.sql("SELECT * FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query()
                .singleRow();
    }

    Map<String, Object> delivery(String orderNo) {
        return jdbc
                .sql("SELECT * FROM delivery_order WHERE order_no = ? LIMIT 1")
                .param(orderNo)
                .query()
                .listOfRows()
                .stream()
                .findFirst()
                .orElse(null);
    }

    int holds(String orderNo) {
        return jdbc.sql("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = ? AND reason = 'SERVICE_PENDING'")
                .param(orderNo)
                .query(Integer.class)
                .single();
    }

    long serviceItem(String orderNo) {
        return jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ? AND item_type = 'SERVICE'")
                .param(orderNo)
                .query(Long.class)
                .single();
    }

    Map<String, Object> aftersale(long item) {
        return jdbc.sql("""
                        SELECT a.status, a.system_trigger, a.linked_aftersale_no FROM aftersale_order a
                        JOIN aftersale_item i ON i.aftersale_no = a.aftersale_no WHERE i.item_id = ?
                        ORDER BY a.id DESC LIMIT 1""").param(item).query().listOfRows().stream()
                .findFirst()
                .orElse(Map.of());
    }

    /** 事件链现场：未完成的事件、售后单、消费记录、连接池。 */
    String eventDiagnostics(String orderNo, long item) {
        Object pool = "unknown";
        if (dataSource instanceof com.zaxxer.hikari.HikariDataSource h && h.getHikariPoolMXBean() != null) {
            var m = h.getHikariPoolMXBean();
            pool = "active=" + m.getActiveConnections() + " idle=" + m.getIdleConnections() + " waiting="
                    + m.getThreadsAwaitingConnection();
        }
        return "incomplete=" + jdbc.sql("""
                        SELECT listener_id, publication_date FROM EVENT_PUBLICATION WHERE completion_date IS NULL
                         ORDER BY publication_date LIMIT 30""").query().listOfRows()
                + " aftersale=" + aftersale(item)
                + " consumed=" + jdbc.sql("""
                        SELECT consumer FROM consumed_event WHERE consumer LIKE 'aftersale.workOrder%'""").query(String.class).list()
                + " order=" + order(orderNo).get("status")
                + " pool=" + pool;
    }

    void assertNoStuckListeners() {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT listener_id FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND listener_id NOT LIKE 'com.yuanyuan.search.%'")
                                        .query(String.class)
                                        .list())
                        .isEmpty());
    }

    long warehouse() throws Exception {
        JsonNode r = adminOk(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                json.readTree("{\"code\":\"SV" + tag + "\",\"name\":\"Oakland " + tag
                        + "\",\"type\":\"SELF_OPERATED\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Main St\",\"city\":\"Oakland\","
                        + "\"state\":\"CA\",\"postalCode\":\"94607\",\"timezone\":\"America/Los_Angeles\","
                        + "\"cutoffTime\":\"14:00\",\"handlingDays\":1,\"capabilities\":[],\"priority\":1}"));
        return Long.parseLong(r.get("warehouseId").asString());
    }

    String goodsOffer(String leaf, String brand, String sku) throws Exception {
        String family = family(leaf, brand, "AC Unit " + sku);
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "sv-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "SV-" + tag + "-" + sku);
        product.put("title", "Window AC " + tag + ("G".equals(sku) ? "" : " " + sku));
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 60);
        product.put("mainImage", "http://localhost:9100/shop-media/product/g.jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "SV-" + tag + "-" + sku);
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String id =
                adminOk("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = ?")
                                .param(Long.parseLong(id))
                                .query(Long.class)
                                .single()
                        > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + id + "/content-review", Map.of("approve", true));
        return id;
    }

    String serviceOffer(String leaf, String brand, String sku, String kind, String price) throws Exception {
        String family = family(leaf, brand, "Service " + sku);
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "sv-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "SERVICE");
        product.put("modelNumber", "SV-" + tag + "-" + sku);
        product.put("title", kind + " service " + tag);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("mainImage", "http://localhost:9100/shop-media/product/s.jpg");
        product.put(
                "serviceSpec",
                Map.of(
                        "kind",
                        kind,
                        "requiresAppointment",
                        true,
                        "sameVisitAsDelivery",
                        kind.equals("DELIVERY_INSTALL"),
                        "includes",
                        List.of("Mounting"),
                        "excludes",
                        List.of("Electrical work")));
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "SV-" + tag + "-" + sku);
        o.put("productId", productId);
        o.put("fulfillmentType", "SERVICE_APPOINTMENT");
        o.put(
                "returnPolicy",
                Map.of("returnable", false, "returnDays", 0, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        o.put("publishIntent", true);
        String id = adminOk("POST", "/api/admin/v1/offers", o).get("offerId").asString();
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + id + "/content-review", Map.of("approve", true));
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(id, price));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + id, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        return id;
    }

    String family(String leaf, String brand, String name) throws Exception {
        return adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                name + " " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
    }

    static Map<String, Object> priceChange(String offerId, String amount) {
        return Map.of(
                "requestId",
                UUID.randomUUID().toString(),
                "reason",
                "chain",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
    }

    void inbound(long warehouseId, String offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouseId),
                                "type", "INBOUND",
                                "supplierName", "Supplier",
                                "lines",
                                        List.of(Map.of(
                                                "offerId",
                                                offerId,
                                                "quantity",
                                                String.valueOf(qty),
                                                "unitCost",
                                                "50.00"))))
                .get("adjustmentNo")
                .asString();
        adminOk("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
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
        HttpResponse<String> r = admin.send(
                method, path, payload == null ? null : json.writeValueAsString(payload), !"GET".equals(method));
        assertThat(r.statusCode()).as(path + " " + r.body()).isBetween(200, 204);
        return r.body() == null || r.body().isBlank() ? json.readTree("{}") : body(r);
    }

    void adminPut(String path, Object payload) throws Exception {
        adminOk("PUT", path, payload);
    }

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20)).until(() -> otp(email), c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    String otp(String to) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        JsonNode list = json.readTree(HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(base + "/api/v1/search?query=to:%22" + to + "%22"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
        for (JsonNode m : list.get("messages")) {
            java.util.regex.Matcher mm = java.util.regex.Pattern.compile("(\\d{6})")
                    .matcher(
                            m.get("Subject").asString() + " " + m.get("Snippet").asString());
            if (mm.find()) {
                return mm.group(1);
            }
        }
        return null;
    }

    String createAddress(Browser b) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Install Buyer\",\"phone\":\"+14155550123\",\"country\":\"US\","
                        + "\"region\":\"CA\",\"city\":\"Oakland\",\"line1\":\"1 Market St\",\"postalCode\":\"94607\"},"
                        + "\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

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
