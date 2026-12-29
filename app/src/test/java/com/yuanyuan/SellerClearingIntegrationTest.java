package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.OrderPaid.AmountDetailBrief;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 第三方商家的清分与记账跑在真实数据库上（资金与结算 §3、§5 的 109.59 示例；多商家，变更 iteration-5 #1063）：扣点规则按优先级取、
 * 付款 → 签收 → 退款后，两个商家的待结算余额各自等于自己的清分合计，互不影响。金额细节见模块测试 SellerSettlementFlowTest。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"worker", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SellerClearingIntegrationTest {

    static final long MARKET = 8101L;
    static final long SUPPLIER = 8102L;
    static final long CATEGORY = 8800L;
    static final Instant AT = Instant.now().truncatedTo(ChronoUnit.SECONDS);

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
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @BeforeAll
    void rules() {
        rule(1, "PLATFORM", 0, "0.1000", "ACTIVE");
        rule(2, "CATEGORY", CATEGORY, "0.0500", "ACTIVE");
        rule(3, "SELLER", SUPPLIER, "0.2000", "ACTIVE");
        rule(4, "OFFER", 101, "0.9000", "RETIRED");
    }

    void rule(long id, String scope, long scopeId, String rate, String status) {
        jdbc.sql(
                        "INSERT INTO commission_rule (id, scope_type, scope_id, rate, effective_from, status, created_by, created_at)"
                                + " VALUES (?, ?, ?, ?, '2020-01-01', ?, 0, '2020-01-01')")
                .params(id, scope, scopeId, new BigDecimal(rate), status)
                .update();
    }

    void publish(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    static AmountDetailBrief d(Long item, String component, String bearer, String amount) {
        return new AmountDetailBrief(item, component, "", bearer, null, Money.usd(amount));
    }

    static OrderPaid paid(String orderNo, long seller, CooperationMode mode, Long categoryId) {
        Money zero = Money.zero();
        OrderLineBrief line = new OrderLineBrief(
                orderNo,
                1L,
                "GOODS",
                null,
                101L,
                201L,
                "Filter",
                null,
                new Quantity(new BigDecimal("2")),
                Money.usd("50.00"),
                Money.usd("103.00"),
                Map.of(),
                Map.of(),
                Money.usd("100.00"),
                categoryId);
        return new OrderPaid(
                "paid-" + orderNo,
                orderNo,
                AT,
                "P" + orderNo,
                1,
                42L,
                seller,
                FulfillmentType.values()[0],
                "PAY" + orderNo,
                "ch_1",
                Money.usd("113.00"),
                AT,
                List.of(
                        d(1L, "ITEM_PRICE", null, "100.00"),
                        d(1L, "COUPON", "PLATFORM", "-5.00"),
                        d(1L, "TAX", null, "8.00"),
                        d(null, "FREIGHT", null, "10.00")),
                List.of(line),
                zero,
                zero,
                zero,
                zero,
                zero,
                false,
                false,
                false,
                0,
                false,
                mode,
                "self.vsmall.2c");
    }

    static AftersaleRefunded refund(String orderNo, long seller) {
        Money zero = Money.zero();
        return new AftersaleRefunded(
                "refund-" + orderNo,
                "A" + orderNo,
                AT,
                "A" + orderNo,
                orderNo,
                "P" + orderNo,
                42L,
                seller,
                "R" + orderNo,
                Money.usd("51.50"),
                zero,
                zero,
                List.of(),
                zero,
                zero,
                zero,
                "SELLER",
                true,
                List.of(new RefundedItem(
                        1L,
                        101L,
                        201L,
                        "GOODS",
                        new Quantity(BigDecimal.ONE),
                        Money.usd("51.50"),
                        true,
                        List.of(
                                new RefundSplitBrief(1L, "ITEM_PRICE", "", null, Money.usd("50.00")),
                                new RefundSplitBrief(1L, "COUPON", "", "PLATFORM", Money.usd("-2.50")),
                                new RefundSplitBrief(1L, "TAX", "", null, Money.usd("4.00"))))),
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    BigDecimal entrySum(long seller) {
        return jdbc.sql("SELECT COALESCE(SUM(seller_amount), 0) FROM settle_entry WHERE seller_id = ?")
                .param(seller)
                .query(BigDecimal.class)
                .single();
    }

    BigDecimal credit(String account) {
        return jdbc.sql("SELECT COALESCE(SUM(IF(direction = 'C', amount, -amount)), 0) FROM ledger_posting"
                        + " WHERE account_code = ?")
                .param(account)
                .query(BigDecimal.class)
                .single();
    }

    long count(String orderNo, String type) {
        return jdbc.sql("SELECT COUNT(*) FROM settle_entry WHERE order_no = ? AND entry_type = ?")
                .params(orderNo, type)
                .query(Long.class)
                .single();
    }

    void awaitEntries(String orderNo, String type, long expected) {
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(count(orderNo, type)).isEqualTo(expected));
    }

    @Test
    void eachSellerIsClearedSeparatelyAndTheLedgerAgrees() {
        // 平台入驻：商品行按类目 5%，运费没有类目、按平台默认 10%
        publish(paid("SCL1", MARKET, CooperationMode.MARKETPLACE, CATEGORY));
        // 联营：商家级 20% 盖过类目
        publish(paid("SCL2", SUPPLIER, CooperationMode.CONSIGNMENT, CATEGORY));
        awaitEntries("SCL1", "SALE", 2);
        awaitEntries("SCL2", "SALE", 2);
        assertThat(entrySum(MARKET)).isEqualByComparingTo("104.00");
        assertThat(entrySum(SUPPLIER)).isEqualByComparingTo("88.00");
        assertThat(credit("SELLER_PENDING:" + MARKET)).isEqualByComparingTo("104.00");
        assertThat(credit("SELLER_PENDING:" + SUPPLIER)).isEqualByComparingTo("0");

        publish(new OrderShipped(
                "ship-SCL2",
                "SCL2",
                AT,
                "SCL2",
                "PSCL2",
                42L,
                SUPPLIER,
                List.of("D1"),
                AT,
                true,
                DeliveryBy.PLATFORM,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () -> assertThat(credit("SELLER_PENDING:" + SUPPLIER)).isEqualByComparingTo("88.00"));
        assertThat(credit("CONSIGNMENT_COGS")).isEqualByComparingTo("-88.00");

        publish(new OrderDelivered("del-SCL1", "SCL1", AT, "SCL1", "PSCL1", 42L, MARKET, AT, "self.vsmall.2c", null));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM settle_entry WHERE order_no = 'SCL1' AND settle_at IS NOT NULL")
                                .query(Long.class)
                                .single())
                        .isEqualTo(2));

        publish(refund("SCL1", MARKET));
        publish(refund("SCL2", SUPPLIER));
        awaitEntries("SCL1", "REFUND", 1);
        awaitEntries("SCL2", "REFUND", 1);
        // 50.00 − 佣金 2.50；50.00 − 扣点 10.00
        for (long seller : List.of(MARKET, SUPPLIER)) {
            assertThat(credit("SELLER_PENDING:" + seller)).isEqualByComparingTo(entrySum(seller));
        }
        assertThat(entrySum(MARKET)).isEqualByComparingTo("56.50");
        assertThat(entrySum(SUPPLIER)).isEqualByComparingTo("48.00");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM settle_entry WHERE order_no = 'SCL1' AND settle_at IS NULL")
                        .query(Long.class)
                        .single())
                .isZero();
    }
}
