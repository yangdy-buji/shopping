package com.yuanyuan.app;

import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.session.web.http.CookieHttpSessionIdResolver;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.HeaderHttpSessionIdResolver;
import org.springframework.session.web.http.HttpSessionIdResolver;

/**
 * 服务端会话（Spring Session + Redis，indexed 仓库按主体名建索引；API 与鉴权规范 §7、§8）。
 * 买家、员工与 B2B 采购商用不同的 Cookie：/api/admin 读写 SHOP_ADMIN_SID，/api/b2b 读写 SHOP_B2B_SID，其余读写 SHOP_SID。都是 host-only、HttpOnly、SameSite=Lax，
 * 生产 Secure；生产中各站在不同域名，Cookie 本就隔离，名称区分保证同机本地开发时互不覆盖。
 *
 * <p>小程序 / App 的请求头会话（中国站设计 §5.9 第 3 条，变更 cn-#28）：站点打开 {@code shop.auth.header-session.enabled} 时，
 * 买家接口上原生客户端（{@code X-Client-Type: miniprogram|app}）不带 SHOP_SID 的请求从 {@code X-Session-Token} 读会话 ID，
 * 新会话 ID 写回同名响应头（判定 {@link ClientHeaders#headerSession}，与 CsrfFilter 同一个）。会话本身同一套：列表、远程登出、轮换、过期规则不变。
 */
@Configuration(proxyBeanMethods = false)
@Profile("web")
public class SessionConfiguration {

    static final String BUYER_COOKIE = ClientHeaders.BUYER_SESSION_COOKIE;
    static final String ADMIN_COOKIE = "SHOP_ADMIN_SID";
    /** 商家后台员工（变更 iteration-5 #1065）。 */
    static final String SELLER_COOKIE = "SHOP_SELLER_SID";
    /** B2B 贸易站采购商（设计 22-B2B 贸易站 §5.1）。 */
    static final String B2B_COOKIE = "SHOP_B2B_SID";

    /** 关掉浏览器再开仍是登录状态，与会话绝对期限 90 天一致，空闲 30 天由服务端判（邮件链接登录，没有密码可再输）；登出与会话失效时照常清除。买家、员工仍是会话 Cookie。 */
    static final Duration B2B_COOKIE_AGE = Duration.ofDays(90);

    @Bean
    HttpSessionIdResolver httpSessionIdResolver(
            @Value("${shop.security.secure-cookies:true}") boolean secure,
            @Value("${shop.auth.header-session.enabled:false}") boolean headerSession) {
        CookieHttpSessionIdResolver buyer = resolver(BUYER_COOKIE, secure, null);
        CookieHttpSessionIdResolver admin = resolver(ADMIN_COOKIE, secure, null);
        CookieHttpSessionIdResolver seller = resolver(SELLER_COOKIE, secure, null);
        CookieHttpSessionIdResolver b2b = resolver(B2B_COOKIE, secure, B2B_COOKIE_AGE);
        HeaderHttpSessionIdResolver header = new HeaderHttpSessionIdResolver(ClientHeaders.SESSION_TOKEN);
        return new HttpSessionIdResolver() {
            private HttpSessionIdResolver pick(HttpServletRequest request) {
                if (ClientHeaders.headerSession(request, headerSession)) {
                    return header;
                }
                return switch (cookieFor(request)) {
                    case ADMIN_COOKIE -> admin;
                    case SELLER_COOKIE -> seller;
                    case B2B_COOKIE -> b2b;
                    default -> buyer;
                };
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
        String path = RequestPaths.of(request);
        if (path.startsWith("/api/admin/")) {
            return ADMIN_COOKIE;
        }
        if (path.startsWith("/api/seller/")) {
            return SELLER_COOKIE;
        }
        return path.startsWith("/api/b2b/") ? B2B_COOKIE : BUYER_COOKIE;
    }

    private static CookieHttpSessionIdResolver resolver(String name, boolean secure, Duration maxAge) {
        DefaultCookieSerializer s = new DefaultCookieSerializer();
        s.setCookieName(name);
        // 四个 Cookie 的 Path 都是 /，隔离靠“按请求路径选名字”与会话里的身份类型（AccessInterceptor、Auth），不靠 Path
        s.setCookiePath("/");
        s.setUseHttpOnlyCookie(true);
        s.setSameSite("Lax");
        s.setUseSecureCookie(secure);
        if (maxAge != null) {
            s.setCookieMaxAge((int) maxAge.toSeconds());
        }
        CookieHttpSessionIdResolver r = new CookieHttpSessionIdResolver();
        r.setCookieSerializer(s);
        return r;
    }
}
