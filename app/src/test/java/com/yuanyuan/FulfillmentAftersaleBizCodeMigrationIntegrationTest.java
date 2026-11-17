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
 * 迁移 V202612229030（fulfillment_order、delivery_order.biz_code）与 V202612229040（aftersale_order.biz_code）
 * （平台 SPI 计划 A5，变更 platform-spi #31、#33）：先迁到 A3 的版本、按旧表结构写入存量单据，再迁到最新，断言回填与交易
 * V202612229010 的规则一致（履约单、售后单按 seller_id + fulfillment_type；发货单取所属履约单，找不到按卖家）、没有空 biz_code、
 * updated_at 与 version 不变、索引存在。独立 MySQL 与 Flyway，不经应用上下文。
 */
class FulfillmentAftersaleBizCodeMigrationIntegrationTest {

    static MySQLContainer mysql = new MySQLContainer("mysql:8.4").withDatabaseName("shop");
    static HikariDataSource ds;
    static JdbcClient jdbc;
    static final AtomicLong IDS = new AtomicLong(1000);
    static final String T0 = "2026-11-01 00:00:00";

    @BeforeAll
    static void start() {
        mysql.start();
        ds = new HikariDataSource();
        ds.setJdbcUrl(mysql.getJdbcUrl());
        ds.setUsername(mysql.getUsername());
        ds.setPassword(mysql.getPassword());
        jdbc = JdbcClient.create(ds);
        flyway("202612229010").migrate();
        fulfillmentOrder("FO-PHY", "S-PHY", 1, "PHYSICAL");
        fulfillmentOrder("FO-SVC", "S-PHY", 1, "SERVICE_APPOINTMENT");
        fulfillmentOrder("FO-VOU", "S-VOU", 1, "VOUCHER");
        fulfillmentOrder("FO-CRE", "S-CRE", 1, "CREDENTIAL");
        fulfillmentOrder("FO-OTHER", "S-OTHER", 1024, "PHYSICAL");
        delivery("DL-PHY", "FO-PHY", "S-PHY", 1, "NORMAL");
        delivery("DL-PHY-RESHIP", "FO-PHY", "S-PHY", 1, "RESHIP");
        delivery("DL-OTHER", "FO-OTHER", "S-OTHER", 1024, "NORMAL");
        // 找不到履约单的发货单（理论上没有）：按卖家推算
        delivery("DL-ORPHAN", "FO-MISSING", "S-ORPHAN", 1, "NORMAL");
        delivery("DL-ORPHAN-OTHER", "FO-MISSING-2", "S-ORPHAN-2", 1024, "NORMAL");
        aftersale("AS-PHY", "S-PHY", 1, "PHYSICAL");
        aftersale("AS-SVC", "S-SVC", 1, "SERVICE_APPOINTMENT");
        aftersale("AS-VOU", "S-VOU", 1, "VOUCHER");
        aftersale("AS-CRE", "S-CRE", 1, "CREDENTIAL");
        aftersale("AS-OTHER", "S-OTHER", 1024, "VOUCHER");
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

    private static void fulfillmentOrder(String no, String orderNo, long sellerId, String type) {
        jdbc.sql(
                        "INSERT INTO fulfillment_order (id, fulfillment_no, order_no, parent_order_no, seller_id, buyer_id,"
                                + " fulfillment_type, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 7, ?, 'IN_PROGRESS', ?, ?)")
                .params(IDS.incrementAndGet(), no, orderNo, "P" + orderNo, sellerId, type, T0, T0)
                .update();
    }

    private static void delivery(String no, String fulfillmentNo, String orderNo, long sellerId, String type) {
        jdbc.sql("INSERT INTO delivery_order (id, delivery_no, fulfillment_no, order_no, parent_order_no, seller_id,"
                        + " buyer_id, warehouse_id, delivery_type, status, receiver_snapshot, receiver_zip, receiver_state,"
                        + " promised_ship_by, current_ship_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 7, 1, ?,"
                        + " 'PENDING_LABEL', X'00', '94110', 'CA', ?, ?, ?, ?)")
                .params(
                        IDS.incrementAndGet(),
                        no,
                        fulfillmentNo,
                        orderNo,
                        "P" + orderNo,
                        sellerId,
                        type,
                        T0,
                        T0,
                        T0,
                        T0)
                .update();
    }

    private static void aftersale(String no, String orderNo, long sellerId, String type) {
        jdbc.sql("INSERT INTO aftersale_order (id, aftersale_no, order_no, parent_order_no, pay_no, user_id, seller_id,"
                        + " initiator, type, fulfillment_type, reason_code, responsibility, apply_amount, status, created_at,"
                        + " updated_at) VALUES (?, ?, ?, ?, 'PAY1', 7, ?, 'BUYER', 'REFUND_ONLY_UNSHIPPED', ?, 'CHANGED_MIND',"
                        + " 'BUYER', 10.00, 'REFUNDED', ?, ?)")
                .params(IDS.incrementAndGet(), no, orderNo, "P" + orderNo, sellerId, type, T0, T0)
                .update();
    }

    private static Map<String, String> codes(String table, String key) {
        return jdbc.sql("SELECT " + key + ", biz_code FROM " + table).query().listOfRows().stream()
                .collect(Collectors.toMap(r -> (String) r.get(key), r -> (String) r.get("biz_code")));
    }

    @Test
    void fulfillmentOrdersFollowTheTradeRules() {
        assertThat(codes("fulfillment_order", "fulfillment_no"))
                .containsEntry("FO-PHY", "self.vsmall.2c")
                .containsEntry("FO-SVC", "self.vsmall.2c")
                .containsEntry("FO-VOU", "voucher.self.vsmall.2c")
                .containsEntry("FO-CRE", "credential.self.vsmall.2c")
                .containsEntry("FO-OTHER", "vsmall.2c");
    }

    @Test
    void deliveriesTakeTheirFulfillmentOrderAndFallBackToTheSeller() {
        assertThat(codes("delivery_order", "delivery_no"))
                .containsEntry("DL-PHY", "self.vsmall.2c")
                .containsEntry("DL-PHY-RESHIP", "self.vsmall.2c")
                .containsEntry("DL-OTHER", "vsmall.2c")
                .containsEntry("DL-ORPHAN", "self.vsmall.2c")
                .containsEntry("DL-ORPHAN-OTHER", "vsmall.2c");
    }

    @Test
    void aftersaleOrdersFollowTheTradeRules() {
        assertThat(codes("aftersale_order", "aftersale_no"))
                .containsEntry("AS-PHY", "self.vsmall.2c")
                .containsEntry("AS-SVC", "self.vsmall.2c")
                .containsEntry("AS-VOU", "voucher.self.vsmall.2c")
                .containsEntry("AS-CRE", "credential.self.vsmall.2c")
                .containsEntry("AS-OTHER", "vsmall.2c");
    }

    @Test
    void noBlankRemainsAndBackfillIsNotABusinessChange() {
        for (String table : new String[] {"fulfillment_order", "delivery_order", "aftersale_order"}) {
            assertThat(jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE biz_code = ''")
                            .query(Integer.class)
                            .single())
                    .as(table)
                    .isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE updated_at <> ? OR version <> 0")
                            .param(T0)
                            .query(Integer.class)
                            .single())
                    .as(table)
                    .isZero();
            assertThat(jdbc.sql(
                                    "SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics"
                                            + " WHERE table_schema = DATABASE() AND table_name = ? AND index_name = 'idx_biz_created'")
                            .param(table)
                            .query(String.class)
                            .single())
                    .as(table)
                    .isEqualToIgnoringCase("biz_code,created_at");
        }
    }

    @Test
    void columnDefaultsToBlankForOldWriters() {
        // 迁移后、新版本上线前旧版本写入的行（不带 biz_code）得到空串而不是报错
        fulfillmentOrder("FO-NEW", "S-NEW", 1, "PHYSICAL");
        assertThat(codes("fulfillment_order", "fulfillment_no")).containsEntry("FO-NEW", "");
        jdbc.sql("DELETE FROM fulfillment_order WHERE fulfillment_no = 'FO-NEW'")
                .update();
    }
}
