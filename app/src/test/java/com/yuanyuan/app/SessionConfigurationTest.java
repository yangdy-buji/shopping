package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SessionConfigurationTest {

    static MockHttpServletRequest get(String rawUri) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", rawUri);
        r.setRequestURI(rawUri);
        return r;
    }

    @Test
    void adminPathsWithSemicolonOrEncodingUseTheAdminCookie() {
        // review 修复：曾按原始 getRequestURI() 前缀判断，分号参数 / 百分号编码的管理后台路径会读写买家 Cookie
        assertThat(SessionConfiguration.cookieFor(get("/api/admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api;x=1/admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/admin;jsessionid=1/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/%61dmin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api//admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
    }

    @Test
    void otherPathsUseTheBuyerCookie() {
        assertThat(SessionConfiguration.cookieFor(get("/api/buyer/v1/cart")))
                .isEqualTo(SessionConfiguration.BUYER_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/administrator")))
                .isEqualTo(SessionConfiguration.BUYER_COOKIE);
    }
}
