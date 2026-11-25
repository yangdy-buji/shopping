package com.yuanyuan.common.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.LocaleResolver;

/** 管理后台接口可用中文，买家与其他接口仍只有英文（变更 iteration-5 #770）。 */
class AdminAwareLocaleResolverTest {

    private final LocaleResolver resolver = new I18nConfiguration.AdminAwareLocaleResolver(
            I18nConfiguration.acceptHeaderResolver(List.of("en-US")),
            I18nConfiguration.acceptHeaderResolver(List.of("en-US", "zh-CN")),
            I18nConfiguration.languageResolver(List.of("en-US", "zh-CN")));

    private static MockHttpServletRequest request(String uri, String acceptLanguage) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
        if (acceptLanguage != null) {
            r.addHeader("Accept-Language", acceptLanguage);
        }
        return r;
    }

    @Test
    void adminRequestsGetChineseWhenAsked() {
        assertThat(resolver.resolveLocale(request("/api/admin/v1/orders", "zh-CN,zh;q=0.9")))
                .isEqualTo(Locale.forLanguageTag("zh-CN"));
    }

    @Test
    void adminRequestsWithoutHeaderStayEnglish() {
        assertThat(resolver.resolveLocale(request("/api/admin/v1/orders", null)))
                .isEqualTo(Locale.US);
    }

    @Test
    void buyerRequestsStayEnglishEvenWhenTheBrowserIsChinese() {
        assertThat(resolver.resolveLocale(request("/api/buyer/v1/cart", "zh-CN,zh;q=0.9")))
                .isEqualTo(Locale.US);
        assertThat(resolver.resolveLocale(request("/api/adminx/v1", "zh-CN"))).isEqualTo(Locale.US);
    }

    /** B2B 贸易站是中英双语：按 Accept-Language，写法变体也一样；没有请求头为英文。 */
    @Test
    void b2bRequestsFollowTheBrowserLanguage() {
        for (String uri : List.of(
                "/api/b2b/v1/config", "/api/b2b;x=1/v1/config", "/api/%622b/v1/config", "//api/b2b/v1/config")) {
            assertThat(resolver.resolveLocale(request(uri, "zh-CN,zh;q=0.9")))
                    .as(uri)
                    .isEqualTo(Locale.forLanguageTag("zh-CN"));
            assertThat(resolver.resolveLocale(request(uri, null))).as(uri).isEqualTo(Locale.US);
        }
        assertThat(resolver.resolveLocale(request("/api/b2bx/v1", "zh-CN"))).isEqualTo(Locale.US);
    }

    /** 中文不分地区与文字都归到 zh-CN，其余（含没有请求头、认不出的）为 en-US；按偏好顺序取第一个有的。 */
    @Test
    void b2bMatchesByLanguage() {
        for (String tag :
                List.of("zh", "zh-CN", "zh-HK", "zh-TW", "zh-SG", "zh-Hans-CN", "zh-Hant-TW", "fr,zh-HK;q=0.8")) {
            assertThat(resolver.resolveLocale(request("/api/b2b/v1/config", tag)))
                    .as(tag)
                    .isEqualTo(Locale.forLanguageTag("zh-CN"));
        }
        for (String tag : List.of("en", "en-GB", "en-US", "fr-FR", "ja", "es-MX,es;q=0.9", "en-GB,zh-CN;q=0.5")) {
            assertThat(resolver.resolveLocale(request("/api/b2b/v1/config", tag)))
                    .as(tag)
                    .isEqualTo(Locale.US);
        }
        // 没有请求头不取服务器语言（容器此时的 getLocales() 是服务器默认语言）
        MockHttpServletRequest none = new MockHttpServletRequest("GET", "/api/b2b/v1/config") {
            @Override
            public java.util.Enumeration<Locale> getLocales() {
                return java.util.Collections.enumeration(List.of(Locale.CHINA));
            }
        };
        assertThat(resolver.resolveLocale(none)).isEqualTo(Locale.US);
    }

    @Test
    void b2bHasItsOwnSupportedList() {
        LocaleResolver englishOnlyB2b = new I18nConfiguration.AdminAwareLocaleResolver(
                I18nConfiguration.acceptHeaderResolver(List.of("en-US", "zh-CN")),
                I18nConfiguration.acceptHeaderResolver(List.of("en-US", "zh-CN")),
                I18nConfiguration.languageResolver(List.of("en-US")));
        assertThat(englishOnlyB2b.resolveLocale(request("/api/b2b/v1/config", "zh-CN")))
                .isEqualTo(Locale.US);
    }
}
