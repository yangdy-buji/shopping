package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.WechatAuthApi;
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
 * 微信登录（中国站设计 23 页 §5.9 第 2 条，变更 cn-#13、cn-#28）。向微信换码在这里完成（同 Google / Apple 登录在 web-buyer，不新增渠道模块），
 * 账号的查找、合并与注册在用户模块 {@link WechatAuthApi}。
 *
 * <ul>
 *   <li>小程序 / App：{@code POST /auth/wechat/login}（code）→ 已有账号直接登录；否则返回 PHONE_REQUIRED 与绑定令牌，
 *       客户端再调 {@code POST /auth/wechat/bind-phone}（小程序手机号组件的 phoneCode，或短信验证码）。</li>
 *   <li>公众号 H5（微信内置浏览器）：{@code GET /auth/wechat/authorize} 跳微信授权页，回调 {@code GET /auth/wechat/callback}；
 *       需要绑定手机号时令牌放在会话里（不进跳转地址），跳回登录页 {@code /login?wechat=bind}。</li>
 *   <li>公众号 JSAPI 付款人（cn-#68）：{@code GET /auth/wechat/payer} 静默授权，回调 {@code GET /auth/wechat/payer-callback}
 *       把 openid 记在会话里（{@link WechatPayer}），跳回付款页。</li>
 * </ul>
 */
@Tag(name = "买家认证")
@RestController
@RequestMapping("/api/buyer/v1/auth/wechat")
class WechatLoginController {

    private static final Logger log = LoggerFactory.getLogger(WechatLoginController.class);
    static final String BIND_ATTR = "shop.wechat.bind";
    static final String PAYER_PROVIDER = "wechat-payer";

    private final WechatClient wechat;
    private final WechatConfiguration.WechatProperties props;
    private final WechatAuthApi wechatAuth;
    private final AuthApi auth;
    private final OidcClient oidc;
    private final OidcStateStore states;
    private final BuyerAuthController login;
    private final SysConfig config;
    private final String baseUrl;
    private final String privacyVersion;
    private final OidcBrowserBinding binding;
    private final com.yuanyuan.web.buyer.site.PublicRateLimiter limiter;

    WechatLoginController(
            WechatClient wechat,
            WechatConfiguration.WechatProperties props,
            WechatAuthApi wechatAuth,
            AuthApi auth,
            OidcClient oidc,
            OidcStateStore states,
            BuyerAuthController login,
            SysConfig config,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String baseUrl,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion,
            OidcBrowserBinding binding,
            com.yuanyuan.web.buyer.site.PublicRateLimiter limiter) {
        this.wechat = wechat;
        this.props = props;
        this.wechatAuth = wechatAuth;
        this.auth = auth;
        this.oidc = oidc;
        this.states = states;
        this.login = login;
        this.config = config;
        this.baseUrl = baseUrl;
        this.privacyVersion = privacyVersion;
        this.binding = binding;
        this.limiter = limiter;
    }

    /** @param app miniprogram（wx.login 的 code）或 app（App 微信登录 SDK 的 code） */
    record LoginRequest(@NotBlank String app, @NotBlank String code) {
        @Override
        public String toString() {
            return "LoginRequest[app=" + app + "]";
        }
    }

    /**
     * @param status LOGGED_IN 或 PHONE_REQUIRED
     * @param bindToken PHONE_REQUIRED 时给小程序 / App，10 分钟内调 bind-phone
     * @param sessionToken 登录成功且是请求头会话时的会话 ID（X-Session-Token）
     */
    record WechatLoginResponse(
            String status,
            String userId,
            String displayName,
            boolean newlyRegistered,
            String sessionToken,
            String bindToken) {
        @Override
        public String toString() {
            return "WechatLoginResponse[status=" + status + ", userId=" + userId + "]";
        }
    }

    /**
     * 三种确认手机号的方式选一种：{@code phoneCode}（小程序“手机号快速验证”组件，服务端向微信换号）；或 {@code phone} + {@code challengeId}
     * + {@code code}（先用 {@code POST /auth/otp/send} 给该手机号发验证码）；已有账号也可以用 {@code phone} + {@code password}，不发短信（cn-#129）。
     * H5 与网站扫码不传 bindToken（在会话里）。
     */
    /**
     * @param agreementAccepted 勾选了“已阅读并同意《用户协议》《隐私政策》，并确认已年满十四周岁”（中国站 cn-#63）：手机号还没有账号（将新建）时必须为
     *     true，否则 422 AUTH_SIGNUP_AGREEMENT_REQUIRED；手机号已有账号（合并登录）不看
     */
    record BindPhoneRequest(
            String bindToken,
            String phoneCode,
            String phone,
            String challengeId,
            String code,
            String challengeToken,
            Boolean agreementAccepted,
            String password) {
        @Override
        public String toString() {
            return "BindPhoneRequest[phoneCode=" + (phoneCode == null ? "null" : "***") + "]";
        }
    }

    @Operation(summary = "小程序 / App 微信登录：用 code 换身份；已有账号即登录，否则返回 PHONE_REQUIRED 与绑定令牌")
    @PostMapping("/login")
    WechatLoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http, HttpServletResponse res) {
        requireEnabled();
        limiter.check(com.yuanyuan.web.buyer.site.PublicRateLimiter.AUTH_START, http.getRemoteAddr(), null);
        if (!"miniprogram".equals(req.app()) && !"app".equals(req.app())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        WechatConfiguration.WechatProperties.App app = requireApp(req.app());
        WechatClient.Identity id = exchange(() -> "miniprogram".equals(req.app())
                ? wechat.code2Session(app.appId(), app.appSecret(), req.code())
                : wechat.oauth(app.appId(), app.appSecret(), req.code()));
        WechatAuthApi.WechatLoginResult r = wechatAuth.login(command(req.app(), app, id, http));
        if (WechatAuthApi.PHONE_REQUIRED.equals(r.status())) {
            return new WechatLoginResponse(r.status(), null, null, false, null, r.bindToken());
        }
        String sid = login.establish(r.login(), http, res);
        return new WechatLoginResponse(
                r.status(),
                String.valueOf(r.login().userId()),
                r.login().displayName(),
                r.login().newlyRegistered(),
                login.sessionTokenFor(http, sid),
                null);
    }

    @Operation(summary = "微信首次登录绑定手机号（手机号已有账号则合并）并登录：手机号组件、短信验证码，或已有账号的登录密码")
    @PostMapping("/bind-phone")
    BuyerAuthController.BuyerSessionResponse bindPhone(
            @RequestBody BindPhoneRequest req, HttpServletRequest http, HttpServletResponse res) {
        requireEnabled();
        HttpSession session = http.getSession(false);
        String token = req.bindToken();
        if ((token == null || token.isBlank()) && session != null) {
            token = (String) session.getAttribute(BIND_ATTR);
        }
        AuthApi.BuyerLoginResult r = req.password() == null || req.password().isBlank()
                ? bindByPhoneProof(token, req, http)
                : bindByPassword(token, req, http);
        if (session != null) {
            session.removeAttribute(BIND_ATTR);
        }
        String sid = login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(
                String.valueOf(r.userId()), r.displayName(), r.newlyRegistered(), login.sessionTokenFor(http, sid));
    }

    private AuthApi.BuyerLoginResult bindByPassword(String token, BindPhoneRequest req, HttpServletRequest http) {
        if (req.phone() == null || req.phone().isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return wechatAuth.bindByPassword(new WechatAuthApi.WechatBindPasswordCommand(
                token, req.phone(), req.password(), BuyerAuthController.clientIp(http), req.challengeToken()));
    }

    /** 小程序手机号组件或短信验证码。 */
    private AuthApi.BuyerLoginResult bindByPhoneProof(String token, BindPhoneRequest req, HttpServletRequest http) {
        String phone;
        boolean verified;
        Long challengeId = null;
        if (req.phoneCode() != null && !req.phoneCode().isBlank()) {
            WechatConfiguration.WechatProperties.App mp = requireApp("miniprogram");
            phone = exchange(() -> wechat.phoneNumber(mp.appId(), mp.appSecret(), req.phoneCode()));
            if (phone == null) {
                throw new BizException(UserError.AUTH_WECHAT_FAILED);
            }
            verified = true;
        } else {
            if (req.phone() == null || req.challengeId() == null || req.code() == null) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            phone = req.phone();
            challengeId = BuyerAuthController.parseId(req.challengeId());
            verified = false;
        }
        return wechatAuth.bindPhone(new WechatAuthApi.WechatBindPhoneCommand(
                token,
                phone,
                verified,
                challengeId,
                req.code(),
                LegalVersions.termsVersion(config),
                privacyVersion,
                BuyerAuthController.clientIp(http),
                http.getHeader("User-Agent"),
                req.challengeToken(),
                req.agreementAccepted(),
                com.yuanyuan.common.web.ClientHeaders.clientType(http)));
    }

    @Operation(summary = "公众号 H5：跳转到微信网页授权页（只在微信内置浏览器里有效）")
    @GetMapping("/authorize")
    void authorize(@RequestParam(required = false) String next, HttpServletRequest http, HttpServletResponse res)
            throws IOException {
        requireEnabled();
        limiter.check(com.yuanyuan.web.buyer.site.PublicRateLimiter.AUTH_START, http.getRemoteAddr(), null);
        WechatConfiguration.WechatProperties.App h5 = requireApp("h5");
        OidcClient.Pending pending = oidc.newPending("wechat", SocialLoginController.safeNext(next));
        states.save(pending);
        binding.issue(res, OidcBrowserBinding.WECHAT_COOKIE, pending.state(), false);
        res.sendRedirect(props.authorize() + "/connect/oauth2/authorize?appid=" + enc(h5.appId()) + "&redirect_uri="
                + enc(baseUrl + "/api/buyer/v1/auth/wechat/callback")
                + "&response_type=code&scope=snsapi_userinfo&state=" + enc(pending.state()) + "#wechat_redirect");
    }

    @Operation(summary = "公众号 H5：微信网页授权回调")
    @GetMapping("/callback")
    void callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        OidcClient.Pending pending = states.take(state);
        // 浏览器绑定：回调必须落在发起授权的那个浏览器里（全局 review 2026-12-19 S-02）
        boolean bound = binding.verify(http, res, OidcBrowserBinding.WECHAT_COOKIE, state, false);
        if (pending == null || code == null || !"wechat".equals(pending.provider()) || !bound) {
            res.sendRedirect("/login?wechat=error");
            return;
        }
        WechatAuthApi.WechatLoginResult r;
        try {
            requireEnabled();
            WechatConfiguration.WechatProperties.App h5 = requireApp("h5");
            WechatClient.Identity id = exchange(() -> wechat.oauth(h5.appId(), h5.appSecret(), code));
            r = wechatAuth.login(command("h5", h5, id, http));
        } catch (BizException e) {
            res.sendRedirect("/login?wechat=error&code=" + e.code());
            return;
        }
        if (WechatAuthApi.PHONE_REQUIRED.equals(r.status())) {
            http.getSession(true).setAttribute(BIND_ATTR, r.bindToken());
            res.sendRedirect("/login?wechat=bind&next=" + enc(pending.next()));
            return;
        }
        login.establish(r.login(), http, res);
        res.sendRedirect(pending.next());
    }

    /**
     * 公众号 JSAPI 付款人（cn-#68）：手机微信内置浏览器里还没有公众号 openid 的买家（用手机号等方式登录的），付款前经这里做一次静默授权
     * （{@code snsapi_base}，不弹授权页），回调把 openid 记在会话里只作付款人，不绑账号、不登录。不要求站点开放微信登录。
     */
    @Operation(summary = "公众号 H5：付款前静默授权取付款人 openid（只在微信内置浏览器里有效）")
    @GetMapping("/payer")
    void payer(@RequestParam(required = false) String next, HttpServletResponse res) throws IOException {
        WechatConfiguration.WechatProperties.App h5 = requireApp("h5");
        OidcClient.Pending pending = oidc.newPending(PAYER_PROVIDER, SocialLoginController.safeNext(next));
        states.save(pending);
        binding.issue(res, OidcBrowserBinding.WECHAT_COOKIE, pending.state(), false);
        res.sendRedirect(props.authorize() + "/connect/oauth2/authorize?appid=" + enc(h5.appId()) + "&redirect_uri="
                + enc(baseUrl + "/api/buyer/v1/auth/wechat/payer-callback")
                + "&response_type=code&scope=snsapi_base&state=" + enc(pending.state()) + "#wechat_redirect");
    }

    @Operation(summary = "公众号 H5：付款人静默授权回调（openid 记在会话里，跳回付款页）")
    @GetMapping("/payer-callback")
    void payerCallback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            HttpServletRequest http,
            HttpServletResponse res)
            throws IOException {
        OidcClient.Pending pending = states.take(state);
        // 没有绑定的回调不记付款人：否则别人能把自己的 openid 塞进买家的会话
        boolean bound = binding.verify(http, res, OidcBrowserBinding.WECHAT_COOKIE, state, false);
        if (pending == null || !PAYER_PROVIDER.equals(pending.provider()) || !bound) {
            res.sendRedirect("/");
            return;
        }
        if (code != null) {
            try {
                WechatConfiguration.WechatProperties.App h5 = requireApp("h5");
                WechatClient.Identity id = exchange(() -> wechat.oauth(h5.appId(), h5.appSecret(), code));
                WechatPayer.rememberPayer(http, id.openid());
            } catch (BizException e) {
                // 授权失败照样回付款页：收银台仍提示先授权，买家再点一次重试
                log.warn("wechat payer authorization failed: {}", e.code());
            }
        }
        res.sendRedirect(pending.next());
    }

    private WechatAuthApi.WechatLoginCommand command(
            String app,
            WechatConfiguration.WechatProperties.App cfg,
            WechatClient.Identity id,
            HttpServletRequest http) {
        return new WechatAuthApi.WechatLoginCommand(
                app,
                cfg.appId(),
                id.openid(),
                id.unionid(),
                BuyerAuthController.clientIp(http),
                http.getHeader("User-Agent"));
    }

    /** 站点没开放微信登录时，不去调微信。 */
    private void requireEnabled() {
        if (!auth.loginMethods().contains("wechat")) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }

    private WechatConfiguration.WechatProperties.App requireApp(String name) {
        WechatConfiguration.WechatProperties.App a = props.of(name);
        if (!a.enabled()) {
            log.warn("wechat login requested but shop.wechat.{} is not configured", name);
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        }
        return a;
    }

    private static <T> T exchange(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (WechatClient.WechatException e) {
            log.warn("wechat exchange failed: errcode={}", e.errcode());
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        } catch (org.springframework.web.client.RestClientException e) {
            log.warn("wechat exchange failed: {}", e.getClass().getSimpleName());
            throw new BizException(UserError.AUTH_WECHAT_FAILED);
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
