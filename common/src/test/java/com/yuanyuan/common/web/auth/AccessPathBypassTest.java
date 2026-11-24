package com.yuanyuan.common.web.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 回归：请求路径带分号路径参数（/api;x/admin/…）或百分号编码（/api/%61dmin/…）时，Spring MVC 仍会匹配到 /api/admin/** 的处理器，
 * 鉴权与 CSRF 必须按规范化后的路径判断区域，不能用原始 getRequestURI 做前缀比较（否则绕过默认拒绝、权限点与 CSRF 校验）。
 */
class AccessPathBypassTest {

    MockMvc mvc;

    @RestController
    static class Controllers {
        @GetMapping("/api/admin/v1/secret")
        String secret() {
            return "secret";
        }

        @RequirePermission("x:y")
        @GetMapping("/api/admin/v1/guarded")
        String guarded() {
            return "guarded";
        }

        @BuyerOnly
        @GetMapping("/api/buyer/v1/mine")
        String mine() {
            return "mine";
        }

        @BuyerOnly
        @PostMapping("/api/buyer/v1/mine")
        String write() {
            return "written";
        }

        @B2bContactOnly
        @GetMapping("/api/b2b/v1/mine")
        String b2bMine() {
            return "b2b-mine";
        }

        @PostMapping("/api/b2b/v1/inquiries")
        String b2bInquiry() {
            return "submitted";
        }
    }

    @RestControllerAdvice
    static class Advice {
        @ExceptionHandler(BizException.class)
        ResponseEntity<String> biz(BizException e) {
            HttpStatus s = CommonError.COMMON_FORBIDDEN.name().equals(e.code())
                    ? HttpStatus.FORBIDDEN
                    : HttpStatus.UNAUTHORIZED;
            return ResponseEntity.status(s).body(e.code());
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Controllers())
                .setControllerAdvice(new Advice())
                .addInterceptors(
                        new AccessInterceptor(Clock.fixed(Instant.parse("2026-11-09T00:00:00Z"), ZoneOffset.UTC)))
                // B2B 没配来源、非正式环境：只看令牌
                .addFilters(new CsrfFilter(true, null, null, List.of(), true))
                .build();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/admin/v1/secret",
                "/api;x=1/admin/v1/secret",
                "/api/%61dmin/v1/secret",
                "/api/admin;a/v1/secret"
            })
    void undeclaredAdminEndpointDeniedWhateverTheSpelling(String uri) throws Exception {
        mvc.perform(get(URI.create(uri))).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/admin/v1/guarded", "/api;x/admin/v1/guarded", "/api/%61dmin/v1/guarded"})
    void permissionEndpointRequiresStaff(String uri) throws Exception {
        mvc.perform(get(URI.create(uri))).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/buyer/v1/mine", "/api;x/buyer/v1/mine", "/api/%62uyer/v1/mine"})
    void buyerOnlyRequiresBuyer(String uri) throws Exception {
        mvc.perform(get(URI.create(uri))).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/buyer/v1/mine", "/api;x/buyer/v1/mine", "/api/%62uyer/v1/mine"})
    void csrfAppliesWhateverTheSpelling(String uri) throws Exception {
        mvc.perform(post(URI.create(uri))).andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/b2b/v1/mine", "/api/b2b;x/v1/mine", "/api;x/b2b/v1/mine", "/api/%622b/v1/mine"})
    void b2bContactOnlyRequiresContact(String uri) throws Exception {
        mvc.perform(get(URI.create(uri))).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/api/b2b/v1/inquiries",
                "/api/b2b;x/v1/inquiries",
                "/api;x/b2b/v1/inquiries",
                "/api/%622b/v1/inquiries"
            })
    void b2bCsrfAppliesToAnonymousWritesWhateverTheSpelling(String uri) throws Exception {
        mvc.perform(post(URI.create(uri))).andExpect(status().isForbidden());
        mvc.perform(post(URI.create(uri))
                        .cookie(new jakarta.servlet.http.Cookie(CsrfFilter.COOKIE, "t"))
                        .header(CsrfFilter.HEADER, "t"))
                .andExpect(status().isOk());
    }
}
