package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.supply.PurchaseOrderAccepted;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.events.supply.SupplierShipmentCreated;
import com.yuanyuan.events.supply.SupplierShipmentDelivered;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.ManualFulfillmentApi;
import com.yuanyuan.supply.api.ManualFulfillmentApi.AcceptCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.DeliveredCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ManualPoView;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ManualTab;
import com.yuanyuan.supply.api.ManualFulfillmentApi.RejectCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ShipCommand;
import com.yuanyuan.supply.api.ManualFulfillmentApi.ShipLine;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.application.PoReconciler;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 人工供应商（平台 SPI 计划 S4，设计变更 platform-spi #350–#369）：接入包 shop-plugin-supply-manual 的正式产物 zip（解压到
 * target/payment-plugins，经运行时 SpiInvoker 调用），连接是部署配置里的 {@code manual-main}。履约交接（S6）还没有：采购单直接用
 * {@code PurchaseOrderApi.createForDelivery} 建；worker 任务在 web 角色不存在，直接调用提交循环与对账服务。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.flyway.enabled=true"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ManualSupplierFlowIntegrationTest {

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
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        Recorded manualRecorded() {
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
    ManualFulfillmentApi manual;

    @Autowired
    PurchaseOrderSubmitter submitter;

    @Autowired
    PoReconciler reconciler;

    @Autowired
    SpiInvoker spi;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(System.nanoTime() % 1_000_000L * 1000);
    long warehouse;
    long supplier;

    @BeforeAll
    void setUp() {
        for (String f :
                List.of("supply.enabled", "supply.po.submit", "supply.manual", "inventory.supplier-warehouse")) {
            setFlag(f, true);
        }
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "MIT" + tag,
                "Manual IT " + tag,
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
        supplier = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "M" + tag,
                "Manual supplier " + tag,
                "manual",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "OFFLINE",
                "US",
                warehouse,
                3,
                null,
                1L));
        // 连接 id 是部署配置 shop.biz.connections 里登记的 manual-main（application.yml）
        admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                supplier, "manual-main", null, null, Map.of(), null, null, 1L));
    }

    @Test
    void packageIsLoadedFromItsZip() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("supply-manual"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.critical()).isFalse();
                    assertThat(p.providers()).anySatisfy(x -> assertThat(x).endsWith("manual"));
                });
    }

    @Test
    void operatorAcceptsAndShipsWithStandardEvents() {
        long offer = bindOffer("MS-1", "3.90", 1);
        PurchaseOrderView po = create(offer, 2);
        assertThat(po.providerCode()).isEqualTo("manual");
        assertThat(po.expectedTotal()).isEqualTo(Money.usd("7.80"));

        // 提交循环：包返回「等待人工」，采购单停在提交中，出现在待接单
        submitter.process(poId(po.poNo()));
        assertThat(status(po.poNo())).isEqualTo("SUBMITTING");
        assertThat(trail(po.poNo())).containsExactly("SUBMIT:InProgress");
        assertThat(nextAttemptAt(po.poNo())).isAfter(Instant.now().plus(Duration.ofMinutes(14)));
        ManualPoView waiting = inTab(ManualTab.AWAITING_ACCEPT, po.poNo());
        assertThat(waiting.stage()).isEqualTo("WAITING_OPERATOR");
        assertThat(waiting.shipToMasked())
                .doesNotContain("Jane", "Roe", "91761")
                .contains("CA", "917");
        assertThat(manual.shipTo(po.poNo()).name()).isEqualTo("Jane Roe");

        // 受理前录运单号被拒
        assertThatThrownBy(
                        () -> manual.ship(new ShipCommand(po.poNo(), "USPS", null, "9400100000000000000001", null, 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_MANUAL_STATUS.code()));

        // 接单：立即受理，实付 = 录入值
        ManualPoView accepted = manual.accept(new AcceptCommand(po.poNo(), "SUP-1001", Money.usd("8.15"), 9L));
        assertThat(accepted.status()).isEqualTo("ACCEPTED");
        assertThat(accepted.extOrderId()).isEqualTo("SUP-1001");
        assertThat(accepted.actualTotal()).isEqualTo(Money.usd("8.15"));
        assertThat(trail(po.poNo()))
                .containsExactly("SUBMIT:InProgress", "OPERATOR:OPERATOR_ACCEPT", "SUBMIT:Accepted");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(recorded.of(PurchaseOrderAccepted.class))
                    .filteredOn(e -> e.poNo().equals(po.poNo()))
                    .hasSize(1);
            assertThat(recorded.of(SupplierCostIncurred.class))
                    .filteredOn(e -> e.poNo().equals(po.poNo()))
                    .singleElement()
                    .satisfies(e -> {
                        assertThat(e.actualTotal()).isEqualTo(Money.usd("8.15"));
                        assertThat(e.bizCode()).isEqualTo(DROPSHIP);
                    });
        });
        // 重复接单（同一供应商订单号）是重放；换一个号被拒
        assertThat(manual.accept(new AcceptCommand(po.poNo(), "SUP-1001", Money.usd("8.15"), 9L))
                        .status())
                .isEqualTo("ACCEPTED");
        assertThatThrownBy(() -> manual.accept(new AcceptCommand(po.poNo(), "SUP-OTHER", null, 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_MANUAL_STATUS.code()));
        assertThat(inTab(ManualTab.AWAITING_SHIPMENT, po.poNo()).status()).isEqualTo("ACCEPTED");

        // 对账查人工包：只凭引用给「已受理」，不改动采购单
        reconciler.runDue();
        assertThat(status(po.poNo())).isEqualTo("ACCEPTED");
        assertThat(trail(po.poNo())).contains("RECONCILE:ACCEPTED");

        // 录入运单号：承运商编码直接用（不经映射、不开工单），已发货，发 SupplierShipmentCreated；同一运单号重复录入不重复发
        ShipCommand ship = new ShipCommand(
                po.poNo(), "USPS", "usps ground", "9400100000000000000002", List.of(new ShipLine(1, 2)), 9L);
        assertThat(manual.ship(ship).status()).isEqualTo("SHIPPED");
        assertThat(manual.ship(ship).shipments()).hasSize(1);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierShipmentCreated.class))
                        .filteredOn(e -> e.poNo().equals(po.poNo()))
                        .singleElement()
                        .satisfies(e -> {
                            assertThat(e.carrierCode()).isEqualTo("USPS");
                            assertThat(e.extCarrierName()).isEqualTo("usps ground");
                            assertThat(e.trackingNo()).isEqualTo("9400100000000000000002");
                            assertThat(e.lines()).singleElement().satisfies(l -> {
                                assertThat(l.itemId()).isEqualTo(1L);
                                assertThat(l.quantity()).isEqualTo(2);
                            });
                            assertThat(e.bizCode()).isEqualTo(DROPSHIP);
                        }));
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'CARRIER_UNMAPPED' AND ref_id LIKE ?",
                        po.poNo() + "%"))
                .isZero();
        assertThat(inTab(ManualTab.SHIPPED, po.poNo()).shipments())
                .singleElement()
                .satisfies(s -> assertThat(s.carrierCode()).isEqualTo("USPS"));

        // 签收（兜底）
        assertThat(manual.markDelivered(new DeliveredCommand(po.poNo(), 9L)).status())
                .isEqualTo("DELIVERED");
        assertThat(manual.markDelivered(new DeliveredCommand(po.poNo(), 9L)).status())
                .isEqualTo("DELIVERED");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(SupplierShipmentDelivered.class))
                        .filteredOn(e -> e.poNo().equals(po.poNo()))
                        .singleElement()
                        .satisfies(e -> assertThat(e.trackingNo()).isEqualTo("9400100000000000000002")));
    }

    @Test
    void acceptWithoutDetailsUsesTheExpectedTotal() {
        long offer = bindOffer("MS-2", "5.00", 2);
        PurchaseOrderView po = create(offer, 1);
        submitter.process(poId(po.poNo()));
        ManualPoView v = manual.accept(new AcceptCommand(po.poNo(), null, null, 9L));
        assertThat(v.status()).isEqualTo("ACCEPTED");
        assertThat(v.extOrderId()).isEqualTo("MAN-" + po.poNo());
        assertThat(v.actualTotal()).isEqualTo(Money.usd("10.00"));
        assertThat(v.lines()).singleElement().satisfies(l -> {
            assertThat(l.orderQty()).isEqualTo(1);
            assertThat(l.sourceQty()).isEqualTo(2);
        });
    }

    @Test
    void operatorRejectionFailsWhenThereIsNoOtherSource() {
        long offer = bindOffer("MS-3", "2.00", 1);
        PurchaseOrderView po = create(offer, 1);
        // 提交循环还没跑过（待提交）也能拒单
        ManualPoView v = manual.reject(new RejectCommand(po.poNo(), "OUT_OF_STOCK", 9L));
        assertThat(v.status()).isEqualTo("REJECTED");
        assertThat(v.rejectCode()).isEqualTo("OUT_OF_STOCK");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(PurchaseOrderFailed.class))
                        .filteredOn(e -> e.poNo().equals(po.poNo()))
                        .singleElement()
                        .satisfies(e -> assertThat(e.reasonCode()).isEqualTo("OUT_OF_STOCK")));
        assertThatThrownBy(() -> manual.reject(new RejectCommand(po.poNo(), "OTHER", 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_MANUAL_STATUS.code()));
        assertThatThrownBy(() -> manual.reject(new RejectCommand(po.poNo(), "NOPE", 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(
                        e -> assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_INVALID_ARGUMENT.code()));
    }

    @Test
    void operatorMaintainsTheStockOfAManualSource() {
        long offer = bindOffer("MS-5", "4.00", 1);
        ManualFulfillmentApi.StockReport r =
                manual.reportStock(new ManualFulfillmentApi.StockCommand(supplier, "MS-5" + tag, 20, 9L));
        assertThat(r.syncedBindings()).isEqualTo(1);
        // S1 公式：20 − 默认安全水位 max(5, 2) = 15
        assertThat(available(offer)).isEqualByComparingTo("15");
        // 每次录入是一次新观测（不被当成重放）
        manual.reportStock(new ManualFulfillmentApi.StockCommand(supplier, "MS-5" + tag, 8, 9L));
        assertThat(available(offer)).isEqualByComparingTo("3");
        assertThatThrownBy(() -> manual.reportStock(new ManualFulfillmentApi.StockCommand(supplier, "NOPE", 1, 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code())
                        .isEqualTo(SupplyError.SUP_SOURCE_VARIANT_NOT_FOUND.code()));
    }

    @Test
    void entryNeedsTheManualFlag() {
        long offer = bindOffer("MS-4", "1.00", 1);
        PurchaseOrderView po = create(offer, 1);
        setFlag("supply.manual", false);
        try {
            assertThatThrownBy(() -> manual.accept(new AcceptCommand(po.poNo(), null, null, 9L)))
                    .isInstanceOf(BizException.class)
                    .satisfies(e ->
                            assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_MANUAL_DISABLED.code()));
            assertThat(manual.list(ManualTab.AWAITING_ACCEPT, 200))
                    .extracting(ManualPoView::poNo)
                    .contains(po.poNo());
        } finally {
            setFlag("supply.manual", true);
        }
        // 别的提供方的采购单在这里视为不存在
        assertThatThrownBy(() -> manual.get("PO-NOT-MANUAL"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo(SupplyError.SUP_PO_NOT_FOUND.code()));
    }

    // ---------------------------------------------------------------- 工具

    long bindOffer(String extVariant, String cost, int packQty) {
        SourceCatalogApi.SourceProductView p = catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                supplier,
                "P-" + extVariant + tag,
                "Product " + extVariant,
                null,
                Map.of(),
                List.of(new SourceCatalogApi.VariantInput(
                        extVariant + tag, null, Map.of(), 500, null, null, Money.usd(cost))),
                1L));
        long variant = p.variants().getFirst().sourceVariantId();
        long offer = seq.incrementAndGet();
        bindings.bind(new BindingApi.BindCommand(offer, offer + 7, supplier, variant, packQty, 1, warehouse, null, 1L));
        return offer;
    }

    PurchaseOrderView create(long offer, int qty) {
        return purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                "DL" + seq.incrementAndGet(),
                "FO" + seq.incrementAndGet(),
                "SO" + seq.incrementAndGet(),
                1L,
                warehouse,
                List.of(new PurchaseOrderApi.Line(1, offer, qty)),
                SHIP_TO,
                1,
                Instant.now().plus(Duration.ofDays(3)),
                DROPSHIP));
    }

    ManualPoView inTab(ManualTab tab, String poNo) {
        return manual.list(tab, 200).stream()
                .filter(v -> v.poNo().equals(poNo))
                .findFirst()
                .orElseThrow(() -> new AssertionError(poNo + " not in " + tab));
    }

    java.math.BigDecimal available(long offer) {
        return jdbc.sql("SELECT available FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offer, warehouse)
                .query(java.math.BigDecimal.class)
                .single();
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

    Instant nextAttemptAt(String poNo) {
        return jdbc.sql("SELECT next_attempt_at FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(java.sql.Timestamp.class)
                .single()
                .toLocalDateTime()
                .toInstant(java.time.ZoneOffset.UTC);
    }

    List<String> trail(String poNo) {
        return jdbc.sql("SELECT CONCAT(operation, ':', outcome) FROM supply_po_call WHERE po_id = ? ORDER BY id")
                .param(poId(poNo))
                .query(String.class)
                .list();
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
