package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxQuote;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxReverseLine;
import com.yuanyuan.channel.tax.application.TaxEngine;
import com.yuanyuan.channel.tax.application.TaxEngineException;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.LockCommand;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.QuoteMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 迭代 2 切片 2（计价与税）集成测试：MySQL + Redis + stripe-mock（固定版本，只验证请求被 Stripe OpenAPI 规范接受与响应解析，
 * 不访问真实 Stripe）。
 * <ul>
 *   <li>降级路径：功能开关 tax.stripe 关闭 → 按迁移种子的州基础税率估算、打标、州规定费用（CO 零售配送费）落在第一个子单；免税州为 0</li>
 *   <li>运行参数热调：改备用税率后（缓存失效）立即按新税率估算</li>
 *   <li>Stripe 路径：开关打开后计算请求被 stripe-mock 接受；stripe-mock 的固定响应与请求行不符 → 该分组降级（迭代 2 计划“stripe-mock 下税走降级”）</li>
 *   <li>commit / reverse 对 stripe-mock：落库、幂等、partial / full 冲回</li>
 *   <li>营销空实现：lock 幂等登记、release 写墓碑后 lock 拒绝、getUsage</li>
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TaxPromotionIntegrationTest {

    /** stripe-mock 固定版本（2026-10-01 发布）；支付切片共用同一镜像版本。 */
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    static {
        STRIPE_MOCK.start();
    }

    @DynamicPropertySource
    static void stripe(DynamicPropertyRegistry registry) {
        registry.add("shop.channel.tax.stripe.api-key", () -> "sk_test_123");
        registry.add(
                "shop.channel.tax.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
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

    static final TaxAddress DENVER = new TaxAddress("1 Main St", null, "Denver", "CO", "80202", "US");
    static final TaxAddress PORTLAND = new TaxAddress("2 Oak Ave", null, "Portland", "OR", "97201", "US");
    static final TaxAddress SAN_JUAN = new TaxAddress("1 Calle Sol", null, "San Juan", "PR", "00901", "US");
    static final TaxAddress HAGATNA = new TaxAddress("3 Marine Dr", null, "Hagatna", "GU", "96910", "US");
    static final TaxAddress CA_WH = new TaxAddress("10 Dock Rd", null, "Ontario", "CA", "91761", "US");
    static final TaxAddress NJ_WH = new TaxAddress("20 Pier St", null, "Edison", "NJ", "08817", "US");

    @Autowired
    TaxProvider tax;

    /** 税务引擎（平台 SPI 计划 M4：经运行时调用 tax-stripe 接入包；迁移前直接注入 StripeTaxClient）。 */
    @Autowired
    TaxEngine stripeClient;

    @Autowired
    PromotionCalcApi promotion;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate txTemplate;

    static TaxLine line(String ref, int qty, String amount) {
        return new TaxLine(ref, Quantity.of(qty), Money.usd(amount), null, "txcd_99999999");
    }

    static TaxRequest twoWarehouses(TaxAddress shipTo) {
        return new TaxRequest(
                "SUBMIT",
                "USD",
                shipTo,
                List.of(
                        new TaxGroup(
                                "1-CA",
                                CA_WH,
                                List.of(line("A", 1, "74.28"), line("B", 2, "27.86")),
                                Money.usd("6.50")),
                        new TaxGroup("1-NJ", NJ_WH, List.of(line("C", 3, "92.85")), Money.usd("4.49"))));
    }

    void setFlag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'tax.stripe'")
                .param(on)
                .update();
        flags.invalidate();
    }

    @Test
    @Order(1)
    void fallbackWithSeededRatesMarksEstimatedAndAddsRegulatoryFee() {
        setFlag(false);
        TaxQuote q = tax.quote(twoWarehouses(DENVER));
        assertThat(q.provider()).isEqualTo("FALLBACK");
        assertThat(q.estimated()).isTrue();
        GroupTax ca = q.groups().get(0);
        GroupTax nj = q.groups().get(1);
        // CO 州基础税率 2.90%：102.14 → 2.96（分到 A / B 为 2.15 / 0.81）；92.85 → 2.69；CO 运费不计税
        assertThat(ca.taxByLine())
                .containsExactly(Map.entry("A", Money.usd("2.15")), Map.entry("B", Money.usd("0.81")));
        assertThat(nj.taxByLine()).containsExactly(Map.entry("C", Money.usd("2.69")));
        assertThat(ca.freightTax()).isEqualTo(Money.zero());
        assertThat(ca.calculationId()).isNull();
        assertThat(ca.estimated()).isTrue();
        assertThat(ca.regulatoryFees()).containsExactly(Map.entry("CO_RETAIL_DELIVERY_FEE", Money.usd("0.29")));
        assertThat(nj.regulatoryFees()).isEmpty();

        // 可配送的属地也能降级估算（UAT 复核 #763）：PR 按 IVU 11.5%（102.14 → 11.75、92.85 → 10.68），GU 无销售税
        TaxQuote pr = tax.quote(twoWarehouses(SAN_JUAN));
        assertThat(pr.estimated()).isTrue();
        assertThat(pr.groups().get(0).taxByLine().values().stream().reduce(Money.zero(), Money::plus))
                .isEqualTo(Money.usd("11.75"));
        assertThat(pr.groups().get(1).taxByLine()).containsExactly(Map.entry("C", Money.usd("10.68")));
        assertThat(tax.quote(twoWarehouses(HAGATNA)).groups())
                .allSatisfy(g -> assertThat(g.taxByLine().values()).allMatch(Money::isZero));

        TaxQuote exempt = tax.quote(twoWarehouses(PORTLAND));
        assertThat(exempt.groups()).allSatisfy(g -> {
            assertThat(g.taxByLine().values()).allMatch(Money::isZero);
            assertThat(g.regulatoryFees()).isEmpty();
        });
    }

    @Test
    @Order(2)
    void hotAdjustedFallbackRateTakesEffect() {
        String rates = jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'tax.fallback.state-rates'")
                .query(String.class)
                .single();
        try {
            jdbc.sql("UPDATE sys_config SET config_value = ?, version = version + 1 WHERE config_key = ?")
                    .params(rates.replace("\"CO\":\"2.90\"", "\"CO\":\"4.00\""), "tax.fallback.state-rates")
                    .update();
            sysConfig.invalidate();
            TaxQuote q = tax.quote(twoWarehouses(DENVER));
            assertThat(q.groups().get(1).taxByLine()).containsEntry("C", Money.usd("3.71")); // 92.85 × 4%
        } finally {
            jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                    .params(rates, "tax.fallback.state-rates")
                    .update();
            sysConfig.invalidate();
        }
        // 降级被关闭：不估算，计价失败
        jdbc.sql("UPDATE sys_config SET config_value = 'false' WHERE config_key = 'tax.fallback.enabled'")
                .update();
        sysConfig.invalidate();
        try {
            assertThatThrownBy(() -> tax.quote(twoWarehouses(DENVER)))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        } finally {
            jdbc.sql("UPDATE sys_config SET config_value = 'true' WHERE config_key = 'tax.fallback.enabled'")
                    .update();
            sysConfig.invalidate();
        }
    }

    @Test
    @Order(3)
    void stripeMockAcceptsCalculationAndFixedResponseFallsBack() {
        TaxRequest request = twoWarehouses(DENVER);
        // 请求通过 stripe-mock 的 OpenAPI 校验（否则为 400），固定响应的行引用与请求不符 → 响应不一致
        assertThatThrownBy(
                        () -> stripeClient.calculate(request, request.groups().getFirst()))
                .isInstanceOfSatisfying(TaxEngineException.class, e -> {
                    assertThat(e.outage()).isFalse();
                    assertThat(e.reason()).isEqualTo("inconsistent_response");
                });
        setFlag(true);
        try {
            TaxQuote q = tax.quote(request);
            assertThat(q.estimated()).isTrue();
            assertThat(q.provider()).isEqualTo("FALLBACK");
            assertThat(q.groups().get(0).regulatoryFees()).containsKey("CO_RETAIL_DELIVERY_FEE");
        } finally {
            setFlag(false);
        }
    }

    @Test
    @Order(4)
    void commitIsIdempotentAndStoresTransactionLines() {
        tax.commit("taxcalc_mock_1", "S100");
        tax.commit("taxcalc_mock_1", "S100");
        Map<String, Object> row = jdbc.sql(
                        "SELECT status, provider_txn_id, line_items, shipping_amount FROM tax_transaction"
                                + " WHERE calculation_id = 'taxcalc_mock_1'")
                .query()
                .singleRow();
        assertThat(row.get("status")).isEqualTo("COMMITTED");
        assertThat((String) row.get("provider_txn_id")).startsWith("tax_");
        assertThat((String) row.get("line_items")).contains("Pepperoni Pizza").contains("14.99");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM tax_transaction WHERE order_no = 'S100'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    /** 调用方事务回滚时，已在 Stripe 建好的税务交易的本地记录仍在（单独提交，变更 iteration-5 #846）。 */
    @Test
    @Order(4)
    void commitRecordSurvivesTheCallersRollback() {
        txTemplate.executeWithoutResult(status -> {
            tax.commit("taxcalc_mock_rb", "S150");
            status.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT status FROM tax_transaction WHERE calculation_id = 'taxcalc_mock_rb'")
                        .query(String.class)
                        .single())
                .isEqualTo("COMMITTED");
    }

    @Test
    @Order(5)
    void reversePartialThenFullAndIdempotent() {
        // stripe-mock 的固定交易行引用为 "Pepperoni Pizza"（14.99，税 1.48），运费 3.00
        tax.reverse(
                "S100", "R100", List.of(new TaxReverseLine("Pepperoni Pizza", Money.usd("5.00"), Money.usd("0.50"))));
        tax.reverse(
                "S100", "R100", List.of(new TaxReverseLine("Pepperoni Pizza", Money.usd("5.00"), Money.usd("0.50"))));
        Map<String, Object> partial = jdbc.sql("SELECT mode, status, provider_reversal_id, tax_amount FROM tax_reversal"
                        + " WHERE refund_no = 'R100'")
                .query()
                .singleRow();
        assertThat(partial.get("mode")).isEqualTo("PARTIAL");
        assertThat(partial.get("status")).isEqualTo("COMPLETED");
        assertThat((String) partial.get("provider_reversal_id")).startsWith("tax_");

        tax.commit("taxcalc_mock_2", "S200");
        tax.reverse(
                "S200",
                "R200",
                List.of(
                        new TaxReverseLine("Pepperoni Pizza", Money.usd("14.99"), Money.usd("1.48")),
                        new TaxReverseLine("SHIPPING:S200", Money.usd("3.00"), Money.zero())));
        assertThat(jdbc.sql("SELECT mode FROM tax_reversal WHERE refund_no = 'R200'")
                        .query(String.class)
                        .single())
                .isEqualTo("FULL");

        assertThatThrownBy(() -> tax.reverse(
                        "S200", "R201", List.of(new TaxReverseLine("no-such-line", Money.usd("1.00"), Money.zero()))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_REVERSE_INVALID.code()));
        // 未提交的子单：抛不可用，由调用方重试
        assertThatThrownBy(() -> tax.reverse("S999", "R999", List.of()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
    }

    @Test
    @Order(6)
    void promotionNoopLockReleaseAndUsage() {
        QuoteRequest req = new QuoteRequest(
                QuoteMode.SUBMIT,
                42L,
                "USD",
                Instant.now(),
                List.of(),
                List.of(),
                null,
                "WELCOME10",
                null,
                null,
                Set.of());
        assertThat(promotion.quote(req).promoCode().valid()).isFalse();

        assertThat(promotion.getUsage("P-1").status()).isEqualTo("NONE");
        promotion.lock(new LockCommand("P-1", req, Money.zero()));
        promotion.lock(new LockCommand("P-1", req, Money.zero()));
        assertThat(promotion.getUsage("P-1").status()).isEqualTo("LOCKED");
        promotion.markUsed("P-1");
        promotion.markUsed("P-1");
        assertThat(promotion.getUsage("P-1").status()).isEqualTo("USED");

        // 空回滚：未锁定也写墓碑，之后同父单号的 lock 拒绝
        promotion.release("P-2");
        assertThat(promotion.getUsage("P-2").aborted()).isTrue();
        assertThatThrownBy(() -> promotion.lock(new LockCommand("P-2", req, Money.zero())))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_ORDER_ABORTED.code()));
        promotion.release("P-2");
        assertThat(promotion.getUsage("P-2").status()).isEqualTo("RELEASED");
    }
}
