package com.yuanyuan.common.web.auth;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.ResponseCookie;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;

/**
 * CSRF 双提交令牌（API 与鉴权规范 §7）：/api/buyer、/api/admin 与 /api/b2b 的非安全方法要求请求头 X-XSRF-TOKEN 等于可读 Cookie XSRF-TOKEN。
 * 没有该 Cookie 时在响应中下发（SameSite=Lax、非 HttpOnly，前端 api-client 读取后放进请求头）。
 * /open（API Key）与 /webhooks（渠道签名）不走会话，也不校验 CSRF。
 * OIDC 回调（/api/buyer/v1/auth/{provider}/callback）不校验：Apple 以跨站 form_post 回调，OAuth 的 state 校验即其 CSRF 防护。
 * 员工 Passport 登录回调与安全事件（/api/admin/v1/auth/passport/callback、/events，变更 5-#785）不校验：回调凭 state，事件是 Passport
 * 服务端推送的签名 SET（验签、aud、jti 去重），都不依赖 Cookie 会话。
 * 外部客服工具侧栏（/api/admin/v1/cs/tool-sidebar/{provider}）不校验：服务端到服务端的签名请求（共享密钥 HMAC + 时间窗），不带 Cookie 会话，CSRF 不适用。
 * 邮件一键退订（/api/buyer/v1/notifications/unsubscribe）不校验：RFC 8058 由邮箱服务商发 POST，不带 Cookie；凭签名令牌，只能退订，不依赖会话。
 * CSP 违规上报（/api/buyer/v1/csp-reports）不校验：浏览器按 report-uri 自动 POST，不带令牌头；接口只计数与写掩码日志，不读会话、不改数据。
 * 落地触点（/api/buyer/v1/analytics/touchpoints，平台 SPI K1）不校验：买家站 Next 服务端到后端的转发，不带 Cookie 会话；接口不读会话，按访客限频。
 * B2B 贸易站（/api/b2b/，设计 22-B2B 贸易站 §8）没有任何豁免：匿名写（询盘、聊天）也要令牌；写请求另校验 Origin 在允许列表内
 * （缺 Origin 或 Origin: null 一律拒绝），列表为空时只有 SHOP_ENV 是 local / test / dev 才跳过 Origin 校验，其余环境（staging、prod、没见过的值）拒绝全部写请求。
 * 小程序 / App 的请求头会话（中国站设计 §5.9 第 3 条，变更 cn-#28）不校验：站点打开 shop.auth.header-session.enabled 时，
 * 买家接口上带 X-Client-Type: miniprogram|app 且没带买家会话 Cookie 的请求（判定 {@link com.yuanyuan.common.web.ClientHeaders#headerSession}，
 * 与会话解析同一个）——浏览器跨站带自定义头要过 CORS 预检，平台不开 CORS；带 Cookie 的照常校验。
 * 校验失败时同样下发令牌 Cookie，前端重试一次即可（api-client 自动处理）。
 * 可被 CDN 缓存的公开导购接口（/api/buyer/v1/catalog/ 下的安全方法）与买家站运行时设置（/api/buyer/v1/site/，迭代 4 切片 4）
 * 不下发令牌：缓存的响应不能带 Set-Cookie（买家端前端架构 §2“CDN 缓存键不含 Cookie”）。
 */
public class CsrfFilter extends OncePerRequestFilter {

    public static final String COOKIE = "XSRF-TOKEN";
    public static final String HEADER = "X-XSRF-TOKEN";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private static final Pattern OIDC_CALLBACK = Pattern.compile("^/api/buyer/v1/auth/[a-z]+/callback$");

    private static final Pattern PASSPORT_CALLBACK_OR_EVENTS =
            Pattern.compile("^/api/admin/v1/auth/passport/(callback|events)$");

    private static final Pattern SUPPORT_TOOL_SIDEBAR =
            Pattern.compile("^/api/admin/v1/cs/tool-sidebar/[A-Za-z0-9_-]+$");

    /** 邮件一键退订（RFC 8058）。 */
    static final String ONE_CLICK_UNSUBSCRIBE = "/api/buyer/v1/notifications/unsubscribe";

    /** CSP 违规上报（买家端前端架构 §5；与 web-buyer CspReportController 同一路径）。 */
    static final String CSP_REPORTS = "/api/buyer/v1/csp-reports";

    /** 落地触点（买家站服务端转发；与 web-buyer TouchpointController 同一路径）。 */
    static final String TOUCHPOINTS = "/api/buyer/v1/analytics/touchpoints";

    /** B2B 贸易站接口前缀：令牌之外另校验 Origin。 */
    public static final String B2B_PREFIX = "/api/b2b/";

    /** 公开、可缓存的导购接口前缀（首页楼层、类目树、搜索）。 */
    public static final String PUBLIC_CACHEABLE_PREFIX = "/api/buyer/v1/catalog/";

    /** 公开、可缓存的买家站运行时设置（法律页面开关、GA4 衡量 ID）。 */
    public static final String PUBLIC_SITE_PREFIX = "/api/buyer/v1/site/";

    /** 公开、可缓存的帮助中心（变更 iteration-5 #243）。 */
    public static final String PUBLIC_HELP_PREFIX = "/api/buyer/v1/help/";
    /** 政策页（服务端读取、可缓存，与帮助中心相同，变更 iteration-5 #520）。 */
    public static final String PUBLIC_POLICY_PREFIX = "/api/buyer/v1/policies/";
    /** 行政区划（地址三级联动，公开、可缓存；中国站设计 §5.5，变更 cn-#24）。 */
    public static final String PUBLIC_GEO_PREFIX = "/api/buyer/v1/geo/";
    /** 快递公司字典（买家自寄退货，公开、可缓存；中国站设计 §5.7，变更 cn-#35）。 */
    public static final String PUBLIC_CARRIERS_PATH = "/api/buyer/v1/carriers";

    /** 拒绝时的文案 key（提示文案 I18N 第二阶段 Y 组，变更 iteration-4 #274）。 */
    static final String REJECTED_KEY = "COMMON_FORBIDDEN.common.sessionExpired";

    /** 资源缺失或未装配 ShopMessages 时的英文兜底（与资源逐字一致）。 */
    static final String REJECTED_MESSAGE = "Your session has expired. Please refresh the page and try again.";

    private static final Set<String> B2B_ORIGIN_OPTIONAL_ENVS = Set.of("local", "test", "dev");

    /** Origin 不被允许时的文案 key（错误码本身）。 */
    static final String ORIGIN_REJECTED_KEY = "COMMON_FORBIDDEN";

    private final boolean secureCookie;
    private final ShopMessages messages;
    private final LocaleResolver localeResolver;
    private final Set<String> b2bOrigins;
    private final boolean skipB2bOriginWhenEmpty;
    private boolean headerSessionEnabled;

    /** 不解析资源（单测）：固定英文文案。 */
    public CsrfFilter(boolean secureCookie) {
        this(secureCookie, null, null);
    }

    /**
     * @param messages 文案解析；null 时用固定英文
     * @param localeResolver 过滤器早于 DispatcherServlet，LocaleContextHolder 还不是按支持列表解析的 Locale，须用它自行解析；
     *     null 时为 en-US
     */
    public CsrfFilter(boolean secureCookie, ShopMessages messages, LocaleResolver localeResolver) {
        this(secureCookie, messages, localeResolver, List.of(), false);
    }

    /**
     * @param b2bOrigins 允许写 /api/b2b/ 的站点来源（scheme://host[:port]，是买家浏览器所在的站点，不是后端域名）
     * @param skipB2bOriginWhenEmpty 列表为空时跳过 Origin 校验；只有 {@link #b2bOriginOptional} 的环境可以为 true
     */
    public CsrfFilter(
            boolean secureCookie,
            ShopMessages messages,
            LocaleResolver localeResolver,
            List<String> b2bOrigins,
            boolean skipB2bOriginWhenEmpty) {
        this.secureCookie = secureCookie;
        this.messages = messages;
        this.localeResolver = localeResolver;
        this.b2bOrigins = b2bOrigins.stream()
                .map(CsrfFilter::normalizeOrigin)
                .filter(o -> !o.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        this.skipB2bOriginWhenEmpty = skipB2bOriginWhenEmpty;
    }

    /** 站点开关 shop.auth.header-session.enabled（中国站打开）。 */
    public void setHeaderSessionEnabled(boolean enabled) {
        this.headerSessionEnabled = enabled;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 规范化路径：原始 URI 可用分号参数或百分号编码绕过前缀比较（见 RequestPaths）
        String p = RequestPaths.of(request);
        return !(p.startsWith("/api/buyer/")
                        || p.startsWith("/api/admin/")
                        || p.startsWith("/api/seller/")
                        || p.startsWith(B2B_PREFIX))
                || ONE_CLICK_UNSUBSCRIBE.equals(p)
                || CSP_REPORTS.equals(p)
                || TOUCHPOINTS.equals(p)
                || OIDC_CALLBACK.matcher(p).matches()
                || PASSPORT_CALLBACK_OR_EVENTS.matcher(p).matches()
                || SUPPORT_TOOL_SIDEBAR.matcher(p).matches()
                || com.yuanyuan.common.web.ClientHeaders.headerSession(request, headerSessionEnabled);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String cookieToken = readCookie(request);
        if (!SAFE.contains(request.getMethod())) {
            if (!originAllowed(request)) {
                reject(response, rejectedBody(request, ORIGIN_REJECTED_KEY, "You don't have permission to do this."));
                return;
            }
            String header = request.getHeader(HEADER);
            if (cookieToken == null || !Hashes.constantTimeEquals(cookieToken, header)) {
                if (cookieToken == null) {
                    issue(response);
                }
                reject(response, rejectedBody(request));
                return;
            }
        }
        String uri = RequestPaths.of(request);
        if (cookieToken == null
                && !uri.startsWith(PUBLIC_CACHEABLE_PREFIX)
                && !uri.startsWith(PUBLIC_SITE_PREFIX)
                && !uri.startsWith(PUBLIC_HELP_PREFIX)
                && !uri.startsWith(PUBLIC_POLICY_PREFIX)
                && !uri.startsWith(PUBLIC_GEO_PREFIX)
                && !uri.equals(PUBLIC_CARRIERS_PATH)) {
            issue(response);
        }
        chain.doFilter(request, response);
    }

    /** 没配来源也放行写请求的环境；其余（含 staging、prod、空与没见过的值）一律要配。 */
    public static boolean b2bOriginOptional(String env) {
        return env != null && B2B_ORIGIN_OPTIONAL_ENVS.contains(env.strip().toLowerCase(Locale.ROOT));
    }

    /** 没有可用的来源而又必须校验：/api/b2b/ 的写请求会全部被拒（启动时据此告警）。 */
    public boolean rejectsAllB2bWrites() {
        return b2bOrigins.isEmpty() && !skipB2bOriginWhenEmpty;
    }

    /** 只管 /api/b2b/ 的写请求；其余区域一律 true。 */
    private boolean originAllowed(HttpServletRequest request) {
        if (!RequestPaths.of(request).startsWith(B2B_PREFIX)) {
            return true;
        }
        if (b2bOrigins.isEmpty()) {
            return skipB2bOriginWhenEmpty;
        }
        String origin = request.getHeader("Origin");
        return origin != null && b2bOrigins.contains(origin.strip().toLowerCase(Locale.ROOT));
    }

    /** 配置项可能带末尾斜杠或大写主机；"null" 不是站点来源，配了也不算。 */
    private static String normalizeOrigin(String configured) {
        String o = configured == null ? "" : configured.strip().toLowerCase(Locale.ROOT);
        while (o.endsWith("/")) {
            o = o.substring(0, o.length() - 1);
        }
        return "null".equals(o) ? "" : o;
    }

    private static void reject(HttpServletResponse response, String body) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(body);
    }

    String rejectedBody(HttpServletRequest request) {
        return rejectedBody(request, REJECTED_KEY, REJECTED_MESSAGE);
    }

    /** 错误体与全局异常处理器同形（code、message）；message 按请求 Locale 解析，缺失时回退英文。 */
    private String rejectedBody(HttpServletRequest request, String key, String fallback) {
        String message = fallback;
        if (messages != null) {
            Locale locale = localeResolver == null ? Locale.US : localeResolver.resolveLocale(request);
            message = messages.text(key, List.of(), fallback, locale);
        }
        return "{\"code\":\"COMMON_FORBIDDEN\",\"message\":\"" + jsonEscape(message) + "\"}";
    }

    public static String jsonEscape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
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
