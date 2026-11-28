package com.yuanyuan.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 接口响应的安全头（非功能与安全基线 §10，OWASP ASVS V14.4；迭代 4 安全自查 S-04）：/api、/open、/webhooks、/skills 与 OpenAPI 文档（/v3/api-docs，open 分组经网关公开）的 JSON 与下载响应
 * 原先只靠 dev 网关补部分头，直连后端（ALB）时没有。这里在后端统一下发，不依赖前置代理：
 *
 * <ul>
 *   <li>X-Content-Type-Options: nosniff；X-Frame-Options: DENY 与 CSP frame-ancestors 'none'（不加 default-src 'none'：管理后台在新标签页直接打开面单 PDF，避免影响浏览器 PDF 查看器）
 *   <li>Referrer-Policy: no-referrer；Cross-Origin-Resource-Policy: same-origin（下载的标签 PDF、技能包不被其他站点嵌入）
 *   <li>Strict-Transport-Security：仅在 HTTPS（直连或 X-Forwarded-Proto = https）时下发，浏览器忽略 HTTP 响应里的该头；值 max-age=31536000
 *       与网关一致（经网关时网关去掉本头、统一下发一条，deploy/docker/nginx/templates/gateway.conf.template；staging 走查 SEC7-1）
 * </ul>
 * Cache-Control 不在这里设置：公开导购接口有自己的缓存策略，其余接口由各控制器按需 no-store。Swagger UI（仅 local）不经过本过滤器。
 */
public class SecurityHeadersFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String p = RequestPaths.of(request);
        return !(p.startsWith("/api/")
                || p.startsWith("/open/")
                || p.equals("/mcp")
                || p.startsWith("/webhooks/")
                || p.startsWith("/skills/")
                || p.startsWith("/v3/api-docs"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        if (request.isSecure() || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"))) {
            response.setHeader("Strict-Transport-Security", "max-age=31536000");
        }
        chain.doFilter(request, response);
    }
}
