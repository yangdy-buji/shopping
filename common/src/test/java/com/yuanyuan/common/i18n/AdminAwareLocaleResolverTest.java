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
            I18nConfiguration.acceptHeaderResolver(List.of("en-US", "zh-CN")));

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
}
