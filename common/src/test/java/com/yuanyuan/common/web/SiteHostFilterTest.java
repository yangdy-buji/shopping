package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 买家接口 Host 校验（中国站设计 §5.3，变更 cn-#4）。 */
class SiteHostFilterTest {

    private final SiteHostFilter cn =
            new SiteHostFilter(List.of("www.vsshop.cn", " API.vsshop.cn ", "web:8080", "localhost:8080"), null, null);

    @Test
    void emptyListDoesNotCheck() {
        SiteHostFilter us = new SiteHostFilter(List.of(), null, null);
        assertThat(us.enabled()).isFalse();
        assertThat(us.allowed("anything.example", 443)).isTrue();
        assertThat(new SiteHostFilter(List.of(" ", ""), null, null).enabled()).isFalse();
    }

    /** 运行参数 site.extra-hosts 的额外主机名（cn-#83）：每次请求读取，改了即时生效；格式与基础名单相同。 */
    @Test
    void extraHostsFromRuntimeParameterAreAcceptedAndFollowChanges() {
        java.util.concurrent.atomic.AtomicReference<String> extra =
                new java.util.concurrent.atomic.AtomicReference<>("");
        SiteHostFilter filter = new SiteHostFilter(List.of("www.vsshop.cn"), extra::get, null, null);
        assertThat(filter.allowed("uxapp.yangdy.com", 443)).isFalse();

        extra.set(" UXAPP.yangdy.com , m6.example:9010,, ");
        assertThat(filter.allowed("uxapp.yangdy.com", 443)).isTrue();
        assertThat(filter.allowed("m6.example", 9010)).isTrue();
        assertThat(filter.allowed("m6.example", 443)).isFalse();
        assertThat(filter.allowed("www.vsshop.cn", 443)).isTrue();

        extra.set(null);
        assertThat(filter.allowed("uxapp.yangdy.com", 443)).isFalse();
    }

    /** 基础名单为空（美国站）时不校验，额外主机名不会把校验打开。 */
    @Test
    void extraHostsDoNotTurnTheCheckOnWhenTheBaseListIsEmpty() {
        SiteHostFilter us = new SiteHostFilter(List.of(), () -> "only.example", null, null);
        assertThat(us.enabled()).isFalse();
        assertThat(us.allowed("anything.example", 443)).isTrue();
    }

    /** 读运行参数出错（如数据库不可用）时只按基础名单判断，不放行也不报错。 */
    @Test
    void failingRuntimeParameterFallsBackToTheBaseList() {
        SiteHostFilter filter = new SiteHostFilter(
                List.of("www.vsshop.cn"),
                () -> {
                    throw new IllegalStateException("db down");
                },
                null,
                null);
        assertThat(filter.allowed("www.vsshop.cn", 443)).isTrue();
        assertThat(filter.allowed("uxapp.yangdy.com", 443)).isFalse();
    }

    @Test
    void hostWithoutPortMatchesAnyPortAndHostWithPortMatchesOnlyThatPort() {
        assertThat(cn.allowed("www.vsshop.cn", 443)).isTrue();
        assertThat(cn.allowed("WWW.VSSHOP.CN", 80)).isTrue();
        assertThat(cn.allowed("api.vsshop.cn", 443)).isTrue();
        assertThat(cn.allowed("web", 8080)).isTrue();
        assertThat(cn.allowed("web", 9000)).isFalse();
        assertThat(cn.allowed("localhost", 8080)).isTrue();
        assertThat(cn.allowed("www.vsmall.cc", 443)).isFalse();
        assertThat(cn.allowed(null, 443)).isFalse();
    }

    @Test
    void unknownHostGets421WithErrorBody() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/buyer/v1/site/settings");
        request.setServerName("www.vsmall.cc");
        request.setServerPort(443);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        cn.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(421);
        assertThat(response.getContentAsString())
                .contains("\"code\":\"COMMON_SITE_HOST_UNKNOWN\"")
                .contains("This site is not served here.");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void knownHostPassesThrough() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/buyer/v1/site/settings");
        request.setServerName("web");
        request.setServerPort(8080);
        MockFilterChain chain = new MockFilterChain();
        cn.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
    }
}
