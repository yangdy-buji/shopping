package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.supply.PurchaseOrderCancelResolved;
import com.yuanyuan.events.supply.PurchaseOrderDelayed;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.PurchaseOrderApi.CancelDecision;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.Action;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import com.yuanyuan.supply.api.SupplyHealthApi;
import com.yuanyuan.supply.application.CancelProcessor;
import com.yuanyuan.supply.application.PoReconciler;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import com.yuanyuan.supply.application.SlaChecker;
import com.yuanyuan.supply.application.StockPuller;
import com.yuanyuan.supply.application.WebhookHealthChecker;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 供应链核心的运营部分（平台 SPI 计划 S3 第二个 PR，设计变更 platform-spi #340–#349）：异常工单（认领、重试、换源、关闭、人工拦截结果）、订单对账、
 * 库存拉取、提交 SLA 与延迟事件、Webhook 健康、健康 api、目录搜索。货源提供方同 {@link SupplyCoreIntegrationTest}：内存供应商测试包，
 * 每个场景一个连接（{@code shop.biz.connections.sop-*}）；worker 任务直接调用服务。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.supply.webhook-base-url=https://hooks.example.test",
            // 余额 0：付款停在待充值
            "shop.biz.connections.sop-funds.provider=memory",
            "shop.biz.connections.sop-funds.settings[wallet.balance]=0",
            // 自动付款；库存拉取的报告数
            "shop.biz.connections.sop-auto.provider=memory",
            "shop.biz.connections.sop-auto.settings[auto-pay]=true",
            "shop.biz.connections.sop-auto.settings[stock.PULL-1]=60",
            // 付款后续传遇到需人工 / 业务拒绝 / 账号停用 / 拒单（各一次），iteration-5 #1043
            "shop.biz.connections.sop-paid-na.provider=memory",
            "shop.biz.connections.sop-paid-na.settings[fault.submitPaid]=NEEDS_ACTION",
            "shop.biz.connections.sop-paid-na.settings[fault.submitPaid.times]=1",
            "shop.biz.connections.sop-paid-br.provider=memory",
            "shop.biz.connections.sop-paid-br.settings[fault.submitPaid]=BUSINESS_REJECTED",
            "shop.biz.connections.sop-paid-br.settings[fault.submitPaid.times]=1",
            "shop.biz.connections.sop-paid-as.provider=memory",
            "shop.biz.connections.sop-paid-as.settings[fault.submitPaid]=ACCOUNT_SUSPENDED",
            "shop.biz.connections.sop-paid-as.settings[fault.submitPaid.times]=1",
            "shop.biz.connections.sop-paid-rj.provider=memory",
            "shop.biz.connections.sop-paid-rj.settings[fault.submitPaid]=REJECTED_OUT_OF_STOCK",
            "shop.biz.connections.sop-paid-rj.settings[fault.submitPaid.times]=1",
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SupplyOpsIntegrationTest {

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
        Recorded supplyOpsRecorded() {
            return new Recorded();
        }
    }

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
    SupplyExceptionApi exceptionApi;

    @Autowired
    SupplyHealthApi healthApi;

    @Autowired
    PurchaseOrderSubmitter submitter;

    @Autowired
    CancelProcessor cancels;

    @Autowired
    PoReconciler reconciler;

    @Autowired
    StockPuller stockPuller;

    @Autowired
    SlaChecker sla;

    @Autowired
    WebhookHealthChecker webhookHealth;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(System.nanoTime() % 1_000_000L * 1000);
    final Map<String, Long> suppliersByConnection = new ConcurrentHashMap<>();
    long warehouse;

    @BeforeAll
    void setUp() {
        for (String f : List.of("supply.enabled", "supply.po.submit", "supply.sync", "inventory.supplier-warehouse")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "SOP" + tag,
                "Supply ops " + tag,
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

    // ---------------------------------------------------------------- 异常工单

    @Test
    void fundsTicketCanBeRetriedAndSwitchedToAnotherSource() {
        long offer = seq.incrementAndGet();
        long funds = supplierFor("sop-funds");
        long auto = supplierFor("sop-auto");
        bind(offer, funds, variant(funds, "FD-1" + tag, "3.00"), 1);
        bind(offer, auto, variant(auto, "FD-2" + tag, "3.10"), 2);
        PurchaseOrderView po = create(offer, 1);
        drive(po.deliveryNo(), "AWAITING_FUNDS");

        ExceptionView ticket = openTicket("AWAITING_FUNDS", po.poNo());
        ExceptionView claimed = exceptionApi.claim(ticket.id(), ticket.version(), 9L);
        assertThat(claimed.status()).isEqualTo("CLAIMED");
        assertThat(claimed.assignee()).isEqualTo(9L);

        // 重试：立即重新付款（余额仍不足 → 又到待充值、新开一张工单）
        exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                claimed.id(), claimed.version(), Action.RETRY, "topped up", null, 9L));
        assertThat(exceptionApi.get(ticket.id()).status()).isEqualTo("RESOLVED");
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    return trail(po.poNo()).stream()
                                    .filter(t -> t.equals("PAY:INSUFFICIENT_FUNDS"))
                                    .count()
                            == 2;
                });
        ExceptionView again = openTicket("AWAITING_FUNDS", po.poNo());
        assertThat(again.id()).isNotEqualTo(ticket.id());

        // 换源：作废（待充值 → 待付款 → 取消），排除用过的绑定后路由到另一家供应商
        exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                again.id(), again.version(), Action.SWITCH_SOURCE, "switch to backup", null, 9L));
        assertThat(status(po.poNo())).isEqualTo("CANCELLED");
        drive(po.deliveryNo(), "ACCEPTED");
        List<PurchaseOrderView> all = purchaseOrders.listByOrder(po.orderNo());
        assertThat(all).extracting(PurchaseOrderView::status).containsExactly("CANCELLED", "ACCEPTED");
        assertThat(all.get(1).supplierId()).isEqualTo(auto);
        assertThat(all.get(1).poNo()).isEqualTo(po.poNo() + "-2");
        // 已处理的工单不能再处理
        assertThatThrownBy(() -> exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                        again.id(), again.version(), Action.CLOSE, "x", null, 9L)))
                .isInstanceOf(BizException.class);
    }

    // ---------------------------------------------------------------- 已付款的采购单（iteration-5 #1043）

    @Test
    void paidOrderNeedingActionIsRetriedWithoutPayingAgain() {
        paidOrderStopsForOperator("sop-paid-na", "SUBMIT:NeedsAction", "PAID_NOT_ACCEPTED");
    }

    @Test
    void paidOrderRejectedByBusinessErrorIsRetriedWithoutPayingAgain() {
        paidOrderStopsForOperator("sop-paid-br", "SUBMIT:BUSINESS_REJECTED", "PAID_NOT_ACCEPTED");
    }

    @Test
    void paidOrderOnSuspendedAccountIsNotSwitchedOrPaidAgain() {
        paidOrderStopsForOperator("sop-paid-as", "SUBMIT:ACCOUNT_SUSPENDED", "PAID_NOT_ACCEPTED");
    }

    @Test
    void paidOrderRejectedBySupplierIsNotSwitchedOrPaidAgain() {
        paidOrderStopsForOperator("sop-paid-rj", "SUBMIT:Rejected", "PAID_NOT_ACCEPTED");
    }

    /**
     * 付款成功后续传 submit 出错一次：不自动换源（发货单只有这一张采购单，有备用货源也不换）、开人工工单；工单重试后只续传、不再付款，最终受理。
     */
    void paidOrderStopsForOperator(String connection, String failure, String ticketType) {
        long offer = seq.incrementAndGet();
        long paid = supplierFor(connection);
        long backup = supplierFor("sop-auto");
        bind(offer, paid, variant(paid, "PD-1" + connection + tag, "5.00"), 1);
        bind(offer, backup, variant(backup, "PD-2" + connection + tag, "5.10"), 2);
        PurchaseOrderView po = create(offer, 1);
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    List<String> t = trail(po.poNo());
                    return t.contains("PAY:PAID") && t.indexOf(failure) > t.indexOf("PAY:PAID");
                });
        // 之后几轮提交循环：不再付款、不换源
        for (int i = 0; i < 3; i++) {
            submitter.runDue();
        }
        assertThat(purchaseOrders.listByOrder(po.orderNo()))
                .as("paid purchase order must not be switched to another source")
                .extracting(PurchaseOrderView::poNo)
                .containsExactly(po.poNo());
        assertThat(status(po.poNo())).isEqualTo("AWAITING_PAYMENT");
        assertThat(payments(po.poNo())).isEqualTo(1);

        ExceptionView ticket = exceptionApi.get(jdbc.sql("SELECT id FROM supply_exception WHERE ref_type = 'PO'"
                        + " AND ref_id = ? AND status <> 'RESOLVED'")
                .param(po.poNo())
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new AssertionError("no open PO ticket for " + po.poNo())));
        exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                ticket.id(), ticket.version(), Action.RETRY, "supplier confirmed payment", null, 9L));
        drive(po.deliveryNo(), "ACCEPTED");
        assertThat(status(po.poNo())).isEqualTo("ACCEPTED");
        assertThat(payments(po.poNo()))
                .as("retry after payment must not pay again")
                .isEqualTo(1);
        assertThat(purchaseOrders.listByOrder(po.orderNo())).hasSize(1);
        assertThat(ticket.type()).isEqualTo(ticketType);
    }

    long payments(String poNo) {
        return trail(poNo).stream().filter(t -> t.startsWith("PAY:")).count();
    }

    @Test
    void manualInterceptResultResolvesTheCancelRequest() {
        long offer = seq.incrementAndGet();
        long auto = supplierFor("sop-auto");
        bind(offer, auto, variant(auto, "IC-1" + tag, "4.00"), 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.deliveryNo(), "ACCEPTED");
        String requestNo = "AS" + seq.incrementAndGet();
        assertThat(purchaseOrders
                        .requestCancel(new PurchaseOrderApi.CancelCommand(
                                requestNo, po.deliveryNo(), List.of(new PurchaseOrderApi.CancelLine(1, 1))))
                        .decision())
                .isEqualTo(CancelDecision.PENDING);
        // 内存供应商不支持付款后取消 → 人工拦截工单
        cancels.runDue();
        ExceptionView ticket = exceptionApi.list("OPEN", "CANCEL_INTERCEPT", 500).stream()
                .filter(e -> e.refId().equals(requestNo))
                .findFirst()
                .orElseThrow();
        assertThat(ticket.refType()).isEqualTo("CANCEL");
        assertThatThrownBy(() -> exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                        ticket.id(), ticket.version(), Action.CLOSE, "no result", null, 9L)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_INVALID_ARGUMENT"));
        exceptionApi.resolve(new SupplyExceptionApi.ResolveCommand(
                ticket.id(), ticket.version(), Action.CLOSE, "supplier confirmed by phone", true, 9L));
        assertThat(status(po.poNo())).isEqualTo("CANCELLED");
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(PurchaseOrderCancelResolved.class))
                        .filteredOn(e -> e.requestNo().equals(requestNo))
                        .singleElement()
                        .satisfies(e -> assertThat(e.lines()).allMatch(PurchaseOrderCancelResolved.Line::success)));
    }

    // ---------------------------------------------------------------- 对账、库存拉取、SLA、Webhook 健康

    @Test
    void reconcileQueriesAcceptedOrders() {
        long offer = seq.incrementAndGet();
        long auto = supplierFor("sop-auto");
        bind(offer, auto, variant(auto, "RC-1" + tag, "2.00"), 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.deliveryNo(), "ACCEPTED");
        assertThat(reconciler.runDue()).isPositive();
        assertThat(trail(po.poNo())).contains("RECONCILE:ACCEPTED");
        assertThat(status(po.poNo())).isEqualTo("ACCEPTED");
    }

    @Test
    void stockPullSyncsBoundVariantsByTier() {
        long offer = seq.incrementAndGet();
        long auto = supplierFor("sop-auto");
        bind(offer, auto, variant(auto, "PULL-1", "2.00"), 1);
        assertThat(stockPuller.runDue()).isPositive();
        // 报告 60，默认安全水位 max(5, 6) = 6 → 可售 54
        assertThat(stock(offer, "ext_available")).isEqualByComparingTo("60");
        assertThat(stock(offer, "available")).isEqualByComparingTo("54");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM supply_sync_cursor WHERE connection_id = 'sop-auto'"
                                + " AND job IN ('stock-pull:all', 'stock-pull:hot') AND last_success_at IS NOT NULL")
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
        // 刚拉过：全量与热点都不到期
        assertThat(stockPuller.runDue()).isZero();
    }

    @Test
    void slaCheckOpensTicketsAndAnnouncesTheDelayOnce() {
        long offer = seq.incrementAndGet();
        long auto = supplierFor("sop-auto");
        bind(offer, auto, variant(auto, "SL-1" + tag, "2.00"), 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.deliveryNo(), "ACCEPTED");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.sql("UPDATE supply_purchase_order SET accepted_at = ?, promised_ship_by = ? WHERE po_no = ?")
                .params(now.minusHours(25), now.minusHours(1), po.poNo())
                .update();
        sla.runDue();
        sla.runDue();
        assertThat(openTicket("SLA_NOT_SHIPPED", po.poNo())).isNotNull();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorded.of(PurchaseOrderDelayed.class))
                        .filteredOn(e -> e.poNo().equals(po.poNo()))
                        .singleElement()
                        .satisfies(e -> {
                            assertThat(e.deliveryNo()).isEqualTo(po.deliveryNo());
                            assertThat(e.newShipBy()).isAfter(Instant.now().plus(Duration.ofDays(1)));
                            assertThat(e.reasonCode()).isEqualTo("SUPPLIER_DELAY");
                            assertThat(e.bizCode()).isEqualTo(DROPSHIP);
                        }));

        // 提交 2 小时仍未受理
        long fundsOffer = seq.incrementAndGet();
        long funds = supplierFor("sop-funds");
        bind(fundsOffer, funds, variant(funds, "SL-2" + tag, "2.00"), 1);
        PurchaseOrderView stuck = create(fundsOffer, 1);
        drive(stuck.deliveryNo(), "AWAITING_FUNDS");
        jdbc.sql("UPDATE supply_purchase_order SET submitted_at = ? WHERE po_no = ?")
                .params(now.minusHours(3), stuck.poNo())
                .update();
        sla.runDue();
        assertThat(openTicket("SLA_NOT_ACCEPTED", stuck.poNo())).isNotNull();
    }

    @Test
    void webhookHealthReRegistersSilentConnectionsOnce() {
        supplierFor("sop-auto");
        assertThat(webhookHealth.runDue()).isPositive();
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM supply_sync_cursor WHERE connection_id = 'sop-auto' AND job = 'webhook-register'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        ExceptionView stale = exceptionApi.list("OPEN", "WEBHOOK_STALE", 500).stream()
                .filter(e -> e.refId().equals("sop-auto"))
                .findFirst()
                .orElseThrow();
        assertThat(stale.detail()).contains("re-registered");
        // 刚重新登记过：6 小时内不再登记
        long before = jdbc.sql(
                        "SELECT version FROM supply_sync_cursor WHERE connection_id = 'sop-auto' AND job = 'webhook-register'")
                .query(Long.class)
                .single();
        webhookHealth.runDue();
        assertThat(jdbc.sql(
                                "SELECT version FROM supply_sync_cursor WHERE connection_id = 'sop-auto' AND job = 'webhook-register'")
                        .query(Long.class)
                        .single())
                .isEqualTo(before);
        // 关闭工单
        exceptionApi.resolve(
                new SupplyExceptionApi.ResolveCommand(stale.id(), stale.version(), Action.CLOSE, "ok", null, 9L));
        assertThat(exceptionApi.get(stale.id()).resolution()).isEqualTo("CLOSE");
    }

    // ---------------------------------------------------------------- 健康与目录

    @Test
    void healthListsConnectionsTopicsAndBacklog() {
        long offer = seq.incrementAndGet();
        long funds = supplierFor("sop-funds");
        bind(offer, funds, variant(funds, "HL-1" + tag, "2.00"), 1);
        drive(create(offer, 1).deliveryNo(), "AWAITING_FUNDS");
        SupplyHealthApi.HealthView h = healthApi.health();
        assertThat(h.connections())
                .filteredOn(c -> c.connectionId().equals("sop-funds"))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.providerCode()).isEqualTo("memory");
                    assertThat(c.declaredTopics()).containsExactly("LOGISTIC", "ORDER", "PRODUCT", "STOCK");
                    assertThat(c.status()).isEqualTo("ACTIVE");
                });
        assertThat(h.purchaseOrdersByStatus().get("AWAITING_FUNDS")).isPositive();
        assertThat(h.openExceptions()).isPositive();
    }

    @Test
    void catalogSearchNeedsACatalogPort() {
        long auto = supplierFor("sop-auto");
        assertThatThrownBy(() -> catalog.search(new SourceCatalogApi.SearchCommand(auto, "lamp", null, 1, 20)))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_CATALOG_UNSUPPORTED"));
        assertThatThrownBy(() -> catalog.importFromCatalog(auto, "P-1", 9L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_CATALOG_UNSUPPORTED"));
    }

    // ---------------------------------------------------------------- 辅助

    long supplierFor(String connectionId) {
        return suppliersByConnection.computeIfAbsent(connectionId, c -> {
            long id = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                    "O" + tag + c.substring(4),
                    "Supplier " + c,
                    "memory",
                    Set.of("DROPSHIP_TO_CONSUMER"),
                    "PREPAID_WALLET",
                    "US",
                    warehouse,
                    2,
                    null,
                    1L));
            admin.createConnection(
                    new SupplierAdminApi.SaveConnectionCommand(id, c, null, null, Map.of(), null, null, 1L));
            return id;
        });
    }

    long variant(long supplier, String extVariant, String cost) {
        return catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                        supplier,
                        "P-" + extVariant,
                        "Product " + extVariant,
                        null,
                        Map.of(),
                        List.of(new SourceCatalogApi.VariantInput(
                                extVariant, null, Map.of(), 500, null, null, Money.usd(cost))),
                        1L))
                .variants()
                .getFirst()
                .sourceVariantId();
    }

    void bind(long offer, long supplier, long variant, int priority) {
        bindings.bind(
                new BindingApi.BindCommand(offer, offer + 7, supplier, variant, 1, priority, warehouse, null, 1L));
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

    ExceptionView openTicket(String type, String refId) {
        return exceptionApi.list(null, type, 500).stream()
                .filter(e -> e.refId().equals(refId) && !e.status().equals("RESOLVED"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no open " + type + " for " + refId));
    }

    String status(String poNo) {
        return jdbc.sql("SELECT status FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    List<String> trail(String poNo) {
        return jdbc.sql("SELECT CONCAT(c.operation, ':', c.outcome) FROM supply_po_call c"
                        + " JOIN supply_purchase_order p ON p.id = c.po_id WHERE p.po_no = ? ORDER BY c.id")
                .param(poNo)
                .query(String.class)
                .list();
    }

    BigDecimal stock(long offerId, String column) {
        return jdbc.sql("SELECT " + column + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, warehouse)
                .query(BigDecimal.class)
                .single();
    }
}
