package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.ErrorBody;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/**
 * 边缘密钥（设计 22-B2B 贸易站 §8）：/api/b2b/** 只接受站点 Pages Function 转发来的请求（请求头 {@code X-Edge-Key}）。
 * 没配密钥、或配得不合规（超过 2 把、任一把短于 32 字符）一律 503 B2B_EDGE_UNAVAILABLE：
 * 配置错只停 B2B，不拖垮同机的零售，所以打 ERROR 而不是启动失败；缺失或不匹配一律 404，不暴露接口存在。两把密钥用于轮换，逐把常量时间比较、不提前返回。
 * 排在来源 IP 解析与安全头之后、会话与 CSRF 之前：被拒的请求不读会话。
 */
class EdgeKeyFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Edge-Key";
    static final String PREFIX = "/api/b2b/";
    static final int MAX_KEYS = 2;
    static final int MIN_LENGTH = 32;

    private static final Logger log = LoggerFactory.getLogger(EdgeKeyFilter.class);

    private final List<String> keys;
    private final JsonMapper json;
    private final ShopMessages messages;
    private final LocaleResolver localeResolver;

    EdgeKeyFilter(List<String> configured, JsonMapper json, ShopMessages messages, LocaleResolver localeResolver) {
        this.keys = validated(configured);
        this.json = json;
        this.messages = messages;
        this.localeResolver = localeResolver;
    }

    /** 不合规按没配处理（整组都不用，免得以为轮换已生效）；日志里不带密钥值。 */
    private static List<String> validated(List<String> configured) {
        List<String> keys =
                configured.stream().map(String::strip).filter(k -> !k.isEmpty()).toList();
        if (keys.size() > MAX_KEYS) {
            log.error(
                    "B2B_EDGE_KEYS_INVALID: shop.b2b.edge-keys (B2B_EDGE_KEYS) accepts at most {} keys, got {};"
                            + " /api/b2b is unavailable",
                    MAX_KEYS,
                    keys.size());
            return List.of();
        }
        if (keys.stream().anyMatch(k -> k.length() < MIN_LENGTH)) {
            log.error(
                    "B2B_EDGE_KEYS_INVALID: every key in shop.b2b.edge-keys (B2B_EDGE_KEYS) must have at least {}"
                            + " characters; /api/b2b is unavailable",
                    MIN_LENGTH);
            return List.of();
        }
        return keys;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 规范化路径：/api;x/b2b/、/api/%62b2b/ 这类写法同样会路由到本模块的控制器（见 RequestPaths）
        return !RequestPaths.of(request).startsWith(PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (keys.isEmpty()) {
            reject(request, response, B2bError.B2B_EDGE_UNAVAILABLE);
            return;
        }
        String presented = request.getHeader(HEADER);
        boolean matched = false;
        for (String key : keys) {
            matched |= Hashes.constantTimeEquals(key, presented);
        }
        if (!matched) {
            reject(request, response, CommonError.COMMON_NOT_FOUND);
            return;
        }
        EdgeClient.trust(request);
        chain.doFilter(request, response);
    }

    /** 过滤器早于 DispatcherServlet，自己写错误体（与全局异常处理器同形）。 */
    private void reject(HttpServletRequest request, HttpServletResponse response, ErrorCode code) throws IOException {
        Locale locale = localeResolver == null ? Locale.US : localeResolver.resolveLocale(request);
        String message = messages == null
                ? code.defaultMessage()
                : messages.text(code.code(), List.of(), code.defaultMessage(), locale);
        response.setStatus(code.category().httpStatus());
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json.writeValueAsString(new ErrorBody(code.code(), message, null, null)));
    }
}
