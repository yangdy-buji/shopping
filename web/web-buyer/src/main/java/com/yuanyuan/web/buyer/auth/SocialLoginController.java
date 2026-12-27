package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.user.api.AuthApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Google / Apple 登录（OIDC 授权码 + PKCE，回调由 web-buyer 处理；API 与鉴权规范 §7）。
 * 同邮箱已有账号时须先向该邮箱发验证码确认再绑定，绑定令牌只存在服务端会话中。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth")
class SocialLoginController {

    private static final Logger log = LoggerFactory.getLogger(SocialLoginController.class);
    private static final String BIND_ATTR = "shop.oidc.bind";

    private final OidcClient oidc;
    private final OidcStateStore states;
    private final OidcConfiguration.OidcProviders providers;
    private final AuthApi auth;
    private final BuyerAuthController login;
    private final String baseUrl;
    private final SysConfig config;
    private final String privacyVersion;
    private final OidcBrowserBinding binding;
    private final com.yuanyuan.web.buyer.site.PublicRateLimiter limiter;

    SocialLoginController(
            OidcClient oidc,
            OidcStateStore states,
            OidcConfiguration.OidcProviders providers,
            AuthApi auth,
            BuyerAuthController login,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl,
            SysConfig config,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion,
            OidcBrowserBinding binding,
            com.yuanyuan.web.buyer.site.PublicRateLimiter limiter) {
        this.oidc = oidc;
        this.states = states;
        this.providers = providers;
        this.auth = auth;
        this.login = login;
        this.baseUrl = baseUrl;
        this.config = config;
        this.privacyVersion = privacyVersion;
        this.binding = binding;
        this.limiter = limiter;
    }

    record ProvidersResponse(List<String> providers) {}

    record BindRequest(
            @NotBlank String challengeId, @NotBlank String code) {}

    @Operation(summary = "已启用的社交登录方式（google、apple）")
    @GetMapping("/providers")
    ProvidersResponse enabledProviders() {
        return new ProvidersResponse(providers.byPath().entrySet().stream()
                .filter(e -> e.getValue().enabled())
                .map(java.util.Map.Entry::getKey)
                .sorted()
                .toList());
    }

    @Operation(summary = "跳转到身份提供方授权页")
    @GetMapping("/{provider}/authorize")
    void authorize(
            @PathVariable String provider,
            @RequestParam(required = false) String next,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        OidcProvider p = enabled(provider);
        limiter.check(com.yuanyuan.web.buyer.site.PublicRateLimiter.AUTH_START, http.getRemoteAddr(), null);
        OidcClient.Pending pending = oidc.newPending(provider, safeNext(next));
        states.save(pending);
        binding.issue(res, OidcBrowserBinding.SOCIAL_COOKIE, pending.state(), p.formPost());
        res.sendRedirect(oidc.authorizationUrl(p, pending, redirectUri(provider)));
    }

    @Operation(summary = "身份提供方回调（Google 为 GET，Apple 为 form_post）")
    @RequestMapping(
            value = "/{provider}/callback",
            method = {RequestMethod.GET, RequestMethod.POST})
    void callback(
            @PathVariable String provider,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        // 取出即删：state 只能用一次；过期、重放或伪造的 state 找不到
        OidcClient.Pending pending = states.take(state);
        // 浏览器绑定：回调必须落在发起授权的那个浏览器里（登录 CSRF、授权码注入；全局 review 2026-12-19 S-02）
        OidcProvider known = providers.byPath().get(provider);
        boolean bound =
                binding.verify(http, res, OidcBrowserBinding.SOCIAL_COOKIE, state, known != null && known.formPost());
        if (error != null || pending == null || code == null || !provider.equals(pending.provider()) || !bound) {
            res.sendRedirect("/login?social=error");
            return;
        }
        OidcClient.VerifiedIdentity id;
        try {
            id = oidc.exchangeAndVerify(enabled(provider), pending, code, redirectUri(provider));
        } catch (Exception e) {
            log.warn(
                    "social login failed: provider={}, reason={}",
                    provider,
                    e.getClass().getSimpleName());
            res.sendRedirect("/login?social=error");
            return;
        }
        AuthApi.SocialLoginResult r;
        try {
            r = auth.socialLogin(new AuthApi.SocialLoginCommand(
                    id.provider(),
                    id.subject(),
                    id.email(),
                    id.emailVerified(),
                    LegalVersions.termsVersion(config),
                    privacyVersion,
                    BuyerAuthController.clientIp(http),
                    http.getHeader("User-Agent")));
        } catch (BizException e) {
            res.sendRedirect("/login?social=error&code=" + e.code());
            return;
        }
        if ("BIND_REQUIRED".equals(r.status())) {
            http.getSession(true).setAttribute(BIND_ATTR, r.bindToken());
            res.sendRedirect("/login?social=bind&challengeId=" + r.challengeId()
                    + "&email=" + URLEncoder.encode(r.maskedEmail(), StandardCharsets.UTF_8)
                    + "&next=" + URLEncoder.encode(pending.next(), StandardCharsets.UTF_8));
            return;
        }
        login.establish(r.login(), http, res);
        res.sendRedirect(pending.next());
    }

    @Operation(summary = "同邮箱账号：输入发到该邮箱的验证码后绑定并登录")
    @PostMapping("/social/bind")
    BuyerAuthController.BuyerSessionResponse bind(
            @Valid @RequestBody BindRequest req, HttpServletRequest http, HttpServletResponse res) {
        HttpSession session = http.getSession(false);
        String token = session == null ? null : (String) session.getAttribute(BIND_ATTR);
        AuthApi.BuyerLoginResult r =
                auth.confirmSocialBind(BuyerAuthController.parseId(req.challengeId()), req.code(), token);
        if (session != null) {
            session.removeAttribute(BIND_ATTR);
        }
        login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(String.valueOf(r.userId()), r.displayName(), false);
    }

    record SocialIdentityItem(String provider, java.time.Instant boundAt) {}

    @Operation(operationId = "listSocialIdentities", summary = "已绑定的第三方登录（Google、Apple、支付宝、微信）")
    @com.yuanyuan.common.web.auth.BuyerOnly
    @GetMapping("/social/identities")
    java.util.List<SocialIdentityItem> identities(HttpServletRequest http) {
        return auth
                .listSocialIdentities(
                        com.yuanyuan.common.web.auth.Auth.buyer(http).accountId())
                .stream()
                .map(i -> new SocialIdentityItem(i.provider(), i.boundAt()))
                .toList();
    }

    @Operation(operationId = "unbindSocialIdentity", summary = "解绑 Google、Apple、支付宝或微信登录（邮箱或手机号仍可登录；有邮箱的发安全提醒邮件）")
    @com.yuanyuan.common.web.auth.BuyerOnly
    @RequestMapping(value = "/social/identities/{provider}", method = RequestMethod.DELETE)
    void unbind(@org.springframework.web.bind.annotation.PathVariable String provider, HttpServletRequest http) {
        String p = provider == null ? "" : provider.toUpperCase(java.util.Locale.ROOT);
        if (!"GOOGLE".equals(p) && !"APPLE".equals(p) && !"ALIPAY".equals(p) && !"WECHAT".equals(p)) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND,
                    com.yuanyuan.common.i18n.MessageText.variant(
                            CommonError.COMMON_NOT_FOUND, "auth.socialProviderUnknown"));
        }
        auth.unbindSocial(com.yuanyuan.common.web.auth.Auth.buyer(http).accountId(), p);
    }

    private OidcProvider enabled(String provider) {
        OidcProvider p = providers.get(provider);
        if (p == null || !p.enabled()) {
            throw new BizException(
                    CommonError.COMMON_NOT_FOUND,
                    MessageText.variant(CommonError.COMMON_NOT_FOUND, "webBuyer.thisSignInOptionIsnt"));
        }
        return p;
    }

    private String redirectUri(String provider) {
        return baseUrl + "/api/buyer/v1/auth/" + provider + "/callback";
    }

    /** 路径里的 "." / ".." 段（含 %2e 编码）：浏览器规范化后 "/.//evil.com" 的路径变成 "//evil.com"，再被当作相对地址用就是外站。 */
    private static final Pattern DOT_SEGMENT = Pattern.compile("(?i)/(\\.|%2e){1,2}(?=/|$)");

    /**
     * 只允许站内相对路径，防开放重定向（与买家站 site-path.ts 同一规则）：必须单个 "/" 开头；拒绝控制字符（浏览器解析 URL 时去掉 tab / 换行，
     * "/\t/evil.com" 会变成 "//evil.com"）、反斜杠（等同 "/"）与路径里的点段。不用 java.net.URI 校验：它不接受 "|"、空格等，
     * 会把正常的站内搜索链接打回首页；上面几条已覆盖能改变主机的写法。
     */
    static String safeNext(String next) {
        if (next == null || !next.startsWith("/") || next.startsWith("//")) {
            return "/";
        }
        for (int i = 0; i < next.length(); i++) {
            char c = next.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '\\') {
                return "/";
            }
        }
        int end = next.length();
        for (char stop : new char[] {'?', '#'}) {
            int at = next.indexOf(stop);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        if (DOT_SEGMENT.matcher(next.substring(0, end)).find()) {
            return "/";
        }
        return next;
    }
}
