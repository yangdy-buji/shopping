package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.api.PatrolApi;
import com.yuanyuan.agent.api.PatrolApi.PatrolRun;
import com.yuanyuan.common.BizException;
import com.yuanyuan.config.application.DbFeatureFlags;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 主动巡检（平台 SPI 计划 AI1 第二批，设计变更 platform-spi #584–#587）：MySQL + Redis + 进程内 Claude 桩。造一个超时未发货的订单与一个毛利低于底线的
 * 商品（近 30 天采购实付单价 $7.00、售价 $9.00、底线 30%）→ 跑一轮巡检 → 收件箱两条 SUGGESTION（毛利那条带建议动作 pricing.follow-cost 与预填输入），
 * 再跑一次不重复；建议「转为动作」后进待批准；AI 不可用时规则结果照常、没有摘要；规则可停用；总开关关闭时不跑。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentPatrolIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final AtomicLong IDS = new AtomicLong(95_800_000L);
    static final long STAFF = 9_580_001L;
    static final long SUPPLIER = 77_001L;
    static final String RECEIVER = "{\"name\":\"P T\",\"phone\":\"+14155550100\",\"email\":\"pt@example.test\","
            + "\"line1\":\"1 Test Way\",\"line2\":\"\",\"city\":\"Mill Valley\",\"state\":\"CA\",\"zip\":\"94941\","
            + "\"country\":\"US\",\"verified\":true,\"poBox\":false,\"military\":false,\"residential\":true,"
            + "\"normalizedHash\":\"pth\"}";

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:AI1P_TEST_ANTHROPIC_KEY");
        r.add("AI1P_TEST_ANTHROPIC_KEY", () -> "sk-ant-ai1p-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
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

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    PatrolApi patrol;

    @Autowired
    InboxApi inbox;

    static volatile String summaryOut;

    @BeforeAll
    void setUp() {
        STUB.responder(b -> b.contains("A daily check found a problem") ? summaryOut : null);
        flag("agent.gateway", true);
        flag("agent.patrol", true);
    }

    @AfterAll
    void stop() {
        STUB.close();
    }

    @BeforeEach
    void defaults() {
        STUB.mode(ClaudeApiStub.Mode.OK);
        summaryOut = null;
        flag("agent.ai", false);
        flag("agent.triggers", false);
        flag("agent.trigger.patrol-summarize", false);
    }

    @Test
    void overdueOrderAndLowMarginGoToInboxOnceWithSuggestedAction() {
        String orderNo = seedOverdueOrder();
        long offer = seedLowMarginOffer();

        PatrolRun run = patrol.runNow();

        assertThat(run.ran()).isTrue();
        assertThat(run.failedRules()).isEmpty();
        InboxItemView overdue = suggestion("order:" + orderNo);
        assertThat(overdue.type()).isEqualTo("SUGGESTION");
        assertThat(overdue.source()).isEqualTo("ROLE:ops");
        assertThat(overdue.inputJson()).contains("\"rule\": \"SHIP_OVERDUE\"").contains("\"suggestedAction\": null");
        InboxItemView margin = suggestion("offer:" + offer);
        assertThat(margin.inputJson())
                .contains("\"rule\": \"LOW_MARGIN\"")
                .contains("\"suggestedAction\": \"pricing.follow-cost\"")
                .contains("\"newPrice\": 9.45");
        assertThat(margin.impactJson()).contains("\"margin\":\"22.22%\"");

        // 再跑一次：同一规则同一对象 7 天内不重复
        patrol.runNow();
        assertThat(inbox.pending("patrol.finding", "order:" + orderNo)).hasSize(1);
        assertThat(inbox.pending("patrol.finding", "offer:" + offer)).hasSize(1);

        // 转为动作：以预填输入提交跟价（L1 进待批准），建议本身标为已处理
        ActionSubmitResult converted = patrol.convert(margin.id(), STAFF);
        assertThat(converted.status()).isEqualTo("PENDING");
        assertThat(inbox.pending("pricing.follow-cost", "offer:" + offer)).hasSize(1);
        assertThat(inbox.get(margin.id()).status()).isEqualTo("REJECTED");
        BizException none = catchThrowableOfType(BizException.class, () -> patrol.convert(overdue.id(), STAFF));
        assertThat(none.code()).isEqualTo("AGT_PATROL_NO_SUGGESTED_ACTION");
    }

    @Test
    void aiDownRulesStillRunAndSummaryIsEmpty() {
        flag("agent.ai", true);
        flag("agent.triggers", true);
        flag("agent.trigger.patrol-summarize", true);
        String down = seedOverdueOrder();
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        patrol.runNow();
        assertThat(suggestion("order:" + down).inputJson()).contains("\"summary\": null");

        STUB.mode(ClaudeApiStub.Mode.OK);
        String up = seedOverdueOrder();
        summaryOut = "{\"summary\":\"Order " + up + " is past its ship-by time and still not shipped.\"}";
        patrol.runNow();
        assertThat(suggestion("order:" + up).inputJson()).contains("is past its ship-by time");
    }

    @Test
    void disabledRuleAndPatrolSwitchSkip() {
        patrol.setRuleEnabled("SHIP_OVERDUE", false, STAFF);
        try {
            String orderNo = seedOverdueOrder();
            patrol.runNow();
            assertThat(inbox.pending("patrol.finding", "order:" + orderNo)).isEmpty();
            assertThat(patrol.rules())
                    .filteredOn(r -> r.code().equals("SHIP_OVERDUE"))
                    .singleElement()
                    .satisfies(r -> assertThat(r.enabled()).isFalse());
        } finally {
            patrol.setRuleEnabled("SHIP_OVERDUE", true, STAFF);
        }
        flag("agent.patrol", false);
        try {
            assertThat(patrol.runNow().ran()).isFalse();
        } finally {
            flag("agent.patrol", true);
        }
    }

    // ---------------------------------------------------------------- 辅助

    InboxItemView suggestion(String target) {
        List<InboxItemView> items = inbox.pending("patrol.finding", target);
        assertThat(items).as(target).hasSize(1);
        return items.getFirst();
    }

    String seedOverdueOrder() {
        long tag = IDS.incrementAndGet();
        String parentNo = "PTP" + tag;
        String orderNo = "PTO" + tag;
        LocalDateTime paid = LocalDateTime.now(ZoneOffset.UTC).minusDays(3);
        jdbc.sql("INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,"
                        + " pay_status, pay_no, pay_deadline, paid_at, submit_token, created_at, updated_at)"
                        + " VALUES (?, ?, 958777, 'CART', 40.00, 43.30, 'PAID', ?, ?, ?, ?, ?, ?)")
                .params(IDS.incrementAndGet(), parentNo, "PTPAY" + tag, paid, paid, "ptst" + tag, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, warehouse_id, delivery_by, status, flow_code, order_flow_type, flow_version, stage,"
                                + " stage_entered_at, item_amount, freight_amount, pay_amount, pay_no, paid_at, receiver_snapshot,"
                                + " promised_ship_by, created_at, updated_at) VALUES (?, ?, ?, 958777, 1, 1, 'PHYSICAL', 'g', 1,"
                                + " 'PLATFORM', 'WAIT_SHIP', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'WAIT_SHIP', ?, 40.00, 0.00, 43.30,"
                                + " ?, ?, ?, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        orderNo,
                        parentNo,
                        paid,
                        "PTPAY" + tag,
                        paid,
                        RECEIVER,
                        paid.plusDays(1),
                        paid,
                        paid)
                .update();
        return orderNo;
    }

    /** 售价 $9.00；近 30 天一张已受理的采购单，2 件实付 $14.00（单价 $7.00）→ 毛利率 22.22% < 30%。 */
    long seedLowMarginOffer() {
        long n = IDS.addAndGet(10);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime paid = now.minusDays(5);
        jdbc.sql(
                        "INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, version, created_at,"
                                + " updated_at) VALUES (?, 1, ?, ?, '[]', 'ACTIVE', 0, ?, ?)")
                .params(n, "Patrol family " + n, "pt-f-" + n, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO product (id, family_id, category_id, product_type, title, variant_key, slug, status, data_source,"
                                + " main_image, version, created_at, updated_at)"
                                + " VALUES (?, ?, 1, 'GOODS', ?, '', ?, 'ACTIVE', 'PLATFORM', 'https://img.example.test/p.png', 0, ?, ?)")
                .params(n + 1, n, "Patrol mug " + n, "pt-p-" + n, now, now)
                .update();
        long offer = n + 2;
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, family_id, seller_sku, item_condition, sale_mode,"
                                + " fulfillment_type, return_policy, status, content_review_status, created_via, version, created_at, updated_at)"
                                + " VALUES (?, 1, 1, ?, ?, ?, 'NEW', 'IN_STOCK', 'PHYSICAL',"
                                + " '{\"returnable\":true,\"returnDays\":30,\"buyerPaysReturnShipping\":false,\"policyVersion\":\"v1\"}',"
                                + " 'ON_SHELF', 'APPROVED', 'AGENT', 0, ?, ?)")
                .params(offer, n + 1, n, "PT-" + n, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO offer_price (id, offer_id, product_id, seller_id, price_type, amount, currency, status, version,"
                                + " created_by, created_at, updated_at, start_at)"
                                + " VALUES (?, ?, ?, 1, 'REGULAR', 9.00, 'USD', 'ACTIVE', 0, 5, ?, ?, ?)")
                .params(n + 3, offer, n + 1, now.minusDays(30), now.minusDays(30), now.minusDays(30))
                .update();
        long binding = n + 4;
        long variant = n + 5;
        jdbc.sql(
                        "INSERT INTO supply_sku_binding (id, supplier_id, offer_id, product_id, source_variant_id, pack_qty, priority,"
                                + " warehouse_id, active, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 1, 10, 1, 1, ?, ?)")
                .params(binding, SUPPLIER, offer, n + 1, variant, now, now)
                .update();
        long po = n + 6;
        jdbc.sql(
                        "INSERT INTO supply_purchase_order (id, po_no, root_po_no, delivery_no, route_seq, fulfillment_no, order_no, seller_id,"
                                + " supplier_id, provider_code, connection_id, biz_code, warehouse_id, mode, ship_to_enc, address_version, status,"
                                + " expected_total, max_acceptable_total, actual_total, currency, reject_code, submitted_at, version, created_at,"
                                + " updated_at) VALUES (?, ?, ?, ?, 1, 'F1', 'PTO1', 1, ?, 'manual', 'manual-main', 'self.vsmall.2c', 1,"
                                + " 'DROPSHIP_TO_CONSUMER', X'00', 1, 'DELIVERED', 12.00, 13.00, 14.00, 'USD', NULL, ?, 0, ?, ?)")
                .params(po, "PTPO" + n, "PTPO" + n, "D-PT" + n, SUPPLIER, paid, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO supply_purchase_order_line (id, supplier_id, po_id, line_no, item_id, offer_id, binding_id, source_variant_id,"
                                + " ext_variant_id, order_qty, qty, expected_unit_cost, actual_unit_cost, currency, created_at)"
                                + " VALUES (?, ?, ?, '1', ?, ?, ?, ?, 'EXT-V', 2, 2, 6.00, 6.00, 'USD', ?)")
                .params(n + 7, SUPPLIER, po, n + 8, offer, binding, variant, paid)
                .update();
        return offer;
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    static BigDecimal usd(String v) {
        return new BigDecimal(v);
    }
}
