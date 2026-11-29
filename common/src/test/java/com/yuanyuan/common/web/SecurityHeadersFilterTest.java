package com.yuanyuan.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 接口响应安全头（迭代 4 安全自查 S-04）。 */
class SecurityHeadersFilterTest {

    static MockHttpServletResponse run(String uri, String forwardedProto) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        if (forwardedProto != null) {
            req.addHeader("X-Forwarded-Proto", forwardedProto);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SecurityHeadersFilter().doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void apiResponsesGetBaselineHeadersAndHstsOnlyOverHttps() throws Exception {
        MockHttpServletResponse plain = run("/api/buyer/v1/cart", null);
        assertThat(plain.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(plain.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(plain.getHeader("Content-Security-Policy")).contains("frame-ancestors 'none'");
        assertThat(plain.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(plain.getHeader("Strict-Transport-Security")).isNull();
        assertThat(run("/webhooks/stripe", "https").getHeader("Strict-Transport-Security"))
                .isEqualTo("max-age=31536000");
        assertThat(run("/open/v1/listings", null).getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(run("/skills/listing.zip", null).getHeader("Cross-Origin-Resource-Policy"))
                .isEqualTo("same-origin");
        assertThat(run("/v3/api-docs/open", null).getHeader("X-Content-Type-Options"))
                .isEqualTo("nosniff");
    }

    @Test
    void otherPathsAreUntouched() throws Exception {
        assertThat(run("/swagger-ui/index.html", null).getHeader("Content-Security-Policy"))
                .isNull();
        assertThat(run("/actuator/health", null).getHeader("X-Frame-Options")).isNull();
    }
}
