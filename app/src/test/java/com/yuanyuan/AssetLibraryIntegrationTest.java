package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetFilter;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.LicenseChange;
import com.yuanyuan.agent.api.AssetApi.SetLicenseCommand;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckRequest;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.ContentGuardApi.Violation;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.agent.domain.ContentRedLines;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.product.api.ComplianceRulesApi;
import com.yuanyuan.product.api.ComplianceRulesApi.RuleSetContent;
import com.yuanyuan.product.api.ComplianceRulesApi.WordRule;
import com.yuanyuan.product.application.listing.ComplianceRuleBook;
import com.yuanyuan.product.domain.listing.ContentRules;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SupplierAdminApi;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 公共素材库与内容红线检查（平台 SPI 计划 G1，设计变更 platform-spi #700–#719），MySQL + Redis：
 *
 * <ul>
 *   <li>{@code seededRedLinesEqualTheBuiltin}：迁移以已发布版本为底发布新版本，CONTENT_REDLINE 规则与 agent 内置逐条相同，第 1 版 SUPERSEDED；
 *   <li>{@code bannedWordBlockedWithReason}（主计划验收）：含 FDA approved 的文案不通过，违规码 CERT_CLAIM，说明为资源 key 的文案；开关关闭时只查违禁词与功效宣称；
 *   <li>{@code supplierImportRegistersAssets}：货源登记带 3 张图 → SourceProductImported → 素材库 3 行、缺省只许站内，重复导入不重复；
 *   <li>{@code unlicensedImageNotUsableForSocial}（主计划验收）：只许站内的图不能用于社媒（原因与说明），授权加上社媒后可用；开关关闭时一律不可用；
 *   <li>{@code revokeListsAffectedUsages}：撤销或收窄授权返回受影响的引用；
 *   <li>{@code redLinesFallBackToBuiltinWhenRuleBookHasNone}：运营发布的新版本删掉全部 CONTENT_REDLINE 后用内置兜底。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AssetLibraryIntegrationTest {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final long ALICE = 901L;
    static final long BOB = 902L;

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }
    }

    @Autowired
    AssetApi assets;

    @Autowired
    ContentGuardApi guard;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    SupplierAdminApi suppliers;

    @Autowired
    ComplianceRulesApi rules;

    @Autowired
    ComplianceRuleBook ruleBook;

    @Autowired
    ShopMessages messages;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    private long supplier;

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    long supplier() {
        if (supplier == 0) {
            supplier = suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                    "G1" + (System.nanoTime() % 100000),
                    "G1 image supplier",
                    "manual",
                    Set.of("DROPSHIP_TO_CONSUMER"),
                    "OFFLINE",
                    "US",
                    null,
                    3,
                    null,
                    1L));
        }
        return supplier;
    }

    SourceCatalogApi.SourceProductView importWithImages(String extProductId, long supplierId, List<String> images) {
        return catalog.importProduct(new ImportSourceProductCommand(
                supplierId,
                extProductId,
                "Desk lamp " + extProductId,
                null,
                Map.of(),
                List.of(new VariantInput(
                        extProductId + "-V1", "SKU-" + extProductId, Map.of(), 500, null, null, Money.usd("7.50"))),
                1L,
                images));
    }

    List<AssetView> assetsOf(long supplierId) {
        return assets.list(new AssetFilter(AssetApi.SOURCE_SUPPLIER_PREFIX + supplierId, null, null, null, 1, 100))
                .items();
    }

    @Test
    @Order(1)
    void seededRedLinesEqualTheBuiltin() throws Exception {
        String json = jdbc.sql("SELECT content FROM compliance_rule_set WHERE status = 'PUBLISHED'")
                .query(String.class)
                .single();
        RuleSetContent published = JSON.readValue(json, RuleSetContent.class);
        List<WordRule> redLines = published.rules().stream()
                .filter(r -> "CONTENT_REDLINE".equals(r.kind()))
                .toList();
        assertThat(redLines)
                .extracting(WordRule::code, WordRule::pattern, WordRule::matchType)
                .containsExactlyElementsOf(ContentRedLines.builtin().stream()
                        .map(r -> org.assertj.core.groups.Tuple.tuple(r.code(), r.pattern(), "REGEX"))
                        .toList());
        // 其余规则原样保留（第 1 版 = 内置词表）
        assertThat(published.rules().stream()
                        .filter(r -> !"CONTENT_REDLINE".equals(r.kind()))
                        .toList())
                .isEqualTo(ContentRules.builtinContent().rules());
        assertThat(rules.listRuleSets().stream()
                        .filter(r -> r.ruleVersion() == 1)
                        .findFirst()
                        .orElseThrow()
                        .status())
                .isEqualTo("SUPERSEDED");
        ruleBook.invalidate();
        assertThat(ruleBook.currentVersion()).isEqualTo(2);
    }

    @Test
    @Order(2)
    void bannedWordBlockedWithReason() {
        String text = "Our FDA approved lamp, made in USA";
        // 开关关闭：只查违禁词与功效宣称（FDA approved 是功效宣称，产地声明不查）
        ContentCheckResult off =
                guard.check(new ContentCheckRequest(text, LicenseScope.SOCIAL_ORGANIC, List.of(), "en"));
        assertThat(off.redLinesApplied()).isFalse();
        assertThat(off.passed()).isFalse();
        assertThat(off.violations()).extracting(Violation::code).containsExactly(ContentRedLines.HEALTH_CLAIM);

        flag("agent.content-guard", true);
        ContentCheckResult r = guard.check(new ContentCheckRequest(text, LicenseScope.SOCIAL_ORGANIC, List.of(), "en"));
        assertThat(r.redLinesApplied()).isTrue();
        assertThat(r.passed()).isFalse();
        assertThat(r.ruleVersion()).isEqualTo(2);
        Violation cert = r.violations().stream()
                .filter(v -> ContentRedLines.CERT_CLAIM.equals(v.code()))
                .findFirst()
                .orElseThrow();
        assertThat(cert.ruleCode()).isEqualTo("redline.cert.mark");
        assertThat(text.substring(cert.start(), cert.end())).isEqualTo("FDA approved");
        assertThat(cert.messageKey()).isEqualTo("AGT_CONTENT.CERT_CLAIM");
        assertThat(messages.text(cert.messageKey(), List.of(), null, Locale.ENGLISH))
                .startsWith("Don't claim certifications or approvals");
        assertThat(messages.text(cert.messageKey(), List.of(), null, Locale.SIMPLIFIED_CHINESE))
                .startsWith("未经核实不能写认证或批准声明");
        // 同一位置只报一条（红线优先于通用功效宣称）
        assertThat(r.violations())
                .extracting(Violation::code)
                .containsExactly(ContentRedLines.CERT_CLAIM, ContentRedLines.ORIGIN_CLAIM);

        assertThat(guard.check(new ContentCheckRequest("A warm desk lamp with a linen shade", null, null, null))
                        .passed())
                .isTrue();
        assertThatThrownBy(() -> guard.check(new ContentCheckRequest(" ", null, null, null)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AGT_CONTENT_INVALID"));
    }

    @Test
    @Order(3)
    void supplierImportRegistersAssets() {
        long s = supplier();
        List<String> images = List.of(
                "https://img.supplier.example/p1/main.jpg",
                "https://img.supplier.example/p1/side.jpg",
                "https://img.supplier.example/p1/box.jpg");
        var p = importWithImages("G1-P1", s, images);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(assetsOf(s)).hasSize(3));
        assertThat(assetsOf(s)).allSatisfy(a -> {
            assertThat(a.licenseScopes()).containsExactly(LicenseScope.SITE);
            assertThat(a.status()).isEqualTo("ACTIVE");
            assertThat(a.type()).isEqualTo("IMAGE");
            assertThat(a.sourceRef()).isEqualTo(String.valueOf(p.sourceProductId()));
            assertThat(a.s3Key()).isNull();
        });
        assertThat(assetsOf(s)).extracting(AssetView::sourceUrl).containsExactlyInAnyOrderElementsOf(images);

        // 重复导入（同一批地址再加一张）：不重复登记，只多一张
        importWithImages("G1-P1", s, List.of(images.get(0), "https://img.supplier.example/p1/extra.jpg"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(assetsOf(s)).hasSize(4));
        // 不带图片的登记不发事件
        importWithImages("G1-P2", s, List.of());
        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(4))
                .untilAsserted(() -> assertThat(assetsOf(s)).hasSize(4));

        // 逐家放开：这家供应商之后登记的图带社媒授权
        long other = suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "G1O" + (System.nanoTime() % 100000),
                "G1 licensed supplier",
                "manual",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "OFFLINE",
                "US",
                null,
                3,
                null,
                1L));
        jdbc.sql("""
                        INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at)
                        VALUES (?, '["SITE","SOCIAL_ORGANIC"]', 'JSON', 'test', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").param("agent.asset.supplier-license." + other).update();
        sysConfig.invalidate();
        importWithImages("G1-P3", other, List.of("https://img.other.example/p3.jpg"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(assetsOf(other)).hasSize(1));
        assertThat(assetsOf(other).getFirst().licenseScopes())
                .containsExactlyInAnyOrder(LicenseScope.SITE, LicenseScope.SOCIAL_ORGANIC);
    }

    @Test
    @Order(4)
    void unlicensedImageNotUsableForSocial() {
        AssetView image = assetsOf(supplier()).getFirst();
        // 开关关闭：一律不可用（素材库未启用）
        UsableResult disabled = assets.usable(List.of(image.assetId()), LicenseScope.SITE);
        assertThat(disabled.allUsable()).isFalse();
        assertThat(disabled.unusable().getFirst().reason()).isEqualTo("LIBRARY_DISABLED");

        flag("agent.assets", true);
        assertThat(assets.usable(List.of(image.assetId()), LicenseScope.SITE).allUsable())
                .isTrue();
        UsableResult social = assets.usable(List.of(image.assetId(), 42L), LicenseScope.SOCIAL_ORGANIC);
        assertThat(social.allUsable()).isFalse();
        assertThat(social.usable()).isEmpty();
        assertThat(social.unusable())
                .extracting(AssetApi.Unusable::assetId, AssetApi.Unusable::reason, AssetApi.Unusable::messageKey)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                image.assetId(), "NOT_LICENSED", "AGT_ASSET_UNUSABLE.NOT_LICENSED"),
                        org.assertj.core.groups.Tuple.tuple(42L, "NOT_FOUND", "AGT_ASSET_UNUSABLE.NOT_FOUND"));
        assertThat(messages.text("AGT_ASSET_UNUSABLE.NOT_LICENSED", List.of(), null, Locale.ENGLISH))
                .contains("isn't licensed");
        // 帖子引用（G2 调 bindUsage）：不可用时什么都不登记
        assertThat(assets.bindUsage(
                                AssetApi.REF_POST_VARIANT,
                                "pv-1",
                                List.of(image.assetId()),
                                LicenseScope.SOCIAL_ORGANIC)
                        .allUsable())
                .isFalse();
        assertThat(assets.usagesOf(image.assetId())).isEmpty();

        // 运营确认授权后加上社媒：可用
        LicenseChange c = assets.setLicense(new SetLicenseCommand(
                image.assetId(),
                EnumSet.of(LicenseScope.SITE, LicenseScope.SOCIAL_ORGANIC),
                "Supplier agreement 2026-11 allows social use",
                null,
                false,
                image.version(),
                ALICE));
        assertThat(c.asset().version()).isEqualTo(image.version() + 1);
        assertThat(assets.usable(List.of(image.assetId()), LicenseScope.SOCIAL_ORGANIC)
                        .allUsable())
                .isTrue();
        assertThat(assets.usable(List.of(image.assetId()), LicenseScope.SOCIAL_PAID)
                        .allUsable())
                .isFalse();
        // 旧版本号改授权：冲突
        assertThatThrownBy(() -> assets.setLicense(new SetLicenseCommand(
                        image.assetId(), EnumSet.of(LicenseScope.SITE), null, null, false, image.version(), BOB)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AGT_ASSET_VERSION_CONFLICT"));
        // 过期：不可用
        AssetView fresh = assets.get(image.assetId());
        assets.setLicense(new SetLicenseCommand(
                image.assetId(),
                fresh.licenseScopes(),
                fresh.licenseNote(),
                Instant.now().minus(1, ChronoUnit.MINUTES),
                false,
                fresh.version(),
                ALICE));
        assertThat(assets.usable(List.of(image.assetId()), LicenseScope.SITE)
                        .unusable()
                        .getFirst()
                        .reason())
                .isEqualTo("EXPIRED");
    }

    @Test
    @Order(5)
    void revokeListsAffectedUsages() {
        AssetView image = assetsOf(supplier()).get(1);
        AssetView granted = assets.setLicense(new SetLicenseCommand(
                        image.assetId(),
                        EnumSet.of(LicenseScope.SITE, LicenseScope.SOCIAL_ORGANIC),
                        "confirmed",
                        null,
                        false,
                        image.version(),
                        ALICE))
                .asset();
        assertThat(assets.bindUsage(
                                AssetApi.REF_POST_VARIANT,
                                "pv-7",
                                List.of(granted.assetId()),
                                LicenseScope.SOCIAL_ORGANIC)
                        .allUsable())
                .isTrue();
        assets.bindUsage(AssetApi.REF_POST_VARIANT, "pv-7", List.of(granted.assetId()), LicenseScope.SOCIAL_ORGANIC);
        assertThat(assets.bindUsage(AssetApi.REF_LISTING, "offer-9", List.of(granted.assetId()), LicenseScope.SITE)
                        .allUsable())
                .isTrue();
        assertThat(assets.usagesOf(granted.assetId())).hasSize(2);
        assertThat(assets.get(granted.assetId()).usageCount()).isEqualTo(2);

        // 收窄到只许站内：帖子变体受影响，上架不受影响
        AssetView cur = assets.get(granted.assetId());
        LicenseChange narrowed = assets.setLicense(new SetLicenseCommand(
                cur.assetId(), EnumSet.of(LicenseScope.SITE), "social withdrawn", null, false, cur.version(), ALICE));
        assertThat(narrowed.affected())
                .extracting(AssetApi.AssetUsageView::refType, AssetApi.AssetUsageView::refId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(AssetApi.REF_POST_VARIANT, "pv-7"));

        // 撤销：全部引用受影响
        LicenseChange revoked = assets.setLicense(new SetLicenseCommand(
                cur.assetId(),
                EnumSet.of(LicenseScope.SITE),
                "DMCA notice",
                null,
                true,
                narrowed.asset().version(),
                ALICE));
        assertThat(revoked.asset().status()).isEqualTo("REVOKED");
        assertThat(revoked.affected())
                .extracting(AssetApi.AssetUsageView::refId)
                .containsExactlyInAnyOrder("pv-7", "offer-9");
        assertThat(assets.usable(List.of(cur.assetId()), LicenseScope.SITE)
                        .unusable()
                        .getFirst()
                        .reason())
                .isEqualTo("REVOKED");

        assets.releaseUsage(AssetApi.REF_POST_VARIANT, "pv-7");
        assertThat(assets.usagesOf(cur.assetId()))
                .extracting(AssetApi.AssetUsageView::refId)
                .containsExactly("offer-9");
    }

    @Test
    @Order(6)
    void ownAssetsDefaultToAllScopesAndAreDeduplicated() {
        var cmd = new AssetApi.RegisterAssetCommand(
                "IMAGE",
                null,
                "assets/2026/own-1.jpg",
                null,
                1200,
                1200,
                AssetApi.SOURCE_OWN,
                null,
                null,
                null,
                null,
                null,
                ALICE);
        AssetView own = assets.register(cmd);
        assertThat(own.licenseScopes()).containsExactlyInAnyOrder(LicenseScope.values());
        assertThat(assets.register(cmd).assetId()).isEqualTo(own.assetId());
        assertThatThrownBy(() -> assets.register(new AssetApi.RegisterAssetCommand(
                        "IMAGE",
                        "ftp://x/y.jpg",
                        null,
                        null,
                        null,
                        null,
                        AssetApi.SOURCE_OWN,
                        null,
                        null,
                        null,
                        null,
                        null,
                        ALICE)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AGT_ASSET_INVALID"));
    }

    @Test
    @Order(7)
    void redLinesFallBackToBuiltinWhenRuleBookHasNone() {
        // 运营发布了一个不含 CONTENT_REDLINE 的新版本
        long id = rules.createDraft(ContentRules.builtinContent(), "drop red lines", ALICE);
        int v = rules.getRuleSet(id).version();
        rules.submit(id, v, ALICE);
        rules.approve(id, v + 1, BOB);
        ruleBook.invalidate();
        ContentCheckResult r = guard.check(new ContentCheckRequest("Last chance! Made in USA", null, null, null));
        assertThat(r.ruleVersion()).isEqualTo(3);
        assertThat(r.violations())
                .extracting(Violation::code, Violation::ruleCode)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(ContentRedLines.FAKE_URGENCY, "redline.urgency.phrases"),
                        org.assertj.core.groups.Tuple.tuple(ContentRedLines.ORIGIN_CLAIM, "redline.origin.usa"));
    }
}
