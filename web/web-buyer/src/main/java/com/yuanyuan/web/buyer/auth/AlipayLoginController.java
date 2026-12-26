package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AlipayAuthApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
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
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付宝登录（中国站设计 23 页 §5.9，变更 cn-#122）：电脑浏览器与支付宝 App 内置浏览器。向支付宝换码在这里完成，账号的查找、合并与注册在用户模块
 * {@link AlipayAuthApi}。
 *
 * <ul>
 *   <li>登录：{@code GET /auth/alipay/authorize} 跳支付宝授权页，回调 {@code GET /auth/alipay/callback}；已绑定的直接登录，没绑定的把绑定令牌放在会话里
 *       （不进跳转地址），跳到 {@code /login?alipay=bind}，再调 {@code POST /auth/alipay/bind-phone}。</li>
 *   <li>账户页绑定：{@code GET /auth/alipay/link}（15 分钟内登录过）走同一个回调；只绑到发起绑定的那个账号，不切换登录。</li>
 * </ul>
 * 手机普通浏览器里授权页只能唤起支付宝 App 打开，回调落在 App 里而不是原来的浏览器，会被浏览器绑定拒绝，所以页面不在那里显示入口。
 */
@Tag(name = "买家认证")
@RestController
@RequestMapping("/api/buyer/v1/auth/alipay")
class AlipayLoginController {

    private static final Logger log = LoggerFactory.getLogger(AlipayLoginController.class);
    static final String LOGIN = "alipay";
    static final String LINK = "alipay-link";
    static final String BIND_ATTR = "shop.alipay.bind";
    /** 发起账户页绑定的账号；回调时会话里的账号必须还是它。 */
    static final String LINK_ATTR = "shop.alipay.link-account";

    private static final String ACCOUNT_PAGE = "/account";

    private final AlipayLoginClient alipay;
    private final AlipayLogin availability;
    private final AlipayAuthApi alipayAuth;
    private final OidcClient oidc;
    private final OidcStateStore states;
    private final BuyerAuthController login;
    private final SysConfig config;
    private final String baseUrl;
    private final String privacyVersion;
    private final OidcBrowserBinding binding;
    private final PublicRateLimiter limiter;
    private final Clock clock;

    AlipayLoginController(
            AlipayLoginClient alipay,
            AlipayLogin availability,
            AlipayAuthApi alipayAuth,
            OidcClient oidc,
            OidcStateStore states,
            BuyerAuthController login,
            SysConfig config,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion,
            OidcBrowserBinding binding,
            PublicRateLimiter limiter,
            Clock clock) {
        this.alipay = alipay;
        this.availability = availability;
        this.alipayAuth = alipayAuth;
        this.oidc = oidc;
        this.states = states;
        this.login = login;
        this.config = config;
        this.baseUrl = baseUrl;
        this.privacyVersion = privacyVersion;
        this.binding = binding;
        this.limiter = limiter;
        this.clock = clock;
    }

    /**
     * 两种方式二选一：{@code challengeId} + {@code code}（先用 {@code POST /auth/otp/send} 带 {@code wechatBind: true} 给手机号发验证码），
     * 或已有账号的 {@code password}（不发短信）。绑定令牌在会话里，不用传。
     *
     * @param agreementAccepted 手机号还没有账号（将新建）时必须为 true，否则 422 AUTH_SIGNUP_AGREEMENT_REQUIRED
     */
    record AlipayBindPhoneRequest(
            @NotBlank String phone,
            String challengeId,
            String code,
            String password,
            String challengeToken,
            Boolean agreementAccepted) {
        @Override
        public String toString() {
            return "AlipayBindPhoneRequest[phone=***]";
        }
    }

    @Operation(operationId = "alipayAuthorize", summary = "跳转到支付宝授权页登录（电脑浏览器与支付宝 App 内置浏览器）")
    @GetMapping("/authorize")
    void authorize(@RequestParam(required = false) String next, HttpServletRequest http, HttpServletResponse res)
            throws IOException {
        requireAvailable();
        start(LOGIN, SocialLoginController.safeNext(next), http, res);
    }

    @Operation(operationId = "linkAlipay", summary = "已登录的买家绑定支付宝：跳转到支付宝授权页（15 分钟内没登录过先去重新登录）")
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
        binding.issue(res, OidcBrowserBinding.ALIPAY_COOKIE, pending.state(), false);
        res.sendRedirect(alipay.authorizationUrl(baseUrl + "/api/buyer/v1/auth/alipay/callback", pending.state()));
    }

    @Operation(operationId = "alipayCallback", summary = "支付宝授权回调")
    @GetMapping("/callback")
    void callback(
            @RequestParam(name = "auth_code", required = false) String authCode,
            @RequestParam(required = false) String state,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        // 取出即删：state 只能用一次；回调必须落在发起授权的那个浏览器里
        OidcClient.Pending pending = states.take(state);
        boolean bound = binding.verify(http, res, OidcBrowserBinding.ALIPAY_COOKIE, state, false);
        boolean linking = pending != null && LINK.equals(pending.provider());
        if (pending == null || !bound || !(linking || LOGIN.equals(pending.provider()))) {
            res.sendRedirect("/login?alipay=error");
            return;
        }
        if (authCode == null || authCode.isBlank()) {
            // 买家在支付宝里取消了授权
            res.sendRedirect(failure(linking, "cancelled", pending));
            return;
        }
        try {
            requireAvailable();
            if (linking) {
                finishLink(authCode, http);
                res.sendRedirect(ACCOUNT_PAGE + "?alipay=linked");
                return;
            }
            AlipayAuthApi.AlipayLoginResult r = alipayAuth.login(exchange(authCode));
            if (AlipayAuthApi.PHONE_REQUIRED.equals(r.status())) {
                http.getSession(true).setAttribute(BIND_ATTR, r.bindToken());
                res.sendRedirect("/login?alipay=bind&next=" + enc(pending.next()));
                return;
            }
            login.establish(r.login(), http, res);
            res.sendRedirect(pending.next());
        } catch (BizException e) {
            boolean conflict = UserError.AUTH_ALIPAY_ALREADY_BOUND.code().equals(e.code());
            res.sendRedirect(failure(linking, conflict ? "conflict" : "error", pending));
        }
    }

    /** 只绑到发起绑定时的那个账号：期间退出或换了账号的不绑。 */
    private void finishLink(String authCode, HttpServletRequest http) {
        HttpSession session = http.getSession(false);
        Object expected = session == null ? null : session.getAttribute(LINK_ATTR);
        SessionPrincipal p = Auth.buyer(http);
        if (!(expected instanceof Long id) || id != p.accountId()) {
            throw new BizException(CommonError.COMMON_UNAUTHENTICATED);
        }
        session.removeAttribute(LINK_ATTR);
        alipayAuth.link(p.accountId(), exchange(authCode));
    }

    @Operation(operationId = "alipayBindPhone", summary = "支付宝首次登录绑定手机号（手机号已有账号则合并）并登录：短信验证码，或已有账号的登录密码")
    @PostMapping("/bind-phone")
    BuyerAuthController.BuyerSessionResponse bindPhone(
            @Valid @RequestBody AlipayBindPhoneRequest req, HttpServletRequest http, HttpServletResponse res) {
        HttpSession session = http.getSession(false);
        String token = session == null ? null : (String) session.getAttribute(BIND_ATTR);
        AuthApi.BuyerLoginResult r = alipayAuth.bindPhone(new AlipayAuthApi.AlipayBindPhoneCommand(
                token,
                req.phone(),
                req.challengeId() == null || req.challengeId().isBlank()
                        ? null
                        : BuyerAuthController.parseId(req.challengeId()),
                req.code(),
                req.password(),
                LegalVersions.termsVersion(config),
                privacyVersion,
                BuyerAuthController.clientIp(http),
                http.getHeader("User-Agent"),
                req.challengeToken(),
                req.agreementAccepted(),
                ClientHeaders.clientType(http)));
        if (session != null) {
            session.removeAttribute(BIND_ATTR);
        }
        String sid = login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(
                String.valueOf(r.userId()), r.displayName(), r.newlyRegistered(), login.sessionTokenFor(http, sid));
    }

    private String exchange(String authCode) {
        try {
            return alipay.exchange(authCode);
        } catch (AlipayLoginClient.AlipayLoginException e) {
            log.warn("alipay login exchange failed: {}", e.getMessage());
            throw new BizException(UserError.AUTH_ALIPAY_FAILED);
        }
    }

    private void requireAvailable() {
        if (!availability.available()) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }

    private static String failure(boolean linking, String reason, OidcClient.Pending pending) {
        return linking
                ? ACCOUNT_PAGE + "?alipay=" + reason
                : "/login?alipay=" + reason + "&next=" + enc(pending.next());
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
