package com.yuanyuan.common.web.auth;

import com.yuanyuan.common.crypto.Hashes;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.http.ResponseCookie;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * CSRF 双提交令牌（API 与鉴权规范 §7）：/api/buyer 与 /api/admin 的非安全方法要求请求头 X-XSRF-TOKEN 等于可读 Cookie XSRF-TOKEN。
 * 没有该 Cookie 时在响应中下发（SameSite=Lax、非 HttpOnly，前端 api-client 读取后放进请求头）。
 * /open（API Key）与 /webhooks（渠道签名）不走会话，也不校验 CSRF。
 */
public class CsrfFilter extends OncePerRequestFilter {

    public static final String COOKIE = "XSRF-TOKEN";
    public static final String HEADER = "X-XSRF-TOKEN";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final boolean secureCookie;

    public CsrfFilter(boolean secureCookie) {
        this.secureCookie = secureCookie;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = request.getRequestURI();
        return !(p.startsWith("/api/buyer/") || p.startsWith("/api/admin/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String cookieToken = readCookie(request);
        if (!SAFE.contains(request.getMethod())) {
            String header = request.getHeader(HEADER);
            if (cookieToken == null || !Hashes.constantTimeEquals(cookieToken, header)) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json");
                response.getWriter()
                        .write(
                                "{\"code\":\"COMMON_FORBIDDEN\",\"message\":\"Your session has expired. Please refresh the page and try again.\"}");
                return;
            }
        }
        if (cookieToken == null) {
            ResponseCookie c = ResponseCookie.from(COOKIE, Hashes.randomToken())
                    .path("/")
                    .sameSite("Lax")
                    .secure(secureCookie)
                    .httpOnly(false)
                    .build();
            response.addHeader("Set-Cookie", c.toString());
        }
        chain.doFilter(request, response);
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
