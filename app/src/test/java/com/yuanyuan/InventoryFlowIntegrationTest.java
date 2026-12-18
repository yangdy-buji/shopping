package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.inventory.StockLow;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.LockLine;
import com.yuanyuan.inventory.api.StockApi.SourceAndLockCommand;
import com.yuanyuan.inventory.api.StockApi.SourceAndLockResult;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.report.application.InventoryReconService;
import com.yuanyuan.report.domain.InventoryReconRules;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 库存切片端到端集成测试（MySQL + Redis 容器）：OfferChanged 建 0 库存行（重复事件幂等）→ 管理后台入库调整确认
 * → StockChanged(inStock=true) → 预占 / 扣减 / 出库 / 回补 / 补发 / 释放全流程与幂等 → 库存不足 → 防悬挂 →
 * 并发预占不超卖；永续盘存账实一致（切片 D2：期初、入库、盘点、报损、出库、退货后 INVENTORY_ASSET 账面 = 在库数量 × 均价）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InventoryFlowIntegrationTest {

    static final long SELLER = 1L;
    static final long WH = 1L;
    static final long OFFER = 9001L;
    static final long PRODUCT = 8001L;
    static final long HOT_OFFER = 9002L;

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
        InventoryEvents inventoryEvents() {
            return new InventoryEvents();
        }
    }

    /** 记录库存发出的事件（发布时同步收到）。 */
    static class InventoryEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(StockChanged e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(StockLow e) {
            received.add(e);
        }

        List<StockChanged> changed(long offerId) {
            return received.stream()
                    .filter(e -> e instanceof StockChanged c && c.offerId() == offerId)
                    .map(e -> (StockChanged) e)
                    .toList();
        }

        List<StockLow> low(long offerId) {
            return received.stream()
                    .filter(e -> e instanceof StockLow l && l.offerId() == offerId)
                    .map(e -> (StockLow) e)
                    .toList();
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
    StockQueryApi queryApi;

    @Autowired
    StockManageApi manageApi;

    @Autowired
    InventoryEvents events;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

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

    // ---------------------------------------------------------------- OfferChanged → 0 库存行

    @Test
    @Order(1)
    void offerChangedCreatesZeroStockRowIdempotently() {
        OfferChanged created = offerChanged(OFFER, PRODUCT, OfferChangeType.CREATED, "GOODS");
        publish(created);
        publish(created); // 同一事件重复投递
        publish(offerChanged(OFFER, PRODUCT, OfferChangeType.PRODUCT_BOUND, "GOODS")); // 另一事件同一 offer
        publish(offerChanged(9100L, 8100L, OfferChangeType.CREATED, "SERVICE")); // 服务类不建行
        publish(offerChanged(9101L, null, OfferChangeType.CREATED, "GOODS")); // 待审核未绑定产品不建行
        publish(offerChanged(HOT_OFFER, 8002L, OfferChangeType.CREATED, "GOODS"));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(count("SELECT COUNT(*) FROM stock WHERE offer_id = " + HOT_OFFER))
                    .isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM consumed_event WHERE consumer = 'inventory.initStock'"))
                    .isEqualTo(3);
        });
        assertThat(count("SELECT COUNT(*) FROM stock WHERE offer_id = " + OFFER + " AND warehouse_id = " + WH))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM stock WHERE offer_id IN (9100, 9101)"))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE offer_id = " + OFFER + " AND biz_type = 'INIT'"))
                .isEqualTo(1);
        assertThat(events.changed(OFFER)).isEmpty();
        List<StockQueryApi.OfferStockView> views = queryApi.batchGetStock(List.of(OFFER, 9100L));
        assertThat(views).hasSize(1);
        assertThat(views.get(0).inStock()).isFalse();
        assertThat(views.get(0).byWarehouse().get(0).warehouseCode()).isEqualTo("OAK1");
    }

    // ---------------------------------------------------------------- 管理后台：调整单、安全库存、流水

    @Test
    @Order(2)
    void adminInboundAdjustmentMakesOfferInStock() throws Exception {
        assertThat(body(send("GET", "/api/admin/v1/inventory/warehouses", null, null))
                        .get(0)
                        .get("code")
                        .asString())
                .isEqualTo("OAK1");

        String key = UUID.randomUUID().toString();
        String req = "{\"warehouseId\":\"1\",\"type\":\"INBOUND\",\"supplierName\":\"Acme\",\"poRef\":\"PO-1\","
                + "\"lines\":[{\"offerId\":\"" + OFFER + "\",\"quantity\":\"10\",\"unitCost\":\"5.00\"}]}";
        HttpResponse<String> submitted = send("POST", "/api/admin/v1/inventory/adjustments", req, key);
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(201);
        String no = body(submitted).get("adjustmentNo").asString();
        // 同一 Idempotency-Key 重复提交返回同一调整单
        assertThat(body(send("POST", "/api/admin/v1/inventory/adjustments", req, key))
                        .get("adjustmentNo")
                        .asString())
                .isEqualTo(no);
        // 草稿不改库存
        assertThat(stock(OFFER).get("available")).isEqualTo("0");

        assertThat(send("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null, null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(send("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null, null)
                        .statusCode())
                .isEqualTo(204);
        Map<String, String> s = stock(OFFER);
        assertThat(s.get("available")).isEqualTo("10");
        assertThat(s.get("inStock")).isEqualTo("true");
        assertThat(events.changed(OFFER)).singleElement().satisfies(e -> {
            assertThat(e.inStock()).isTrue();
            assertThat(e.productId()).isEqualTo(PRODUCT);
            assertThat(e.bizNo()).isEqualTo(String.valueOf(OFFER));
        });
        assertThat(jdbc.sql("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = ?")
                        .param(OFFER)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("5.00");

        JsonNode adjustments = body(send("GET", "/api/admin/v1/inventory/adjustments?status=CONFIRMED", null, null));
        assertThat(adjustments
                        .get("items")
                        .get(0)
                        .get("items")
                        .get(0)
                        .get("afterAvailable")
                        .asString())
                .isEqualTo("10");

        // 负调整超过可售被拒绝；取消草稿
        String bad = body(send(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        "{\"requestId\":\"r-neg\",\"warehouseId\":\"1\",\"type\":\"ADJUST\",\"lines\":[{\"offerId\":\""
                                + OFFER + "\",\"quantity\":\"-50\"}]}",
                        null))
                .get("adjustmentNo")
                .asString();
        HttpResponse<String> rejected =
                send("POST", "/api/admin/v1/inventory/adjustments/" + bad + "/confirm", null, null);
        assertThat(rejected.statusCode()).isEqualTo(422);
        assertThat(body(rejected).get("code").asString()).isEqualTo("INV_ADJUST_INSUFFICIENT");
        assertThat(send("POST", "/api/admin/v1/inventory/adjustments/" + bad + "/cancel", null, null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(send("POST", "/api/admin/v1/inventory/adjustments/" + bad + "/confirm", null, null)
                        .statusCode())
                .isEqualTo(409);
        // 服务类 / 无库存行的 offer 不能调整
        HttpResponse<String> noRow = send(
                "POST",
                "/api/admin/v1/inventory/adjustments",
                "{\"requestId\":\"r-svc\",\"warehouseId\":\"1\",\"type\":\"ADJUST\",\"lines\":[{\"offerId\":\"9100\","
                        + "\"quantity\":\"1\"}]}",
                null);
        assertThat(body(noRow).get("code").asString()).isEqualTo("INV_STOCK_NOT_FOUND");

        // 安全库存 2：可分配 8
        assertThat(send(
                                "PUT",
                                "/api/admin/v1/inventory/stocks/" + OFFER + "/safety-stock",
                                "{\"warehouseId\":\"1\",\"safetyStock\":\"2\"}",
                                null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(stock(OFFER).get("safetyStock")).isEqualTo("2");

        JsonNode logs = body(send("GET", "/api/admin/v1/inventory/logs?offerId=" + OFFER + "&bizNo=" + no, null, null));
        assertThat(logs.get("total").asLong()).isEqualTo(1);
        assertThat(logs.get("items").get(0).get("bizType").asString()).isEqualTo("ADJUST");
        assertThat(logs.get("items").get(0).get("afterAvailable").asString()).isEqualTo("10");
        assertThat(logs.get("items").get(0).get("operator").asString()).startsWith("staff:");

        assertThat(body(send("GET", "/api/admin/v1/system/audit-logs?action=inventory:adjustment:confirm", null, null))
                        .get("total")
                        .asLong())
                .isGreaterThanOrEqualTo(1);
        assertThat(body(send("GET", "/api/admin/v1/inventory/stocks?keyword=" + PRODUCT, null, null))
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        assertThat(body(send("GET", "/api/admin/v1/inventory/stocks?keyword=abc", null, null))
                        .get("total")
                        .asLong())
                .isZero();
    }

    // ---------------------------------------------------------------- 交易、履约、售后链路

    @Test
    @Order(3)
    void lockDeductShipRestoreReshipWithIdempotency() {
        // 可售 10、安全库存 2：主商品 3 件锁住，同 offer 赠品 20 件不足 → 只缺赠品
        SourceAndLockCommand cmd = new SourceAndLockCommand(
                "P1",
                SELLER,
                new StockApi.ShipToDto("10001", "NY", "US"),
                List.of(line("O1", 11, "GOODS", null, OFFER, 3), line("O1", 12, "GIFT", 11L, OFFER, 20)));
        SourceAndLockResult r = stockApi.sourceAndLock(cmd);
        assertThat(r.onlyGiftShort()).isTrue();
        assertThat(r.giftShortages()).singleElement().satisfies(g -> {
            assertThat(g.itemId()).isEqualTo(12);
            assertThat(g.allocatable()).isEqualByComparingTo("5");
        });
        assertThat(r.allocations()).singleElement().satisfies(a -> {
            assertThat(a.status()).isEqualTo("LOCKED");
            assertThat(a.warehouse().code()).isEqualTo("OAK1");
        });
        assertThat(r.lowStock()).isTrue();
        assertLevels(OFFER, "7", "3", "0", "0");
        assertThat(events.low(OFFER))
                .singleElement()
                .satisfies(l -> assertThat(l.available()).isEqualByComparingTo("7"));

        // 重放：同一结果，不重复预占
        SourceAndLockResult again = stockApi.sourceAndLock(cmd);
        assertThat(again.onlyGiftShort()).isTrue();
        assertThat(again.giftShortages()).hasSize(1);
        assertThat(again.allocations()).hasSize(1);
        assertLevels(OFFER, "7", "3", "0", "0");
        assertThat(stockApi.getLockByOrder("P1").status()).isEqualTo("LOCKED");

        stockApi.deduct(new StockApi.DeductCommand("O1"));
        stockApi.deduct(new StockApi.DeductCommand("O1"));
        assertLevels(OFFER, "7", "0", "3", "0");
        assertThat(stockApi.getLockByOrder("P1").status()).isEqualTo("CONFIRMED");

        StockApi.ShipCommand ship =
                new StockApi.ShipCommand("D1", "O1", List.of(new StockApi.ShipLine(11, WH, Quantity.of(2))));
        stockApi.ship(ship);
        stockApi.ship(ship);
        assertLevels(OFFER, "7", "0", "1", "0");
        assertThatThrownBy(() -> stockApi.ship(
                        new StockApi.ShipCommand("D2", "O1", List.of(new StockApi.ShipLine(11, WH, Quantity.of(5))))))
                .hasFieldOrPropertyWithValue("code", "INV_SHIP_EXCEEDS");

        // 未出库的 1 件仅退款：释放 committed 回可售；分配随之完结为 SHIPPED
        StockApi.RestoreCommand refund =
                new StockApi.RestoreCommand("AS1", "O1", 11, WH, Quantity.of(1), true, "self.vsmall.2c");
        stockApi.restore(refund);
        stockApi.restore(refund);
        assertLevels(OFFER, "8", "0", "0", "0");
        assertThat(stockApi.getAllocations("O1"))
                .singleElement()
                .satisfies(a -> assertThat(a.status()).isEqualTo("SHIPPED"));

        // 已出库的 1 件退回验收为残次
        stockApi.restore(new StockApi.RestoreCommand("AS2", "O1", 11, WH, Quantity.of(1), false, "self.vsmall.2c"));
        assertLevels(OFFER, "8", "0", "0", "1");

        // 补发 1 件：可售 − 1、committed + 1；重放返回同一分配
        StockApi.ReshipDeductCommand reship = new StockApi.ReshipDeductCommand(
                "AS3", "O1", SELLER, List.of(new StockApi.ReshipLine(11, OFFER, PRODUCT, Quantity.of(1))), null);
        assertThat(stockApi.deductForReship(reship))
                .singleElement()
                .satisfies(a -> assertThat(a.status()).isEqualTo("DEDUCTED"));
        assertThat(stockApi.deductForReship(reship)).hasSize(1);
        assertLevels(OFFER, "7", "0", "1", "1");
        stockApi.ship(new StockApi.ShipCommand("D3", "O1", List.of(new StockApi.ShipLine(11, WH, Quantity.of(1)))));
        assertLevels(OFFER, "7", "0", "0", "1");
        assertThat(stockApi.getAllocations("O1"))
                .extracting(StockApi.AllocationView::status)
                .containsOnly("SHIPPED");

        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE offer_id = " + OFFER))
                .isEqualTo(9);
        // 出库流水按移动加权成本记 unit_cost（COGS）
        assertThat(jdbc.sql("SELECT unit_cost FROM stock_log WHERE biz_type = 'SHIP' AND biz_no = 'D1'")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("5.0000");
        assertThat(stockApi.lockedByUnpaid(List.of(OFFER)))
                .singleElement()
                .satisfies(v -> assertThat(v.available()).isEqualByComparingTo("7"));
    }

    @Test
    @Order(4)
    void shortageUnlockTombstoneAndRejections() {
        // 主商品不足：整体回滚并带缺货行
        assertThatThrownBy(() -> stockApi.sourceAndLock(new SourceAndLockCommand(
                        "P2", SELLER, null, List.of(line("O2", 21, "GOODS", null, OFFER, 100)))))
                .isInstanceOfSatisfying(StockShortageException.class, e -> {
                    assertThat(e.lines())
                            .singleElement()
                            .satisfies(l -> assertThat(l.allocatable()).isEqualByComparingTo("5"));
                    assertThat(e.details()).containsKey("lines");
                });
        assertThat(count("SELECT COUNT(*) FROM order_allocation WHERE parent_order_no = 'P2'"))
                .isZero();
        assertThatThrownBy(() -> stockApi.sourceAndLock(new SourceAndLockCommand(
                        "P2", SELLER, null, List.of(line("O2", 21, "SERVICE", null, OFFER, 1)))))
                .hasFieldOrPropertyWithValue("code", "INV_SERVICE_NOT_STOCKED");

        // 整父单释放 → 可售回补，写 tombstone，迟到的预占拒绝
        SourceAndLockCommand p3 =
                new SourceAndLockCommand("P3", SELLER, null, List.of(line("O3", 31, "GOODS", null, OFFER, 2)));
        stockApi.sourceAndLock(p3);
        assertLevels(OFFER, "5", "2", "0", "1");
        stockApi.unlock(new StockApi.UnlockCommand("P3", null, "PAY_TIMEOUT"));
        stockApi.unlock(new StockApi.UnlockCommand("P3", null, "PAY_TIMEOUT"));
        assertLevels(OFFER, "7", "0", "0", "1");
        StockApi.LockStatusView status = stockApi.getLockByOrder("P3");
        assertThat(status.status()).isEqualTo("RELEASED");
        assertThat(status.aborted()).isTrue();
        assertThatThrownBy(() -> stockApi.sourceAndLock(p3)).hasFieldOrPropertyWithValue("code", "INV_ORDER_ABORTED");

        // 空回滚：从未锁定的父单也写 tombstone
        stockApi.unlock(new StockApi.UnlockCommand("P4", List.of("O4"), "SUBMIT_ABORTED"));
        assertThat(stockApi.getLockByOrder("P4").status()).isEqualTo("RELEASED");
        assertThatThrownBy(() -> stockApi.sourceAndLock(
                        new SourceAndLockCommand("P4", SELLER, null, List.of(line("O4", 41, "GOODS", null, OFFER, 1)))))
                .hasFieldOrPropertyWithValue("code", "INV_ORDER_ABORTED");
        assertThat(stockApi.getLockByOrder("P-none").status()).isEqualTo("NONE");

        // 按子单释放后迟到的支付：不再扣减
        stockApi.sourceAndLock(
                new SourceAndLockCommand("P5", SELLER, null, List.of(line("O5", 51, "GOODS", null, OFFER, 1))));
        stockApi.unlock(new StockApi.UnlockCommand("P5", List.of("O5"), "CANCELLED"));
        assertThatThrownBy(() -> stockApi.deduct(new StockApi.DeductCommand("O5")))
                .hasFieldOrPropertyWithValue("code", "INV_ALLOCATION_STATE");
        // 从未出库的分配不能按退货入仓回补
        assertThatThrownBy(() -> stockApi.restore(
                        new StockApi.RestoreCommand("AS5", "O5", 51, WH, Quantity.of(1), true, "self.vsmall.2c")))
                .hasFieldOrPropertyWithValue("code", "INV_ALLOCATION_STATE");
        assertThatThrownBy(() -> stockApi.deduct(new StockApi.DeductCommand("O-none")))
                .hasFieldOrPropertyWithValue("code", "INV_ALLOCATION_NOT_FOUND");
        assertLevels(OFFER, "7", "0", "0", "1");

        // 预演：不锁库存
        StockApi.PreviewSourcingResult preview = stockApi.previewSourcing(new StockApi.PreviewSourcingQuery(
                SELLER,
                "10001",
                List.of(
                        new StockApi.PreviewLine(OFFER, Quantity.of(5), null),
                        new StockApi.PreviewLine(OFFER, Quantity.of(1), OFFER))));
        assertThat(preview.allDeliverable()).isFalse();
        assertThat(preview.allocations())
                .extracting(StockApi.PreviewAllocation::deliverable)
                .containsExactly(true, false);
        assertThat(preview.warehouses())
                .singleElement()
                .satisfies(w -> assertThat(w.code()).isEqualTo("OAK1"));
        assertLevels(OFFER, "7", "0", "0", "1");

        // 残次销毁：只减残次，流水记移动加权成本
        String scrap = manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "scrap-1",
                SELLER,
                WH,
                "SCRAP",
                List.of(new StockManageApi.AdjustmentLine(OFFER, BigDecimal.ONE, null)),
                "damaged in return",
                null,
                null,
                null,
                1));
        manageApi.confirmAdjustment(SELLER, scrap, 1);
        assertLevels(OFFER, "7", "0", "0", "0");
        assertThat(jdbc.sql("SELECT unit_cost FROM stock_log WHERE biz_type = 'SCRAP' AND biz_no = ?")
                        .param(scrap)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("5.0000");

        // 安全库存提到 7：可分配归零 → StockChanged(false)
        manageApi.setSafetyStock(
                new StockManageApi.SetSafetyStockCommand(SELLER, OFFER, WH, BigDecimal.valueOf(7), null, 1));
        assertThat(events.changed(OFFER)).extracting(StockChanged::inStock).containsExactly(true, false);
        assertThat(queryApi.batchGetStock(List.of(OFFER)).get(0).inStock()).isFalse();
        assertThat(manageApi
                        .listStock(new StockManageApi.StockListQuery(
                                SELLER, WH, null, true, List.of(OFFER), new PageQuery(1, 20)))
                        .total())
                .isEqualTo(1);

        // 后台库存预警口径（D2）：从未入过库的 0 库存行（只有建行、没有任何流水）不算低库存
        long neverStocked = 9_099L;
        jdbc.sql("INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed,"
                        + " defective, safety_stock, in_stock, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, 0, 0, 0, 0, 0, 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(990_099L, SELLER, neverStocked, PRODUCT, WH)
                .update();
        assertThat(manageApi
                        .listStock(new StockManageApi.StockListQuery(
                                SELLER, WH, null, true, List.of(neverStocked), new PageQuery(1, 20)))
                        .total())
                .isZero();
    }

    // ---------------------------------------------------------------- 并发预占不超卖

    @Test
    @Order(5)
    void concurrentLocksNeverOversell() throws Exception {
        String no = manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "hot-inbound",
                SELLER,
                WH,
                "INBOUND",
                List.of(new StockManageApi.AdjustmentLine(HOT_OFFER, BigDecimal.TEN, BigDecimal.ONE)),
                null,
                null,
                null,
                null,
                1));
        manageApi.confirmAdjustment(SELLER, no, 1);

        int threads = 24;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int n = i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    stockApi.sourceAndLock(new SourceAndLockCommand(
                            "HP" + n, SELLER, null, List.of(line("HO" + n, 1000 + n, "GOODS", null, HOT_OFFER, 1))));
                    return "OK";
                } catch (StockShortageException e) {
                    return "SHORT";
                } catch (BizException e) {
                    return e.code();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : results) {
            outcomes.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(outcomes.stream().filter("OK"::equals).count()).isEqualTo(10);
        assertThat(outcomes.stream().filter("SHORT"::equals).count()).isEqualTo(threads - 10);
        assertLevels(HOT_OFFER, "0", "10", "0", "0");
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE offer_id = " + HOT_OFFER + " AND biz_type = 'LOCK'"))
                .isEqualTo(10);
        assertThat(events.changed(HOT_OFFER)).extracting(StockChanged::inStock).containsExactly(true, false);
        // 低于 10 件时只在进入低库存那一刻发一次
        assertThat(events.low(HOT_OFFER)).hasSize(1);
    }

    // ---------------------------------------------------------------- 并发首次入库（不同 offer）不死锁

    @Test
    @Order(6)
    void concurrentFirstInboundsForDifferentOffersDoNotDeadlock() throws Exception {
        int n = 8;
        List<String> nos = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long offerId = 9300L + i;
            publish(offerChanged(offerId, 8300L + i, OfferChangeType.CREATED, "GOODS"));
        }
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(count("SELECT COUNT(*) FROM stock WHERE offer_id BETWEEN 9300 AND 9307"))
                                .isEqualTo(n));
        for (int i = 0; i < n; i++) {
            nos.add(manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                    "first-inbound-" + i,
                    SELLER,
                    WH,
                    "INBOUND",
                    List.of(new StockManageApi.AdjustmentLine(
                            9300L + i, BigDecimal.valueOf(3), new BigDecimal("12.50"))),
                    null,
                    null,
                    null,
                    null,
                    1)));
        }
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (String no : nos) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    manageApi.confirmAdjustment(SELLER, no, 1);
                    return "OK";
                } catch (RuntimeException e) {
                    return e.getClass().getSimpleName();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : results) {
            outcomes.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        // 曾因先对不存在的 offer_cost 行加锁读、再插入而间隙锁死锁（dev 上并行 E2E 复现）
        assertThat(outcomes).containsOnly("OK");
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM offer_cost WHERE offer_id BETWEEN 9300 AND 9307 AND avg_unit_cost = 12.5"))
                .isEqualTo(n);

        // 再次入库：移动加权均价 = (3 × 12.50 + 3 × 20.00) ÷ 6 = 16.25
        String again = manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "second-inbound-9300",
                SELLER,
                WH,
                "INBOUND",
                List.of(new StockManageApi.AdjustmentLine(9300L, BigDecimal.valueOf(3), new BigDecimal("20.00"))),
                null,
                null,
                null,
                null,
                1));
        manageApi.confirmAdjustment(SELLER, again, 1);
        assertThat(jdbc.sql("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = 9300")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("16.25");
        assertThat(jdbc.sql("SELECT qty_basis FROM offer_cost WHERE offer_id = 9300")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("6");
    }

    /**
     * 回归（全面 review 缺陷）：拒付败诉释放未出库数量时，同一 (item, 仓) 的原单与补发分配汇总成一条流水一起释放；
     * 原先逐条写流水，第二条被 (RESTORE, bizNo, itemId, warehouseId) 幂等检查跳过，committed 永远不回可售。
     */
    @Test
    @Order(7)
    void releaseUnshippedFreesOriginalAndReshipAllocationsOfTheSameItem() {
        String no = manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                "inv-release-unshipped",
                SELLER,
                WH,
                "INBOUND",
                List.of(new StockManageApi.AdjustmentLine(OFFER, BigDecimal.TEN, BigDecimal.ONE)),
                null,
                null,
                null,
                null,
                1));
        manageApi.confirmAdjustment(SELLER, no, 1);
        Map<String, Object> before = levels(OFFER);
        stockApi.sourceAndLock(new SourceAndLockCommand(
                "P-RU1",
                SELLER,
                new StockApi.ShipToDto("10001", "NY", "US"),
                List.of(line("O-RU1", 91, "GOODS", null, OFFER, 2))));
        stockApi.deduct(new StockApi.DeductCommand("O-RU1"));
        stockApi.deductForReship(new StockApi.ReshipDeductCommand(
                "AS-RU1", "O-RU1", SELLER, List.of(new StockApi.ReshipLine(91, OFFER, PRODUCT, Quantity.of(1))), null));
        assertThat((BigDecimal) levels(OFFER).get("committed"))
                .isEqualByComparingTo(((BigDecimal) before.get("committed")).add(BigDecimal.valueOf(3)));

        assertThat(stockApi.releaseUnshipped("CB-RU1", "O-RU1")).isEqualByComparingTo("3");
        assertThat(stockApi.releaseUnshipped("CB-RU1", "O-RU1")).isEqualByComparingTo("0");

        Map<String, Object> after = levels(OFFER);
        assertThat((BigDecimal) after.get("available")).isEqualByComparingTo((BigDecimal) before.get("available"));
        assertThat((BigDecimal) after.get("committed")).isEqualByComparingTo((BigDecimal) before.get("committed"));
        assertThat(stockApi.getAllocations("O-RU1"))
                .extracting(StockApi.AllocationView::status)
                .containsOnly("RELEASED");
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_type = 'RESTORE' AND biz_no = 'CB-RU1'"))
                .isEqualTo(1);
    }

    /**
     * 永续盘存（切片 D2，变更 iteration-4 #403–#408）：无成本在库 → 期初（每仓一次，首次定价补记）→ 采购入库 → 盘盈 → 调减 → 报损 → 残次处置
     * → 出库 → 不同单价再入库 → 可售退货按原出库成本回到均价 → 残次退货。每一步之后：本 offer 的 INVENTORY_ASSET 账面（库存发出的凭证 +
     * 出库成本，后者由履约的 PackageShipped 记账，这里按 shippedCosts 模拟）= 在库数量 × 移动加权均价，误差在舍入容差内。
     */
    @Test
    @Order(8)
    void perpetualInventoryKeepsBookValueEqualToOnHandTimesAverageCost() throws Exception {
        long offer = 9003L;
        long product = 8003L;
        publish(offerChanged(offer, product, OfferChangeType.CREATED, "GOODS"));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = " + offer) == 1);
        // 另一个 offer 模拟 D2 之前的库存：有成本行（旧 INBOUND）、有在库、从未入账
        long legacy = 9004L;
        publish(offerChanged(legacy, 8004L, OfferChangeType.CREATED, "GOODS"));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = " + legacy) == 1);
        List<Long> offers = List.of(offer, legacy);
        List<String> bizNos = new ArrayList<>();
        BigDecimal[] cogs = {BigDecimal.ZERO};

        // 1. 无成本的数量调整：不出凭证（账面与估值同为 0）
        bizNos.add(adjust("pi-adjust-0", offer, "ADJUST", "3", null));
        bizNos.add(adjust("pi-legacy-0", legacy, "ADJUST", "4", null));
        assertValuation(offers, bizNos, cogs[0], "0");
        jdbc.sql("INSERT INTO offer_cost (offer_id, seller_id, avg_unit_cost, qty_basis, currency, version, updated_at)"
                        + " VALUES (?, 1, 3.0000, 4, 'USD', 0, UTC_TIMESTAMP(3))")
                .param(legacy)
                .update();

        // 期初是独立敏感权限（变更 iteration-5 #183）：只有 inventory:adjust 的员工 403；预置财务角色持有
        Long adjustOnlyRole = jdbc.sql(
                        "SELECT id FROM admin_role WHERE JSON_CONTAINS(permissions, '\"inventory:adjust\"')"
                                + " AND NOT JSON_CONTAINS(permissions, '\"*\"') ORDER BY id LIMIT 1")
                .query(Long.class)
                .single();
        assertThat(jdbc.sql(
                                "SELECT JSON_CONTAINS(permissions, '\"inventory:opening-balance\"') FROM admin_role WHERE id = ?")
                        .param(adjustOnlyRole)
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql(
                                "SELECT JSON_CONTAINS(permissions, '\"inventory:opening-balance\"') FROM admin_role WHERE id = 5")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        String stockEmail = "stock." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode stockAccount = body(send(
                "POST",
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"" + stockEmail + "\",\"name\":\"Stock\",\"roleIds\":[\"" + adjustOnlyRole + "\"]}",
                null));
        var stockClerk = AftersaleFlowIntegrationTest.AdminClient.login(
                port, stockEmail, stockAccount.get("initialPassword").asString());
        assertThat(stockClerk
                        .send(
                                "POST",
                                "/api/admin/v1/inventory/opening-balance",
                                "{\"warehouseId\":\"1\",\"lines\":[{\"offerId\":\"" + offer
                                        + "\",\"quantity\":\"1\",\"unitCost\":\"1.00\"}]}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(stockClerk
                        .send("GET", "/api/admin/v1/inventory/opening-balance", null)
                        .statusCode())
                .isEqualTo(403);

        // 2. 期初：offer 2 件 @4.00 + 已在库 3 件按 4.00 补记（20）；legacy 数量 0，已在库 4 件按现有均价 3.00 计入（12）
        //    → 借 INVENTORY_ASSET 32 贷 OPENING_BALANCE_EQUITY 32；legacy 均价不变
        HttpResponse<String> opening = send(
                "POST",
                "/api/admin/v1/inventory/opening-balance",
                "{\"warehouseId\":\"1\",\"lines\":[{\"offerId\":\"" + offer
                        + "\",\"quantity\":\"2\",\"unitCost\":\"4.00\"},{\"offerId\":\"" + legacy
                        + "\",\"quantity\":\"0\",\"unitCost\":\"9.99\"}]}",
                null);
        assertThat(opening.statusCode()).as(opening.body()).isEqualTo(201);
        String openingNo = body(opening).get("adjustmentNo").asString();
        bizNos.add(openingNo);
        assertThat(journalTotal(openingNo, "OPENING_BALANCE_EQUITY", "C")).isEqualByComparingTo("32.00");
        assertThat(jdbc.sql("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = ?")
                        .param(legacy)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("3.0000");
        assertValuation(offers, bizNos, cogs[0], "32.00");
        // 每仓只能一次；普通调整单不能用 OPENING
        HttpResponse<String> again = send(
                "POST",
                "/api/admin/v1/inventory/opening-balance",
                "{\"warehouseId\":\"1\",\"lines\":[{\"offerId\":\"" + offer
                        + "\",\"quantity\":\"1\",\"unitCost\":\"4.00\"}]}",
                null);
        assertThat(again.statusCode()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("INV_ADJUSTMENT_STATE");
        assertThatThrownBy(() -> adjust("pi-open-generic", offer, "OPENING", "1", "1.00"))
                .isInstanceOf(BizException.class);
        JsonNode recorded = body(send("GET", "/api/admin/v1/inventory/opening-balance", null, null));
        assertThat(recorded).hasSize(1);
        assertThat(recorded.get(0).get("adjustmentNo").asString()).isEqualTo(openingNo);
        assertThat(body(send("GET", "/api/admin/v1/system/audit-logs?action=inventory:opening-balance", null, null))
                        .get("total")
                        .asLong())
                .isEqualTo(1);

        // 3. 采购入库 5 件 @6.00 → 均价 (5 × 4 + 5 × 6) ÷ 10 = 5.00；借 INVENTORY_ASSET 30 贷 PURCHASE_PAYABLE 30
        String inbound = adjust("pi-inbound-1", offer, "INBOUND", "5", "6.00");
        bizNos.add(inbound);
        assertThat(journalTotal(inbound, "PURCHASE_PAYABLE", "C")).isEqualByComparingTo("30.00");
        assertValuation(offers, bizNos, cogs[0], "62.00");

        // 4. 盘点实盘 12（盘盈 2 @5）→ 贷 INVENTORY_GAIN_LOSS 10；5. 调减 1 → 借 INVENTORY_GAIN_LOSS 5
        String count = adjust("pi-count", offer, "STOCKTAKE", "12", null);
        bizNos.add(count);
        assertThat(journalTotal(count, "INVENTORY_GAIN_LOSS", "C")).isEqualByComparingTo("10.00");
        String minus = adjust("pi-minus", offer, "ADJUST", "-1", null);
        bizNos.add(minus);
        assertThat(journalTotal(minus, "INVENTORY_GAIN_LOSS", "D")).isEqualByComparingTo("5.00");
        assertValuation(offers, bizNos, cogs[0], "67.00");

        // 6. 报损 1：残次零账面，借 INVENTORY_GAIN_LOSS 5；7. 残次销毁不出凭证
        String damage = adjust("pi-damage", offer, "DAMAGE", "1", null);
        bizNos.add(damage);
        assertThat(journalTotal(damage, "INVENTORY_GAIN_LOSS", "D")).isEqualByComparingTo("5.00");
        String scrap = adjust("pi-scrap", offer, "SCRAP", "1", null);
        assertValuation(offers, bizNos, cogs[0], "62.00");
        assertThat(count("SELECT COUNT(*) FROM ledger_journal WHERE biz_no = '" + scrap + "'"))
                .isZero();

        // 8. 出库 2 件（成本按出库时均价 5.00，COGS 凭证由 PackageShipped 记，这里按 shippedCosts 模拟）
        stockApi.sourceAndLock(new SourceAndLockCommand(
                "P-PI1",
                SELLER,
                new StockApi.ShipToDto("10001", "NY", "US"),
                List.of(new LockLine(
                        "O-PI1",
                        93,
                        "GOODS",
                        null,
                        offer,
                        product,
                        Quantity.of(2),
                        Money.usd("10.00"),
                        Set.of(),
                        null))));
        stockApi.deduct(new StockApi.DeductCommand("O-PI1"));
        stockApi.ship(
                new StockApi.ShipCommand("PK-PI1", "O-PI1", List.of(new StockApi.ShipLine(93, WH, Quantity.of(2)))));
        stockApi.shippedCosts("PK-PI1")
                .forEach(c -> cogs[0] = cogs[0].add(c.cost().amount()));
        assertThat(cogs[0]).isEqualByComparingTo("10.00");
        assertValuation(offers, bizNos, cogs[0], "52.00");

        // 9. 再入库 2 件 @10.00 → 均价 (8 × 5 + 2 × 10) ÷ 10 = 6.00
        bizNos.add(adjust("pi-inbound-2", offer, "INBOUND", "2", "10.00"));
        assertValuation(offers, bizNos, cogs[0], "72.00");

        // 10. 可售退货 1 件：按原出库成本 5.00 冲回 COGS（ReturnRestocked），并按 5.00 回到均价 (10 × 6 + 5) ÷ 11 = 5.9091
        stockApi.restore(
                new StockApi.RestoreCommand("AS-PI1", "O-PI1", 93, WH, Quantity.of(1), true, "self.vsmall.2c"));
        bizNos.add("AS-PI1");
        assertThat(jdbc.sql("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = ?")
                        .param(offer)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("5.9091");
        assertValuation(offers, bizNos, cogs[0], "77.00");

        // 11. 残次退货 1 件：成本留在 COGS（不冲回），残次零账面，均价不变
        stockApi.restore(
                new StockApi.RestoreCommand("AS-PI2", "O-PI1", 93, WH, Quantity.of(1), false, "self.vsmall.2c"));
        assertThat(count("SELECT COUNT(*) FROM ledger_journal WHERE biz_no = 'AS-PI2'"))
                .isZero();
        assertValuation(offers, bizNos, cogs[0], "77.00");

        // 账实核对任务能跑通：若有 VALUATION 差异，账面取自 INVENTORY_ASSET 余额（本测试类其他 offer 的出库未经履约记 COGS，全局会有差额）
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            BigDecimal book = jdbc.sql(
                            "SELECT COALESCE(SUM(CASE direction WHEN 'D' THEN amount ELSE -amount END), 0) FROM ledger_posting"
                                    + " WHERE account_code = 'INVENTORY_ASSET'")
                    .query(BigDecimal.class)
                    .single();
            List<InventoryReconRules.Diff> diffs = reconService.run(java.time.LocalDate.of(2030, 1, 1));
            diffs.stream()
                    .filter(d -> d.type() == InventoryReconRules.CheckType.VALUATION)
                    .forEach(d -> assertThat(d.expected()).isEqualByComparingTo(book));
        });
    }

    @Autowired
    InventoryReconService reconService;

    String adjust(String requestId, long offerId, String type, String qty, String unitCost) {
        String no = manageApi.submitAdjustment(new StockManageApi.AdjustmentCommand(
                requestId,
                SELLER,
                WH,
                type,
                List.of(new StockManageApi.AdjustmentLine(
                        offerId, new BigDecimal(qty), unitCost == null ? null : new BigDecimal(unitCost))),
                null,
                null,
                null,
                null,
                1));
        manageApi.confirmAdjustment(SELLER, no, 1);
        return no;
    }

    /** 某凭证（按 bizNo）某科目某方向的合计；等结算异步记账。 */
    BigDecimal journalTotal(String bizNo, String account, String direction) {
        return await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> jdbc.sql("""
                                        SELECT COALESCE(SUM(p.amount), 0) FROM ledger_posting p
                                        JOIN ledger_journal j ON j.journal_no = p.journal_no
                                        WHERE j.biz_no = ? AND p.account_code = ? AND p.direction = ?""")
                                .params(bizNo, account, direction)
                                .query(BigDecimal.class)
                                .single(),
                        v -> v.signum() > 0);
    }

    /** 这些 offer 的 INVENTORY_ASSET 账面 − 模拟的出库成本 = 在库数量 × 均价（容差 0.01）= expected。 */
    void assertValuation(List<Long> offerIds, List<String> bizNos, BigDecimal shippedCost, String expected) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            BigDecimal book = BigDecimal.ZERO;
            for (String no : bizNos) {
                book = book.add(jdbc.sql("""
                                SELECT COALESCE(SUM(CASE p.direction WHEN 'D' THEN p.amount ELSE -p.amount END), 0)
                                FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no
                                WHERE j.biz_no = ? AND p.account_code = 'INVENTORY_ASSET'""").param(no).query(BigDecimal.class).single());
            }
            book = book.subtract(shippedCost);
            BigDecimal value =
                    jdbc.sql("""
                            SELECT COALESCE(SUM((s.available + s.locked + s.committed) * c.avg_unit_cost), 0)
                            FROM stock s LEFT JOIN offer_cost c ON c.offer_id = s.offer_id WHERE s.offer_id IN (:ids)""").param("ids", offerIds).query(BigDecimal.class).single();
            assertThat(book).isEqualByComparingTo(expected);
            assertThat(book.subtract(value).abs()).isLessThanOrEqualTo(new BigDecimal("0.01"));
        });
    }

    // ---------------------------------------------------------------- 工具

    Map<String, Object> levels(long offerId) {
        return jdbc.sql("SELECT available, locked, committed FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, WH)
                .query()
                .singleRow();
    }

    static LockLine line(String orderNo, long itemId, String type, Long parent, long offerId, long qty) {
        return new LockLine(
                orderNo,
                itemId,
                type,
                parent,
                offerId,
                offerId == OFFER ? PRODUCT : 8002L,
                Quantity.of(qty),
                Money.usd("10.00"),
                Set.of(),
                null);
    }

    OfferChanged offerChanged(long offerId, Long productId, OfferChangeType type, String productType) {
        return new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(offerId),
                Instant.now(),
                offerId,
                productId,
                SELLER,
                type,
                productType,
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                1,
                null);
    }

    void publish(OfferChanged e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    void assertLevels(long offerId, String available, String locked, String committed, String defective) {
        Map<String, Object> row = jdbc.sql(
                        "SELECT available, locked, committed, defective FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, WH)
                .query()
                .singleRow();
        assertThat(((BigDecimal) row.get("available"))).isEqualByComparingTo(available);
        assertThat(((BigDecimal) row.get("locked"))).isEqualByComparingTo(locked);
        assertThat(((BigDecimal) row.get("committed"))).isEqualByComparingTo(committed);
        assertThat(((BigDecimal) row.get("defective"))).isEqualByComparingTo(defective);
    }

    Map<String, String> stock(long offerId) throws Exception {
        JsonNode item = body(send("GET", "/api/admin/v1/inventory/stocks?keyword=" + offerId, null, null))
                .get("items")
                .get(0);
        return Map.of(
                "available", item.get("available").asString(),
                "safetyStock", item.get("safetyStock").asString(),
                "inStock", String.valueOf(item.get("inStock").asBoolean()));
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
