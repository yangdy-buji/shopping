package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.api.BizIdentityView;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** 站点初始化的启停顺序与时区残留检查（中国站设计 §5.2、§5.4，变更 cn-#25）。 */
class SiteInitPlanTest {

    private static BizIdentityView id(String code, String status) {
        return new BizIdentityView(code, code, null, status, 1, Instant.EPOCH);
    }

    private static final List<BizIdentityView> FRESH_DB = List.of(
            id("2c", "ACTIVE"),
            id("vsmall.2c", "ACTIVE"),
            id("self.vsmall.2c", "ACTIVE"),
            id("voucher.self.vsmall.2c", "ACTIVE"),
            id("dropship.self.vsmall.2c", "ACTIVE"),
            id("vsshop.2c", "DISABLED"),
            id("self.vsshop.2c", "DISABLED"),
            id("dropship.self.vsshop.2c", "DISABLED"),
            id("2b", "ACTIVE"),
            id("voyageseek.2b", "ACTIVE"),
            id("self.voyageseek.2b", "ACTIVE"));

    @Test
    void chinaSiteEnablesItsTreeRootFirstAndDisablesOthersLeavesFirst() {
        SiteInitService.Plan plan = SiteInitService.plan("vsshop.2c", FRESH_DB, List.of("2b"));
        assertThat(plan.enable())
                .extracting(BizIdentityView::code)
                .containsExactly("vsshop.2c", "self.vsshop.2c", "dropship.self.vsshop.2c");
        List<String> disable =
                plan.disable().stream().map(BizIdentityView::code).toList();
        assertThat(disable)
                .containsExactlyInAnyOrder(
                        "vsmall.2c",
                        "self.vsmall.2c",
                        "voucher.self.vsmall.2c",
                        "dropship.self.vsmall.2c",
                        "2b",
                        "voyageseek.2b",
                        "self.voyageseek.2b");
        // 子身份先于父身份停用（还有启用中的子身份时不能停用父身份）
        assertThat(disable.indexOf("self.vsmall.2c")).isLessThan(disable.indexOf("vsmall.2c"));
        assertThat(disable.indexOf("dropship.self.vsmall.2c")).isLessThan(disable.indexOf("self.vsmall.2c"));
        assertThat(disable.indexOf("self.voyageseek.2b")).isLessThan(disable.indexOf("voyageseek.2b"));
        assertThat(disable.indexOf("voyageseek.2b")).isLessThan(disable.indexOf("2b"));
        assertThat(disable).doesNotContain("2c");
    }

    @Test
    void alreadyInitializedDatabaseHasNothingToDo() {
        List<BizIdentityView> done = FRESH_DB.stream()
                .map(v -> id(v.code(), v.code().equals("2c") || v.code().endsWith("vsshop.2c") ? "ACTIVE" : "DISABLED"))
                .toList();
        SiteInitService.Plan plan = SiteInitService.plan("vsshop.2c", done, List.of("2b"));
        assertThat(plan.enable()).isEmpty();
        assertThat(plan.disable()).isEmpty();
    }

    @Test
    void usSiteWithoutExtraRootsOnlyKeepsChinaDisabled() {
        SiteInitService.Plan plan = SiteInitService.plan("vsmall.2c", FRESH_DB, List.of());
        assertThat(plan.enable()).isEmpty();
        assertThat(plan.disable()).isEmpty();
    }

    @Test
    void configStillOnLosAngelesIsReportedButOverriddenKeysAreNot() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources()
                .addLast(new MapPropertySource(
                        "base",
                        Map.of(
                                "shop.site.business-zone", "America/Los_Angeles",
                                "shop.report.zone", "America/Los_Angeles",
                                "shop.other", "UTC")));
        env.getPropertySources()
                .addFirst(new MapPropertySource("cn", Map.of("shop.site.business-zone", "Asia/Shanghai")));
        assertThat(SiteZoneResidueCheck.configResidue(env))
                .contains("shop.report.zone")
                .doesNotContain("shop.site.business-zone", "shop.other");
    }
}
