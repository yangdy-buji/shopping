package com.yuanyuan.common.web;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.CsrfFilter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;

/**
 * 客户端头（中国站设计 §5.9 第 4 条，变更 cn-#28）：{@code X-Client-Type}、{@code X-App-Version} 写进日志 MDC（{@code clientType}、
 * {@code appVersion}）与请求属性，按客户端类型计数（{@code shop_client_requests_total{client_type}}，版本号不进标签：取值无界）。
 *
 * <p>原生客户端（小程序、App）配置了最低版本 {@code shop.client.min-version.<类型>} 时，版本低于它或没带合法版本头返回 426
 * {@code COMMON_CLIENT_UPGRADE_REQUIRED}（主流做法：缺版本按过旧处理，强制升级）。未配置不检查；浏览器不检查。
 */
public class ClientHeaderFilter extends OncePerRequestFilter {

    public static final String MDC_CLIENT_TYPE = "clientType";
    public static final String MDC_APP_VERSION = "appVersion";
    public static final String ATTR_CLIENT_TYPE = ClientHeaderFilter.class.getName() + ".clientType";

    private final Map<String, String> minVersions;
    private final MeterRegistry meters;
    private final ShopMessages messages;
    private final LocaleResolver localeResolver;

    /**
     * @param minVersions 客户端类型 → 最低版本（空值或格式不对的项忽略）
     * @param meters 可为 null（单测）
     */
    public ClientHeaderFilter(
            Map<String, String> minVersions,
            MeterRegistry meters,
            ShopMessages messages,
            LocaleResolver localeResolver) {
        Map<String, String> m = new java.util.HashMap<>();
        if (minVersions != null) {
            minVersions.forEach((k, v) -> {
                if (k != null && v != null && v.strip().matches("^\\d{1,6}(\\.\\d{1,6}){0,3}$")) {
                    m.put(k.strip().toLowerCase(Locale.ROOT), v.strip());
                }
            });
        }
        this.minVersions = Map.copyOf(m);
        this.meters = meters;
        this.messages = messages;
        this.localeResolver = localeResolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String type = ClientHeaders.clientType(request);
        String version = ClientHeaders.appVersion(request);
        request.setAttribute(ATTR_CLIENT_TYPE, type);
        MDC.put(MDC_CLIENT_TYPE, type);
        if (version != null) {
            MDC.put(MDC_APP_VERSION, version);
        }
        try {
            if (meters != null) {
                meters.counter("shop_client_requests_total", "client_type", type)
                        .increment();
            }
            String min = minVersions.get(type);
            if (min != null && (version == null || ClientHeaders.compareVersions(version, min) < 0)) {
                reject(request, response);
                return;
            }
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_CLIENT_TYPE);
            MDC.remove(MDC_APP_VERSION);
        }
    }

    private void reject(HttpServletRequest request, HttpServletResponse response) throws IOException {
        CommonError e = CommonError.COMMON_CLIENT_UPGRADE_REQUIRED;
        String message = e.defaultMessage();
        if (messages != null) {
            Locale locale = localeResolver == null ? Locale.US : localeResolver.resolveLocale(request);
            message = messages.text(e.code(), List.of(), message, locale);
        }
        response.setStatus(e.category().httpStatus());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter()
                .write("{\"code\":\"" + e.code() + "\",\"message\":\"" + CsrfFilter.jsonEscape(message) + "\"}");
    }
}
