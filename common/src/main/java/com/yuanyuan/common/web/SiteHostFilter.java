package com.yuanyuan.common.web;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.CsrfFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;

/**
 * 买家接口的 Host 校验（中国站设计 §5.3 第 2 条，变更 cn-#4）：请求的主机不在 {@code shop.site.hosts} 里返回 421
 * {@code COMMON_SITE_HOST_UNKNOWN}，不回落到缺省站点。列表为空时不校验（美国站不设，保持现状）。
 *
 * <p>主机取 {@link HttpServletRequest#getServerName()}：排在 {@link TrustedProxyFilter} 之后，只有可信代理的 X-Forwarded-Host 才被采信。
 * 列表项带端口（如 {@code web:8080}）时主机与端口都要相同；不带端口时任意端口。列表须包含内部来源：buyer-web 服务端渲染经
 * {@code API_INTERNAL_URL} 直连后端的主机名、健康检查与运维脚本用的主机名。
 *
 * <p>额外主机名（变更 cn-#83）：运行参数 {@code site.extra-hosts}（逗号分隔，格式同上）在基础名单之外再放行，后台改了即时生效，
 * 新增对外域名不用改环境文件重新部署。基础名单为空时仍不校验；读参数出错时只按基础名单判断。
 */
public class SiteHostFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SiteHostFilter.class);

    private final Set<String> hosts;
    /** 运行参数 site.extra-hosts 的原值（逗号分隔）；每次请求读取，参数实现自带本地缓存。 */
    private final Supplier<String> extraHosts;

    private final ShopMessages messages;
    private final LocaleResolver localeResolver;
    /** 上次解析的额外主机名：原值没变就不重新解析。 */
    private volatile ParsedExtra parsedExtra = new ParsedExtra("", Set.of());

    private record ParsedExtra(String raw, Set<String> hosts) {}

    public SiteHostFilter(List<String> hosts, ShopMessages messages, LocaleResolver localeResolver) {
        this(hosts, () -> "", messages, localeResolver);
    }

    public SiteHostFilter(
            List<String> hosts, Supplier<String> extraHosts, ShopMessages messages, LocaleResolver localeResolver) {
        this.hosts = normalize(hosts);
        this.extraHosts = extraHosts;
        this.messages = messages;
        this.localeResolver = localeResolver;
    }

    private static Set<String> normalize(List<String> hosts) {
        Set<String> normalized = new LinkedHashSet<>();
        for (String h : hosts == null ? List.<String>of() : hosts) {
            if (h != null && !h.isBlank()) {
                normalized.add(h.strip().toLowerCase(Locale.ROOT));
            }
        }
        return Set.copyOf(normalized);
    }

    private Set<String> extra() {
        String raw;
        try {
            raw = extraHosts.get();
        } catch (RuntimeException e) {
            log.warn("site.extra-hosts unavailable, using shop.site.hosts only: {}", e.toString());
            return Set.of();
        }
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        ParsedExtra cached = parsedExtra;
        if (!cached.raw().equals(raw)) {
            cached = new ParsedExtra(raw, normalize(List.of(raw.split(","))));
            parsedExtra = cached;
        }
        return cached.hosts();
    }

    /** 列表为空：不校验。 */
    public boolean enabled() {
        return !hosts.isEmpty();
    }

    /** @param host 请求主机（不含端口） @param port 请求端口 */
    boolean allowed(String host, int port) {
        if (hosts.isEmpty()) {
            return true;
        }
        String h = host == null ? "" : host.strip().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if (matches(hosts, h, port)) {
            return true;
        }
        return matches(extra(), h, port);
    }

    private static boolean matches(Set<String> list, String h, int port) {
        return list.contains(h) || list.contains(h + ":" + port) || list.contains("[" + h + "]:" + port);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (allowed(request.getServerName(), request.getServerPort())) {
            chain.doFilter(request, response);
            return;
        }
        log.warn(
                "buyer request for unknown host rejected: host={} port={}",
                request.getServerName(),
                request.getServerPort());
        String message = CommonError.COMMON_SITE_HOST_UNKNOWN.defaultMessage();
        if (messages != null) {
            Locale locale = localeResolver == null ? Locale.US : localeResolver.resolveLocale(request);
            message = messages.text(CommonError.COMMON_SITE_HOST_UNKNOWN.code(), List.of(), message, locale);
        }
        response.setStatus(CommonError.COMMON_SITE_HOST_UNKNOWN.category().httpStatus());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter()
                .write("{\"code\":\"" + CommonError.COMMON_SITE_HOST_UNKNOWN.code() + "\",\"message\":\""
                        + CsrfFilter.jsonEscape(message) + "\"}");
    }
}
