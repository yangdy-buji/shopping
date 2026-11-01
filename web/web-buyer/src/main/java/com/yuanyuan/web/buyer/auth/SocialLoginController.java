package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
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
    private static final String PENDING_ATTR = "shop.oidc.pending";
    private static final String BIND_ATTR = "shop.oidc.bind";

    private final OidcClient oidc;
    private final OidcConfiguration.OidcProviders providers;
    private final AuthApi auth;
    private final BuyerAuthController login;
    private final String baseUrl;
    private final String termsVersion;
    private final String privacyVersion;

    SocialLoginController(
            OidcClient oidc,
            OidcConfiguration.OidcProviders providers,
            AuthApi auth,
            BuyerAuthController login,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl,
            @Value("${shop.legal.terms-version:2026-11-01}") String termsVersion,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion) {
        this.oidc = oidc;
        this.providers = providers;
        this.auth = auth;
        this.login = login;
        this.baseUrl = baseUrl;
        this.termsVersion = termsVersion;
        this.privacyVersion = privacyVersion;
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
        OidcClient.Pending pending = oidc.newPending(provider, safeNext(next));
        http.getSession(true).setAttribute(PENDING_ATTR, pending);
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
        HttpSession session = http.getSession(false);
        OidcClient.Pending pending = session == null ? null : (OidcClient.Pending) session.getAttribute(PENDING_ATTR);
        if (session != null) {
            session.removeAttribute(PENDING_ATTR);
        }
        if (error != null
                || pending == null
                || code == null
                || !provider.equals(pending.provider())
                || !pending.state().equals(state)) {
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
                    termsVersion,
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
        session.removeAttribute(BIND_ATTR);
        login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(String.valueOf(r.userId()), r.displayName(), false);
    }

    private OidcProvider enabled(String provider) {
        OidcProvider p = providers.get(provider);
        if (p == null || !p.enabled()) {
            throw new BizException(CommonError.COMMON_NOT_FOUND, "This sign-in option isn't available.");
        }
        return p;
    }

    private String redirectUri(String provider) {
        return baseUrl + "/api/buyer/v1/auth/" + provider + "/callback";
    }

    /** 只允许站内相对路径，防开放重定向。 */
    static String safeNext(String next) {
        if (next == null || !next.startsWith("/") || next.startsWith("//") || next.contains("\\")) {
            return "/";
        }
        return next;
    }
}
