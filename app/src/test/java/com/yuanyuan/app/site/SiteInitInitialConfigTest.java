package com.yuanyuan.app.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.api.ConfigAdminApi.SysConfigView;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** site-init 初始阈值（sys-config-initial）的写入判定：强制值优先、运营调过的保留、值相同跳过。 */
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
}
