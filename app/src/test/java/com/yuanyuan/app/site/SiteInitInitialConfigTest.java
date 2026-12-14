package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.api.ConfigAdminApi.FeatureFlagView;
import com.yuanyuan.config.api.ConfigAdminApi.SysConfigView;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** site-init 初始阈值（sys-config-initial）与初始打开的开关（flags-on-initial）的写入判定：强制值优先、运营调过的保留、值相同跳过。 */
class SiteInitInitialConfigTest {

    private static SysConfigView view(String value, int version) {
        return new SysConfigView("k", value, "INT", "", false, version, 0L, Instant.EPOCH);
    }

    @Test
    void writesOnlyUntouchedKeysWithADifferentValue() {
        assertThat(SiteInitService.initialApplies("k", "5", view("3", 0), Map.of()))
                .isTrue();
        assertThat(SiteInitService.initialApplies("k", "5", view("3", 2), Map.of()))
                .isFalse();
        assertThat(SiteInitService.initialApplies("k", "3", view("3", 0), Map.of()))
                .isFalse();
    }

    @Test
    void keyAlsoForcedBySysConfigIsLeftToTheForcedValue() {
        assertThat(SiteInitService.initialApplies("k", "5", view("3", 0), Map.of("k", "7")))
                .isFalse();
    }

    private static FeatureFlagView flag(boolean enabled, int version) {
        return new FeatureFlagView("f", enabled, null, "", version, 0L, Instant.EPOCH);
    }

    @Test
    void initialFlagsTurnOnOnlyUntouchedClosedFlagsAndYieldToFlagsOff() {
        assertThat(SiteInitService.initialFlagApplies(flag(false, 0), List.of()))
                .isTrue();
        assertThat(SiteInitService.initialFlagApplies(flag(true, 0), List.of())).isFalse();
        assertThat(SiteInitService.initialFlagApplies(flag(false, 1), List.of()))
                .isFalse();
        assertThat(SiteInitService.initialFlagApplies(flag(false, 0), List.of("f")))
                .isFalse();
    }
}
