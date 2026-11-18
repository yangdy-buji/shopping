package com.yuanyuan.spi.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxQuote;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 税迁成接入包后的整条链路（平台 SPI 计划 M4 验收）：MySQL + Redis + stripe-mock v0.206.0，接入包 {@code tax-stripe} 从正式产物 zip
 * 解压的包目录（{@code target/payment-plugins}）加载，经运行时调用。
 *
 * <ul>
 *   <li>包从 zip 加载、ACTIVE，熔断 {@code stripe-tax} 启动即注册（告警指标连续）
 *   <li>税务服务不可用（stripe-mock 暂停）时照样按备用税率收单：估算、provider FALLBACK、PR 属地 11.5%、{@code shop_tax_fallback{stripe_enabled=true}} 计数
 *   <li>备用税率被关闭时报 CHANNEL_TAX_UNAVAILABLE（与 gap_flows.py 的税务场景一致）
 *   <li>后台停用包（R6）后计价走平台默认实现、不再调包，提交报不可用由事件重试；重新启用后提交经包完成
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TaxEngineIntegrationTest {

    static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>("stripe/stripe-mock:v0.206.0")
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort());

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
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    static final TaxAddress DENVER = new TaxAddress("1 Main St", null, "Denver", "CO", "80202", "US");
    static final TaxAddress SAN_JUAN = new TaxAddress("1 Calle Sol", null, "San Juan", "PR", "00901", "US");
    static final TaxAddress CA_WH = new TaxAddress("10 Dock Rd", null, "Ontario", "CA", "91761", "US");

    @Autowired
    TaxProvider tax;

    @Autowired
    SpiInvoker spi;

    @Autowired
    SpiPackageStateApi packageStates;

    @Autowired
    SpiPackageStates runtimeStates;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    MeterRegistry meters;

    @Autowired
    JdbcClient jdbc;

    static TaxRequest request(TaxAddress shipTo) {
        return new TaxRequest(
                "SUBMIT",
                "USD",
                shipTo,
                List.of(new TaxGroup(
                        "1-CA",
                        CA_WH,
                        List.of(
                                new TaxLine("A", Quantity.of(1), Money.usd("74.28"), null, "txcd_99999999"),
                                new TaxLine("B", Quantity.of(2), Money.usd("27.86"), null, "txcd_99999999")),
                        Money.usd("6.50"))));
    }

    void setFlag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'tax.stripe'")
                .param(on)
                .update();
        flags.invalidate();
    }

    void setFallbackEnabled(boolean on) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = 'tax.fallback.enabled'")
                .param(String.valueOf(on))
                .update();
        sysConfig.invalidate();
    }

    double fallbackCount(boolean stripeEnabled) {
        var c = meters.find("shop_tax_fallback")
                .tag("stripe_enabled", String.valueOf(stripeEnabled))
                .counter();
        return c == null ? 0 : c.count();
    }

    double packageCalls() {
        return meters.find("shop.spi.calls").tag("plugin", "tax-stripe").counters().stream()
                .mapToDouble(c -> c.count())
                .sum();
    }

    static void pauseStripeMock(boolean pause) {
        var docker = DockerClientFactory.instance().client();
        if (pause) {
            docker.pauseContainerCmd(STRIPE_MOCK.getContainerId()).exec();
        } else {
            docker.unpauseContainerCmd(STRIPE_MOCK.getContainerId()).exec();
        }
    }

    /** 关掉计价冷却（iteration-5 #751）：每个用例都真的走到引擎（或包不可用）这一步，而不是被上一个用例的故障冷却挡掉。 */
    @org.junit.jupiter.api.BeforeAll
    void noCooldown() {
        jdbc.sql("UPDATE sys_config SET config_value = '0' WHERE config_key = 'tax.stripe.failure-cooldown'")
                .update();
        sysConfig.invalidate();
    }

    @Test
    @Order(1)
    void packageIsLoadedFromItsZipAndTheBreakerIsRegisteredUpFront() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("tax-stripe"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.critical()).isFalse();
                });
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "stripe-tax")
                        .gauge()
                        .value())
                .isZero();
        // 经包调到 stripe-mock：固定响应的行对不上 → 降级（与 TaxPromotionIntegrationTest 同），但包确实被调用了
        setFlag(true);
        try {
            double before = packageCalls();
            assertThat(tax.quote(request(DENVER)).provider()).isEqualTo("FALLBACK");
            assertThat(packageCalls()).isGreaterThan(before);
        } finally {
            setFlag(false);
        }
    }

    @Test
    @Order(3)
    void pluginDownStillCollectsWithFallback() {
        setFlag(true);
        pauseStripeMock(true);
        try {
            double before = fallbackCount(true);
            TaxQuote q = tax.quote(request(SAN_JUAN));
            assertThat(q.estimated()).isTrue();
            assertThat(q.provider()).isEqualTo("FALLBACK");
            assertThat(q.groups().getFirst().calculationId()).isNull();
            // PR 属地按 IVU 11.5%：74.28 + 27.86 = 102.14 → 11.75
            assertThat(q.groups().getFirst().taxByLine().values().stream().reduce(Money.zero(), Money::plus))
                    .isEqualTo(Money.usd("11.75"));
            assertThat(fallbackCount(true)).isEqualTo(before + 1);
        } finally {
            pauseStripeMock(false);
            setFlag(false);
        }
    }

    @Test
    @Order(4)
    void fallbackDisabledRejects() {
        setFlag(true);
        setFallbackEnabled(false);
        pauseStripeMock(true);
        try {
            assertThatThrownBy(() -> tax.quote(request(DENVER)))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        } finally {
            pauseStripeMock(false);
            setFallbackEnabled(true);
            setFlag(false);
        }
    }

    @Test
    @Order(2)
    void pluginDisabledUsesPlatformDefault() {
        setFlag(true);
        packageStates.setDisabled("tax-stripe", true, 1L);
        runtimeStates.reconcile();
        try {
            assertThat(spi.packages())
                    .filteredOn(p -> p.code().equals("tax-stripe"))
                    .singleElement()
                    .extracting(PackageStatus::state)
                    .isEqualTo(PackageStatus.State.DISABLED);
            double calls = packageCalls();
            TaxQuote q = tax.quote(request(SAN_JUAN));
            assertThat(q.provider()).isEqualTo("FALLBACK");
            assertThat(q.groups().getFirst().taxByLine().values().stream().reduce(Money.zero(), Money::plus))
                    .isEqualTo(Money.usd("11.75"));
            assertThat(packageCalls()).as("disabled package is not called").isEqualTo(calls);
            // 提交不能降级：报不可用，由事件发布登记重试
            assertThatThrownBy(() -> tax.commit("taxcalc_m4_1", "S-M4-1"))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        } finally {
            packageStates.setDisabled("tax-stripe", false, 1L);
            runtimeStates.reconcile();
            setFlag(false);
        }
        // 重新启用后同一笔提交经包完成（stripe-mock 接受）
        tax.commit("taxcalc_m4_1", "S-M4-1");
        assertThat(jdbc.sql("SELECT status FROM tax_transaction WHERE calculation_id = 'taxcalc_m4_1'")
                        .query(String.class)
                        .single())
                .isEqualTo("COMMITTED");
    }
}
