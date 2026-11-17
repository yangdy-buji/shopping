package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 迁移 V202612229010（trade_order.biz_code，平台 SPI 计划 A3，变更 platform-spi #9）：先迁到上一个版本、按旧表结构写入存量子单，
 * 再迁到最新，断言回填结果与 A2 解析规则（BizIdentityRules）一致、没有空 biz_code、索引存在。独立 MySQL 与 Flyway，不经应用上下文
 * （共享上下文启动时迁移早已跑完，插旧数据不会再触发回填）。
 */
class TradeBizCodeMigrationIntegrationTest {

    static MySQLContainer mysql = new MySQLContainer("mysql:8.4").withDatabaseName("shop");
    static HikariDataSource ds;
    static JdbcClient jdbc;
    static final AtomicLong IDS = new AtomicLong(1000);

    @BeforeAll
    static void start() {
        mysql.start();
        ds = new HikariDataSource();
        ds.setJdbcUrl(mysql.getJdbcUrl());
        ds.setUsername(mysql.getUsername());
        ds.setPassword(mysql.getPassword());
        jdbc = JdbcClient.create(ds);
        flyway("202612229001").migrate();
        legacyOrder("S-PHY", 1, "PHYSICAL");
        legacyOrder("S-VOU", 1, "VOUCHER");
        legacyOrder("S-CRE", 1, "CREDENTIAL");
        legacyOrder("S-SVC", 1, "SERVICE_APPOINTMENT");
        legacyOrder("S-OTHER-PHY", 1024, "PHYSICAL");
        legacyOrder("S-OTHER-VOU", 1024, "VOUCHER");
        flyway(null).migrate();
    }

    @AfterAll
    static void stop() {
        ds.close();
        mysql.stop();
    }

    private static Flyway flyway(String target) {
        var cfg = Flyway.configure().dataSource(ds).locations("filesystem:../db/migration");
        if (target != null) {
            cfg = cfg.target(target);
        }
        return cfg.load();
    }

    private static void legacyOrder(String orderNo, long sellerId, String fulfillmentType) {
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, status, flow_code, order_flow_type, flow_version, stage, stage_entered_at,"
                                + " item_amount, pay_amount, created_at, updated_at) VALUES (?, ?, ?, 7, ?, ?, ?, 'g', 'WAIT_SHIP',"
                                + " 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'FULFILL', '2026-11-01 00:00:00', 10.00, 10.00,"
                                + " '2026-11-01 00:00:00', '2026-11-01 00:00:00')")
                .params(IDS.incrementAndGet(), orderNo, "P" + orderNo, sellerId, sellerId, fulfillmentType)
                .update();
    }

    @Test
    void backfillFollowsTheResolverRulesAndLeavesNoBlank() {
        Map<String, String> codes = jdbc.sql("SELECT order_no, biz_code FROM trade_order").query().listOfRows().stream()
                .collect(Collectors.toMap(r -> (String) r.get("order_no"), r -> (String) r.get("biz_code")));
        assertThat(codes)
                .containsEntry("S-PHY", "self.vsmall.2c")
                .containsEntry("S-VOU", "voucher.self.vsmall.2c")
                .containsEntry("S-CRE", "credential.self.vsmall.2c")
                .containsEntry("S-SVC", "self.vsmall.2c")
                // s1024.vsmall.2c 及其子身份未登记，逐级回落到 vsmall.2c
                .containsEntry("S-OTHER-PHY", "vsmall.2c")
                .containsEntry("S-OTHER-VOU", "vsmall.2c");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM trade_order WHERE biz_code = ''")
                        .query(Integer.class)
                        .single())
                .isZero();
        // 回填不是业务变更：updated_at、version 不动
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM trade_order WHERE updated_at <> '2026-11-01 00:00:00' OR version <> 0")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void columnDefaultsToBlankForOldWritersAndIsIndexed() {
        // 迁移后、新版本上线前旧版本写入的行（不带 biz_code）得到空串而不是报错
        legacyOrder("S-N-1", 1, "PHYSICAL");
        assertThat(jdbc.sql("SELECT biz_code FROM trade_order WHERE order_no = 'S-N-1'")
                        .query(String.class)
                        .single())
                .isEmpty();
        jdbc.sql("DELETE FROM trade_order WHERE order_no = 'S-N-1'").update();
        assertThat(jdbc.sql("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics"
                                + " WHERE table_schema = DATABASE() AND table_name = 'trade_order'"
                                + " AND index_name = 'idx_biz_created'")
                        .query(String.class)
                        .single())
                .isEqualToIgnoringCase("biz_code,created_at");
    }
}
