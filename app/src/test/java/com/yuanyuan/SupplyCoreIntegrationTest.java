package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.supply.PurchaseOrderAccepted;
import com.yuanyuan.events.supply.PurchaseOrderCancelResolved;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.events.supply.SupplierShipmentCreated;
import com.yuanyuan.events.supply.SupplierShipmentDelivered;
import com.yuanyuan.events.supply.SupplierStockChanged;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.supply.SupplierOrderView;
import com.yuanyuan.spi.supply.SupplierProvider;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.PurchaseOrderApi.AddressDecision;
import com.yuanyuan.supply.api.PurchaseOrderApi.CancelDecision;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.application.CancelProcessor;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import com.yuanyuan.supply.application.SupplyInboxService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 供应链核心（平台 SPI 计划 S3，设计变更 platform-spi #320–#349）。MySQL + Redis；货源提供方是 S2 的内存供应商测试包
 * （{@code spi/test-plugins/plugin-supply-memory} 的正式产物 zip，解压到 target/payment-plugins，经运行时 SpiInvoker 调用）。
 * 内存供应商按连接 id 分开记状态，每个场景一个连接（{@code shop.biz.connections.sit-*}），故障用连接参数 fault.*。
 * worker 任务在 web 角色不存在：直接调用常驻的服务（提交循环、收件箱消费、取消处理）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "SUPPLY_IT_WEBHOOK_SECRET=" + SupplyCoreIntegrationTest.SECRET,
            // 结果未知（已建单）后反查
            "shop.biz.connections.sit-unknown-after.provider=memory",
            "shop.biz.connections.sit-unknown-after.settings[fault.submit]=UNKNOWN_AFTER_CREATE",
            "shop.biz.connections.sit-unknown-after.settings[fault.submit.times]=1",
            "shop.biz.connections.sit-unknown-after.settings[auto-pay]=true",
            // 结果未知（未建单）后反查
            "shop.biz.connections.sit-unknown-before.provider=memory",
            "shop.biz.connections.sit-unknown-before.settings[fault.submit]=UNKNOWN_BEFORE_CREATE",
            "shop.biz.connections.sit-unknown-before.settings[fault.submit.times]=1",
            "shop.biz.connections.sit-unknown-before.settings[auto-pay]=true",
            // 平台付款路径（不自动付款）
            "shop.biz.connections.sit-dup.provider=memory",
            // webhook、库存同步与发货
            "shop.biz.connections.sit-hook.provider=memory",
            "shop.biz.connections.sit-hook.credentials[webhookSecret]=env:SUPPLY_IT_WEBHOOK_SECRET",
            "shop.biz.connections.sit-hook.settings[auto-pay]=true",
            // 缺货换源
            "shop.biz.connections.sit-oos.provider=memory",
            "shop.biz.connections.sit-oos.settings[auto-pay]=true",
            // 取消与改址：余额 0，付款停在待充值
            "shop.biz.connections.sit-cancel.provider=memory",
            "shop.biz.connections.sit-cancel.settings[wallet.balance]=0",
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SupplyCoreIntegrationTest {

    static final String SECRET = "whsec_supply_it_local_only";
    static final String DROPSHIP = "dropship.self.vsmall.2c";
    static final ShipToDto SHIP_TO =
            new ShipToDto("Jane Roe", "555-0100", "jane@example.test", "1 Main St", "", "Ontario", "CA", "91761", "US");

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
        Recorded supplyRecorded() {
            return new Recorded();
        }
    }

    /** 只记录供应链事件（事务结束后）。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
            if (e.getClass().getPackageName().equals("com.yuanyuan.events.supply")) {
                events.add(e);
            }
        }

        <T> List<T> of(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    Recorded recorded;

    @Autowired
    WarehouseAdminApi warehouses;

    @Autowired
    SupplierAdminApi admin;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    BindingApi bindings;

    @Autowired
    PurchaseOrderApi purchaseOrders;

    @Autowired
    PurchaseOrderSubmitter submitter;

    @Autowired
    SupplyInboxService inbox;

    @Autowired
    CancelProcessor cancels;

    @Autowired
    SpiInvoker invoker;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(System.nanoTime() % 1_000_000L * 1000);
    final HttpClient http = HttpClient.newHttpClient();
    long warehouse;

    @BeforeAll
    void setUp() {
        for (String f : List.of("supply.enabled", "supply.po.submit", "supply.sync", "inventory.supplier-warehouse")) {
            setFlag(f, true);
        }
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "SIT" + tag,
                "Supply IT " + tag,
                "SUPPLIER",
                "PLATFORM",
                new WarehouseAdminApi.AddressDto("1 Supplier Way", "", "Ontario", "CA", "91761", "US"),
                "America/Los_Angeles",
                LocalTime.NOON,
                2,
                Set.of(),
                500,
                false,
                1L));
    }

    // ---------------------------------------------------------------- 结果未知

    @Test
    void unknownOutcomeQueriesBeforeRetry() {
        // 已建单：提交抛结果未知 → 反查查到 → 用已存的续传状态继续，不另建一单
        Scenario a = scenario("sit-unknown-after", "UA-1", "4.00", 1);
        PurchaseOrderView poA = create(a, 2);
        drive(poA.deliveryNo(), "ACCEPTED");
        long idA = poId(poA.poNo());
        assertThat(trail(idA)).containsExactly("SUBMIT:UNKNOWN_OUTCOME", "LOOKUP:FOUND", "SUBMIT:Accepted");
        assertThat(count("SELECT COUNT(*) FROM supply_supplier_order WHERE po_id = ?", idA))
                .isEqualTo(1);
        Optional<SupplierOrderView> atSupplier = lookup("sit-unknown-after", poA.poNo());
        assertThat(atSupplier).isPresent();
        assertThat(atSupplier.get().ref().supplierOrderId()).isEqualTo(extOrderId(poA.poNo()));

        // 未建单：反查查无 → 从头重新提交一次
        Scenario b = scenario("sit-unknown-before", "UB-1", "4.00", 1);
        PurchaseOrderView poB = create(b, 1);
        drive(poB.deliveryNo(), "ACCEPTED");
        assertThat(trail(poId(poB.poNo())))
                .containsExactly("SUBMIT:UNKNOWN_OUTCOME", "LOOKUP:NOT_FOUND", "SUBMIT:InProgress", "SUBMIT:Accepted");
        assertThat(count("SELECT COUNT(*) FROM supply_supplier_order WHERE po_id = ?", poId(poB.poNo())))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 重复提交

    @Test
    void duplicateSubmitCreatesOneSupplierOrder() throws Exception {
        Scenario s = scenario("sit-dup", "DUP-1", "5.25", 1);
        String delivery = "DL" + seq.incrementAndGet();
        PurchaseOrderView first = purchaseOrders.createForDelivery(command(s, delivery, 2));
        PurchaseOrderView again = purchaseOrders.createForDelivery(command(s, delivery, 2));
        assertThat(again.poNo()).isEqualTo(first.poNo());
        assertThat(first.status()).isEqualTo("PENDING");
        assertThat(first.expectedTotal()).isEqualTo(Money.usd("10.50"));
        assertThat(first.maxAcceptableTotal()).isEqualTo(Money.usd("11.03"));

        long id = poId(first.poNo());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            await().atMost(Duration.ofSeconds(30))
                    .pollInterval(Duration.ofMillis(300))
                    .until(() -> {
                        Future<?> x = pool.submit(() -> submitter.process(id));
                        Future<?> y = pool.submit(() -> submitter.process(id));
                        x.get();
                        y.get();
                        return "ACCEPTED".equals(status(first.poNo()));
                    });
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM supply_purchase_order WHERE delivery_no = ?", delivery))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM supply_supplier_order WHERE po_id = ?", id))
                .isEqualTo(1);
        assertThat(trail(id)).filteredOn(t -> t.startsWith("PAY:")).containsExactly("PAY:PAID");
        assertThat(lookup("sit-dup", first.poNo())).isPresent();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(recorded.of(PurchaseOrderAccepted.class))
                    .filteredOn(e -> e.poNo().equals(first.poNo()))
                    .hasSize(1);
            assertThat(recorded.of(SupplierCostIncurred.class))
                    .filteredOn(e -> e.poNo().equals(first.poNo()))
                    .singleElement()
                    .satisfies(e -> {
                        assertThat(e.actualTotal()).isEqualTo(Money.usd("10.50"));
                        assertThat(e.bizCode()).isEqualTo(DROPSHIP);
                        assertThat(e.lines()).singleElement().satisfies(l -> {
                            assertThat(l.quantity()).isEqualTo(2);
                            assertThat(l.unitCost()).isEqualTo(Money.usd("5.25"));
                        });
                    });
        });
        PurchaseOrderView accepted = purchaseOrders.get(first.poNo());
        assertThat(accepted.actualTotal()).isEqualTo(Money.usd("10.50"));
        assertThat(accepted.addressUpdatable()).isFalse();
    }

    // ---------------------------------------------------------------- Webhook

    @Test
    void webhookDedupAndVerify() throws Exception {
        Scenario s = scenario("sit-hook", "HK-1", "3.00", 1);
        String msgId = "m-" + seq.incrementAndGet();
        String body = "messageId=" + msgId + "\ntype=STOCK\nat=" + Instant.now() + "\nvariant=HK-1\navailable=12";
        HttpResponse<String> first = post("memory", "sit-hook", body, sign(body));
        HttpResponse<String> second = post("memory", "sit-hook", body, sign(body));
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).isEqualTo("OK");
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM supply_inbox WHERE connection_id = 'sit-hook' AND dedup_key = ?", msgId))
                .isEqualTo(1);

        // 验签失败：401 且不落库
        String badId = "m-" + seq.incrementAndGet();
        String bad = "messageId=" + badId + "\ntype=STOCK\nat=" + Instant.now() + "\nvariant=HK-1\navailable=1";
        HttpResponse<String> rejected = post("memory", "sit-hook", bad, tamper(sign(bad)));
        assertThat(rejected.statusCode()).isEqualTo(401);
        assertThat(count("SELECT COUNT(*) FROM supply_inbox WHERE dedup_key = ?", badId))
                .isZero();
        // 连接不存在、提供方不符：404
        assertThat(post("memory", "sit-nope", body, sign(body)).statusCode()).isEqualTo(404);
        assertThat(post("other", "sit-hook", body, sign(body)).statusCode()).isEqualTo(404);
        // 总开关关闭：404
        setFlag("supply.enabled", false);
        try {
            assertThat(post("memory", "sit-hook", body, sign(body)).statusCode())
                    .isEqualTo(404);
        } finally {
            setFlag("supply.enabled", true);
        }

        // 同一报文只消费一次
        consumeAll();
        consumeAll();
        assertThat(jdbc.sql("SELECT status FROM supply_inbox WHERE dedup_key = ?")
                        .param(msgId)
                        .query(String.class)
                        .single())
                .isEqualTo("PROCESSED");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierStockChanged.class))
                        .filteredOn(e -> e.offerIds().contains(s.offerId()))
                        .hasSize(1));
    }

    @Test
    void stockWebhookSyncsVirtualWarehouse() throws Exception {
        Scenario s = scenario("sit-hook", "STK-1", "3.00", 1);
        // 同一货源另一个 offer 一件 = 两件货源
        long offer2 = seq.incrementAndGet();
        bindings.bind(new BindingApi.BindCommand(
                offer2, offer2 + 7, s.supplierId(), s.variantId(), 2, 10, warehouse, null, 1L));
        String body = "messageId=m-" + seq.incrementAndGet() + "\ntype=STOCK\nat=" + Instant.now()
                + "\nvariant=STK-1\navailable=40";
        assertThat(post("memory", "sit-hook", body, sign(body)).statusCode()).isEqualTo(200);
        consumeAll();

        // S1 公式：报告 40，默认安全水位 max(5, 40 × 10%) = 5 → 可售 35；pack 2 → 报告 20，水位 5 → 15
        assertThat(stock(s.offerId(), "ext_available")).isEqualByComparingTo("40");
        assertThat(stock(s.offerId(), "available")).isEqualByComparingTo("35");
        assertThat(stock(offer2, "ext_available")).isEqualByComparingTo("20");
        assertThat(stock(offer2, "available")).isEqualByComparingTo("15");
        assertThat(count("SELECT COUNT(*) FROM supply_source_stock WHERE source_variant_id = ?", s.variantId()))
                .isEqualTo(1);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierStockChanged.class))
                        .filteredOn(e -> e.sourceVariantId() == s.variantId())
                        .singleElement()
                        .satisfies(e -> {
                            assertThat(e.available()).isEqualTo(40);
                            assertThat(e.offerIds()).containsExactlyInAnyOrder(s.offerId(), offer2);
                            assertThat(e.bizCode()).isEqualTo(DROPSHIP);
                        }));
    }

    // ---------------------------------------------------------------- 换源

    @Test
    void rejectedOutOfStockSwitchesSource() {
        // 第一货源缺货 → 换第二货源
        Scenario s = scenario("sit-oos", "OOS-A" + tag, "2.00", 1);
        long backup = variant(s.supplierId(), "SW-B" + tag, "2.10");
        bindings.bind(new BindingApi.BindCommand(
                s.offerId(), s.offerId() + 7, s.supplierId(), backup, 1, 2, warehouse, null, 1L));
        PurchaseOrderView po = create(s, 1);
        drive(po.deliveryNo(), "ACCEPTED");
        List<PurchaseOrderView> both = purchaseOrders.listByOrder(po.orderNo());
        assertThat(both).extracting(PurchaseOrderView::status).containsExactly("REJECTED", "ACCEPTED");
        assertThat(both.get(0).rejectCode()).isEqualTo("OUT_OF_STOCK");
        assertThat(both.get(1).poNo()).isEqualTo(po.poNo() + "-2");
        assertThat(both.get(1).lines())
                .singleElement()
                .satisfies(l -> assertThat(l.extVariantId()).isEqualTo("SW-B" + tag));
        assertThat(recorded.of(PurchaseOrderFailed.class))
                .noneMatch(e -> e.deliveryNo().equals(po.deliveryNo()));

        // 两个货源都缺货 → PurchaseOrderFailed(OUT_OF_STOCK)
        Scenario t = scenario("sit-oos", "OOS-C" + tag, "2.00", 1);
        long other = variant(t.supplierId(), "OOS-D" + tag, "2.00");
        bindings.bind(new BindingApi.BindCommand(
                t.offerId(), t.offerId() + 7, t.supplierId(), other, 1, 2, warehouse, null, 1L));
        PurchaseOrderView failed = create(t, 1);
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    return recorded.of(PurchaseOrderFailed.class).stream()
                            .anyMatch(e -> e.deliveryNo().equals(failed.deliveryNo()));
                });
        assertThat(purchaseOrders.listByOrder(failed.orderNo()))
                .extracting(PurchaseOrderView::status)
                .containsExactly("REJECTED", "REJECTED");
        assertThat(recorded.of(PurchaseOrderFailed.class))
                .filteredOn(e -> e.deliveryNo().equals(failed.deliveryNo()))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.reasonCode()).isEqualTo("OUT_OF_STOCK");
                    assertThat(e.poNo()).isEqualTo(failed.poNo() + "-2");
                });
        // 没有绑定：不建单
        assertThatThrownBy(() -> purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                        "DL" + seq.incrementAndGet(),
                        "FO" + seq.incrementAndGet(),
                        "SO" + seq.incrementAndGet(),
                        1L,
                        warehouse,
                        List.of(new PurchaseOrderApi.Line(1, seq.incrementAndGet(), 1)),
                        SHIP_TO,
                        1,
                        null,
                        DROPSHIP)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_NO_SOURCE"));
    }

    // ---------------------------------------------------------------- 发货与承运商映射

    @Test
    void unmappedCarrierOpensException() throws Exception {
        Scenario s = scenario("sit-hook", "SHP-1" + tag, "6.00", 1);
        PurchaseOrderView po = create(s, 1);
        drive(po.deliveryNo(), "ACCEPTED");
        String tracking = "TRK" + seq.incrementAndGet();
        ship(po.poNo(), tracking, "Mystery Express");
        assertThat(status(po.poNo())).isEqualTo("SHIPPED");
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'CARRIER_UNMAPPED' AND ref_id = ? AND status = 'OPEN'",
                        po.poNo() + ":" + tracking))
                .isEqualTo(1);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierShipmentCreated.class))
                        .filteredOn(e -> e.trackingNo().equals(tracking))
                        .singleElement()
                        .satisfies(e -> {
                            assertThat(e.carrierCode()).isNull();
                            assertThat(e.extCarrierName()).isEqualTo("Mystery Express");
                            assertThat(e.deliveryNo()).isEqualTo(po.deliveryNo());
                            assertThat(e.lines())
                                    .singleElement()
                                    .satisfies(l -> assertThat(l.quantity()).isEqualTo(1));
                        }));

        // 映射上的承运商（名称按去空白、小写匹配）
        admin.saveCarrierMapping(
                new SupplierAdminApi.SaveCarrierMappingCommand(s.supplierId(), " USPS ", "USPS", true, 1L));
        PurchaseOrderView po2 = create(s, 1);
        drive(po2.deliveryNo(), "ACCEPTED");
        String tracking2 = "TRK" + seq.incrementAndGet();
        ship(po2.poNo(), tracking2, "usps");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierShipmentCreated.class))
                        .filteredOn(e -> e.trackingNo().equals(tracking2))
                        .singleElement()
                        .satisfies(e -> assertThat(e.carrierCode()).isEqualTo("USPS")));

        // 供应商报告签收 → DELIVERED + SupplierShipmentDelivered
        String body = "messageId=m-" + seq.incrementAndGet() + "\ntype=ORDER\nat=" + Instant.now() + "\norderId="
                + extOrderId(po.poNo()) + "\npoNo=" + po.poNo() + "\nstatus=DELIVERED";
        assertThat(post("memory", "sit-hook", body, sign(body)).statusCode()).isEqualTo(200);
        consumeAll();
        assertThat(status(po.poNo())).isEqualTo("DELIVERED");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierShipmentDelivered.class))
                        .filteredOn(e -> e.poNo().equals(po.poNo()))
                        .singleElement()
                        .satisfies(e -> assertThat(e.trackingNo()).isEqualTo(tracking)));
    }

    // ---------------------------------------------------------------- 取消与改址（S6 用的核心侧）

    @Test
    void cancelAndAddressChangeFollowTheSubmissionState() {
        Scenario s = scenario("sit-cancel", "CN-1" + tag, "7.00", 1);

        // 待提交：直接作废，重放同一请求仍为 VOIDED
        PurchaseOrderView pending = create(s, 1);
        PurchaseOrderApi.CancelCommand cancel = new PurchaseOrderApi.CancelCommand(
                "AS" + seq.incrementAndGet(), pending.deliveryNo(), List.of(new PurchaseOrderApi.CancelLine(1, 1)));
        assertThat(purchaseOrders.requestCancel(cancel).decision()).isEqualTo(CancelDecision.VOIDED);
        assertThat(purchaseOrders.requestCancel(cancel).decision()).isEqualTo(CancelDecision.VOIDED);
        assertThat(status(pending.poNo())).isEqualTo("CANCELLED");
        assertThat(purchaseOrders
                        .requestCancel(
                                new PurchaseOrderApi.CancelCommand("AS" + seq.incrementAndGet(), "DL-none", List.of()))
                        .decision())
                .isEqualTo(CancelDecision.NOT_FOUND);

        // 改址：待提交时直接改；同一 changeNo 重放仍 UPDATED；旧版本 VERSION_MISMATCH
        PurchaseOrderView po = create(s, 1);
        ShipToDto moved = new ShipToDto("Jane Roe", "555-0100", "", "9 Elm St", "", "Austin", "TX", "73301", "US");
        PurchaseOrderApi.UpdateShipToCommand change =
                new PurchaseOrderApi.UpdateShipToCommand("CH" + seq.incrementAndGet(), po.deliveryNo(), moved, 2);
        assertThat(purchaseOrders.updateShipTo(change).decision()).isEqualTo(AddressDecision.UPDATED);
        assertThat(purchaseOrders.updateShipTo(change).decision()).isEqualTo(AddressDecision.UPDATED);
        assertThat(purchaseOrders
                        .updateShipTo(new PurchaseOrderApi.UpdateShipToCommand(
                                "CH" + seq.incrementAndGet(), po.deliveryNo(), moved, 2))
                        .decision())
                .isEqualTo(AddressDecision.VERSION_MISMATCH);
        assertThat(jdbc.sql("SELECT ship_to_state FROM supply_purchase_order WHERE po_no = ?")
                        .param(po.poNo())
                        .query(String.class)
                        .single())
                .isEqualTo("TX");

        // 余额 0：付款停在待充值（开 AWAITING_FUNDS 工单）；已提交后改址被拒（内存供应商不支持提交后改址）
        drive(po.deliveryNo(), "AWAITING_FUNDS");
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'AWAITING_FUNDS' AND ref_id = ?",
                        po.poNo()))
                .isEqualTo(1);
        assertThat(purchaseOrders
                        .updateShipTo(new PurchaseOrderApi.UpdateShipToCommand(
                                "CH" + seq.incrementAndGet(), po.deliveryNo(), SHIP_TO, 3))
                        .decision())
                .isEqualTo(AddressDecision.REJECTED_SUBMITTED);

        // 已提交：取消异步，供应商（付款前可取消）取消成功 → CANCELLED + PurchaseOrderCancelResolved(成功)
        String requestNo = "AS" + seq.incrementAndGet();
        assertThat(purchaseOrders
                        .requestCancel(new PurchaseOrderApi.CancelCommand(
                                requestNo, po.deliveryNo(), List.of(new PurchaseOrderApi.CancelLine(1, 1))))
                        .decision())
                .isEqualTo(CancelDecision.PENDING);
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    cancels.runDue();
                    return "CANCELLED".equals(status(po.poNo()));
                });
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(PurchaseOrderCancelResolved.class))
                        .filteredOn(e -> e.requestNo().equals(requestNo))
                        .singleElement()
                        .satisfies(e -> {
                            assertThat(e.lines())
                                    .singleElement()
                                    .satisfies(l -> assertThat(l.success()).isTrue());
                            assertThat(e.deliveryNo()).isEqualTo(po.deliveryNo());
                        }));
        assertThat(lookup("sit-cancel", po.poNo())).map(v -> v.status().name()).contains("CANCELLED");
    }

    @Test
    void connectionMustBeRegisteredForTheSupplierProvider() {
        long supplier = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "SC" + seq.incrementAndGet(),
                "Conn check",
                "memory",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "PREPAID_WALLET",
                "US",
                warehouse,
                2,
                null,
                1L));
        assertThatThrownBy(() -> admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                        supplier, "not-configured", null, null, Map.of(), null, null, 1L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_CONNECTION_NOT_REGISTERED"));
        // 连接已被别的供应商登记
        supplierFor("sit-dup");
        assertThatThrownBy(() -> admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                        supplier, "sit-dup", null, null, Map.of(), null, null, 1L)))
                .isInstanceOf(BizException.class);
    }

    // ---------------------------------------------------------------- 辅助

    /** 一个场景：供应商（每个连接一个，首次用到时建）+ 货源变体 + 绑定一个新 offer。 */
    record Scenario(String connectionId, long supplierId, long variantId, long offerId) {}

    final Map<String, Long> suppliersByConnection = new java.util.concurrent.ConcurrentHashMap<>();

    Scenario scenario(String connectionId, String extVariant, String cost, int packQty) {
        long supplier = supplierFor(connectionId);
        long variant = variant(supplier, extVariant, cost);
        long offer = seq.incrementAndGet();
        bindings.bind(new BindingApi.BindCommand(offer, offer + 7, supplier, variant, packQty, 1, warehouse, null, 1L));
        return new Scenario(connectionId, supplier, variant, offer);
    }

    long supplierFor(String connectionId) {
        return suppliersByConnection.computeIfAbsent(connectionId, c -> {
            long id = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                    "S" + tag + c.substring(4),
                    "Supplier " + c,
                    "memory",
                    Set.of("DROPSHIP_TO_CONSUMER"),
                    "PREPAID_WALLET",
                    "US",
                    warehouse,
                    2,
                    null,
                    1L));
            admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                    id, c, "secret:test/" + c, null, Map.of("note", "it"), null, null, 1L));
            return id;
        });
    }

    long variant(long supplier, String extVariant, String cost) {
        SourceCatalogApi.SourceProductView p = catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                supplier,
                "P-" + extVariant,
                "Product " + extVariant,
                null,
                Map.of(),
                List.of(new SourceCatalogApi.VariantInput(
                        extVariant, null, Map.of(), 500, null, null, Money.usd(cost))),
                1L));
        return p.variants().getFirst().sourceVariantId();
    }

    PurchaseOrderApi.CreatePurchaseOrderCommand command(Scenario s, String delivery, int qty) {
        return new PurchaseOrderApi.CreatePurchaseOrderCommand(
                delivery,
                "FO" + seq.incrementAndGet(),
                "SO" + seq.incrementAndGet(),
                1L,
                warehouse,
                List.of(new PurchaseOrderApi.Line(1, s.offerId(), qty)),
                SHIP_TO,
                1,
                Instant.now().plus(Duration.ofDays(3)),
                DROPSHIP);
    }

    PurchaseOrderView create(Scenario s, int qty) {
        return purchaseOrders.createForDelivery(command(s, "DL" + seq.incrementAndGet(), qty));
    }

    /** 跑提交循环与取消处理直到发货单当前的采购单到达 status（内存供应商的续传间隔 1 秒）。 */
    void drive(String deliveryNo, String status) {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    cancels.runDue();
                    return status.equals(jdbc.sql("SELECT status FROM supply_purchase_order WHERE delivery_no = ?"
                                    + " ORDER BY route_seq DESC LIMIT 1")
                            .param(deliveryNo)
                            .query(String.class)
                            .single());
                });
    }

    void ship(String poNo, String tracking, String carrier) throws Exception {
        String body = "messageId=m-" + seq.incrementAndGet() + "\ntype=SHIPMENT\nat=" + Instant.now() + "\norderId="
                + extOrderId(poNo) + "\npoNo=" + poNo + "\ntrackingNo=" + tracking + "\ncarrier=" + carrier;
        assertThat(post("memory", "sit-hook", body, sign(body)).statusCode()).isEqualTo(200);
        consumeAll();
    }

    void consumeAll() {
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            inbox.runDue();
            return count("SELECT COUNT(*) FROM supply_inbox WHERE status = 'RECEIVED'") == 0;
        });
    }

    Optional<SupplierOrderView> lookup(String connectionId, String poNo) {
        return invoker.provider(SupplierProvider.class, BizContext.of(DROPSHIP))
                .byCode("memory")
                .connection(connectionId)
                .call((p, ctx) -> p.orders().findByExternalRef(ctx, poNo));
    }

    HttpResponse<String> post(String provider, String connection, String body, String signature) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(
                                "http://localhost:" + port + "/webhooks/supply/" + provider + "/" + connection))
                        .header("Content-Type", "text/plain")
                        .header("X-Memory-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** 改掉签名的第一个十六进制字符：保证与原签名不同（原写法把前两位换成 "00"，原签名恰以 00 开头时约 1/256 不变、验签照过）。 */
    static String tamper(String hex) {
        return (hex.charAt(0) == '0' ? "1" : "0") + hex.substring(1);
    }

    static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    long poId(String poNo) {
        return jdbc.sql("SELECT id FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(Long.class)
                .single();
    }

    String status(String poNo) {
        return jdbc.sql("SELECT status FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    String extOrderId(String poNo) {
        return jdbc.sql("SELECT ext_order_id FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    List<String> trail(long poId) {
        return jdbc.sql("SELECT CONCAT(operation, ':', outcome) FROM supply_po_call WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query(String.class)
                .list();
    }

    BigDecimal stock(long offerId, String column) {
        return jdbc.sql("SELECT " + column + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, warehouse)
                .query(BigDecimal.class)
                .single();
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    void setFlag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }
}
