package com.yuanyuan.app;

import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.HttpSessionIdResolver;

/**
 * 服务端会话（Spring Session + Redis，indexed 仓库按主体名建索引；API 与鉴权规范 §7、§8）。
 * 买家与员工用不同的 Cookie：/api/admin 读写 SHOP_ADMIN_SID，其余读写 SHOP_SID。两者都是 HttpOnly、SameSite=Lax，
 * 生产 Secure；生产中两站在不同域名，Cookie 本就隔离，名称区分保证同机本地开发时互不覆盖。
 */
@Configuration(proxyBeanMethods = false)
@Profile("web")
public class SessionConfiguration {

    static final String BUYER_COOKIE = "SHOP_SID";
    static final String ADMIN_COOKIE = "SHOP_ADMIN_SID";

    @Bean
    HttpSessionIdResolver httpSessionIdResolver(@Value("${shop.security.secure-cookies:true}") boolean secure) {
        CookieHttpSessionIdResolver buyer = resolver(BUYER_COOKIE, secure);
        CookieHttpSessionIdResolver admin = resolver(ADMIN_COOKIE, secure);
        return new HttpSessionIdResolver() {
            private HttpSessionIdResolver pick(HttpServletRequest request) {
                return cookieFor(request).equals(ADMIN_COOKIE) ? admin : buyer;
            }

            @Override
            public List<String> resolveSessionIds(HttpServletRequest request) {
                return pick(request).resolveSessionIds(request);
            }

            @Override
            public void setSessionId(HttpServletRequest request, HttpServletResponse response, String sessionId) {
                pick(request).setSessionId(request, response, sessionId);
            }

            @Override
            public void expireSession(HttpServletRequest request, HttpServletResponse response) {
                pick(request).expireSession(request, response);
            }
        };
    }

    /**
     * 按规范化后的路径选会话 Cookie。不能用 getRequestURI()：原始串未解码、含分号参数，
     * {@code /api;x/admin/…}、{@code /api/%61dmin/…} 会被 Spring MVC 路由到管理后台控制器，却读写买家 Cookie（与 AccessInterceptor 区域判断不一致）。
     */
    static String cookieFor(HttpServletRequest request) {
        return RequestPaths.of(request).startsWith("/api/admin/") ? ADMIN_COOKIE : BUYER_COOKIE;
    }

    private static CookieHttpSessionIdResolver resolver(String name, boolean secure) {
        DefaultCookieSerializer s = new DefaultCookieSerializer();
        s.setCookieName(name);
        s.setCookiePath("/");
        s.setUseHttpOnlyCookie(true);
        s.setSameSite("Lax");
        s.setUseSecureCookie(secure);
        CookieHttpSessionIdResolver r = new CookieHttpSessionIdResolver();
        r.setCookieSerializer(s);
        return r;
    }
}
