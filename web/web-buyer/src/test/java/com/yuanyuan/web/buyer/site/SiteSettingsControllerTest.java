package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.InviteOnlyApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.web.buyer.auth.AlipayLogin;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import com.yuanyuan.web.buyer.auth.WechatWebLogin;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 站点设置里的站点参数与备案信息（中国站设计 §5.10，变更 cn-#26）。 */
class SiteSettingsControllerTest {

    private static final HomeApi home = mock(HomeApi.class);
    private static final InviteOnlyApi inviteOnly = mock(InviteOnlyApi.class);
    private static final WechatPayer wechat = mock(WechatPayer.class);
    private static final AlipayLogin alipay = mock(AlipayLogin.class);
    private static final WechatWebLogin wechatWeb = mock(WechatWebLogin.class);

    /** 这些桩是静态的：每个用例后还原，不影响别的用例。 */
    @org.junit.jupiter.api.AfterEach
    void resetStubs() {
        org.mockito.Mockito.reset(home, inviteOnly, wechat, alipay, wechatWeb);
    }

    private static SiteSettingsController.SiteSettingsResponse settings(
            Map<String, String> config, List<String> locales) {
        RiskApi risk = mock(RiskApi.class);
        when(risk.challengeConfig()).thenReturn(new RiskApi.ChallengeConfig(null, null));
        AuthApi auth = mock(AuthApi.class);
        when(auth.loginMethods())
                .thenReturn(
                        locales.getFirst().strip().equals("zh-CN")
                                ? List.of("phone-otp", "wechat")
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
                home,
                inviteOnly,
                wechat,
                alipay,
                mock(com.yuanyuan.user.api.PasskeyApi.class),
                wechatWeb,
                cn,
                "",
                "",
                locales);
        return c.settings().getBody();
    }

    /** 微信内置浏览器的“微信登录”（cn-#121）：站点开放微信登录、且公众号已配置才为 true；登录方式列表不变（小程序照用）。 */
    @Test
    void wechatBrowserLoginNeedsConfiguredOfficialAccount() {
        var missing = settings(Map.of(), List.of("zh-CN"));
        assertThat(missing.wechatBrowserLogin()).isFalse();
        assertThat(missing.loginMethods()).contains("wechat");

        when(wechat.officialAccountConfigured()).thenReturn(true);
        assertThat(settings(Map.of(), List.of("zh-CN")).wechatBrowserLogin()).isTrue();
        assertThat(settings(Map.of(), List.of("en-US")).wechatBrowserLogin()).isFalse();
    }

    /** 支付宝登录（cn-#122）：显示与接口执行用同一份判定。 */
    /** 微信扫码（cn-#129）：网站应用配齐才下发，电脑浏览器的登录页据此显示。 */
    @Test
    void wechatWebLoginFollowsItsAvailability() {
        assertThat(settings(Map.of(), List.of("zh-CN")).wechatWebLogin()).isFalse();
        when(wechatWeb.available()).thenReturn(true);
        assertThat(settings(Map.of(), List.of("zh-CN")).wechatWebLogin()).isTrue();
    }

    @Test
    void alipayLoginFollowsItsAvailability() {
        assertThat(settings(Map.of(), List.of("zh-CN")).alipayLogin()).isFalse();
        when(alipay.available()).thenReturn(true);
        assertThat(settings(Map.of(), List.of("zh-CN")).alipayLogin()).isTrue();
    }

    /** 顶部公告（变更 iteration-5 #1044）：CMS 有生效公告时原样带出，没有时为 null（买家端不显示公告条）。 */
    @Test
    void announcementComesFromCmsAndIsNullWhenNoneIsActive() {
        assertThat(settings(Map.of(), List.of("zh-CN")).announcement()).isNull();

        when(home.currentAnnouncement())
                .thenReturn(Optional.of(new HomeApi.AnnouncementView("春节期间照常发货", "/help/shipping")));
        var a = settings(Map.of(), List.of("zh-CN")).announcement();
        assertThat(a.text()).isEqualTo("春节期间照常发货");
        assertThat(a.link()).isEqualTo("/help/shipping");
    }

    /** 邀约内测打开时公告条显示内测公告，代替 CMS 公告（cn-#108）。 */
    @Test
    void inviteOnlyNoticeReplacesTheCmsAnnouncement() {
        when(home.currentAnnouncement()).thenReturn(Optional.of(new HomeApi.AnnouncementView("年货节", "/c/festival")));
        when(inviteOnly.notice()).thenReturn(Optional.of("本站正在内测"));
        var a = settings(Map.of(), List.of("zh-CN")).announcement();
        assertThat(a.text()).isEqualTo("本站正在内测");
        assertThat(a.link()).isNull();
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
        assertThat(s.businessLicenseCreditCode()).isNull();
        assertThat(s.businessLicenseUrl()).isNull();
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
        // 字标没在 sys_config 覆盖时取站点身份的品牌（未初始化 SiteBrand 取美国站）
        assertThat(s.brandWordmark()).isEqualTo("vsgoods.com");
        assertThat(s.brandName()).isEqualTo("VS Goods");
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
        assertThat(s.loginMethods()).containsExactly("phone-otp", "wechat");
        assertThat(s.returnWindowDays()).isEqualTo(7);
        assertThat(s.taxInclusive()).isTrue();
        assertThat(s.brandWordmark()).isEqualTo("vsshop.cn");
    }

    @Test
    void businessLicenseIsReturnedOnlyWhenWellFormed() {
        // 营业执照公示（《电子商务法》第 15 条，cn-#62）：统一社会信用代码 18 位、链接只认 https
        var ok = settings(
                Map.of(
                        "site.business-license.credit-code", " 91330106MA2KXXXX0B ",
                        "site.business-license.url", "https://static.vsshop.cn/license.jpg"),
                List.of("zh-CN"));
        assertThat(ok.businessLicenseCreditCode()).isEqualTo("91330106MA2KXXXX0B");
        assertThat(ok.businessLicenseUrl()).isEqualTo("https://static.vsshop.cn/license.jpg");

        var bad = settings(
                Map.of(
                        "site.business-license.credit-code", "12345",
                        "site.business-license.url", "javascript:alert(1)"),
                List.of("zh-CN"));
        assertThat(bad.businessLicenseCreditCode()).isNull();
        assertThat(bad.businessLicenseUrl()).isNull();
        var http = settings(Map.of("site.business-license.url", "http://example.cn/l.jpg"), List.of("zh-CN"));
        assertThat(http.businessLicenseUrl()).isNull();
    }

    /** 小地图 key 会出现在图片地址里：格式不对的一律不下发（cn-#151）。 */
    @Test
    void storeMapKeyIsReturnedOnlyWhenWellFormed() {
        String key = String.join("-", java.util.Collections.nCopies(6, "AAAA1"));
        assertThat(settings(Map.of("site.map.tencent-key", key), List.of("zh-CN"))
                        .storeMapKey())
                .isEqualTo(key);
        assertThat(settings(Map.of("site.map.tencent-key", key + "&x=1"), List.of("zh-CN"))
                        .storeMapKey())
                .isNull();
        assertThat(settings(Map.of(), List.of("zh-CN")).storeMapKey()).isNull();
    }

    @Test
    void businessLicenseDetailsAreReturnedWhenConfigured() {
        // 营业执照页的企业类型、法定代表人、注册资本（《网络交易监督管理办法》第十二条，cn-#114）：没配为 null
        var s = settings(
                Map.of(
                        "site.business-license.company-type", " 有限责任公司 ",
                        "site.business-license.legal-representative", "张三",
                        "site.business-license.registered-capital", ""),
                List.of("zh-CN"));
        assertThat(s.businessLicenseCompanyType()).isEqualTo("有限责任公司");
        assertThat(s.businessLicenseLegalRepresentative()).isEqualTo("张三");
        assertThat(s.businessLicenseRegisteredCapital()).isNull();
    }
}
