package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.RiskApi;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 站点设置里的站点参数与备案信息（中国站设计 §5.10，变更 cn-#26）。 */
class SiteSettingsControllerTest {

    private static SiteSettingsController.SiteSettingsResponse settings(
            Map<String, String> config, List<String> locales) {
        RiskApi risk = mock(RiskApi.class);
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        AuthApi auth = mock(AuthApi.class);
        when(auth.loginMethods())
                .thenReturn(
                        locales.getFirst().strip().equals("zh-CN")
                                ? List.of("phone-otp")
                                : List.of("email-otp", "google", "apple"));
        boolean cn = locales.getFirst().strip().equals("zh-CN");
        AftersaleQueryApi aftersales = mock(AftersaleQueryApi.class);
        when(aftersales.returnWindowDays()).thenReturn(cn ? 7 : 30);
        SiteSettingsController c = new SiteSettingsController(
                (key, ctx) -> false,
                key -> Optional.ofNullable(config.get(key)),
                risk,
                auth,
                aftersales,
                cn,
                "",
                "",
                locales);
        return c.settings().getBody();
    }

    @Test
    void usSiteDefaultsHaveNoFilingNumbers() {
        var s = settings(Map.of("site.icp-no", "", "site.psb-no", "  "), List.of("en-US"));
        // 单元测试不经 Spring，SiteContext 取美国站缺省值
        assertThat(s.currency()).isEqualTo("USD");
        assertThat(s.locale()).isEqualTo("en-US");
        assertThat(s.businessZone()).isEqualTo("America/Los_Angeles");
        assertThat(s.country()).isEqualTo("US");
        assertThat(s.icpNo()).isNull();
        assertThat(s.psbNo()).isNull();
        assertThat(s.servicePhone()).isNull();
        assertThat(s.serviceHours()).isNull();
        // 登录方式（cn-#27）：原样下发 AuthApi 的判定
        assertThat(s.loginMethods()).containsExactly("email-otp", "google", "apple");
        // 最低额提示（cn-#29）：美元站卡类 0.50
        assertThat(s.minAmountHints())
                .containsEntry("CARD", "0.50")
                .containsEntry("APPLE_PAY", "0.50")
                .doesNotContainKey("PAYPAL");
        // C5-2b：退货天数来自售后配置，美国站不含税，字标未配置
        assertThat(s.returnWindowDays()).isEqualTo(30);
        assertThat(s.taxInclusive()).isFalse();
        assertThat(s.brandWordmark()).isNull();
    }

    @Test
    void configuredFilingNumbersAndFirstLocaleAreReturned() {
        var s = settings(
                Map.of(
                        "site.icp-no", " 浙ICP备2026000000号-1 ",
                        "site.psb-no", "浙公网安备33010602000000号",
                        "site.service.phone", "400-000-0000",
                        "site.service.hours", "每天 9:00–21:00",
                        "site.brand.wordmark", "vsshop.cn"),
                List.of(" zh-CN ", "en-US"));
        assertThat(s.locale()).isEqualTo("zh-CN");
        assertThat(s.icpNo()).isEqualTo("浙ICP备2026000000号-1");
        assertThat(s.psbNo()).isEqualTo("浙公网安备33010602000000号");
        assertThat(s.servicePhone()).isEqualTo("400-000-0000");
        assertThat(s.serviceHours()).isEqualTo("每天 9:00–21:00");
        assertThat(s.loginMethods()).containsExactly("phone-otp");
        assertThat(s.returnWindowDays()).isEqualTo(7);
        assertThat(s.taxInclusive()).isTrue();
        assertThat(s.brandWordmark()).isEqualTo("vsshop.cn");
    }
}
