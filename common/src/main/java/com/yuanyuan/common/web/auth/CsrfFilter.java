package com.yuanyuan.common.web.auth;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.ResponseCookie;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * CSRF 双提交令牌（API 与鉴权规范 §7）：/api/buyer 与 /api/admin 的非安全方法要求请求头 X-XSRF-TOKEN 等于可读 Cookie XSRF-TOKEN。
 * 没有该 Cookie 时在响应中下发（SameSite=Lax、非 HttpOnly，前端 api-client 读取后放进请求头）。
 * /open（API Key）与 /webhooks（渠道签名）不走会话，也不校验 CSRF。
 * OIDC 回调（/api/buyer/v1/auth/{provider}/callback）不校验：Apple 以跨站 form_post 回调，OAuth 的 state 校验即其 CSRF 防护。
 * 外部客服工具侧栏（/api/admin/v1/cs/tool-sidebar/{provider}）不校验：服务端到服务端的签名请求（共享密钥 HMAC + 时间窗），不带 Cookie 会话，CSRF 不适用。
 * 校验失败时同样下发令牌 Cookie，前端重试一次即可（api-client 自动处理）。
 * 可被 CDN 缓存的公开导购接口（/api/buyer/v1/catalog/ 下的安全方法）与买家站运行时设置（/api/buyer/v1/site/，迭代 4 切片 4）
 * 不下发令牌：缓存的响应不能带 Set-Cookie（买家端前端架构 §2“CDN 缓存键不含 Cookie”）。
 */
public class CsrfFilter extends OncePerRequestFilter {

    public static final String COOKIE = "XSRF-TOKEN";
    public static final String HEADER = "X-XSRF-TOKEN";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private static final Pattern OIDC_CALLBACK = Pattern.compile("^/api/buyer/v1/auth/[a-z]+/callback$");

    private static final Pattern SUPPORT_TOOL_SIDEBAR =
            Pattern.compile("^/api/admin/v1/cs/tool-sidebar/[A-Za-z0-9_-]+$");

    /** 公开、可缓存的导购接口前缀（首页楼层、类目树、搜索）。 */
    public static final String PUBLIC_CACHEABLE_PREFIX = "/api/buyer/v1/catalog/";

    /** 公开、可缓存的买家站运行时设置（法律页面开关、GA4 衡量 ID）。 */
    public static final String PUBLIC_SITE_PREFIX = "/api/buyer/v1/site/";

    private static final String REJECTED_BODY = """
            {"code":"COMMON_FORBIDDEN","message":"Your session has expired. Please refresh the page and try again."}\
            """;

    private final boolean secureCookie;

    public CsrfFilter(boolean secureCookie) {
        this.secureCookie = secureCookie;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 规范化路径：原始 URI 可用分号参数或百分号编码绕过前缀比较（见 RequestPaths）
        String p = RequestPaths.of(request);
        return !(p.startsWith("/api/buyer/") || p.startsWith("/api/admin/"))
                || OIDC_CALLBACK.matcher(p).matches()
                || SUPPORT_TOOL_SIDEBAR.matcher(p).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String cookieToken = readCookie(request);
        if (!SAFE.contains(request.getMethod())) {
            String header = request.getHeader(HEADER);
            if (cookieToken == null || !Hashes.constantTimeEquals(cookieToken, header)) {
                if (cookieToken == null) {
                    issue(response);
                }
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json");
                response.getWriter().write(REJECTED_BODY);
                return;
            }
        }
        String uri = RequestPaths.of(request);
        if (cookieToken == null && !uri.startsWith(PUBLIC_CACHEABLE_PREFIX) && !uri.startsWith(PUBLIC_SITE_PREFIX)) {
            issue(response);
        }
        chain.doFilter(request, response);
    }

    private void issue(HttpServletResponse response) {
        ResponseCookie c = ResponseCookie.from(COOKIE, Hashes.randomToken())
                .path("/")
                .sameSite("Lax")
                .secure(secureCookie)
                .httpOnly(false)
                .build();
        response.addHeader("Set-Cookie", c.toString());
    }

    private static String readCookie(HttpServletRequest request) {
        if (request.getCookies() == null) {
            return null;
        }
        for (Cookie c : request.getCookies()) {
            if (COOKIE.equals(c.getName()) && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }
}
