package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.fulfillment.DelayNoticeResponded;
import com.yuanyuan.events.fulfillment.DelayNoticeSent;
import com.yuanyuan.events.fulfillment.DeliveryLabeled;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.fulfillment.PackageRecovered;
import com.yuanyuan.events.fulfillment.PackageReturnedToSender;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.PackageTrackingRecovered;
import com.yuanyuan.events.fulfillment.ReshipDeliveryShipped;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.events.fulfillment.ShipmentDelayed;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.fulfillment.api.DelayResponse;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.application.FulfillmentJobs;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockManageApi;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.context.ApplicationContext;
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
 * 迭代 3 切片 1 履约端到端（MySQL + Redis + easypost-mock 容器，从 deploy/docker/easypost-mock 构建；不连真实 EasyPost）：
 * <ul>
 *   <li>建单（幂等、冷静期）→ 自动打单任务（询价比价、购买面单、DeliveryLabeled / ShippingLabelCharged）→ 发货中心列表、合并打印 PDF → 扫码出库
 *       （库存出库、PackageShipped、OrderShipped、发货邮件）→ 交接单 → 轨迹 webhook（自签 X-Hmac-Signature；揽收、签收、OrderDelivered、重放、错签 400）→ 买家物流接口</li>
 *   <li>打单失败分类：余额不足（可重试退避）、地址无效与缺重量（转人工队列）→ 改地址后自动重打、人工批量打单覆盖称重</li>
 *   <li>售后协作：暂停 / 恢复、按行拦截（作废面单、已出库行失败）、补发（ReshipDeliveryShipped）、退货面单与首扫 / 签收（签收邮编不一致风控）、
 *       买家自寄与运单号冒用、作废退货面单与退费回传</li>
 *   <li>改地址（版本冲突、已出库、风控暂停与解除）；FTC 延迟（超期通知、同意、视为同意、须明确同意到期自动取消、买家取消）</li>
 *   <li>轨迹异常 / 恢复、退回发件人与仓库收回、丢件判定与找回、兜底轮询、作废重试、费用调整、已付关单取消、商家配送手工发货与无揽收检查、发货设置接口</li>
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 邮件路由到本类注册的捕获供应商（消息渠道 SPI，变更 iteration-4 #220）
            "shop.messaging.routes.email=capture"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FulfillmentFlowIntegrationTest {

    static final String WEBHOOK_SECRET = "easypost_whsec_test_local_only";
    static final long SELLER = 1L;
    static final long WH = 1L;
    static final long OFFER = 97001L;
    static final long PRODUCT = 87001L;
    static final String EMAIL = "ship.buyer@example.test";

    @SuppressWarnings("resource")
    static final GenericContainer<?> EASYPOST = SharedContainers.easyPostMock();

    @DynamicPropertySource
    static void easypost(DynamicPropertyRegistry r) {
        EASYPOST.start();
        r.add("shop.channel.easypost.base-url", FulfillmentFlowIntegrationTest::mockBase);
    }

    static String mockBase() {
        return "http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112);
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

        @Bean
        AccountFlowIntegrationTest.CapturingEmailSender capturingEmailSender() {
            return new AccountFlowIntegrationTest.CapturingEmailSender();
        }

        @Bean
        Events fulfillmentEvents() {
            return new Events();
        }
    }

    /** 履约发出的事件（发布时同步收到）。 */
    static class Events {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
            if (e.getClass().getPackageName().equals("com.yuanyuan.events.fulfillment")) {
                received.add(e);
            }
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
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    StockApi stock;

    @Autowired
    StockManageApi stockManage;

    @Autowired
    FulfillmentApi fulfillment;

    @Autowired
    SellerFulfillmentApi seller;

    @Autowired
    BuyerFulfillmentApi buyerApi;

    @Autowired
    Events events;

    @Autowired
    AccountFlowIntegrationTest.CapturingEmailSender mail;

    @Autowired
    ApplicationContext context;

    FulfillmentJobs jobs;
    final JsonMapper json = JsonMapper.builder().build();
    final Browser admin = new Browser();
    final Browser buyer = new Browser();
    final HttpClient raw = HttpClient.newHttpClient();
    final AtomicLong itemSeq = new AtomicLong(5000);
    long buyerId;

    record Paid(String orderNo, String parentOrderNo, long itemId, String deliveryNo) {}

    Paid main;

    @BeforeAll
    void setUp() throws Exception {
        jobs = TestJobs.create(context, FulfillmentJobs.class);
        tx.executeWithoutResult(s -> publisher.publishEvent(new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(OFFER),
                Instant.now(),
                OFFER,
                PRODUCT,
                SELLER,
                OfferChangeType.CREATED,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                1,
                null)));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = " + OFFER) == 1);
        String no = stockManage.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "ful-inbound",
                SELLER,
                WH,
                "INBOUND",
                List.of(new StockManageApi.AdjustmentLine(OFFER, BigDecimal.valueOf(500), BigDecimal.ONE)),
                null,
                null,
                null,
                null,
                1));
        stockManage.confirmAdjustment(SELLER, no, 1);
        adminLogin();
        buyerId = Long.parseLong(buyerLogin(EMAIL));
    }

    // ---------------------------------------------------------------- 主链路

    @Test
    @Order(1)
    void fulfillIsIdempotentAndWaitsForCoolingPeriod() {
        Paid fresh = paid("A0", "94110", "0.5", "20.00", DeliveryBy.PLATFORM, Instant.now(), null);
        var again = fulfillment.fulfill(command(
                fresh.orderNo(),
                fresh.parentOrderNo(),
                fresh.itemId(),
                "94110",
                "0.5",
                "20.00",
                DeliveryBy.PLATFORM,
                Instant.now(),
                null));
        assertThat(again.deliveryNos()).containsExactly(fresh.deliveryNo());
        assertThat(fulfillment.listDeliveries(fresh.orderNo())).singleElement().satisfies(d -> {
            assertThat(d.status()).isEqualTo(DeliveryStatus.PENDING_LABEL);
            assertThat(d.items())
                    .singleElement()
                    .satisfies(i -> assertThat(i.quantity()).isEqualTo(Quantity.of(2)));
        });
        jobs.autoLabel();
        assertThat(status(fresh.deliveryNo())).isEqualTo("PENDING_LABEL");
        assertThat(fulfillment.checkAddressModifiable(fresh.orderNo())).isTrue();
        assertThat(fulfillment.verifyAddress(address("94110")).deliverable()).isTrue();
        assertThat(fulfillment.verifyAddress(address("00000")).deliverable()).isFalse();
    }

    @Test
    @Order(2)
    void autoLabelScanShipAndHandover() throws Exception {
        main = paid(
                "A1",
                "94110",
                "0.5",
                "20.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(31)),
                null);
        jobs.autoLabel();
        assertThat(status(main.deliveryNo())).isEqualTo("LABELED");
        assertThat(events.of(DeliveryLabeled.class))
                .anySatisfy(e -> assertThat(e.deliveryNo()).isEqualTo(main.deliveryNo()));
        JsonNode pkg = packages(main.orderNo()).get(0);
        String tracking = pkg.get("trackingNo").asString();
        // 2 × 0.5 lb = 16 oz + 3 oz 箱规 → 19 oz → 规则 2（16–160 oz 比价）：USPS 4.50 + 0.60 × 2 = 5.70
        assertThat(pkg.get("serviceLevel").asString()).isEqualTo("USPS_GROUND_ADVANTAGE");
        assertThat(events.of(ShippingLabelCharged.class)).anySatisfy(e -> {
            assertThat(e.packageNo()).isEqualTo(pkg.get("packageNo").asString());
            assertThat(e.amount().toPlainString()).isEqualTo("5.70");
        });

        JsonNode labeled = body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=LABELED"));
        assertThat(labeled.get("items").findValuesAsString("deliveryNo")).contains(main.deliveryNo());
        HttpResponse<String> merged = admin.post(
                "/api/admin/v1/fulfillment/labels/merge",
                "{\"packageNos\":[\"" + pkg.get("packageNo").asString() + "\"]}");
        assertThat(merged.statusCode()).as(merged.body()).isEqualTo(200);
        HttpResponse<byte[]> pdf =
                admin.getBytes(body(merged).get("downloadUrl").asString());
        assertThat(pdf.statusCode()).isEqualTo(200);
        assertThat(new String(pdf.body(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("%PDF");

        HttpResponse<String> scanned =
                admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\" " + tracking + " \"}");
        assertThat(scanned.statusCode()).as(scanned.body()).isEqualTo(200);
        assertThat(body(scanned).get("deliveryStatus").asString()).isEqualTo("SHIPPED");
        assertThat(body(scanned).get("allShipped").asBoolean()).isTrue();
        assertThat(body(admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}"))
                        .get("packageNo")
                        .asString())
                .isEqualTo(pkg.get("packageNo").asString());
        assertThat(admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"NOPE\"}")
                        .statusCode())
                .isEqualTo(404);
        assertThat(events.of(PackageShipped.class)).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(main.orderNo());
            assertThat(e.lines())
                    .singleElement()
                    .satisfies(l -> assertThat(l.title()).isEqualTo("Widget A1"));
        });
        assertThat(events.of(OrderShipped.class).stream()
                        .filter(e -> e.orderNo().equals(main.orderNo())))
                .singleElement()
                .satisfies(e -> assertThat(e.allShipped()).isTrue());
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_type = 'SHIP' AND biz_no = '"
                        + pkg.get("packageNo").asString() + "'"))
                .isEqualTo(1);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.sent).anySatisfy(m -> {
                    assertThat(m.to()).isEqualTo(EMAIL);
                    assertThat(m.subject()).contains("has shipped");
                }));
        assertThat(fulfillment.checkAddressModifiable(main.orderNo())).isFalse();

        HttpResponse<String> handover =
                admin.post("/api/admin/v1/fulfillment/handovers", "{\"warehouseId\":\"1\",\"carrierCode\":\"USPS\"}");
        assertThat(handover.statusCode()).as(handover.body()).isEqualTo(200);
        assertThat(body(handover).get("packageCount").asInt()).isEqualTo(1);
        assertThat(body(admin.post(
                                "/api/admin/v1/fulfillment/handovers",
                                "{\"warehouseId\":\"1\",\"carrierCode\":\"USPS\"}"))
                        .get("batchNo")
                        .asString())
                .isEqualTo(body(handover).get("batchNo").asString());
        assertThat(admin.post("/api/admin/v1/fulfillment/handovers", "{\"warehouseId\":\"1\",\"carrierCode\":\"UPS\"}")
                        .statusCode())
                .isEqualTo(422);
        assertThat(body(admin.get("/api/admin/v1/fulfillment/handovers")).size())
                .isEqualTo(1);
    }

    @Test
    @Order(3)
    void trackingWebhooksDriveDeliveryAndBuyerSeesTracking() throws Exception {
        String tracking = packages(main.orderNo()).get(0).get("trackingNo").asString();
        assertThat(advance(tracking, "in_transit")).isEqualTo("PUBLISHED");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(ShipmentPickedUp.class))
                        .anySatisfy(e -> assertThat(e.deliveryNo()).isEqualTo(main.deliveryNo())));
        advance(tracking, "out_for_delivery");
        String deliveredBody = trackerEvent(tracking, "delivered", "evt_" + UUID.randomUUID());
        assertThat(postWebhook(deliveredBody, sign(deliveredBody)).body()).contains("PUBLISHED");
        assertThat(postWebhook(deliveredBody, sign(deliveredBody)).body()).contains("DUPLICATE");
        assertThat(postWebhook(deliveredBody, "hmac-sha256-hex=00").statusCode())
                .isEqualTo(400);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(PackageDelivered.class))
                    .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(main.orderNo()));
            assertThat(events.of(OrderDelivered.class).stream()
                            .filter(e -> e.orderNo().equals(main.orderNo())))
                    .hasSize(1);
        });
        // 测试监听器在事件发布时（业务事务提交前）就记录，事件可见不代表状态已提交，须等待
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(status(main.deliveryNo())).isEqualTo("DELIVERED"));
        var views = fulfillment.listPackages(main.orderNo());
        assertThat(views).singleElement().satisfies(p -> {
            assertThat(p.trackStatus()).isEqualTo(TrackStatus.DELIVERED);
            assertThat(p.deliveredZip()).isEqualTo("94110"); // 模拟服务签收地 = 收货邮编
            assertThat(p.signatureObtained()).isTrue();
        });
        ownOrder(main);
        HttpResponse<String> tr = buyer.get("/api/buyer/v1/orders/" + main.orderNo() + "/tracking");
        assertThat(tr.statusCode()).as(tr.body()).isEqualTo(200);
        JsonNode first = body(tr).get(0);
        assertThat(first.get("trackStatus").asString()).isEqualTo("DELIVERED");
        assertThat(first.get("carrierName").asString()).isEqualTo("USPS");
        assertThat(first.get("trackingUrl").asString()).contains(tracking);
        assertThat(first.get("events").size()).isGreaterThanOrEqualTo(3);
        assertThat(buyerApi.getTracking(buyerId + 999, main.orderNo())).isEmpty();
    }

    // ---------------------------------------------------------------- 打单失败与人工队列

    @Test
    @Order(4)
    void labelFailuresAreClassifiedAndManualQueueRecovers() throws Exception {
        Instant due = Instant.now().minus(Duration.ofMinutes(40));
        Paid broke = paid("B1", "00402", "0.5", "10.00", DeliveryBy.PLATFORM, due, null);
        Paid badAddress = paid("B2", "00000", "0.5", "10.00", DeliveryBy.PLATFORM, due, null);
        Paid noWeight = paid("B3", "94110", null, "10.00", DeliveryBy.PLATFORM, due, null);
        jobs.autoLabel();
        Map<String, Object> b1 = row(broke.deliveryNo());
        assertThat(b1.get("label_fail_reason")).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(((Number) b1.get("label_attempts")).intValue()).isEqualTo(1);
        assertThat(b1.get("auto_label_at")).isNotNull();
        assertThat(row(badAddress.deliveryNo()).get("label_fail_reason")).isEqualTo("ADDRESS_INVALID");
        assertThat(row(badAddress.deliveryNo()).get("auto_label_at")).isNull();
        assertThat(row(noWeight.deliveryNo()).get("label_fail_reason")).isEqualTo("MISSING_WEIGHT");

        JsonNode failed = body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=LABEL_FAILED"));
        assertThat(failed.get("items").findValuesAsString("labelFailReason"))
                .contains("ADDRESS_INVALID", "MISSING_WEIGHT", "INSUFFICIENT_BALANCE");

        // 改地址后重新进入自动打单
        var changed = fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                "CHG-B2", badAddress.orderNo(), address("94110"), 1, 2, false));
        assertThat(changed.success()).isTrue();
        assertThat(fulfillment
                        .updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                                "CHG-B2", badAddress.orderNo(), address("94110"), 1, 2, false))
                        .success())
                .isTrue();
        assertThat(fulfillment
                        .updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                                "CHG-B2X", badAddress.orderNo(), address("94110"), 1, 3, false))
                        .failReason())
                .isEqualTo("VERSION_MISMATCH");
        assertThat(fulfillment
                        .updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                                "CHG-B2Y", badAddress.orderNo(), address("00000"), 2, 3, false))
                        .failReason())
                .isEqualTo("UNDELIVERABLE");
        jobs.autoLabel();
        assertThat(status(badAddress.deliveryNo())).isEqualTo("LABELED");

        // 人工打单：缺重量时覆盖称重与箱规
        HttpResponse<String> manual = admin.post(
                "/api/admin/v1/fulfillment/labels/batch",
                "{\"deliveryNos\":[\"" + noWeight.deliveryNo() + "\",\"" + broke.deliveryNo()
                        + "\"],\"overrides\":[{\"deliveryNo\":\"" + noWeight.deliveryNo()
                        + "\",\"packagingCode\":\"BOX_M\",\"weightOz\":\"30\"}]}");
        assertThat(manual.statusCode()).as(manual.body()).isEqualTo(200);
        JsonNode outcomes = body(manual);
        assertThat(outcomes.get(0).get("success").asBoolean()).isTrue();
        assertThat(outcomes.get(1).get("success").asBoolean()).isFalse();
        assertThat(outcomes.get(1).get("failReason").asString()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(row(broke.deliveryNo()).get("auto_label_at")).isNull();

        // 人工作废面单：回到打单队列（人工）
        String pkgNo = packages(noWeight.orderNo()).get(0).get("packageNo").asString();
        assertThat(admin.post("/api/admin/v1/fulfillment/packages/" + pkgNo + "/void", null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(status(noWeight.deliveryNo())).isEqualTo("PENDING_LABEL");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(pkg(pkgNo).get("void_status")).isEqualTo("SUBMITTED"));
        assertThat(admin.post("/api/admin/v1/fulfillment/packages/" + pkgNo + "/void", null)
                        .statusCode())
                .isEqualTo(409);
        // 模拟承运商退款完成 → refund.successful webhook → VOID_REFUND
        String shipmentId = (String) pkg(pkgNo).get("provider_shipment_id");
        String refund = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"refund.successful\","
                + "\"result\":{\"object\":\"Refund\",\"status\":\"refunded\",\"shipment_id\":\"" + shipmentId + "\"}}";
        assertThat(postWebhook(refund, sign(refund)).statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(pkg(pkgNo).get("void_status")).isEqualTo("REFUNDED");
            assertThat(events.of(ShippingLabelCharged.class))
                    .anySatisfy(e -> assertThat(e.chargeType() + e.packageNo()).isEqualTo("VOID_REFUND" + pkgNo));
        });
        // 费用调整（承运商复核）
        String invoice = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"shipment.invoice.updated\","
                + "\"result\":{\"shipment_id\":\"" + shipmentId + "\",\"amount\":\"1.25\"}}";
        assertThat(postWebhook(invoice, sign(invoice)).statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                new BigDecimal(pkg(pkgNo).get("cost_adjustment").toString()))
                        .isEqualByComparingTo("1.25"));
    }

    // ---------------------------------------------------------------- 售后协作

    @Test
    @Order(5)
    void holdInterceptAndReship() throws Exception {
        Paid p = paid(
                "C1",
                "94110",
                "0.5",
                "30.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        fulfillment.holdDelivery("AS-C1", p.orderNo(), List.of(p.itemId()));
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("PENDING_LABEL");
        assertThat(seller.listDeliveryOrders(new SellerFulfillmentApi.DeliveryOrderQuery(
                                SELLER,
                                "LABEL_FAILED",
                                null,
                                null,
                                p.orderNo(),
                                new com.yuanyuan.common.PageQuery(1, 10)))
                        .items())
                .singleElement()
                .satisfies(r -> assertThat(r.labelFailReason()).isEqualTo(LabelFailReason.AFTERSALE_HOLD));
        fulfillment.releaseDelivery("AS-OTHER", p.orderNo());
        assertThat(row(p.deliveryNo()).get("aftersale_hold")).isEqualTo("AS-C1");
        fulfillment.releaseDelivery("AS-C1", p.orderNo());
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("LABELED");
        String labeledPkg = packages(p.orderNo()).get(0).get("packageNo").asString();

        // 拦截 1 件：作废面单，剩余 1 件回到待打单
        var r = fulfillment.interceptDelivery(new FulfillmentApi.InterceptCommand(
                "AS-C1", p.orderNo(), List.of(new FulfillmentApi.InterceptLine(p.itemId(), Quantity.of(1)))));
        assertThat(r.lines())
                .singleElement()
                .satisfies(l -> assertThat(l.success()).isTrue());
        assertThat(r.voidedPackageNos()).containsExactly(labeledPkg);
        assertThat(fulfillment
                        .interceptDelivery(new FulfillmentApi.InterceptCommand("AS-C1", p.orderNo(), List.of()))
                        .voidedPackageNos())
                .containsExactly(labeledPkg);
        assertThat(events.of(InterceptResult.class))
                .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo("AS-C1"));
        assertThat(status(p.deliveryNo())).isEqualTo("PENDING_LABEL");
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("LABELED");
        String tracking = packages(p.orderNo()).stream()
                .filter(x -> x.get("status").asString().equals("LABELED"))
                .findFirst()
                .orElseThrow()
                .get("trackingNo")
                .asString();
        assertThat(body(admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}"))
                        .get("allShipped")
                        .asBoolean())
                .isTrue();
        // 已出库：拦截失败
        var late = fulfillment.interceptDelivery(new FulfillmentApi.InterceptCommand(
                "AS-C1B",
                p.orderNo(),
                List.of(
                        new FulfillmentApi.InterceptLine(p.itemId(), Quantity.of(1)),
                        new FulfillmentApi.InterceptLine(999L, Quantity.of(1)))));
        assertThat(late.lines().get(0).reason()).isEqualTo("OUTBOUND");
        assertThat(late.lines().get(1).reason()).isEqualTo("NOT_FOUND");
        // 还没有任何发货单的子单（付款后履约异步建单之前）：不判拦截失败、不记拦截结果，抛可重试的冲突（2026-12-18 中国站蓝绿验证发现：
        // 原先按 NOT_FOUND 关掉售后，随后发货单照常生成，买家既不退款又被发货）
        assertThatThrownBy(() -> fulfillment.interceptDelivery(new FulfillmentApi.InterceptCommand(
                        "AS-C1C", "S-NO-DELIVERY-YET", List.of(new FulfillmentApi.InterceptLine(1L, Quantity.of(1))))))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("FUL_DELIVERY_NOT_READY"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM delivery_intercept WHERE aftersale_no = 'AS-C1C'")
                        .query(Long.class)
                        .single())
                .isZero();

        jdbc.sql("UPDATE delivery_order SET work_instructions = ? WHERE delivery_no = ?")
                .params("[\"GIFT SLIP, no prices: C1\"]", p.deliveryNo())
                .update();
        // 补发：库存按 RESHIP_DEDUCT 扣减后建 RESHIP 发货单，立即自动打单
        var alloc = stock.deductForReship(new StockApi.ReshipDeductCommand(
                "AS-C1R",
                p.orderNo(),
                SELLER,
                List.of(new StockApi.ReshipLine(p.itemId(), OFFER, PRODUCT, Quantity.of(1))),
                new StockApi.ShipToDto("10001", "NY", "US")));
        var reship = fulfillment.createReshipDelivery(new FulfillmentApi.ReshipCommand(
                "AS-C1R",
                p.orderNo(),
                alloc.stream()
                        .map(a -> new FulfillmentApi.ReshipAllocation(
                                a.itemId(), a.warehouse().id(), a.quantity()))
                        .toList(),
                null));
        assertThat(fulfillment
                        .createReshipDelivery(new FulfillmentApi.ReshipCommand(
                                "AS-C1R",
                                p.orderNo(),
                                List.of(new FulfillmentApi.ReshipAllocation(p.itemId(), WH, Quantity.of(1))),
                                null))
                        .deliveryNos())
                .isEqualTo(reship.deliveryNos());
        jobs.autoLabel();
        String reshipNo = reship.deliveryNos().getFirst();
        // 补发单沿用原单的作业指引（变更 iteration-5 #412）
        assertThat(row(reshipNo).get("work_instructions").toString()).contains("GIFT SLIP");
        assertThat(status(reshipNo)).isEqualTo("LABELED");
        String reshipTracking =
                (String) jdbc.sql("SELECT tracking_no FROM package WHERE biz_no = ? AND status = 'LABELED'")
                        .param(reshipNo)
                        .query()
                        .singleValue();
        admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + reshipTracking + "\"}");
        assertThat(events.of(ReshipDeliveryShipped.class)).anySatisfy(e -> {
            assertThat(e.aftersaleNo()).isEqualTo("AS-C1R");
            assertThat(e.trackingNos()).contains(reshipTracking);
        });
        assertThat(seller.listDeliveryOrders(new SellerFulfillmentApi.DeliveryOrderQuery(
                                SELLER, "RESHIP", null, null, null, new com.yuanyuan.common.PageQuery(1, 10)))
                        .total())
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(6)
    void returnLabelSelfShipAndVoid() throws Exception {
        var label = fulfillment.createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                "AS-R1",
                main.orderNo(),
                WH,
                List.of(new FulfillmentApi.ReturnLineDto(main.itemId(), Quantity.of(1))),
                true));
        assertThat(label.carrierCode()).isEqualTo("USPS");
        assertThat(label.fee().toPlainString()).isEqualTo("5.10");
        assertThat(fulfillment
                        .createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                                "AS-R1",
                                main.orderNo(),
                                WH,
                                List.of(new FulfillmentApi.ReturnLineDto(main.itemId(), Quantity.of(1))),
                                true))
                        .packageNo())
                .isEqualTo(label.packageNo());
        assertThat(events.of(ShippingLabelCharged.class))
                .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo("AS-R1"));
        // 自寄冒用同一运单号：记风险，原运单签收时以 TRACKING_REUSED 发出
        fulfillment.trackReturn(
                new FulfillmentApi.TrackReturnCommand("AS-R2", "USPS", label.trackingNo(), "self.vsmall.2c", null));
        fulfillment.trackReturn(
                new FulfillmentApi.TrackReturnCommand("AS-R2", "USPS", label.trackingNo(), "self.vsmall.2c", null));
        advance(label.trackingNo(), "in_transit");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(ReturnShipmentScanned.class))
                        .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo("AS-R1")));
        advance(label.trackingNo(), "delivered");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(ReturnShipmentSigned.class)).anySatisfy(e -> {
                assertThat(e.aftersaleNo()).isEqualTo("AS-R1");
                assertThat(e.riskFlag()).isNull(); // 签收地 = 退货仓 94621
                assertThat(e.signedZip()).isEqualTo("94621");
            });
            assertThat(events.of(ReturnShipmentSigned.class)).anySatisfy(e -> {
                assertThat(e.aftersaleNo()).isEqualTo("AS-R2");
                assertThat(e.riskFlag()).isEqualTo("TRACKING_REUSED");
            });
        });
        // 签收邮编与退货仓不一致：照常发出并标 DEST_MISMATCH（自签一条签收地在 10001 的轨迹）
        var elsewhere = fulfillment.createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                "AS-R5",
                main.orderNo(),
                WH,
                List.of(new FulfillmentApi.ReturnLineDto(main.itemId(), Quantity.of(1))),
                false));
        String wrongZip = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"Event\",\"mode\":\"test\","
                + "\"description\":\"tracker.updated\",\"result\":{\"tracking_code\":\"" + elsewhere.trackingNo()
                + "\",\"carrier\":\"USPS\",\"status\":\"delivered\",\"tracking_details\":[{\"status\":\"delivered\","
                + "\"status_detail\":\"arrived_at_destination\",\"datetime\":\""
                + Instant.now().toString().replaceAll("\\.\\d+Z$", "Z")
                + "\",\"tracking_location\":{\"city\":\"NEW YORK\",\"state\":\"NY\",\"zip\":\"10001\"}}]}}";
        assertThat(postWebhook(wrongZip, sign(wrongZip)).statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(ReturnShipmentSigned.class))
                        .anySatisfy(e -> {
                            assertThat(e.aftersaleNo()).isEqualTo("AS-R5");
                            assertThat(e.riskFlag()).isEqualTo("DEST_MISMATCH");
                            assertThat(e.signedZip()).isEqualTo("10001");
                        }));
        // 买家自寄（订阅轨迹）与售后关闭作废未使用的退货面单
        fulfillment.trackReturn(
                new FulfillmentApi.TrackReturnCommand("AS-R3", "UPS", "1ZSELF0000000000A1", "self.vsmall.2c", null));
        assertThat(count("SELECT COUNT(*) FROM package WHERE biz_no = 'AS-R3' AND status = 'MANUAL'"))
                .isEqualTo(1);
        var unused = fulfillment.createReturnLabel(new FulfillmentApi.CreateReturnLabelCommand(
                "AS-R4",
                main.orderNo(),
                WH,
                List.of(new FulfillmentApi.ReturnLineDto(main.itemId(), Quantity.of(1))),
                false));
        fulfillment.voidReturnLabel("AS-R4");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(pkg(unused.packageNo()).get("void_status")).isEqualTo("SUBMITTED"));
        fulfillment.recordClaim(new FulfillmentApi.ClaimCommand(unused.packageNo(), "FILED", Money.usd("3.00"), 1L));
        assertThat(pkg(unused.packageNo()).get("claim_status")).isEqualTo("FILED");
        assertThatThrownBy(() ->
                        fulfillment.recordClaim(new FulfillmentApi.ClaimCommand(unused.packageNo(), "X", null, 1L)))
                .isInstanceOf(BizException.class);
    }

    @Test
    @Order(7)
    void addressChangeRiskHoldAndRelease() throws Exception {
        Paid p = paid(
                "D1",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("LABELED");
        var r = fulfillment.updateReceiver(
                new FulfillmentApi.UpdateReceiverCommand("CHG-D1", p.orderNo(), address("78701"), 1, 2, true));
        assertThat(r.relabeledDeliveryNos()).containsExactly(p.deliveryNo());
        assertThat(row(p.deliveryNo()).get("risk_hold")).isIn(true, 1, (byte) 1);
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("PENDING_LABEL");
        JsonNode risky = body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=RISK_HOLD"));
        assertThat(risky.get("items").findValuesAsString("deliveryNo")).contains(p.deliveryNo());
        assertThat(admin.post("/api/admin/v1/fulfillment/deliveries/" + p.deliveryNo() + "/risk-release", null)
                        .statusCode())
                .isEqualTo(200);
        jobs.autoLabel();
        assertThat(status(p.deliveryNo())).isEqualTo("LABELED");
        assertThat(row(p.deliveryNo()).get("receiver_zip")).isEqualTo("78701");
        String tracking = packages(p.orderNo()).stream()
                .filter(x -> x.get("status").asString().equals("LABELED"))
                .findFirst()
                .orElseThrow()
                .get("trackingNo")
                .asString();
        admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(fulfillment
                        .updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                                "CHG-D1B", p.orderNo(), address("78702"), 2, 3, false))
                        .failReason())
                .isEqualTo("OUTBOUND");
    }

    // ---------------------------------------------------------------- FTC 延迟

    @Test
    @Order(8)
    void ftcDelayNoticesConsentDeemedAndAutoCancel() throws Exception {
        Instant past = Instant.now().minus(Duration.ofHours(1));
        Paid consent = paid("F1", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), past);
        Paid deemed = paid("F2", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), past);
        Paid express = paid("F3", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), past);
        Paid declined = paid("F4", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), past);
        HttpResponse<String> reg = admin.post(
                "/api/admin/v1/fulfillment/deliveries/" + express.deliveryNo() + "/ship-by",
                "{\"newShipBy\":\"" + LocalDate.now().plusDays(60) + "\",\"reason\":\"backorder\"}");
        assertThat(reg.statusCode()).as(reg.body()).isEqualTo(200);
        assertThat(admin.post(
                                "/api/admin/v1/fulfillment/deliveries/" + express.deliveryNo() + "/ship-by",
                                "{\"newShipBy\":\"2020-01-01\"}")
                        .statusCode())
                .isEqualTo(400);
        jobs.shipOverdue();
        assertThat(events.of(ShipmentDelayed.class).stream()
                        .filter(e -> e.orderNo().startsWith("OFF")))
                .hasSize(4);
        List<DelayNoticeSent> sent = events.of(DelayNoticeSent.class);
        assertThat(sent).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(express.orderNo());
            assertThat(e.consentRequired()).isTrue();
        });
        assertThat(sent).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(consent.orderNo());
            assertThat(e.consentRequired()).isFalse();
        });
        jobs.shipOverdue(); // 待回复期间不重复通知
        assertThat(events.of(DelayNoticeSent.class)).hasSize(sent.size());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.sent)
                        .anySatisfy(m -> assertThat(m.subject()).contains("Action needed")));

        ownOrder(consent);
        HttpResponse<String> list = buyer.get("/api/buyer/v1/orders/" + consent.orderNo() + "/delay-notices");
        assertThat(body(list).get(0).get("respondable").asBoolean()).isTrue();
        HttpResponse<String> ok = buyer.post(
                "/api/buyer/v1/orders/" + consent.orderNo() + "/delay-notices/respond",
                "{\"deliveryNo\":\"" + consent.deliveryNo() + "\",\"seq\":1,\"response\":\"CONSENT\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(body(ok).get("response").asString()).isEqualTo("CONSENT");
        assertThat(row(consent.deliveryNo()).get("delay_consent")).isEqualTo("EXPRESS");
        assertThat(body(ok).get("canCancel").asBoolean()).isTrue(); // 同意后发货前仍可取消（变更 iteration-5 #171）
        assertThat(row(consent.deliveryNo()).get("delay_notice_status")).isEqualTo("BUYER_AGREED");
        assertThat(buyer.post(
                                "/api/buyer/v1/orders/" + consent.orderNo() + "/delay-notices/respond",
                                "{\"deliveryNo\":\"" + consent.deliveryNo() + "\",\"seq\":1,\"response\":\"MAYBE\"}")
                        .statusCode())
                .isEqualTo(400);
        buyerApi.respondDelayNotice(
                new BuyerFulfillmentApi.RespondDelayCommand(buyerId, declined.deliveryNo(), 1, DelayResponse.CANCEL));
        assertThat(events.of(ShipmentCancelRequired.class)).anySatisfy(e -> {
            assertThat(e.deliveryNo()).isEqualTo(declined.deliveryNo());
            assertThat(e.reason()).isEqualTo("BUYER_DECLINED");
        });
        assertThatThrownBy(() -> buyerApi.respondDelayNotice(new BuyerFulfillmentApi.RespondDelayCommand(
                        buyerId + 1, deemed.deliveryNo(), 1, DelayResponse.CONSENT)))
                .isInstanceOf(BizException.class);

        jdbc.sql("UPDATE delivery_delay_notice SET consent_deadline_at = ? WHERE delivery_no IN (?, ?)")
                .params(
                        java.sql.Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))),
                        deemed.deliveryNo(),
                        express.deliveryNo())
                .update();
        jobs.delayConsent();
        assertThat(row(deemed.deliveryNo()).get("delay_consent")).isEqualTo("DEEMED");
        assertThat(events.of(DelayNoticeResponded.class))
                .anySatisfy(e -> assertThat(e.response()).isEqualTo("DEEMED"));
        assertThat(events.of(ShipmentCancelRequired.class)).anySatisfy(e -> {
            assertThat(e.deliveryNo()).isEqualTo(express.deliveryNo());
            assertThat(e.reason()).isEqualTo("DELAY_NOT_CONSENTED");
            assertThat(e.lines())
                    .singleElement()
                    .satisfies(l -> assertThat(l.quantity()).isEqualTo(Quantity.of(2)));
        });
        HttpResponse<String> adminNotices =
                admin.get("/api/admin/v1/fulfillment/orders/" + express.orderNo() + "/delay-notices");
        assertThat(body(adminNotices).get(0).get("consentRequired").asBoolean()).isTrue();
    }

    /**
     * 新发货日很近时（登记为次日）：视为同意型的首次截止不晚于中点，结算后二次通知能在旧期限前发出，截止 = 旧期限，不走迟发兜底（变更 iteration-5 #191）。
     */
    @Test
    @Order(8)
    void nearRegisteredShipDateStillLetsTheRenewedNoticeGoOutBeforeTheOldDeadline() throws Exception {
        Paid near = paid(
                "F5",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now(),
                Instant.now().minus(Duration.ofHours(1)));
        LocalDate tomorrow =
                LocalDate.now(java.time.ZoneId.of("America/Los_Angeles")).plusDays(1);
        HttpResponse<String> reg = admin.post(
                "/api/admin/v1/fulfillment/deliveries/" + near.deliveryNo() + "/ship-by",
                "{\"newShipBy\":\"" + tomorrow + "\",\"reason\":\"short delay\"}");
        assertThat(reg.statusCode()).as(reg.body()).isEqualTo(200);
        jobs.shipOverdue();

        Map<String, Object> first = jdbc.sql("SELECT * FROM delivery_delay_notice WHERE delivery_no = ? AND seq = 1")
                .param(near.deliveryNo())
                .query()
                .singleRow();
        assertThat(((Number) first.get("consent_required")).intValue()).isZero();
        LocalDateTime deadline = (LocalDateTime) first.get("consent_deadline_at");
        LocalDateTime sentAt = (LocalDateTime) first.get("sent_at");
        LocalDateTime shipBy = (LocalDateTime) row(near.deliveryNo()).get("current_ship_by");
        assertThat(Duration.between(sentAt, deadline).toMillis())
                .isCloseTo(Duration.between(sentAt, shipBy).toMillis() / 2, org.assertj.core.data.Offset.offset(5L));

        // 时间快进到首次截止后 1 小时（截止任务每小时一次，这是最晚的结算时刻）：三个时间一起前移
        long shift = Duration.between(LocalDateTime.now(java.time.ZoneOffset.UTC), deadline)
                        .toSeconds()
                + 3600;
        jdbc.sql(
                        "UPDATE delivery_delay_notice SET sent_at = DATE_SUB(sent_at, INTERVAL ? SECOND),"
                                + " consent_deadline_at = DATE_SUB(consent_deadline_at, INTERVAL ? SECOND) WHERE delivery_no = ?")
                .params(shift, shift, near.deliveryNo())
                .update();
        jdbc.sql("UPDATE delivery_order SET current_ship_by = DATE_SUB(current_ship_by, INTERVAL ? SECOND)"
                        + " WHERE delivery_no = ?")
                .params(shift, near.deliveryNo())
                .update();
        LocalDateTime oldShipBy = (LocalDateTime) row(near.deliveryNo()).get("current_ship_by");
        assertThat(oldShipBy).isAfter(LocalDateTime.now(java.time.ZoneOffset.UTC));

        jobs.delayConsent();
        assertThat(row(near.deliveryNo()).get("delay_consent")).isEqualTo("DEEMED");
        jobs.shipOverdue();
        Map<String, Object> second = jdbc.sql("SELECT * FROM delivery_delay_notice WHERE delivery_no = ? AND seq = 2")
                .param(near.deliveryNo())
                .query()
                .singleRow();
        assertThat(((Number) second.get("consent_required")).intValue()).isEqualTo(1);
        assertThat(second.get("consent_deadline_at")).isEqualTo(oldShipBy);
    }

    // ---------------------------------------------------------------- 异常、退回、丢件、轮询

    @Test
    @Order(9)
    void exceptionReturnToSenderLostAndPolling() throws Exception {
        Paid ex = shippedOrder("E1");
        String exTracking = packages(ex.orderNo()).get(0).get("trackingNo").asString();
        advance(exTracking, "failure");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(LogisticsException.class))
                        .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(ex.orderNo())));
        advance(exTracking, "in_transit");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(PackageTrackingRecovered.class))
                        .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(ex.orderNo())));
        advance(exTracking, "return_to_sender");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(PackageReturnedToSender.class))
                        .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(ex.orderNo())));
        // 退回签收（变更 iteration-5 #747）：重复扫描只发一次 ReturnToSenderReceived
        admin.post("/api/admin/v1/fulfillment/return-to-sender/receive", "{\"trackingNo\":\"" + exTracking + "\"}");
        admin.post("/api/admin/v1/fulfillment/return-to-sender/receive", "{\"trackingNo\":\"" + exTracking + "\"}");
        assertThat(events.of(ReturnToSenderReceived.class).stream()
                        .filter(e -> e.orderNo().equals(ex.orderNo())))
                .hasSize(1)
                // 模拟服务默认文字（return / “Delivery Attempted - Returning to Sender”）判定不出具体原因（#394）
                .allSatisfy(e -> assertThat(e.returnReason()).isEqualTo("OTHER"));

        Paid lost = shippedOrder("E2");
        String lostPkg = packages(lost.orderNo()).get(0).get("packageNo").asString();
        String lostTracking = packages(lost.orderNo()).get(0).get("trackingNo").asString();
        jdbc.sql("UPDATE package SET outbound_at = ?, last_track_at = NULL WHERE package_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(20))), lostPkg)
                .update();
        jobs.packageLost();
        assertThat(events.of(PackageLost.class))
                .anySatisfy(e -> assertThat(e.packageNo()).isEqualTo(lostPkg));
        assertThat(pkg(lostPkg).get("status")).isEqualTo("LOST");
        // 兜底轮询：查询模拟服务（运输中）→ 找回
        jdbc.sql("UPDATE package SET created_at = ? WHERE package_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(2))), lostPkg)
                .update();
        raw.send(
                HttpRequest.newBuilder(URI.create(
                                mockBase() + "/_mock/trackers/" + lostTracking + "/advance?status=in_transit"))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        jobs.trackingPoll();
        assertThat(events.of(PackageRecovered.class))
                .anySatisfy(e -> assertThat(e.packageNo()).isEqualTo(lostPkg));
        assertThat(pkg(lostPkg).get("status")).isEqualTo("RECOVERED");

        // 已打单 48 小时未出库告警、作废重试、打印批次清理
        Paid stale = paid(
                "E3",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        String stalePkg = packages(stale.orderNo()).get(0).get("packageNo").asString();
        jdbc.sql("UPDATE package SET labeled_at = ? WHERE package_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(3))), stalePkg)
                .update();
        jobs.labeledNotShipped();
        assertThat(pkg(stalePkg).get("stale_alerted")).isIn(true, 1, (byte) 1);
        jdbc.sql("UPDATE package SET status = 'VOIDED', void_status = 'REQUESTED', updated_at = ? WHERE package_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofMinutes(10))), stalePkg)
                .update();
        jobs.voidRetry();
        assertThat(pkg(stalePkg).get("void_status")).isEqualTo("SUBMITTED");
        jobs.labelBatchPurge();
        jobs.pickupCheck();
    }

    /**
     * 回归（全面 review 缺陷）：兜底轮询查不到新轨迹时不能刷新 last_track_at，否则“最近 N 天无新轨迹”的丢件判定永远不成立。
     * 第一次轮询让模拟服务已有的轨迹点入库（去重），再把出库与最后轨迹时间回拨，第二次轮询只有重复点，丢件判定随后命中。
     */
    @Test
    @Order(9)
    void pollingWithoutNewEventsKeepsTheQuietClockForLostDetection() throws Exception {
        Paid quiet = shippedOrder("L1");
        String pkgNo = packages(quiet.orderNo()).get(0).get("packageNo").asString();
        java.sql.Timestamp longAgo = java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(20)));
        java.sql.Timestamp quietSince = java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(10)));
        String backdate = "UPDATE package SET outbound_at = ?, created_at = ?, last_track_at = ? WHERE package_no = ?";
        jdbc.sql(backdate).params(longAgo, longAgo, quietSince, pkgNo).update();
        jobs.trackingPoll();
        jdbc.sql(backdate).params(longAgo, longAgo, quietSince, pkgNo).update();
        jobs.trackingPoll();
        Map<String, Object> polled = pkg(pkgNo);
        assertThat(polled.get("last_polled_at")).isNotNull();
        assertThat(((java.time.LocalDateTime) polled.get("last_track_at")))
                .isBefore(java.time.LocalDateTime.now().minusDays(5));
        jobs.packageLost();
        assertThat(pkg(pkgNo).get("status")).isEqualTo("LOST");
        assertThat(events.of(PackageLost.class))
                .anySatisfy(e -> assertThat(e.packageNo()).isEqualTo(pkgNo));
    }

    // ---------------------------------------------------------------- 已付关单、商家配送、设置

    @Test
    @Order(10)
    void paidOrderClosedCancelsUnshippedDeliveries() throws Exception {
        Paid p = paid(
                "G1",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        tx.executeWithoutResult(s -> publisher.publishEvent(new OrderClosed(
                DomainEvent.newEventId(),
                p.orderNo(),
                Instant.now(),
                p.parentOrderNo(),
                buyerId,
                SELLER,
                "OPS_CLOSE",
                true,
                List.of(),
                "self.vsmall.2c")));
        await().atMost(Duration.ofSeconds(20)).until(() -> "CANCELLED".equals(status(p.deliveryNo())));
        assertThat(packages(p.orderNo()).get(0).get("status").asString()).isEqualTo("VOIDED");
    }

    @Test
    @Order(11)
    void sellerDeliveryManualShippingAndPickupCheck() throws Exception {
        Paid p = paid("S1", "94110", "0.5", "10.00", DeliveryBy.SELLER, Instant.now(), null);
        assertThat(status(p.deliveryNo())).isEqualTo("PENDING_SELLER_SHIP");
        JsonNode carriers = body(admin.get("/api/admin/v1/fulfillment/carriers"));
        assertThat(carriers.findValuesAsString("carrierCode")).contains("USPS", "UPS", "OTHER");
        String path = "/api/admin/v1/fulfillment/deliveries/" + p.deliveryNo() + "/ship";
        assertThat(admin.post(
                                path,
                                "{\"addressVersion\":9,\"packages\":[{\"carrierCode\":\"USPS\",\"trackingNo\":\"9400111111111111111111\"}]}")
                        .statusCode())
                .isEqualTo(409);
        assertThat(admin.post(
                                path,
                                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\",\"trackingNo\":\"BAD\"}]}")
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> partial = admin.post(
                path,
                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\","
                        + "\"trackingNo\":\"9400111111111111111111\",\"items\":[{\"itemId\":\"" + p.itemId()
                        + "\",\"quantity\":\"1\"}]}]}");
        assertThat(partial.statusCode()).as(partial.body()).isEqualTo(200);
        assertThat(body(partial).get("status").asString()).isEqualTo("PARTIALLY_SHIPPED");
        // 超出未发数量：数量类错误码（422），不是售后暂停
        HttpResponse<String> tooMany = admin.post(
                path,
                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\","
                        + "\"trackingNo\":\"9400111111111111111114\",\"items\":[{\"itemId\":\"" + p.itemId()
                        + "\",\"quantity\":\"999\"}]}]}");
        assertThat(tooMany.statusCode()).as(tooMany.body()).isEqualTo(422);
        assertThat(body(tooMany).get("code").asString()).isEqualTo("FUL_SHIP_QUANTITY_INVALID");
        assertThat(admin.post(
                                path,
                                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\","
                                        + "\"trackingNo\":\"9400111111111111111111\",\"items\":[{\"itemId\":\""
                                        + p.itemId() + "\",\"quantity\":\"1\"}]}]}")
                        .statusCode())
                .isEqualTo(200);
        String pkgNo = body(partial).get("packageNos").get(0).asString();
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/fulfillment/packages/" + pkgNo + "/tracking",
                                "{\"carrierCode\":\"USPS\",\"trackingNo\":\"9400111111111111111112\"}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/fulfillment/packages/" + pkgNo + "/tracking",
                                "{\"carrierCode\":\"USPS\",\"trackingNo\":\"9400111111111111111113\"}")
                        .statusCode())
                .isEqualTo(422);
        HttpResponse<String> imported = admin.post(
                "/api/admin/v1/fulfillment/tracking-imports",
                "{\"csv\":\"deliveryNo,carrierCode,trackingNo,itemId,quantity\\n"
                        + p.deliveryNo() + ",UPS,1Z9999999999999999," + p.itemId() + ",1\\n"
                        + p.deliveryNo() + ",USPS,9400111111111111111112," + p.itemId() + ",1\\nbroken-row\"}");
        assertThat(imported.statusCode()).as(imported.body()).isEqualTo(200);
        assertThat(body(imported).get("succeeded").asInt()).isEqualTo(1);
        assertThat(body(imported).get("errors").findValuesAsString("code"))
                .contains("FORMAT_INVALID", "TRACKING_REUSED");
        assertThat(status(p.deliveryNo())).isEqualTo("SHIPPED");
        // 承运商筛选大小写不敏感：usps 与 USPS 结果一致
        JsonNode byLowerCarrier =
                body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=ALL&carrierCode=usps&size=100"));
        assertThat(byLowerCarrier.get("items").findValuesAsString("deliveryNo")).contains(p.deliveryNo());
        assertThat(events.of(OrderShipped.class)).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(p.orderNo());
            assertThat(e.deliveryBy()).isEqualTo(DeliveryBy.SELLER);
        });
        jdbc.sql("UPDATE delivery_order SET shipped_at = ? WHERE delivery_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofHours(130))), p.deliveryNo())
                .update();
        jobs.pickupCheck();
        jobs.pickupCheck();
        assertThat(events.of(TrackingNotActivated.class).stream()
                        .filter(e -> e.deliveryNo().equals(p.deliveryNo())))
                .extracting(TrackingNotActivated::stage)
                .containsExactly("REMIND", "SUSPECTED_FAKE");
        JsonNode noPickup = body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=SHIPPED_NO_PICKUP"));
        assertThat(noPickup.get("items").findValuesAsString("deliveryNo")).contains(p.deliveryNo());
        assertThat(admin.post(
                                "/api/admin/v1/fulfillment/deliveries/" + main.deliveryNo() + "/ship",
                                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\",\"trackingNo\":\"9400111111111111111199\"}]}")
                        .statusCode())
                .isEqualTo(409);
    }

    /** 平台配送手工录运单号（3PL 人工交接，变更 iteration-5 #1053）：分两次录完、不再自动打单、不进待交接；已有面单须先作废。 */
    @Test
    @Order(11)
    void platformDeliveryAcceptsManualTrackingUnlessItHasALabel() throws Exception {
        Paid p = paid("M1", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), null);
        assertThat(status(p.deliveryNo())).isEqualTo("PENDING_LABEL");
        HttpResponse<String> partial = manualShip(p, "9400111111111111111201", "1");
        assertThat(partial.statusCode()).as(partial.body()).isEqualTo(200);
        assertThat(status(p.deliveryNo())).isEqualTo("PARTIALLY_SHIPPED");
        assertThat(deliveryNos("SHIPPED")).contains(p.deliveryNo());
        HttpResponse<String> rest = manualShip(p, "9400111111111111111202", "1");
        assertThat(rest.statusCode()).as(rest.body()).isEqualTo(200);
        assertThat(status(p.deliveryNo())).isEqualTo("SHIPPED");
        assertThat(deliveryNos("TO_HANDOVER")).doesNotContain(p.deliveryNo());
        jobs.autoLabel();
        assertThat(packages(p.orderNo()).size()).isEqualTo(2);
        assertThat(events.of(OrderShipped.class))
                .filteredOn(e -> e.orderNo().equals(p.orderNo()))
                .singleElement()
                .extracting(OrderShipped::deliveryBy)
                .isEqualTo(DeliveryBy.PLATFORM);

        Paid labeled = paid(
                "M2",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        assertThat(status(labeled.deliveryNo())).isEqualTo("LABELED");
        HttpResponse<String> refused = manualShip(labeled, "9400111111111111111203", "2");
        assertThat(refused.statusCode()).as(refused.body()).isEqualTo(409);
        assertThat(body(refused).get("code").asString()).isEqualTo("FUL_STATE_INVALID");
        String label = packages(labeled.orderNo()).get(0).get("packageNo").asString();
        assertThat(admin.post("/api/admin/v1/fulfillment/packages/" + label + "/void", "{}")
                        .statusCode())
                .isEqualTo(200);
        HttpResponse<String> shipped = manualShip(labeled, "9400111111111111111203", "2");
        assertThat(shipped.statusCode()).as(shipped.body()).isEqualTo(200);
        assertThat(status(labeled.deliveryNo())).isEqualTo("SHIPPED");
    }

    HttpResponse<String> manualShip(Paid p, String tracking, String quantity) throws Exception {
        return admin.post(
                "/api/admin/v1/fulfillment/deliveries/" + p.deliveryNo() + "/ship",
                "{\"addressVersion\":1,\"packages\":[{\"carrierCode\":\"USPS\",\"trackingNo\":\"" + tracking
                        + "\",\"items\":[{\"itemId\":\"" + p.itemId() + "\",\"quantity\":\"" + quantity + "\"}]}]}");
    }

    List<String> deliveryNos(String tab) throws Exception {
        return body(admin.get("/api/admin/v1/fulfillment/deliveries?tab=" + tab + "&size=100"))
                .get("items")
                .findValuesAsString("deliveryNo");
    }

    @Test
    @Order(12)
    void shippingSettingsEndpoints() throws Exception {
        JsonNode setting = body(admin.get("/api/admin/v1/fulfillment/settings"));
        assertThat(setting.get("coolingMinutes").asInt()).isEqualTo(30);
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/fulfillment/settings",
                                "{\"autoLabelEnabled\":true,\"coolingMinutes\":45,\"labelMode\":\"BATCH_AT_CUTOFF\","
                                        + "\"shipTrigger\":\"EITHER\",\"showTrackingBeforePickup\":false,\"version\":"
                                        + setting.get("version").asInt() + "}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/fulfillment/settings",
                                "{\"autoLabelEnabled\":true,\"coolingMinutes\":45,\"labelMode\":\"PER_ORDER\",\"shipTrigger\":\"SCAN\","
                                        + "\"showTrackingBeforePickup\":true,\"version\":0}")
                        .statusCode())
                .isEqualTo(409);
        // 当前物流提供方（cn-#126）：美国站只有 easypost；没启用的不能选；切换按 version 并记审计；参数页看不到这个键
        String providerUrl = "/api/admin/v1/fulfillment/settings/logistics-provider";
        JsonNode provider = body(admin.get(providerUrl));
        assertThat(provider.get("providers").size()).isEqualTo(1);
        assertThat(provider.get("providers").get(0).get("code").asString()).isEqualTo("easypost");
        assertThat(provider.get("providers").get(0).get("current").asBoolean()).isTrue();
        assertThat(provider.get("providers").get(0).get("selectable").asBoolean())
                .isTrue();
        assertThat(admin.send("PUT", providerUrl, "{\"code\":\"sf\",\"version\":0}")
                        .statusCode())
                .isEqualTo(422);
        assertThat(admin.send("PUT", providerUrl, "{\"code\":\"easypost\",\"version\":0}")
                        .statusCode())
                .isEqualTo(200);
        assertThat(admin.send("PUT", providerUrl, "{\"code\":\"easypost\",\"version\":0}")
                        .statusCode())
                .isEqualTo(409);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'fulfillment:logistics-provider:switch'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(admin.get("/api/admin/v1/system/configs").body()).doesNotContain("logistics.current-provider");
        JsonNode rules = body(admin.get("/api/admin/v1/fulfillment/settings/rules"));
        assertThat(rules.get("rules").size()).isEqualTo(7);
        HttpResponse<String> saved =
                admin.send("PUT", "/api/admin/v1/fulfillment/settings/rules", json.writeValueAsString(rules));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(admin.send("PUT", "/api/admin/v1/fulfillment/settings/rules", json.writeValueAsString(rules))
                        .statusCode())
                .isEqualTo(409);
        assertThat(admin.send("PUT", "/api/admin/v1/fulfillment/settings/rules", "{\"rules\":[],\"version\":1}")
                        .statusCode())
                .isEqualTo(400);
        JsonNode presets = body(admin.get("/api/admin/v1/fulfillment/settings/packaging-presets"));
        assertThat(presets.size()).isEqualTo(4);
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/fulfillment/settings/packaging-presets",
                                json.writeValueAsString(presets))
                        .statusCode())
                .isEqualTo(200);
        // 揽收前不展示运单号；截单批量打单
        Paid p = paid(
                "H1",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(50)),
                null);
        assertThat(row(p.deliveryNo()).get("auto_label_at")).isNotNull();
        jdbc.sql("UPDATE delivery_order SET auto_label_at = ? WHERE delivery_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), p.deliveryNo())
                .update();
        jobs.autoLabel();
        assertThat(buyerApi.getTracking(buyerId, p.orderNo())).singleElement().satisfies(t -> {
            assertThat(t.trackingNo()).isNull();
            assertThat(t.trackStatus()).isEqualTo(TrackStatus.PRE_TRANSIT);
        });
    }

    /**
     * 一期收尾切片 O（变更 iteration-4 #380、#381）：AllocationReallocated 更新未出库发货单的仓——整张原地改仓（已打面单作废回待打单）、
     * 部分数量拆出到目标仓（split_by_reallocation，再改派并入原地改仓时 seq 避开唯一键）、发货单晚于改派建立则跳过、重放只处理一次；
     * 理赔截止前 7 天提醒只提醒一次。
     */
    @Test
    @Order(11)
    void reallocationMovesUnshippedDeliveriesAndClaimDeadlineIsReminded() throws Exception {
        long target = 9401L;
        // 整张、待打单：原地改仓
        Paid whole = paid("R1", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), null);
        AllocationReallocated moved = reallocated(whole, target, 2, Instant.now());
        publishInTx(moved);
        await().atMost(Duration.ofSeconds(60))
                .until(() -> ((Number) row(whole.deliveryNo()).get("warehouse_id")).longValue() == target);
        assertThat(status(whole.deliveryNo())).isEqualTo("PENDING_LABEL");
        // 重放同一事件不重复处理
        publishInTx(moved);

        // 已打单整张改派：作废面单、回到待打单
        Paid labeled = paid(
                "R2",
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        assertThat(status(labeled.deliveryNo())).isEqualTo("LABELED");
        publishInTx(reallocated(labeled, target, 2, Instant.now()));
        await().atMost(Duration.ofSeconds(60)).until(() -> "PENDING_LABEL".equals(status(labeled.deliveryNo())));
        assertThat(((Number) row(labeled.deliveryNo()).get("warehouse_id")).longValue())
                .isEqualTo(target);
        assertThat(jdbc.sql("SELECT status FROM package WHERE biz_no = ? AND direction = 'OUTBOUND'")
                        .param(labeled.deliveryNo())
                        .query(String.class)
                        .list())
                .containsOnly("VOIDED");

        // 部分改派：原单扣 1 件，目标仓拆出单；剩余 1 件再改派 → 原单原地改仓，seq 避开拆出单
        Paid part = paid("R3", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), null);
        String instructions = "[\"LITHIUM BATTERY label required: R3\"]";
        jdbc.sql("UPDATE delivery_order SET work_instructions = ? WHERE delivery_no = ?")
                .params(instructions, part.deliveryNo())
                .update();
        publishInTx(reallocated(part, target, 1, Instant.now()));
        await().atMost(Duration.ofSeconds(60))
                .until(() ->
                        count("SELECT COUNT(*) FROM delivery_order WHERE order_no = '" + part.orderNo() + "'") == 2);
        Map<String, Object> splitRow = jdbc.sql("SELECT * FROM delivery_order WHERE order_no = ? AND delivery_no <> ?")
                .params(part.orderNo(), part.deliveryNo())
                .query()
                .singleRow();
        assertThat(splitRow.get("split_by_reallocation")).isIn(true, 1, (byte) 1);
        assertThat(splitRow.get("source_biz_no")).isEqualTo(part.deliveryNo());
        // 作业指引跟着拆出单走（变更 iteration-5 #412），原单不丢
        assertThat(splitRow.get("work_instructions").toString()).contains("LITHIUM BATTERY");
        assertThat(row(part.deliveryNo()).get("work_instructions").toString()).contains("LITHIUM BATTERY");
        assertThat(((Number) splitRow.get("warehouse_id")).longValue()).isEqualTo(target);
        assertThat(itemQty(part.deliveryNo())).isEqualByComparingTo("1");
        assertThat(itemQty((String) splitRow.get("delivery_no"))).isEqualByComparingTo("1");
        assertThat(itemPay(part.deliveryNo()).add(itemPay((String) splitRow.get("delivery_no"))))
                .isEqualByComparingTo("10.00");
        publishInTx(reallocated(part, target, 1, Instant.now()));
        await().atMost(Duration.ofSeconds(60))
                .until(() -> ((Number) row(part.deliveryNo()).get("warehouse_id")).longValue() == target);
        assertThat(((Number) row(part.deliveryNo()).get("seq")).intValue())
                .isNotEqualTo(((Number) splitRow.get("seq")).intValue());
        // 原地改仓同样保留
        assertThat(row(part.deliveryNo()).get("work_instructions").toString()).contains("LITHIUM BATTERY");

        // 发货单晚于改派建立（建单时已按新分配拆仓）：不动
        Paid late = paid("R4", "94110", "0.5", "10.00", DeliveryBy.PLATFORM, Instant.now(), null);
        publishInTx(reallocated(late, target, 2, Instant.now().minus(Duration.ofHours(1))));
        await().atMost(Duration.ofSeconds(60))
                .until(() -> count("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                + " AND listener_id LIKE '%ReallocationListener%'")
                        == 0);
        assertThat(((Number) row(late.deliveryNo()).get("warehouse_id")).longValue())
                .isEqualTo(WH);

        // 理赔截止提醒：7 天内未提交的提醒一次；已提交与较远的不提醒
        Paid lost = shippedOrder("R6");
        String lostPkg = packages(lost.orderNo()).get(0).get("packageNo").asString();
        jdbc.sql(
                        "UPDATE package SET status = 'LOST', claim_status = 'NONE', claim_deadline_at = ? WHERE package_no = ?")
                .params(java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(3))), lostPkg)
                .update();
        jobs.claimDeadline();
        Object first = pkg(lostPkg).get("claim_reminded_at");
        assertThat(first).isNotNull();
        jobs.claimDeadline();
        assertThat(pkg(lostPkg).get("claim_reminded_at")).isEqualTo(first);
    }

    AllocationReallocated reallocated(Paid p, long to, int qty, Instant at) {
        return new AllocationReallocated(
                DomainEvent.newEventId(),
                p.orderNo(),
                at,
                p.orderNo(),
                p.itemId(),
                WH,
                to,
                BigDecimal.valueOf(qty),
                "self.vsmall.2c");
    }

    void publishInTx(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    BigDecimal itemQty(String deliveryNo) {
        return jdbc.sql("SELECT quantity FROM delivery_item WHERE delivery_no = ?")
                .param(deliveryNo)
                .query(BigDecimal.class)
                .single();
    }

    BigDecimal itemPay(String deliveryNo) {
        return jdbc.sql("SELECT pay_amount FROM delivery_item WHERE delivery_no = ?")
                .param(deliveryNo)
                .query(BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 工具

    Paid shippedOrder(String suffix) throws Exception {
        Paid p = paid(
                suffix,
                "94110",
                "0.5",
                "10.00",
                DeliveryBy.PLATFORM,
                Instant.now().minus(Duration.ofMinutes(40)),
                null);
        jobs.autoLabel();
        String tracking = packages(p.orderNo()).get(0).get("trackingNo").asString();
        assertThat(admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}")
                        .statusCode())
                .isEqualTo(200);
        return p;
    }

    Paid paid(
            String suffix,
            String zip,
            String weightLb,
            String pay,
            DeliveryBy deliveryBy,
            Instant paidAt,
            Instant promised) {
        String orderNo = "OFF" + suffix;
        String parent = "PFF" + suffix;
        long itemId = itemSeq.incrementAndGet();
        stock.sourceAndLock(new StockApi.SourceAndLockCommand(
                parent,
                SELLER,
                new StockApi.ShipToDto("10001", "NY", "US"),
                List.of(new StockApi.LockLine(
                        orderNo,
                        itemId,
                        "GOODS",
                        null,
                        OFFER,
                        PRODUCT,
                        Quantity.of(2),
                        Money.usd(pay),
                        Set.of(),
                        null))));
        stock.deduct(new StockApi.DeductCommand(orderNo));
        var v = fulfillment.fulfill(command(orderNo, parent, itemId, zip, weightLb, pay, deliveryBy, paidAt, promised));
        return new Paid(orderNo, parent, itemId, v.deliveryNos().getFirst());
    }

    FulfillCommand command(
            String orderNo,
            String parent,
            long itemId,
            String zip,
            String weightLb,
            String pay,
            DeliveryBy deliveryBy,
            Instant paidAt,
            Instant promised) {
        return new FulfillCommand(
                orderNo,
                parent,
                0,
                SELLER,
                buyerId,
                FulfillmentType.PHYSICAL,
                deliveryBy,
                List.of(new FulfillmentLineDto(
                        itemId,
                        OFFER,
                        PRODUCT,
                        "GOODS",
                        null,
                        "Widget " + orderNo.substring(3),
                        Quantity.of(2),
                        Money.usd(pay),
                        weightLb == null ? null : new BigDecimal(weightLb),
                        null,
                        Map.of())),
                EMAIL,
                "+15125550100",
                address(zip),
                1,
                paidAt,
                promised,
                promised == null ? null : promised.plus(Duration.ofDays(7)),
                Map.of("plat.delivery_note", "Leave at back door"),
                "self.vsmall.2c",
                null,
                null);
    }

    static PostalAddressDto address(String zip) {
        return new PostalAddressDto(
                "Ann Buyer", null, "1 Main St", "Apt 2", "San Francisco", "CA", zip, "US", "+15125550100");
    }

    String status(String deliveryNo) {
        return jdbc.sql("SELECT status FROM delivery_order WHERE delivery_no = ?")
                .param(deliveryNo)
                .query(String.class)
                .single();
    }

    Map<String, Object> row(String deliveryNo) {
        return jdbc.sql("SELECT * FROM delivery_order WHERE delivery_no = ?")
                .param(deliveryNo)
                .query()
                .singleRow();
    }

    Map<String, Object> pkg(String packageNo) {
        return jdbc.sql("SELECT * FROM package WHERE package_no = ?")
                .param(packageNo)
                .query()
                .singleRow();
    }

    List<JsonNode> packages(String orderNo) throws Exception {
        HttpResponse<String> r = admin.get("/api/admin/v1/fulfillment/orders/" + orderNo + "/packages");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        List<JsonNode> out = new java.util.ArrayList<>();
        body(r).forEach(n -> {
            if ("OUTBOUND".equals(n.get("direction").asString())) {
                out.add(n);
            }
        });
        return out;
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** 推进模拟服务的轨迹，并把它返回的 tracker 包成 EasyPost Event 自签投递到 webhook 入口（模拟服务不回调测试进程的随机端口）。 */
    String advance(String tracking, String status) throws Exception {
        String body = trackerEvent(tracking, status, "evt_" + UUID.randomUUID());
        HttpResponse<String> r = postWebhook(body, sign(body));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r).get("status").asString();
    }

    String trackerEvent(String tracking, String status, String eventId) throws Exception {
        HttpResponse<String> adv = raw.send(
                HttpRequest.newBuilder(
                                URI.create(mockBase() + "/_mock/trackers/" + tracking + "/advance?status=" + status))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(adv.statusCode()).as(adv.body()).isEqualTo(200);
        JsonNode tracker = json.readTree(adv.body()).get("tracker");
        return "{\"id\":\"" + eventId
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"tracker.updated\",\"result\":"
                + json.writeValueAsString(tracker) + "}";
    }

    HttpResponse<String> postWebhook(String body, String signature) throws Exception {
        return raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/logistics/easypost"))
                        .header("Content-Type", "application/json")
                        .header("X-Hmac-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                Normalizer.normalize(WEBHOOK_SECRET, Normalizer.Form.NFKD).getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        return "hmac-sha256-hex=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    void adminLogin() throws Exception {
        JsonNode first = body(admin.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    /**
     * 买家物流 / 延迟通知接口按订单归属校验（他人或不存在的订单 404，变更 5-#792）：本类的订单只在履约侧落库，
     * 调买家接口前补一行属于登录买家的交易子单（只有归属判定读的列有意义）。
     */
    void ownOrder(Paid p) {
        jdbc.sql(
                        "INSERT IGNORE INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, 1, 1, 'PHYSICAL', 'g', 1, 'PLATFORM', 'WAIT_SHIP', 'BUILTIN_V1',"
                                + " 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', UTC_TIMESTAMP(3), 0.00, 0.00, 0.00, UTC_TIMESTAMP(3),"
                                + " UTC_TIMESTAMP(3))")
                .params(itemSeq.incrementAndGet() + 9_000_000_000L, p.orderNo(), p.parentOrderNo(), buyerId)
                .update();
    }

    String buyerLogin(String email) throws Exception {
        HttpResponse<String> sent = buyer.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = AccountFlowIntegrationTest.match(
                mail.last(email, "verification code").subject(), "(\\d{6})");
        HttpResponse<String> verified = buyer.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<byte[]> getBytes(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body);
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }
}
