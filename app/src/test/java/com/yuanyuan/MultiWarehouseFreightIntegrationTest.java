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
import com.yuanyuan.events.inventory.AllocationReallocated;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateDeliveryQuery;
import com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FreightLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuery;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuote;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockApi.LockLine;
import com.yuanyuan.inventory.api.StockApi.PreviewLine;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingResult;
import com.yuanyuan.inventory.api.StockApi.SourceAndLockCommand;
import com.yuanyuan.inventory.api.StockApi.SourceAndLockResult;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 2 切片 1 多仓与运费端到端（MySQL + Redis，不用替身）：管理后台建两个仓（新泽西、德州）+ 预置的奥克兰默认仓 → 新仓首次入库建行
 * → 配送区域 → previewSourcing 整单优先与拆仓 → sourceAndLock 多仓预占（幂等重放、不足、并发不超卖）→ 改派（LOCKED、DEDUCTED、改派回原仓）
 * 与 AllocationReallocated → 规则链发布、单笔与历史模拟、选仓日志 → 运费模板与 calculateFreight 多分组 → estimateDelivery。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MultiWarehouseFreightIntegrationTest {

    static final long SELLER = 1L;
    static final long OAK = 1L;
    static final long A = 9301L;
    static final long B = 9302L;
    static final long C = 9303L;
    static final String NY_ZIP = "10001";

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
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        Reallocations reallocations() {
            return new Reallocations();
        }
    }

    static class Reallocations {
        final List<AllocationReallocated> received = new CopyOnWriteArrayList<>();

        final List<StockChanged> stockChanged = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(AllocationReallocated e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(StockChanged e) {
            stockChanged.add(e);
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
    StockApi stockApi;

    @Autowired
    FulfillmentApi fulfillmentApi;

    @Autowired
    ShippingZoneQueryApi zones;

    @Autowired
    Reallocations reallocations;

    @Autowired
    StockQueryApi queryApi;

    @Autowired
    SourcingMapper sourcingMapper;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    long nj;
    long tx1;

    @BeforeAll
    void loginAdmin() throws Exception {
        JsonNode first = body(send(
                "POST",
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}",
                null));
        HttpResponse<String> enrolled = send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}",
                null);
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 邮编与分区

    @Test
    @Order(1)
    void zip3SeedResolvesStatesAndZones() {
        assertThat(zones.stateOfZip("10001")).isEqualTo("NY");
        assertThat(zones.stateOfZip("94107")).isEqualTo("CA");
        assertThat(zones.stateOfZip("60601")).isEqualTo("IL");
        assertThat(zones.stateOfZip("99501")).isEqualTo("AK");
        assertThat(zones.stateOfZip("96813")).isEqualTo("HI");
        assertThat(zones.stateOfZip("00901")).isEqualTo("PR");
        assertThat(zones.stateOfZip("20001")).isEqualTo("DC");
        assertThat(zones.stateOfZip("abc")).isNull();
        // shipping_zone 有行时查表；没有时按州中心点距离退化
        jdbc.sql("INSERT INTO shipping_zone (origin_zip3, dest_zip3, zone, source, updated_at)"
                        + " VALUES ('088', '100', 2, 'USPS', UTC_TIMESTAMP(3))")
                .update();
        assertThat(zones.zone("08817", NY_ZIP)).isEqualTo(2);
        assertThat(zones.zone("94621", NY_ZIP)).isEqualTo(8);
        assertThat(zones.zone("75201", NY_ZIP)).isBetween(6, 7);
        assertThat(zones.zone(null, NY_ZIP)).isEqualTo(9);
    }

    // ---------------------------------------------------------------- 仓库与库存

    @Test
    @Order(2)
    void createWarehousesAndStockThemThroughAdjustments() throws Exception {
        nj = createWarehouse("NJ1", "Edison NJ", "NJ", "Edison", "08817", "America/New_York", 100);
        tx1 = createWarehouse("TX1", "Dallas TX", "TX", "Dallas", "75201", "America/Chicago", 100);
        // 重复创建（同编码同内容）幂等返回同一 id；同编码不同内容冲突
        assertThat(createWarehouse("NJ1", "Edison NJ", "NJ", "Edison", "08817", "America/New_York", 100))
                .isEqualTo(nj);
        HttpResponse<String> dup = send(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                warehouseJson("NJ1", "Another", "NJ", "Edison", "08817", "America/New_York", 100, null),
                null);
        assertThat(dup.statusCode()).isEqualTo(409);
        assertThat(body(dup).path("code").asString()).isEqualTo("INV_WAREHOUSE_CODE_DUPLICATE");

        // 德州仓不配送阿拉斯加（排除州）
        HttpResponse<String> areas = send(
                "PUT",
                "/api/admin/v1/inventory/warehouses/" + tx1 + "/service-areas",
                "{\"areas\":[{\"areaType\":\"STATE\",\"areaCode\":\"AK\",\"excluded\":true}]}",
                null);
        assertThat(areas.statusCode()).as(areas.body()).isEqualTo(200);
        JsonNode detail = body(send("GET", "/api/admin/v1/inventory/warehouses/" + tx1, null, null));
        assertThat(detail.path("serviceAreas").get(0).path("areaCode").asString())
                .isEqualTo("AK");
        assertThat(detail.path("isDefault").asBoolean()).isFalse();
        // 默认仓不可停用
        HttpResponse<String> stop = send(
                "POST", "/api/admin/v1/inventory/warehouses/" + OAK + "/status", "{\"status\":\"SUSPENDED\"}", null);
        assertThat(body(stop).path("code").asString()).isEqualTo("INV_WAREHOUSE_DEFAULT_REQUIRED");

        // OfferChanged 在默认仓建 0 库存行；其他仓首次入库时按同 offer 已有行建行
        for (long offer : new long[] {A, B, C}) {
            publish(offerChanged(offer, offer - 1000));
        }
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id IN (9301, 9302, 9303)") == 3);
        inbound(nj, Map.of(A, 5));
        inbound(tx1, Map.of(A, 5, B, 5));
        inbound(OAK, Map.of(B, 5, C, 1));
        assertThat(available(A, nj)).isEqualByComparingTo("5");
        assertThat(available(B, tx1)).isEqualByComparingTo("5");
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_type = 'INIT' AND offer_id = " + A
                        + " AND warehouse_id = " + nj))
                .isEqualTo(1);
        // 没有任何仓有行的 offer 不能入库
        HttpResponse<String> unknown = send(
                "POST",
                "/api/admin/v1/inventory/adjustments",
                adjustmentJson(nj, Map.of(9999L, 1)),
                UUID.randomUUID().toString());
        assertThat(body(unknown).path("code").asString()).isEqualTo("INV_STOCK_NOT_FOUND");
    }

    // ---------------------------------------------------------------- 预演

    @Test
    @Order(3)
    void previewPrefersWholeOrderThenSplits() {
        PreviewSourcingResult whole = stockApi.previewSourcing(new PreviewSourcingQuery(
                SELLER,
                NY_ZIP,
                List.of(new PreviewLine(A, Quantity.of(1), null), new PreviewLine(B, Quantity.of(1), null))));
        // 新泽西更近但缺 B，德州能整单
        assertThat(whole.split()).isFalse();
        assertThat(whole.allDeliverable()).isTrue();
        assertThat(whole.allocations())
                .extracting(StockApi.PreviewAllocation::warehouseId)
                .containsOnly(tx1);

        PreviewSourcingResult split = stockApi.previewSourcing(new PreviewSourcingQuery(
                SELLER,
                NY_ZIP,
                List.of(new PreviewLine(A, Quantity.of(1), null), new PreviewLine(C, Quantity.of(1), null))));
        assertThat(split.split()).isTrue();
        assertThat(split.allocations())
                .extracting(StockApi.PreviewAllocation::warehouseId)
                .containsExactly(nj, OAK);
        assertThat(split.warehouses())
                .extracting(StockApi.WarehouseBrief::code)
                .containsExactlyInAnyOrder("NJ1", "OAK1");

        // 阿拉斯加：德州仓排除，B 只能从奥克兰发
        PreviewSourcingResult ak = stockApi.previewSourcing(
                new PreviewSourcingQuery(SELLER, "99501", List.of(new PreviewLine(B, Quantity.of(1), null))));
        assertThat(ak.allocations())
                .extracting(StockApi.PreviewAllocation::warehouseId)
                .containsExactly(OAK);
        // 预演不记日志、不锁库存
        assertThat(count("SELECT COUNT(*) FROM sourcing_log")).isZero();
        assertThat(available(A, nj)).isEqualByComparingTo("5");
    }

    // ---------------------------------------------------------------- 多仓预占

    @Test
    @Order(4)
    void sourceAndLockSplitsAcrossWarehousesIdempotently() {
        SourceAndLockCommand cmd = new SourceAndLockCommand(
                "P-MW-1",
                SELLER,
                new StockApi.ShipToDto(NY_ZIP, "NY", "US"),
                List.of(line("O-MW-1", 1, A, 1, "50.00"), line("O-MW-1", 2, C, 1, "10.00")));
        SourceAndLockResult r = tx.execute(s -> stockApi.sourceAndLock(cmd));
        assertThat(r.split()).isTrue();
        assertThat(r.allocations())
                .extracting(a -> a.itemId() + "@" + a.warehouse().code())
                .containsExactlyInAnyOrder("1@NJ1", "2@OAK1");
        assertThat(available(A, nj)).isEqualByComparingTo("4");
        assertThat(available(C, OAK)).isEqualByComparingTo("0");
        Map<String, Object> log = jdbc.sql(
                        "SELECT split, candidates, rule_trace FROM sourcing_log WHERE biz_no = 'P-MW-1'")
                .query()
                .singleRow();
        assertThat(((Number) log.get("split")).intValue()).isEqualTo(1);
        assertThat(log.get("candidates").toString()).contains("NJ1", "TX1", "OAK1");
        assertThat(log.get("rule_trace").toString()).contains("WHOLE_ORDER");

        // 幂等重放：不再扣库存，返回同一分配与 split
        SourceAndLockResult again = tx.execute(s -> stockApi.sourceAndLock(cmd));
        assertThat(again.split()).isTrue();
        assertThat(again.allocations()).hasSize(2);
        assertThat(available(A, nj)).isEqualByComparingTo("4");

        // 不足：C 已无货
        assertThatThrownBy(() -> tx.execute(s -> stockApi.sourceAndLock(new SourceAndLockCommand(
                        "P-MW-2",
                        SELLER,
                        new StockApi.ShipToDto(NY_ZIP, "NY", "US"),
                        List.of(line("O-MW-2", 1, C, 1, "10.00"))))))
                .isInstanceOf(StockShortageException.class);
        assertThat(count("SELECT COUNT(*) FROM order_allocation WHERE parent_order_no = 'P-MW-2'"))
                .isZero();
    }

    @Test
    @Order(5)
    void concurrentLocksNeverOversellAcrossWarehouses() throws Exception {
        // B：德州 5 + 奥克兰 5 = 10；12 个并发订单各 1 件，恰好 10 个成功
        int n = 12;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String parent = "P-MW-C" + i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    tx.execute(s -> stockApi.sourceAndLock(new SourceAndLockCommand(
                            parent,
                            SELLER,
                            new StockApi.ShipToDto(NY_ZIP, "NY", "US"),
                            List.of(line(parent + "-1", 1, B, 1, "20.00")))));
                    return true;
                } catch (StockShortageException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int ok = 0;
        for (Future<Boolean> f : results) {
            if (f.get(60, TimeUnit.SECONDS)) {
                ok++;
            }
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(10);
        assertThat(available(B, tx1)).isEqualByComparingTo("0");
        assertThat(available(B, OAK)).isEqualByComparingTo("0");
        assertThat(count("SELECT COUNT(*) FROM stock WHERE available < 0 OR locked < 0"))
                .isZero();
    }

    // ---------------------------------------------------------------- 改派

    @Test
    @Order(6)
    void reallocateLockedThenDeductedAndBack() throws Exception {
        // 订单行 1（A）从新泽西改派到德州（LOCKED）
        HttpResponse<String> moved = send(
                "POST",
                "/api/admin/v1/inventory/allocations/reallocate",
                "{\"orderNo\":\"O-MW-1\",\"itemId\":\"1\",\"toWarehouseId\":\"" + tx1 + "\",\"reason\":\"damaged\"}",
                "RA-1");
        assertThat(moved.statusCode()).as(moved.body()).isEqualTo(200);
        assertThat(body(moved).path("status").asString()).isEqualTo("LOCKED");
        assertThat(available(A, nj)).isEqualByComparingTo("5");
        assertThat(available(A, tx1)).isEqualByComparingTo("4");
        assertThat(reallocations.received).singleElement().satisfies(e -> {
            assertThat(e.fromWarehouseId()).isEqualTo(nj);
            assertThat(e.toWarehouseId()).isEqualTo(tx1);
            assertThat(e.quantity()).isEqualByComparingTo("1");
        });
        // 幂等：同一 requestId 不重复改派
        assertThat(send(
                                "POST",
                                "/api/admin/v1/inventory/allocations/reallocate",
                                "{\"orderNo\":\"O-MW-1\",\"itemId\":\"1\",\"toWarehouseId\":\"" + tx1 + "\"}",
                                "RA-1")
                        .statusCode())
                .isEqualTo(200);
        assertThat(available(A, tx1)).isEqualByComparingTo("4");
        assertThat(reallocations.received).hasSize(1);

        // 支付后扣减，再从德州改派回新泽西（DEDUCTED：原仓释放 committed、新仓直接扣减；新泽西的旧分配行复用）
        tx.executeWithoutResult(s -> stockApi.deduct(new StockApi.DeductCommand("O-MW-1")));
        AllocationView back = tx.execute(s ->
                stockApi.reallocate(new StockApi.ReallocateCommand("RA-2", "O-MW-1", 1, nj, null, "rebalance", 7L)));
        assertThat(back.status()).isEqualTo("DEDUCTED");
        assertThat(back.warehouse().code()).isEqualTo("NJ1");
        Map<String, Object> njRow = levels(A, nj);
        assertThat((BigDecimal) njRow.get("available")).isEqualByComparingTo("4");
        assertThat((BigDecimal) njRow.get("committed")).isEqualByComparingTo("1");
        Map<String, Object> txRow = levels(A, tx1);
        assertThat((BigDecimal) txRow.get("available")).isEqualByComparingTo("5");
        assertThat((BigDecimal) txRow.get("committed")).isEqualByComparingTo("0");
        assertThat(stockApi.getAllocations("O-MW-1"))
                .extracting(a -> a.warehouse().code() + ":" + a.status())
                .contains("NJ1:DEDUCTED", "TX1:REALLOCATED", "OAK1:DEDUCTED");
        // 出库按新分配仓
        tx.executeWithoutResult(s -> stockApi.ship(
                new StockApi.ShipCommand("D-MW-1", "O-MW-1", List.of(new StockApi.ShipLine(1, nj, Quantity.of(1))))));
        assertThat((BigDecimal) levels(A, nj).get("committed")).isEqualByComparingTo("0");
        // 目标仓不足
        assertThatThrownBy(() -> tx.execute(s ->
                        stockApi.reallocate(new StockApi.ReallocateCommand("RA-3", "O-MW-1", 2, tx1, null, null, 7L))))
                .isInstanceOf(StockShortageException.class);
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_type IN ('REALLOCATE_OUT', 'REALLOCATE_IN')"))
                .isEqualTo(4);
    }

    // ---------------------------------------------------------------- 规则链、模拟、日志

    @Test
    @Order(7)
    void ruleChainPublishSimulateAndLogs() throws Exception {
        JsonNode chain = body(send("GET", "/api/admin/v1/inventory/sourcing/rule-chain", null, null));
        assertThat(chain.path("rules")).hasSize(5);
        assertThat(chain.path("maxPackages").asInt()).isEqualTo(3);
        int version = chain.path("version").asInt();

        // 单笔模拟：试算“仓库优先级优先”（德州优先级更高）而不保存
        jdbc.sql("UPDATE warehouse SET priority = 10 WHERE id = ?").param(tx1).update();
        String override = "[{\"ruleCode\":\"WAREHOUSE_PRIORITY\",\"sortOrder\":1,\"enabled\":true},"
                + "{\"ruleCode\":\"NEAREST_ZONE\",\"sortOrder\":2,\"enabled\":true}]";
        JsonNode sim = body(send(
                "POST",
                "/api/admin/v1/inventory/sourcing/simulate",
                "{\"shipToZip\":\"" + NY_ZIP + "\",\"lines\":[{\"offerId\":\"" + A
                        + "\",\"quantity\":\"1\"}],\"rules\":" + override + "}",
                null));
        assertThat(sim.path("allocations").get(0).path("warehouseId").asString())
                .isEqualTo(String.valueOf(tx1));
        assertThat(sim.path("trace").toString()).contains("WAREHOUSE_PRIORITY");
        // 当前规则（就近）下仍是新泽西
        JsonNode current = body(send(
                "POST",
                "/api/admin/v1/inventory/sourcing/simulate",
                "{\"shipToZip\":\"" + NY_ZIP + "\",\"lines\":[{\"offerId\":\"" + A + "\",\"quantity\":\"1\"}]}",
                null));
        assertThat(current.path("allocations").get(0).path("warehouseId").asString())
                .isEqualTo(String.valueOf(nj));

        // 发布：版本冲突 → 409；正确版本 → 生效
        String publish =
                "{\"rules\":" + override + ",\"maxPackages\":2,\"allowSafetyStockFallback\":false,\"version\":";
        assertThat(send("PUT", "/api/admin/v1/inventory/sourcing/rule-chain", publish + (version + 5) + "}", null)
                        .statusCode())
                .isEqualTo(409);
        HttpResponse<String> saved =
                send("PUT", "/api/admin/v1/inventory/sourcing/rule-chain", publish + version + "}", null);
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        JsonNode after = body(send("GET", "/api/admin/v1/inventory/sourcing/rule-chain", null, null));
        assertThat(after.path("rules").get(0).path("ruleCode").asString()).isEqualTo("WAREHOUSE_PRIORITY");
        assertThat(after.path("maxPackages").asInt()).isEqualTo(2);
        PreviewSourcingResult byPriority = stockApi.previewSourcing(
                new PreviewSourcingQuery(SELLER, "10002", List.of(new PreviewLine(A, Quantity.of(1), null))));
        assertThat(byPriority.allocations().get(0).warehouseId()).isEqualTo(tx1);
        // 非法规则
        HttpResponse<String> bad = send(
                "PUT",
                "/api/admin/v1/inventory/sourcing/rule-chain",
                "{\"rules\":[{\"ruleCode\":\"FASTEST\",\"sortOrder\":1,\"enabled\":true}],\"maxPackages\":2,"
                        + "\"allowSafetyStockFallback\":false,\"version\":" + (version + 1) + "}",
                null);
        assertThat(body(bad).path("code").asString()).isEqualTo("INV_RULE_CHAIN_INVALID");

        // 历史批量模拟：重放今天的订单选仓
        JsonNode history = body(send("POST", "/api/admin/v1/inventory/sourcing/simulate", "{\"historyDays\":1}", null));
        assertThat(history.path("sampleSize").asInt()).isGreaterThanOrEqualTo(10);
        assertThat(history.path("splitRate").asString()).isNotBlank();
        assertThat(history.path("avgZone").asString()).isNotBlank();

        JsonNode logs = body(send("GET", "/api/admin/v1/inventory/sourcing/logs?bizNo=P-MW-1", null, null));
        assertThat(logs.path("total").asLong()).isEqualTo(1);
        assertThat(logs.path("items").get(0).path("split").asBoolean()).isTrue();
        assertThat(logs.path("items").get(0).path("ruleTrace")).isNotEmpty();
        JsonNode reallocLog = body(send("GET", "/api/admin/v1/inventory/sourcing/logs?bizNo=RA-1", null, null));
        assertThat(reallocLog.path("items").get(0).path("result").path("type").asString())
                .isEqualTo("REALLOCATE");
    }

    // ---------------------------------------------------------------- 运费

    @Test
    @Order(8)
    void freightTemplatesAndCalculateFreightGroups() throws Exception {
        JsonNode templates = body(send("GET", "/api/admin/v1/fulfillment/freight-templates", null, null));
        assertThat(templates).hasSize(1);
        assertThat(templates.get(0).path("deliveryBy").asString()).isEqualTo("PLATFORM");
        assertThat(templates.get(0).path("isDefault").asBoolean()).isTrue();

        FreightQuery sellerQuery = new FreightQuery(
                "1:SELLER:STANDARD",
                SELLER,
                DeliveryBy.SELLER,
                "CA",
                "94107",
                "STANDARD",
                List.of(freightLine(A, 1, "8", null)));
        assertThat(fulfillmentApi.calculateFreight(List.of(sellerQuery)).get(0).deliverable())
                .isFalse();

        // 商家配送模板：固定 4.00，不配送夏威夷
        String sellerTemplate = "{\"name\":\"Supplier direct\",\"deliveryBy\":\"SELLER\",\"chargeMode\":\"FIXED\","
                + "\"isDefault\":true,\"rules\":["
                + "{\"serviceLevel\":\"STANDARD\",\"regionType\":\"STATE\",\"regionCodes\":[\"HI\"],\"undeliverable\":true,"
                + "\"firstUnit\":\"1\",\"priority\":1},"
                + "{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\",\"undeliverable\":false,\"firstUnit\":\"1\","
                + "\"firstFee\":{\"amount\":\"4.00\",\"currency\":\"USD\"},\"priority\":10}]}";
        HttpResponse<String> created =
                send("POST", "/api/admin/v1/fulfillment/freight-templates", sellerTemplate, null);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        String sellerTemplateId = body(created).path("templateId").asString();
        // 缺少 ALL 兜底规则 → 非法
        HttpResponse<String> invalid = send(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                "{\"name\":\"Bad\",\"chargeMode\":\"FIXED\",\"isDefault\":false,\"rules\":[{\"serviceLevel\":\"STANDARD\","
                        + "\"regionType\":\"STATE\",\"regionCodes\":[\"CA\"],\"undeliverable\":false,\"firstUnit\":\"1\","
                        + "\"firstFee\":{\"amount\":\"1.00\",\"currency\":\"USD\"},\"priority\":1}]}",
                null);
        assertThat(body(invalid).path("code").asString()).isEqualTo("FUL_FREIGHT_TEMPLATE_INVALID");

        // 平台配送的一个非默认模板（按件），随后停用：引用它的行改用默认模板
        String perItem = "{\"name\":\"Per item\",\"chargeMode\":\"BY_QUANTITY\",\"isDefault\":false,\"rules\":["
                + "{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\",\"undeliverable\":false,\"firstUnit\":\"1\","
                + "\"firstFee\":{\"amount\":\"3.00\",\"currency\":\"USD\"},\"additionalUnit\":\"1\","
                + "\"additionalFee\":{\"amount\":\"1.00\",\"currency\":\"USD\"},\"priority\":1}]}";
        long perItemId = Long.parseLong(body(send("POST", "/api/admin/v1/fulfillment/freight-templates", perItem, null))
                .path("templateId")
                .asString());

        List<FreightQuote> quotes = fulfillmentApi.calculateFreight(List.of(
                // 默认模板（官网口径，续重为 0）：2 × 12 oz = 24 oz → 统一 5.95
                new FreightQuery(
                        "q1",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        "CA",
                        "94107",
                        "STANDARD",
                        List.of(freightLine(A, 2, "12", null))),
                // 阿拉斯加州规则：首重 12.99（州由邮编推导）
                new FreightQuery(
                        "q2",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        null,
                        "99501",
                        "STANDARD",
                        List.of(freightLine(A, 1, "10", null))),
                // 军邮 AE 不配送
                new FreightQuery(
                        "q3",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        null,
                        "09001",
                        "STANDARD",
                        List.of(freightLine(A, 1, "10", null))),
                // 加急：weightLb 2 = 32 oz → 统一 14.95
                new FreightQuery(
                        "q4",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        "NY",
                        NY_ZIP,
                        "EXPEDITED",
                        List.of(new FreightLine(A, Quantity.of(1), null, new BigDecimal("2"), null))),
                // 同一组两个模板：按件模板 3 件 = 3.00 + 2 × 1.00；默认模板 8 oz = 5.95
                new FreightQuery(
                        "q5",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        "TX",
                        "75201",
                        "STANDARD",
                        List.of(freightLine(A, 3, "4", perItemId), freightLine(B, 1, "8", null))),
                new FreightQuery(
                        "q6",
                        SELLER,
                        DeliveryBy.SELLER,
                        "CA",
                        "94107",
                        "STANDARD",
                        List.of(freightLine(A, 2, "8", null))),
                new FreightQuery(
                        "q7",
                        SELLER,
                        DeliveryBy.SELLER,
                        "HI",
                        "96813",
                        "STANDARD",
                        List.of(freightLine(A, 1, "8", null)))));
        assertThat(quotes).extracting(FreightQuote::queryKey).containsExactly("q1", "q2", "q3", "q4", "q5", "q6", "q7");
        assertThat(quotes.get(0).freight()).isEqualTo(Money.usd("5.95"));
        assertThat(quotes.get(1).freight()).isEqualTo(Money.usd("12.99"));
        assertThat(quotes.get(2).deliverable()).isFalse();
        assertThat(quotes.get(2).undeliverableReason()).contains("AE");
        assertThat(quotes.get(3).freight()).isEqualTo(Money.usd("14.95"));
        assertThat(quotes.get(4).freight()).isEqualTo(Money.usd("10.95"));
        assertThat(quotes.get(5).freight()).isEqualTo(Money.usd("4.00"));
        assertThat(quotes.get(6).deliverable()).isFalse();

        HttpResponse<String> disabled =
                send("POST", "/api/admin/v1/fulfillment/freight-templates/" + perItemId + "/disable", null, null);
        assertThat(disabled.statusCode()).as(disabled.body()).isEqualTo(200);
        FreightQuote fallback = fulfillmentApi
                .calculateFreight(List.of(new FreightQuery(
                        "q8",
                        SELLER,
                        DeliveryBy.PLATFORM,
                        "TX",
                        "75201",
                        "STANDARD",
                        List.of(freightLine(A, 3, "4", perItemId)))))
                .get(0);
        assertThat(fallback.freight()).isEqualTo(Money.usd("5.95"));
        // 默认模板不能停用
        HttpResponse<String> stopDefault = send(
                "POST", "/api/admin/v1/fulfillment/freight-templates/" + sellerTemplateId + "/disable", null, null);
        assertThat(body(stopDefault).path("code").asString()).isEqualTo("FUL_FREIGHT_TEMPLATE_INVALID");
        // 版本冲突
        HttpResponse<String> stale = send(
                "PUT",
                "/api/admin/v1/fulfillment/freight-templates/" + sellerTemplateId,
                sellerTemplate.replace("}]}", "}],\"version\":99}"),
                null);
        assertThat(body(stale).path("code").asString()).isEqualTo("FUL_FREIGHT_TEMPLATE_CONFLICT");
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE action LIKE 'fulfillment:freight-template:%'"))
                .isEqualTo(3);
    }

    // ---------------------------------------------------------------- 预计送达

    @Test
    @Order(9)
    void estimateDeliveryTakesLatestWarehouse() {
        // 2026-11-23（周一）10:00 PT；时效按官网口径（V202612226602）：STANDARD 各分区统一 3–7 个工作日；感恩节 11-26 不计
        Instant order = LocalDate.of(2026, 11, 23)
                .atTime(10, 0)
                .atZone(ZoneId.of("America/Los_Angeles"))
                .toInstant();
        FulfillmentApi.DeliveryEstimate both = fulfillmentApi.estimateDelivery(new EstimateDeliveryQuery(
                List.of(
                        new EstimateWarehouse(OAK, "94621", "America/Los_Angeles", LocalTime.of(14, 0), 1),
                        new EstimateWarehouse(nj, "08817", "America/New_York", LocalTime.of(14, 0), 1)),
                NY_ZIP,
                "STANDARD",
                order));
        assertThat(both.beforeCutoff()).isTrue();
        assertThat(both.shipBy()).isEqualTo(LocalDate.of(2026, 11, 24));
        assertThat(both.earliest()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(both.latest()).isEqualTo(LocalDate.of(2026, 12, 4));

        FulfillmentApi.DeliveryEstimate nearOnly = fulfillmentApi.estimateDelivery(new EstimateDeliveryQuery(
                List.of(new EstimateWarehouse(nj, "08817", "America/New_York", LocalTime.of(12, 0), 1)),
                NY_ZIP,
                null,
                order));
        // 东部 13:00 已过 12:00 截单 → 周二起算，备货 1 天周三发，3–7 个工作日（跳过感恩节）
        assertThat(nearOnly.beforeCutoff()).isFalse();
        assertThat(nearOnly.shipBy()).isEqualTo(LocalDate.of(2026, 11, 25));
        assertThat(nearOnly.earliest()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(nearOnly.latest()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThatThrownBy(() ->
                        fulfillmentApi.estimateDelivery(new EstimateDeliveryQuery(List.of(), NY_ZIP, null, order)))
                .isInstanceOf(BizException.class);
    }

    // ---------------------------------------------------------------- 仓库维护、启停用与有货、日均销量

    @Test
    @Order(10)
    void maintainWarehouseStatusFlipsOfferInStockAndVelocity() throws Exception {
        JsonNode before = body(send("GET", "/api/admin/v1/inventory/warehouses/" + tx1, null, null));
        int version = before.path("version").asInt();
        String update = warehouseJson("TX1", "Dallas Hub", "TX", "Dallas", "75201", "America/Chicago", 20, version);
        HttpResponse<String> updated = send("PUT", "/api/admin/v1/inventory/warehouses/" + tx1, update, null);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat(send("PUT", "/api/admin/v1/inventory/warehouses/" + tx1, update, null)
                        .statusCode())
                .isEqualTo(409);
        HttpResponse<String> caps = send(
                "PUT",
                "/api/admin/v1/inventory/warehouses/" + tx1 + "/service-capabilities",
                "{\"capabilities\":[{\"serviceType\":\"DELIVERY_INSTALL\",\"providerId\":\"0\","
                        + "\"zipPrefixes\":[\"750\",\"752\"],\"enabled\":true}]}",
                null);
        assertThat(caps.statusCode()).as(caps.body()).isEqualTo(200);
        JsonNode after = body(send("GET", "/api/admin/v1/inventory/warehouses/" + tx1, null, null));
        assertThat(after.path("name").asString()).isEqualTo("Dallas Hub");
        assertThat(after.path("priority").asInt()).isEqualTo(20);
        assertThat(after.path("serviceCapabilities").get(0).path("zipPrefixes")).hasSize(2);

        // D 只在德州仓有货：停用德州仓 → offer 级无货（StockChanged false），重新启用 → 有货
        long d = 9304L;
        publish(offerChanged(d, d - 1000));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = 9304") == 1);
        inbound(tx1, Map.of(d, 3));
        assertThat(queryApi.batchGetStock(List.of(d)).get(0).inStock()).isTrue();
        reallocations.stockChanged.clear();
        HttpResponse<String> suspended = send(
                "POST", "/api/admin/v1/inventory/warehouses/" + tx1 + "/status", "{\"status\":\"SUSPENDED\"}", null);
        assertThat(suspended.statusCode()).as(suspended.body()).isEqualTo(200);
        assertThat(queryApi.batchGetStock(List.of(d)).get(0).inStock()).isFalse();
        assertThat(reallocations.stockChanged)
                .filteredOn(e -> e.offerId() == d)
                .singleElement()
                .satisfies(e -> assertThat(e.inStock()).isFalse());
        // A 在新泽西仍有货：停用德州仓不切换 A
        assertThat(reallocations.stockChanged).noneMatch(e -> e.offerId() == A);
        send("POST", "/api/admin/v1/inventory/warehouses/" + tx1 + "/status", "{\"status\":\"ACTIVE\"}", null);
        assertThat(reallocations.stockChanged)
                .filteredOn(e -> e.offerId() == d)
                .extracting(StockChanged::inStock)
                .containsExactly(false, true);
        assertThat(body(send("GET", "/api/admin/v1/inventory/warehouses/" + tx1, null, null))
                        .path("status")
                        .asString())
                .isEqualTo("ACTIVE");

        // 日均销量：近 30 天 DEDUCT 流水汇总（O-MW-1 在德州扣减了 A × 1）
        tx.executeWithoutResult(s -> {
            java.time.LocalDateTime now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)
                    .truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            sourcingMapper.refreshVelocity(now.minusDays(30), now);
            sourcingMapper.zeroStaleVelocity(now);
        });
        BigDecimal velocity = jdbc.sql(
                        "SELECT avg_daily_30d FROM stock_velocity WHERE offer_id = ? AND warehouse_id = ?")
                .params(A, tx1)
                .query(BigDecimal.class)
                .single();
        assertThat(velocity).isPositive();
    }

    // ---------------------------------------------------------------- 工具

    long createWarehouse(String code, String name, String state, String city, String zip, String tz, int priority)
            throws Exception {
        HttpResponse<String> r = send(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                warehouseJson(code, name, state, city, zip, tz, priority, null),
                null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return Long.parseLong(body(r).path("warehouseId").asString());
    }

    static String warehouseJson(
            String code, String name, String state, String city, String zip, String tz, int priority, Integer version) {
        return "{\"code\":\"" + code + "\",\"name\":\"" + name
                + "\",\"type\":\"SELF_OPERATED\",\"operatorType\":\"PLATFORM\","
                + "\"line1\":\"1 Main St\",\"city\":\"" + city + "\",\"state\":\"" + state + "\",\"postalCode\":\""
                + zip
                + "\",\"timezone\":\"" + tz + "\",\"cutoffTime\":\"14:00\",\"handlingDays\":1,\"capabilities\":[],"
                + "\"priority\":" + priority + (version == null ? "" : ",\"version\":" + version) + "}";
    }

    void inbound(long warehouseId, Map<Long, Integer> qty) throws Exception {
        HttpResponse<String> submitted = send(
                "POST",
                "/api/admin/v1/inventory/adjustments",
                adjustmentJson(warehouseId, qty),
                UUID.randomUUID().toString());
        assertThat(submitted.statusCode()).as(submitted.body()).isBetween(200, 201);
        String no = body(submitted).path("adjustmentNo").asString();
        HttpResponse<String> confirmed =
                send("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null, null);
        assertThat(confirmed.statusCode()).as(confirmed.body()).isBetween(200, 204);
    }

    static String adjustmentJson(long warehouseId, Map<Long, Integer> qty) {
        StringBuilder lines = new StringBuilder();
        qty.forEach((offer, q) -> lines.append(lines.isEmpty() ? "" : ",")
                .append("{\"offerId\":\"")
                .append(offer)
                .append("\",\"quantity\":\"")
                .append(q)
                .append("\",\"unitCost\":\"3.00\"}"));
        return "{\"warehouseId\":\"" + warehouseId + "\",\"type\":\"INBOUND\",\"lines\":[" + lines + "]}";
    }

    static LockLine line(String orderNo, long itemId, long offerId, long qty, String amount) {
        return new LockLine(
                orderNo,
                itemId,
                "GOODS",
                null,
                offerId,
                offerId - 1000,
                Quantity.of(qty),
                Money.usd(amount),
                Set.of(),
                null);
    }

    static FreightLine freightLine(long offerId, long qty, String weightOz, Long templateId) {
        return new FreightLine(offerId, Quantity.of(qty), new BigDecimal(weightOz), null, templateId);
    }

    OfferChanged offerChanged(long offerId, long productId) {
        return new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(offerId),
                Instant.now(),
                offerId,
                productId,
                SELLER,
                OfferChangeType.CREATED,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                1);
    }

    void publish(OfferChanged e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    BigDecimal available(long offerId, long warehouseId) {
        return (BigDecimal) levels(offerId, warehouseId).get("available");
    }

    Map<String, Object> levels(long offerId, long warehouseId) {
        return jdbc.sql("SELECT available, locked, committed FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, warehouseId)
                .query()
                .singleRow();
    }

    HttpResponse<String> send(String method, String path, String body, String idempotencyKey) throws Exception {
        if (xsrf() == null) {
            http.send(
                    HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", xsrf())
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    String xsrf() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElse(null);
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }
}
