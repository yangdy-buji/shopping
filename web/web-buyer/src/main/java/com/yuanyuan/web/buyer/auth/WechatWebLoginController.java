package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.WechatAuthApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 电脑网页微信扫码登录（开放平台“网站应用”，中国站设计 23 页 §5.9，变更 cn-#129）。
 *
 * <ul>
 *   <li>登录：{@code GET /auth/wechat/web/authorize} 跳微信二维码页，回调 {@code GET /auth/wechat/web/callback}；已绑定的直接登录，没绑定的把
 *       绑定令牌放在会话里，跳到 {@code /login?wechat=bind}，再调 {@code POST /auth/wechat/bind-phone}（{@link WechatLoginController}）。</li>
 *   <li>账户页绑定：{@code GET /auth/wechat/web/link}（15 分钟内登录过）走同一个回调；只绑到发起绑定的那个账号，不切换登录。</li>
 * </ul>
 */
@Tag(name = "买家认证")
@RestController
@RequestMapping("/api/buyer/v1/auth/wechat/web")
class WechatWebLoginController {

    private static final Logger log = LoggerFactory.getLogger(WechatWebLoginController.class);
    static final String LOGIN = "wechat-web";
    static final String LINK = "wechat-web-link";
    /** 发起账户页绑定的账号；回调时会话里的账号必须还是它。 */
    static final String LINK_ATTR = "shop.wechat.link-account";

    private static final String ACCOUNT_PAGE = "/account";

    private final WechatWebLoginClient wechat;
    private final WechatWebLogin availability;
    private final WechatAuthApi wechatAuth;
    private final OidcClient oidc;
    private final OidcStateStore states;
    private final BuyerAuthController login;
    private final String baseUrl;
    private final OidcBrowserBinding binding;
    private final PublicRateLimiter limiter;
    private final Clock clock;

    WechatWebLoginController(
            WechatWebLoginClient wechat,
            WechatWebLogin availability,
            WechatAuthApi wechatAuth,
            OidcClient oidc,
            OidcStateStore states,
            BuyerAuthController login,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl,
            OidcBrowserBinding binding,
            PublicRateLimiter limiter,
            Clock clock) {
        this.wechat = wechat;
        this.availability = availability;
        this.wechatAuth = wechatAuth;
        this.oidc = oidc;
        this.states = states;
        this.login = login;
        this.baseUrl = baseUrl;
        this.binding = binding;
        this.limiter = limiter;
        this.clock = clock;
    }

    @Operation(operationId = "wechatWebAuthorize", summary = "跳转到微信扫码登录页（电脑浏览器）")
    @GetMapping("/authorize")
    void authorize(@RequestParam(required = false) String next, HttpServletRequest http, HttpServletResponse res)
            throws IOException {
        requireAvailable();
        start(LOGIN, SocialLoginController.safeNext(next), http, res);
    }

    @Operation(operationId = "linkWechat", summary = "已登录的买家绑定微信：跳转到微信扫码页（15 分钟内没登录过先去重新登录）")
    @GetMapping("/link")
    void link(HttpServletRequest http, HttpServletResponse res) throws IOException {
        requireAvailable();
        // 浏览器直接打开的地址，没登录时跳登录页而不是回 401
        SessionPrincipal p =
                Auth.current(http).filter(SessionPrincipal::isBuyer).orElse(null);
        if (p == null) {
            res.sendRedirect("/login?next=" + enc(ACCOUNT_PAGE));
            return;
        }
        if (!p.recentlyAuthenticated(clock.instant())) {
            res.sendRedirect("/login?reauth=1&next=" + enc(ACCOUNT_PAGE));
            return;
        }
        http.getSession(true).setAttribute(LINK_ATTR, p.accountId());
        start(LINK, ACCOUNT_PAGE, http, res);
    }

    private void start(String kind, String next, HttpServletRequest http, HttpServletResponse res) throws IOException {
        limiter.check(PublicRateLimiter.AUTH_START, http.getRemoteAddr(), null);
        OidcClient.Pending pending = oidc.newPending(kind, next);
        states.save(pending);
        binding.issue(res, OidcBrowserBinding.WECHAT_WEB_COOKIE, pending.state(), false);
        res.sendRedirect(wechat.authorizationUrl(baseUrl + "/api/buyer/v1/auth/wechat/web/callback", pending.state()));
    }

    @Operation(operationId = "wechatWebCallback", summary = "微信扫码登录回调")
    @GetMapping("/callback")
    void callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        // 取出即删：state 只能用一次；回调必须落在发起授权的那个浏览器里
        OidcClient.Pending pending = states.take(state);
        boolean bound = binding.verify(http, res, OidcBrowserBinding.WECHAT_WEB_COOKIE, state, false);
        boolean linking = pending != null && LINK.equals(pending.provider());
        if (pending == null || !bound || !(linking || LOGIN.equals(pending.provider()))) {
            res.sendRedirect("/login?wechat=error");
            return;
        }
        if (code == null || code.isBlank()) {
            res.sendRedirect(failure(linking, "cancelled", pending));
            return;
        }
        try {
            requireAvailable();
            if (linking) {
                finishLink(code, http);
                res.sendRedirect(ACCOUNT_PAGE + "?wechat=linked");
                return;
            }
            WechatAuthApi.WechatLoginResult r = wechatAuth.login(exchange(code, http));
            if (WechatAuthApi.PHONE_REQUIRED.equals(r.status())) {
                http.getSession(true).setAttribute(WechatLoginController.BIND_ATTR, r.bindToken());
                res.sendRedirect("/login?wechat=bind&next=" + enc(pending.next()));
                return;
            }
            login.establish(r.login(), http, res);
            res.sendRedirect(pending.next());
        } catch (BizException e) {
            boolean conflict = UserError.AUTH_WECHAT_ALREADY_BOUND.code().equals(e.code());
            res.sendRedirect(failure(linking, conflict ? "conflict" : "error", pending));
        }
    }

    /** 只绑到发起绑定时的那个账号：期间退出或换了账号的不绑。 */
    private void finishLink(String code, HttpServletRequest http) {
        HttpSession session = http.getSession(false);
        Object expected = session == null ? null : session.getAttribute(LINK_ATTR);
        SessionPrincipal p = Auth.buyer(http);
        if (!(expected instanceof Long id) || id != p.accountId()) {
            throw new BizException(CommonError.COMMON_UNAUTHENTICATED);
        }
        session.removeAttribute(LINK_ATTR);
        wechatAuth.link(p.accountId(), exchange(code, http));
    }

    private WechatAuthApi.WechatLoginCommand exchange(String code, HttpServletRequest http) {
        WechatClient.Identity id;
        try {
            id = wechat.exchange(code);
        } catch (WechatClient.WechatException e) {
            log.warn("wechat web login exchange failed: errcode={}", e.errcode());
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        } catch (org.springframework.web.client.RestClientException e) {
            log.warn("wechat web login exchange failed: {}", e.getClass().getSimpleName());
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        }
        if (id.unionid() == null) {
            // 网站应用总会返回 unionid；没有就认不出同一个微信在小程序里的账号，不建半截绑定
            log.warn("wechat web login exchange returned no unionid");
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        }
        return new WechatAuthApi.WechatLoginCommand(
                "web",
                wechat.appId(),
                id.openid(),
                id.unionid(),
                BuyerAuthController.clientIp(http),
                http.getHeader("User-Agent"));
    }

    private void requireAvailable() {
        if (!availability.available()) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }

    private static String failure(boolean linking, String reason, OidcClient.Pending pending) {
        return linking
                ? ACCOUNT_PAGE + "?wechat=" + reason
                : "/login?wechat=" + reason + "&next=" + enc(pending.next());
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
