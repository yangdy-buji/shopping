package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.site.SiteContext;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 会话时长与会话载荷的约定：应急会话绝对 2 小时，短于普通会话。不依赖 Docker。 */
class AdminAuthControllerConstantsTest {

    @Test
    void breakGlassSessionIsShorterThanOrdinaryOne() {
        assertThat(AdminAuthController.BREAK_GLASS_ABSOLUTE).isEqualTo(Duration.ofHours(2));
        assertThat(AdminAuthController.BREAK_GLASS_ABSOLUTE).isLessThan(AdminAuthController.ABSOLUTE);
    }

    @Test
    void staffSessionCarriesBreakGlassAndAuthMode() {
        var s = new AdminAuthController.StaffSession("7", "Ops", null, Set.of("order:read"), false, true, "LOCAL");

        assertThat(s.breakGlass()).isTrue();
        assertThat(s.authMode()).isEqualTo("LOCAL");
        assertThat(s.permissions()).containsExactly("order:read");
    }

    @Test
    void staffSessionCarriesSiteBusinessZone() {
        var s = new AdminAuthController.StaffSession("7", "Ops", null, Set.of(), false, false, "LOCAL", "CN");

        assertThat(s.siteBusinessZone()).isEqualTo(SiteContext.businessZone().getId());
    }
}
