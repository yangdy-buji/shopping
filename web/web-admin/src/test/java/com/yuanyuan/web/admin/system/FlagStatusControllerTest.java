package com.yuanyuan.web.admin.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.web.admin.system.FlagStatusController.FlagStatusItem;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 功能开关状态（变更 iteration-5 #791）：任何员工可读、只返回白名单内请求的键、判定走 FeatureFlags.isOn。 */
class FlagStatusControllerTest {

    final FeatureFlags flags = mock(FeatureFlags.class);
    final FlagStatusController controller = new FlagStatusController(flags);

    @Test
    void anyStaffCanReadWithoutSystemConfigPermission() {
        assertThat(FlagStatusController.class.getAnnotation(StaffOnly.class)).isNotNull();
        assertThat(FlagStatusController.class.getAnnotation(RequirePermission.class))
                .isNull();
    }

    @Test
    void returnsEnabledForRequestedWhitelistedKeysInRequestOrder() {
        when(flags.isOn("supply.enabled")).thenReturn(true);
        when(flags.isOn("supply.claims")).thenReturn(false);

        assertThat(controller.status(List.of("supply.claims", "supply.enabled")))
                .containsExactly(
                        new FlagStatusItem("supply.claims", false), new FlagStatusItem("supply.enabled", true));
    }

    @Test
    void ignoresKeysOutsideTheWhitelistWithoutReadingThem() {
        when(flags.isOn("agent.assets")).thenReturn(true);

        assertThat(controller.status(List.of("payment.stripe", "agent.assets", "")))
                .containsExactly(new FlagStatusItem("agent.assets", true));
        verify(flags, never()).isOn("payment.stripe");
    }

    @Test
    void splitsCommaSeparatedValuesTrimsAndDeduplicates() {
        when(flags.isOn("supply.enabled")).thenReturn(true);
        when(flags.isOn("analytics.shortlink")).thenReturn(false);

        assertThat(controller.status(List.of(" supply.enabled , analytics.shortlink", "supply.enabled")))
                .containsExactly(
                        new FlagStatusItem("supply.enabled", true), new FlagStatusItem("analytics.shortlink", false));
    }

    @Test
    void emptyRequestReadsNothing() {
        assertThat(controller.status(null)).isEmpty();
        assertThat(controller.status(List.of())).isEmpty();
        verify(flags, never()).isOn(anyString());
    }

    @Test
    void capsTheNumberOfKeys() {
        List<String> keys = new ArrayList<>(FlagStatusController.ALLOWED);
        for (int i = 0; i < 30; i++) {
            keys.add("supply.enabled");
        }
        assertThat(controller.status(keys)).hasSizeLessThanOrEqualTo(FlagStatusController.MAX_KEYS);
        assertThat(FlagStatusController.ALLOWED.size()).isLessThanOrEqualTo(FlagStatusController.MAX_KEYS);
    }
}
