package com.yuanyuan.web.buyer.site;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.CardMinimum;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.InviteOnlyApi;
import com.yuanyuan.user.api.PasskeyApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.web.buyer.auth.AlipayLogin;
import com.yuanyuan.web.buyer.auth.WechatPayer;
import com.yuanyuan.web.buyer.auth.WechatWebLogin;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家站运行时设置（迭代 4 切片 4，设计变更 iteration-4 #80、#82）：同一镜像跑多个环境，开关与 GA4 衡量 ID 不能在前端构建时固化，
 * 由 buyer-web 服务端经内网读取（缓存 60 秒）。公开、可被 CDN 缓存：/api/buyer/v1/site/ 下的 GET 不下发 XSRF Cookie（见 CsrfFilter）。
 */
@Tag(name = "buyer-site")
@RestController
@RequestMapping("/api/buyer/v1/site")
@PublicEndpoint
class SiteSettingsController {

    /** 法律与政策页面开关：迁移 V202612217201 起默认打开（2026-11-02 用户决定“先上线、正式上线前 review”，设计变更 iteration-4 #140）。 */
    static final String LEGAL_PAGES_FLAG = "site.legal-pages";
    /** 法律页面上的运营主体、联系邮箱与邮寄地址（设计变更 iteration-4 #141）。 */
    static final String LEGAL_ENTITY_CONFIG = "site.legal.entity-name";

    static final String LEGAL_EMAIL_CONFIG = "site.legal.contact-email";
    static final String LEGAL_ADDRESS_CONFIG = "site.legal.address";
    /** GA4 衡量 ID；空 = 关闭（用户决定 #5）。 */
    static final String GA4_ID_CONFIG = "web.ga4.measurement-id";

    /** 中国站页脚与客服信息（中国站设计 §5.4 第 4 条、§5.10，变更 cn-#26）：迁移登记、缺省为空，中国站由 site-init 写入。 */
    static final String ICP_NO_CONFIG = "site.icp-no";

    static final String PSB_NO_CONFIG = "site.psb-no";
    static final String SERVICE_PHONE_CONFIG = "site.service.phone";
    static final String SERVICE_HOURS_CONFIG = "site.service.hours";
    /**
     * 营业执照公示（《电子商务法》第 15 条，中国站 cn-#62）：统一社会信用代码与执照照面信息的公示链接（https），缺省为空不显示；
     * 中国站由 site-init 从部署环境 SITE_BUSINESS_LICENSE_* 写入。
     */
    static final String LICENSE_CREDIT_CODE_CONFIG = "site.business-license.credit-code";

    static final String LICENSE_URL_CONFIG = "site.business-license.url";
    /** 自提门店小地图的腾讯位置服务 key（cn-#151）；为空或格式不对时不显示小地图。 */
    static final String MAP_KEY_CONFIG = "site.map.tencent-key";

    private static final Pattern MAP_KEY = Pattern.compile("[A-Z0-9]{5}(-[A-Z0-9]{5}){5}");
    /** 营业执照主体信息页的其余登载项（《网络交易监督管理办法》第十二条，cn-#114）：企业类型、法定代表人、注册资本。 */
    static final String LICENSE_COMPANY_TYPE_CONFIG = "site.business-license.company-type";

    static final String LICENSE_LEGAL_REPRESENTATIVE_CONFIG = "site.business-license.legal-representative";
    static final String LICENSE_REGISTERED_CAPITAL_CONFIG = "site.business-license.registered-capital";
    /** 页头与页脚的站点字标（中国站 C5-2b）：缺省为空，buyer-web 用内置 vsmall.cc；中国站品牌名定之前由 site-init 写站点域名。 */
    static final String BRAND_WORDMARK_CONFIG = "site.brand.wordmark";

    /** 买家站直接发 PostHog 浏览事件的开关（平台 SPI K2，默认关闭；PostHog 是第三方，只在已同意分析时发送）。 */
    static final String POSTHOG_BROWSER_FLAG = "analytics.posthog.browser";

    private static final Pattern POSTHOG_HOST = Pattern.compile("^https?://[A-Za-z0-9.-]+(:\\d{1,5})?$");
    private static final Pattern POSTHOG_KEY = Pattern.compile("^[A-Za-z0-9_-]{8,100}$");
    private static final Pattern GA4_ID = Pattern.compile("^G-[A-Z0-9]{4,20}$");
    private static final Pattern EMAIL =
            Pattern.compile("^[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,190}\\.[A-Za-z]{2,24}$");
    /** 统一社会信用代码：18 位，登记管理部门码 + 机构类别码 + 6 位区划码 + 9 位组织机构代码 + 校验码（GB 32100，不含 I、O、S、V、Z）。 */
    private static final Pattern CREDIT_CODE = Pattern.compile("^[0-9A-HJ-NP-RTUWXY]{2}\\d{6}[0-9A-HJ-NP-RTUWXY]{10}$");

    private static final Pattern HTTPS_URL = Pattern.compile("^https://[A-Za-z0-9.-]+(:\\d{1,5})?(/[^\\s\"'<>]*)?$");
    private static final int MAX_TEXT = 200;
    private static final CacheControl PUBLIC_60S =
            CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic().sMaxAge(Duration.ofSeconds(60));

    private final FeatureFlags flags;
    private final SysConfig config;
    private final RiskApi risk;
    private final AuthApi auth;
    private final AftersaleQueryApi aftersales;
    private final HomeApi home;
    private final InviteOnlyApi inviteOnly;
    private final WechatPayer wechat;
    private final AlipayLogin alipay;
    private final PasskeyApi passkeys;
    private final WechatWebLogin wechatWeb;
    private final boolean taxInclusive;
    private final String posthogHost;
    private final String posthogKey;
    private final String siteLocale;

    SiteSettingsController(
            FeatureFlags flags,
            SysConfig config,
            RiskApi risk,
            AuthApi auth,
            AftersaleQueryApi aftersales,
            HomeApi home,
            InviteOnlyApi inviteOnly,
            WechatPayer wechat,
            AlipayLogin alipay,
            PasskeyApi passkeys,
            WechatWebLogin wechatWeb,
            @Value("${shop.site.tax-inclusive:false}") boolean taxInclusive,
            @Value("${shop.analytics.posthog.browser-host:}") String posthogHost,
            @Value("${shop.analytics.posthog.browser-key:}") String posthogKey,
            @Value("${shop.i18n.supported-locales:en-US}") List<String> supportedLocales) {
        this.flags = flags;
        this.config = config;
        this.risk = risk;
        this.auth = auth;
        this.aftersales = aftersales;
        this.home = home;
        this.inviteOnly = inviteOnly;
        this.wechat = wechat;
        this.alipay = alipay;
        this.passkeys = passkeys;
        this.wechatWeb = wechatWeb;
        this.taxInclusive = taxInclusive;
        this.siteLocale = supportedLocales == null || supportedLocales.isEmpty()
                ? "en-US"
                : supportedLocales.getFirst().strip();
        this.posthogHost = POSTHOG_HOST
                        .matcher(posthogHost == null ? "" : posthogHost.strip())
                        .matches()
                ? posthogHost.strip()
                : null;
        this.posthogKey = POSTHOG_KEY
                        .matcher(posthogKey == null ? "" : posthogKey.strip())
                        .matches()
                ? posthogKey.strip()
                : null;
    }

    /**
     * @param legalPages 法律与政策页面、页脚链接与 “Your Privacy Choices” 入口是否开放
     * @param ga4MeasurementId 格式不合法或未配置时为 null（不加载 gtag）
     * @param legalEntityName 运营主体名称；未配置或超长时为 null（buyer-web 用内置默认值）
     * @param legalContactEmail 客服 / 隐私 / 法律通知邮箱；格式不合法时为 null（buyer-web 用内置默认值）
     * @param legalAddress 邮寄地址（一行）；未配置时为 null（页面改为“请通过邮箱联系”）
     * @param challengeProvider 人机验证提供方（TURNSTILE）；未启用为 null（变更 iteration-4 #300）
     * @param challengeSiteKey 人机验证公开站点 key；未启用为 null
     * @param posthogHost 浏览事件的 PostHog 采集地址（平台 SPI K2）：开关 analytics.posthog.browser 打开且地址、key 都配置时才有，否则为 null（不发送）
     * @param posthogKey PostHog 公开项目 key（同上）
     * @param currency 站点币种（ISO 4217，如 USD、CNY；中国站设计 §5.10，变更 cn-#26）
     * @param locale 站点语言（shop.i18n.supported-locales 的第一个，如 en-US、zh-CN）
     * @param businessZone 站点业务日时区（如 America/Los_Angeles、Asia/Shanghai）：日界、“今日”统计按它
     * @param country 站点国家（US / CN）：地址表单与手机号格式按它
     * @param icpNo ICP 备案号（sys_config site.icp-no）；未配置为 null，页脚不显示
     * @param psbNo 公安备案号（sys_config site.psb-no）；未配置为 null
     * @param servicePhone 客服电话（sys_config site.service.phone）；未配置为 null
     * @param serviceHours 客服服务时间（sys_config site.service.hours）；未配置为 null
     * @param loginMethods 本站开放的买家登录方式（站点参数 shop.auth.login-methods：email-otp、phone-otp、password、google、apple、wechat、alipay、passkey；中国站 cn-#27），
     *     登录页按它显示入口，接口执行用同一份判定
     * @param minAmountHints 站点币种下各支付方式的最低应付金额提示（键为支付方式，如 CARD → "0.50"；中国站 cn-#29）：只来自卡类下限
     *     （{@code CardMinimum}），没有下限的币种为空表；收银台以服务端路由选项为准
     * @param returnWindowDays 站点缺省的无理由退货天数（售后配置 aftersale.return-window-days，与资格判定同源；中国站 C5-2b）：
     *     公告条与政策页按它显示，不在前端另写
     * @param taxInclusive 站点价内含税（shop.site.tax-inclusive，中国站 cn-#37）：商品价格已含税、结算不另加税，页面不写“价格不含税”
     * @param brandWordmark 页头与页脚字标：sys_config site.brand.wordmark 非空时用它（运营临时改），否则站点身份的 settings.brand.wordmark
     *     （{@link SiteBrand}，用户 2026-12-17：品牌按业务身份配置）
     * @param businessLicenseCreditCode 营业执照统一社会信用代码（sys_config site.business-license.credit-code，cn-#62）；未配置或格式不对为
     *     null，页脚不显示
     * @param businessLicenseUrl 营业执照照面信息公示链接（https，sys_config site.business-license.url）；未配置或不是 https 为 null
     * @param brandName 站点品牌名（站点身份的 settings.brand.name，{@link SiteBrand}）：买家站标题与文案里的 {brand} 按它替换
     * @param storeMapKey 自提门店小地图的腾讯位置服务 key（浏览器端公开，靠域名限制；sys_config site.map.tencent-key）；未配置为 null
     * @param announcement 全站顶部公告（CMS“顶部公告”当前生效的一条，变更 iteration-5 #1044；邀约内测打开时是内测公告，cn-#108）；没有时为 null，买家端不显示公告条
     * @param businessLicenseCompanyType 营业执照登载的企业类型（cn-#114，营业执照页按法规公示）；未配置为 null
     * @param businessLicenseLegalRepresentative 营业执照登载的法定代表人（同上）；未配置为 null
     * @param businessLicenseRegisteredCapital 营业执照登载的注册资本（同上，照原文）；未配置为 null
     * @param wechatBrowserLogin 微信内置浏览器里能否用微信登录（cn-#121）：站点开放 wechat 且公众号（服务号）AppID 与密钥已配置；为 false 时登录页不显示
     *     “微信登录”。小程序登录不看它（小程序有自己的 AppID），loginMethods 不变
     * @param alipayLogin 能否用支付宝登录（cn-#122）：站点开放 alipay、开关打开且应用密钥已配齐；电脑浏览器与支付宝 App 内置浏览器显示，手机普通浏览器与微信里不显示
     * @param wechatWebLogin 电脑浏览器能否用微信扫码登录（cn-#129）：站点开放 wechat 且开放平台网站应用的 AppID 与密钥已配置
     * @param passkeyLogin 能否用指纹 / 面容登录（通行密钥，cn-#152）：站点开放 passkey 且域名满足浏览器要求；设备是否支持由页面判断
     */
    record SiteSettingsResponse(
            boolean legalPages,
            String ga4MeasurementId,
            String legalEntityName,
            String legalContactEmail,
            String legalAddress,
            String challengeProvider,
            String challengeSiteKey,
            boolean consentBannerEnabled,
            String consentTitle,
            String consentBody,
            String consentTextVersion,
            String posthogHost,
            String posthogKey,
            String currency,
            String locale,
            String businessZone,
            String country,
            String icpNo,
            String psbNo,
            String servicePhone,
            String serviceHours,
            List<String> loginMethods,
            Map<String, String> minAmountHints,
            int returnWindowDays,
            boolean taxInclusive,
            String brandWordmark,
            String businessLicenseCreditCode,
            String businessLicenseUrl,
            String brandName,
            Announcement announcement,
            String businessLicenseCompanyType,
            String businessLicenseLegalRepresentative,
            String businessLicenseRegisteredCapital,
            boolean wechatBrowserLogin,
            boolean alipayLogin,
            boolean wechatWebLogin,
            String storeMapKey,
            boolean passkeyLogin) {}

    /** @param text 公告文字（纯文本） @param link 可选链接（站内路径或 https），没有为 null */
    record Announcement(String text, String link) {}

    /** 卡类（卡、Apple Pay、Google Pay 同一下限）的最低应付金额，按站点币种。 */
    static Map<String, String> minAmountHints() {
        return CardMinimum.of(SiteContext.currency())
                .map(m -> {
                    String v = m.amount().toPlainString();
                    return Map.of("CARD", v, "APPLE_PAY", v, "GOOGLE_PAY", v);
                })
                .orElse(Map.of());
    }

    @Operation(summary = "买家站运行时设置：法律页面开关、GA4 衡量 ID、法律页面主体信息与站点参数（币种、语言、业务日时区、备案号、登录方式；公开，CDN 60 秒）")
    @GetMapping("/settings")
    ResponseEntity<SiteSettingsResponse> settings() {
        String id = config.getString(GA4_ID_CONFIG, "").trim();
        RiskApi.ChallengeConfig challenge = risk.challengeConfig();
        boolean posthogOn =
                posthogHost != null && posthogKey != null && flags.isOn(POSTHOG_BROWSER_FLAG, FlagContext.empty());
        SiteSettingsResponse body = new SiteSettingsResponse(
                flags.isOn(LEGAL_PAGES_FLAG, FlagContext.empty()),
                GA4_ID.matcher(id).matches() ? id : null,
                text(LEGAL_ENTITY_CONFIG),
                email(),
                text(LEGAL_ADDRESS_CONFIG),
                challenge.provider(),
                challenge.siteKey(),
                config.getBoolean("site.consent.banner-enabled", true),
                blankToNull(config.getString("site.consent.title", "")),
                blankToNull(config.getString("site.consent.body", "")),
                blankToNull(config.getString("site.consent.text-version", "cookie-v1")),
                posthogOn ? posthogHost : null,
                posthogOn ? posthogKey : null,
                SiteContext.currencyCode(),
                siteLocale,
                SiteContext.businessZone().getId(),
                SiteContext.country(),
                text(ICP_NO_CONFIG),
                text(PSB_NO_CONFIG),
                text(SERVICE_PHONE_CONFIG),
                text(SERVICE_HOURS_CONFIG),
                auth.loginMethods(),
                minAmountHints(),
                aftersales.returnWindowDays(),
                taxInclusive,
                Optional.ofNullable(text(BRAND_WORDMARK_CONFIG)).orElseGet(SiteBrand::wordmark),
                matching(LICENSE_CREDIT_CODE_CONFIG, CREDIT_CODE),
                matching(LICENSE_URL_CONFIG, HTTPS_URL),
                SiteBrand.name(),
                announcement(),
                text(LICENSE_COMPANY_TYPE_CONFIG),
                text(LICENSE_LEGAL_REPRESENTATIVE_CONFIG),
                text(LICENSE_REGISTERED_CAPITAL_CONFIG),
                auth.loginMethods().contains("wechat") && wechat.officialAccountConfigured(),
                alipay.available(),
                wechatWeb.available(),
                matching(MAP_KEY_CONFIG, MAP_KEY),
                passkeys.available());
        return ResponseEntity.ok().cacheControl(PUBLIC_60S).body(body);
    }

    /** 邀约内测打开时显示它的公告（cn-#108），否则是 CMS“顶部公告”。 */
    private Announcement announcement() {
        return inviteOnly
                .notice()
                .map(text -> new Announcement(text, null))
                .or(() -> home.currentAnnouncement().map(a -> new Announcement(a.text(), a.link())))
                .orElse(null);
    }

    /** 去首尾空白；空或超过 200 字符（配置错误）时为 null。 */
    private String text(String key) {
        String v = config.getString(key, "").trim();
        return v.isEmpty() || v.length() > MAX_TEXT ? null : v;
    }

    /** 配置值去空白后须整体匹配格式，否则为 null（不把配置错误的值显示出去）。 */
    private String matching(String key, Pattern format) {
        String v = text(key);
        return v != null && format.matcher(v).matches() ? v : null;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }

    private String email() {
        String v = text(LEGAL_EMAIL_CONFIG);
        return v != null && EMAIL.matcher(v).matches() ? v : null;
    }
}
