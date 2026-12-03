package com.yuanyuan.cnsite;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.OpenSearchTestContainer;
import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.app.site.SiteIdentityCheck;
import com.yuanyuan.app.site.SiteInitService;
import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.BizIdentityView;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import com.yuanyuan.user.api.BuyerApi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 中国站整链（中国站设计 §5.2–§5.5，变更 cn-#19、cn-#23–#25）：profile {@code cn} 下站点参数、站点初始化、启动校验、买家 Host 校验、
 * 北京时间业务日与中国地址保存。
 *
 * <p>站点参数（币种、时区、国家、站点身份）是进程级只写一次的值，所以本类只在 app 的 surefire 执行 {@code cn-site-test}（单独的 JVM，系统属性
 * {@code shop.test.cn-site=true}）里运行；默认执行里跳过。上下文同时带 {@code site-init}：启动校验不执行，命令在上下文启动时跑一次且不退出进程，
 * 测试再校验，等价于部署顺序 migrate → site-init → web。下单的 {@code biz_code} 以 {@code .vsshop.2c} 结尾要等中国站
 * 支付、物流、税接入包（C3），见计划。
 */
@EnabledIfSystemProperty(named = "shop.test.cn-site", matches = "true")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "spring.main.web-application-type=servlet",
            "shop.site-init.exit=false",
            "shop.site.hosts=www.vsshop.cn,localhost",
            "shop.site-init.sys-config[site.icp-no]=浙ICP备2026000000号-1"
        })
@ActiveProfiles({"web", "test", "cn", "site-init"})
class CnSiteIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.emptyDatabase();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        static org.springframework.test.context.DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }
    }

    @Autowired
    SiteInitService siteInit;

    @Autowired
    BizIdentityApi identities;

    @Autowired
    ConfigAdminApi config;

    @Autowired
    BizConfigRegistry spiBizConfig;

    @Autowired
    SpiConnections connections;

    @Autowired
    Environment environment;

    @Autowired
    BuyerApi buyers;

    @Autowired
    JdbcClient jdbc;

    @LocalServerPort
    int port;

    @Test
    void cnSiteInitializesChecksHostsCutsDaysAndSavesChineseAddresses() throws Exception {
        // 站点参数（§5.1、§5.2、§5.3、§5.5）
        assertThat(SiteIdentity.code()).isEqualTo("vsshop.2c");
        assertThat(SiteContext.currencyCode()).isEqualTo("CNY");
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        assertThat(SiteContext.country()).isEqualTo("CN");
        assertThat(environment.resolvePlaceholders("${shop.site.business-zone}"))
                .isEqualTo("Asia/Shanghai");

        // 站点初始化：上下文启动时 site-init 命令已跑过一次（不退出进程），中国站子树启用、美国站与 B2B 子树停用
        Map<String, String> status =
                identities.list().stream().collect(Collectors.toMap(BizIdentityView::code, BizIdentityView::status));
        assertThat(status).containsKeys("vsshop.2c", "self.vsshop.2c", "vsmall.2c", "2b");
        status.forEach((code, s) -> {
            if (code.equals("2c") || code.endsWith("vsshop.2c")) {
                assertThat(s).as(code).isEqualTo("ACTIVE");
            } else {
                assertThat(s).as(code).isEqualTo("DISABLED");
            }
        });
        // 幂等：再跑一次没有变更
        assertThat(siteInit.run()).isEmpty();
        assertThat(config.listFlags())
                .filteredOn(f -> f.key().startsWith("b2b.") || f.key().startsWith("chat."))
                .allMatch(f -> !f.enabled());

        // 启动校验：中国站子树每个身份都绑定了支付、物流、税；美国站与 B2B 身份不看
        assertThat(violations()).isEmpty();

        // 买家接口 Host 校验（§5.3 第 2 条）
        HttpClient http = HttpClient.newHttpClient();
        assertThat(get(http, "localhost").statusCode()).isEqualTo(200);
        HttpResponse<String> wrong = get(http, "www.vsmall.cc");
        assertThat(wrong.statusCode()).isEqualTo(421);
        assertThat(wrong.body()).contains("COMMON_SITE_HOST_UNKNOWN");

        // 站点设置接口（§5.10，cn-#26）：站点参数与 site-init 写入的备案号
        HttpResponse<String> settings = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/site/settings"))
                        .header("X-Forwarded-Host", "localhost")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(settings.statusCode()).isEqualTo(200);
        assertThat(settings.body())
                .contains("\"currency\":\"CNY\"")
                .contains("\"locale\":\"zh-CN\"")
                .contains("\"businessZone\":\"Asia/Shanghai\"")
                .contains("\"country\":\"CN\"")
                .contains("\"icpNo\":\"浙ICP备2026000000号-1\"");

        // 北京时间业务日：UTC 12-02 16:30 在洛杉矶仍是 12-02，在北京已是 12-03
        assertThat(LocalDate.ofInstant(Instant.parse("2026-12-02T16:30:00Z"), SiteContext.businessZone()))
                .isEqualTo(LocalDate.of(2026, 12, 3));

        // 中国地址（§5.5）：行政区划数据待种入，这里放夹具行
        jdbc.sql("""
                        INSERT INTO geo_region (code, name, level, parent_code, sort_order, enabled, created_at, updated_at) VALUES
                          ('330000', '浙江省', 1, NULL, 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
                          ('330100', '杭州市', 2, '330000', 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
                          ('330106', '西湖区', 3, '330100', 1, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                        """).update();
        BuyerApi.AddressView saved = buyers.saveAddress(
                990_001L,
                new BuyerApi.SaveAddressCommand(
                        null,
                        new BuyerApi.Address(
                                "张三", "+86 138-0013-8000", "CN", "x", "x", "文三路 1 号", null, null, null, "330106"),
                        false,
                        true,
                        null));
        assertThat(saved.address().region()).isEqualTo("浙江省");
        assertThat(saved.address().city()).isEqualTo("杭州市");
        assertThat(saved.address().district()).isEqualTo("西湖区");
        assertThat(saved.address().phone()).isEqualTo("13800138000");
        BuyerApi.AddressSnapshot snapshot = buyers.addressForOrder(990_001L, saved.id());
        assertThat(snapshot.address().regionCode()).isEqualTo("330106");
        assertThat(snapshot.normalizedHash()).isNotBlank();
    }

    private List<String> violations() {
        List<SiteIdentityCheck.Identity> registered = identities.list().stream()
                .map(v -> new SiteIdentityCheck.Identity(v.code(), v.active()))
                .toList();
        return SiteIdentityCheck.violations(
                environment.getProperty("shop.biz.site-identity"),
                SiteIdentity.code(),
                registered,
                spiBizConfig.current(),
                connections);
    }

    private HttpResponse<String> get(HttpClient http, String host) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/buyer/v1/geo/regions?parent="))
                .header("X-Forwarded-Host", host)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
