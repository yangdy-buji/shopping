package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.analytics.api.TouchpointApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.web.buyer.analytics.AnonymousVisitor;
import com.yuanyuan.web.buyer.analytics.FunnelRecorder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家登录（用户、商家与权限“邮箱验证码一步登录或注册”；API 与鉴权规范 §7）：
 * 会话滑动 30 天、绝对 90 天；登录时轮换会话 id；新设备登录发提醒邮件。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth")
class BuyerAuthController {

    static final Duration IDLE = Duration.ofDays(30);
    static final Duration ABSOLUTE = Duration.ofDays(90);
    static final String DEVICE_COOKIE = "SHOP_DID";

    private final AuthApi auth;
    private final Clock clock;
    private final SysConfig config;
    private final String privacyVersion;
    private final boolean secureCookies;
    private final BuyerSessionRecheck recheck;
    private final TouchpointApi touchpoints;
    private final FunnelRecorder funnel;
    private final boolean headerSession;

    BuyerAuthController(
            AuthApi auth,
            Clock clock,
            SysConfig config,
            BuyerSessionRecheck recheck,
            TouchpointApi touchpoints,
            FunnelRecorder funnel,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion,
            @Value("${shop.security.secure-cookies:true}") boolean secureCookies,
            @Value("${shop.auth.header-session.enabled:false}") boolean headerSession) {
        this.auth = auth;
        this.headerSession = headerSession;
        this.clock = clock;
        this.config = config;
        this.privacyVersion = privacyVersion;
        this.secureCookies = secureCookies;
        this.recheck = recheck;
        this.touchpoints = touchpoints;
        this.funnel = funnel;
    }

    /**
     * 邮箱与手机号二选一（手机号为中国站 cn-#27，按站点参数 shop.auth.login-methods 开放）。
     *
     * @param challengeToken 返回 RISK_CHALLENGE_REQUIRED（带 challengeProvider）后完成人机验证得到的令牌，可空
     * @param wechatBind 微信登录首次绑定手机号时传 true：注册与登录分开的站点（cn-#97）只在这时给未注册的手机号发码
     */
    record SendOtpRequest(String email, String phone, String challengeToken, Boolean wechatBind) {
        @Override
        public String toString() {
            return "SendOtpRequest[email=***, phone=***]";
        }
    }

    /** challengeId 为字符串：雪花 id 超出 JavaScript 安全整数范围。 */
    record SendOtpResponse(String challengeId, int cooldownSeconds) {}

    /**
     * 邮箱与手机号二选一，须与发送时相同；marketingEmailOptIn 只对邮箱注册有效。
     *
     * @param agreementAccepted 勾选了“已阅读并同意《用户协议》《隐私政策》，并确认已年满十四周岁”（中国站 cn-#63）：站点要求时手机号新注册必须为 true，
     *     否则 422 AUTH_SIGNUP_AGREEMENT_REQUIRED（验证码不消耗）；已有账号登录不看
     */
    record VerifyOtpRequest(
            @NotBlank String challengeId,
            String email,
            String phone,
            @NotBlank String code,
            Boolean marketingEmailOptIn,
            String challengeToken,
            Boolean agreementAccepted) {
        @Override
        public String toString() {
            return "VerifyOtpRequest[challengeId=" + challengeId + ", email=***, phone=***]";
        }
    }

    /**
     * @param sessionToken 只给请求头会话的小程序 / App（中国站 cn-#28）：本次登录的会话 ID，之后放在 X-Session-Token；浏览器为空（会话在 Cookie）
     */
    record BuyerSessionResponse(String userId, String displayName, boolean newlyRegistered, String sessionToken) {
        BuyerSessionResponse(String userId, String displayName, boolean newlyRegistered) {
            this(userId, displayName, newlyRegistered, null);
        }

        @Override
        public String toString() {
            return "BuyerSessionResponse[userId=" + userId + ", newlyRegistered=" + newlyRegistered + "]";
        }
    }

    record SessionItem(String sessionId, String deviceLabel, String ipRegion, Instant createdAt, boolean current) {}

    @Operation(summary = "发送验证码（邮箱或手机号二选一，60 秒冷却；登录方式见站点设置 loginMethods）；中国站手机号未注册时不发，AUTH_PHONE_NOT_REGISTERED")
    @PostMapping("/otp/send")
    SendOtpResponse sendOtp(@Valid @RequestBody SendOtpRequest req, HttpServletRequest http, HttpServletResponse res) {
        boolean byPhone = byPhone(req.email(), req.phone());
        String device = deviceId(http, res);
        AuthApi.SendOtpResult r = byPhone
                ? auth.sendPhoneOtp(new AuthApi.SendPhoneOtpCommand(
                        req.phone(),
                        clientIp(http),
                        device,
                        req.challengeToken(),
                        Boolean.TRUE.equals(req.wechatBind())))
                : auth.sendOtp(new AuthApi.SendOtpCommand(req.email(), clientIp(http), device, req.challengeToken()));
        return new SendOtpResponse(String.valueOf(r.challengeId()), r.cooldownSeconds());
    }

    @Operation(summary = "校验验证码并登录；邮箱或手机号未注册则同时注册（中国站手机号除外，注册走 /auth/register）")
    @PostMapping("/otp/verify")
    BuyerSessionResponse verifyOtp(
            @Valid @RequestBody VerifyOtpRequest req, HttpServletRequest http, HttpServletResponse res) {
        if (byPhone(req.email(), req.phone())) {
            AuthApi.BuyerLoginResult r = auth.verifyPhoneOtp(new AuthApi.VerifyPhoneOtpCommand(
                    parseId(req.challengeId()),
                    req.phone(),
                    req.code(),
                    LegalVersions.termsVersion(config),
                    privacyVersion,
                    clientIp(http),
                    http.getHeader("User-Agent"),
                    req.challengeToken(),
                    req.agreementAccepted(),
                    ClientHeaders.clientType(http)));
            String sid = establish(r, http, res);
            return new BuyerSessionResponse(
                    String.valueOf(r.userId()), r.displayName(), r.newlyRegistered(), sessionTokenFor(http, sid));
        }
        AuthApi.BuyerLoginResult r = auth.verifyOtp(new AuthApi.VerifyOtpCommand(
                parseId(req.challengeId()),
                req.email(),
                req.code(),
                // 注册时记录提交时刻的当前条款版本（sys_config site.legal.terms-version，服务端为准）
                LegalVersions.termsVersion(config),
                privacyVersion,
                Boolean.TRUE.equals(req.marketingEmailOptIn()),
                clientIp(http),
                http.getHeader("User-Agent"),
                req.challengeToken()));
        String sid = establish(r, http, res);
        return new BuyerSessionResponse(
                String.valueOf(r.userId()), r.displayName(), r.newlyRegistered(), sessionTokenFor(http, sid));
    }

    @Operation(summary = "当前买家会话；未登录、账号已封禁或注销返回 401（每次复核账号状态，显示名取最新）")
    @BuyerOnly
    @GetMapping("/session")
    BuyerSessionResponse session(HttpServletRequest http) {
        SessionPrincipal p = recheck.refresh(http, Auth.buyer(http))
                .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
        return new BuyerSessionResponse(String.valueOf(p.accountId()), p.displayName(), false);
    }

    @Operation(summary = "登出当前设备")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http) {
        Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .ifPresent(p -> auth.revokeSession(p.accountType(), p.accountId(), p.authSessionId()));
        SessionLogin.logout(http);
    }

    @Operation(summary = "登出全部设备")
    @BuyerOnly
    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logoutAll(HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        auth.revokeAll(p.accountType(), p.accountId());
        SessionLogin.logout(http);
    }

    @Operation(summary = "登录设备列表")
    @BuyerOnly
    @GetMapping("/sessions")
    List<SessionItem> sessions(HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        return auth
                .listSessions(p.accountType(), p.accountId(), http.getSession().getId())
                .stream()
                .map(s -> new SessionItem(
                        String.valueOf(s.sessionId()), s.deviceLabel(), s.ipRegion(), s.createdAt(), s.current()))
                .toList();
    }

    @Operation(summary = "远程登出某个设备")
    @BuyerOnly
    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revoke(@PathVariable String sessionId, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        auth.revokeSession(p.accountType(), p.accountId(), parseId(sessionId));
    }

    record RevokeByTokenRequest(@NotBlank String token) {}

    record RevokeByTokenResponse(boolean revoked) {}

    /**
     * 新设备提醒邮件中的“不是我”：邮件链接指向买家站确认页（/account/sessions/revoke?token=…），由页面 POST 到这里。
     * 不用 GET 直接登出：邮件安全网关会预取链接，GET 会误登出买家自己的新设备。令牌一次性。
     */
    @Operation(summary = "“不是我”：凭邮件中的一次性令牌登出该设备")
    @PostMapping("/sessions/revoke")
    RevokeByTokenResponse revokeByToken(@Valid @RequestBody RevokeByTokenRequest req) {
        return new RevokeByTokenResponse(auth.revokeByToken(req.token()));
    }

    // ---------- 供社交登录回调复用 ----------

    /** 请求头会话的客户端拿到会话 ID（同时在 X-Session-Token 响应头）；浏览器为 null，会话 ID 不进响应体。 */
    String sessionTokenFor(HttpServletRequest http, String sessionId) {
        return ClientHeaders.headerSession(http, headerSession) ? sessionId : null;
    }

    /**
     * 轮换会话并登录，返回新的会话 ID。
     *
     * <p>已登录状态下再次登录（切换账号或重新登录，全局 review 2026-12-19 S-04）：换了账号时清掉上一个账号留在会话里的属性
     * （轮换会话 ID 会保留属性）；新会话建好后吊销原来的设备登录记录——放在最后，因为吊销会删掉记录对应的在线会话，轮换之后旧 ID 已不存在。
     */
    String establish(AuthApi.BuyerLoginResult r, HttpServletRequest http, HttpServletResponse res) {
        Instant now = clock.instant();
        Instant absolute = now.plus(ABSOLUTE);
        SessionPrincipal previous =
                Auth.current(http).filter(SessionPrincipal::isBuyer).orElse(null);
        String sessionId = SessionLogin.rotate(http, IDLE);
        if (previous != null && previous.accountId() != r.userId()) {
            jakarta.servlet.http.HttpSession session = http.getSession(false);
            java.util.Collections.list(session.getAttributeNames()).forEach(session::removeAttribute);
        }
        AuthApi.LoginRecord rec = auth.recordLogin(new AuthApi.RecordLoginCommand(
                SessionPrincipal.BUYER,
                r.userId(),
                sessionId,
                deviceId(http, res),
                http.getHeader("User-Agent"),
                clientIp(http),
                absolute,
                r.newlyRegistered()));
        SessionLogin.bind(
                http,
                new SessionPrincipal(
                        SessionPrincipal.BUYER,
                        r.userId(),
                        null,
                        r.displayName(),
                        Set.of(),
                        now,
                        absolute,
                        rec.authSessionId()));
        mergeTouchpoints(http, r.userId());
        // 漏斗：把该浏览器的匿名访客 id 关联到用户（分析服务的 $identify，平台 SPI K2 步骤 4）；失败只告警
        funnel.identify(http, r.userId());
        retire(previous);
        return sessionId;
    }

    /** 吊销被新登录顶掉的设备登录记录；失败只告警，不影响本次登录（记录已吊销或已清理时）。 */
    private void retire(SessionPrincipal previous) {
        if (previous == null) {
            return;
        }
        try {
            auth.revokeSession(previous.accountType(), previous.accountId(), previous.authSessionId());
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(BuyerAuthController.class)
                    .warn(
                            "could not revoke the replaced login session: {}",
                            e.getClass().getSimpleName());
        }
    }

    /** 登录成功：把该浏览器匿名访客 id（yy_aid）下的触点归到该用户（平台 SPI K1 步骤 7）；失败只告警，不影响登录。 */
    private void mergeTouchpoints(HttpServletRequest http, long userId) {
        String anonId = AnonymousVisitor.of(http);
        if (anonId == null) {
            return;
        }
        try {
            touchpoints.mergeToUser(anonId, userId);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(BuyerAuthController.class)
                    .warn("touchpoint merge failed: {}", e.getClass().getSimpleName());
        }
    }

    String deviceId(HttpServletRequest http, HttpServletResponse res) {
        // 小程序 / App 不保存 Cookie：用客户端自己的设备 id（X-Device-Id），否则每次登录都是“新设备”（cn-#28）
        if (ClientHeaders.headerSession(http, headerSession)) {
            String native_ = ClientHeaders.deviceId(http);
            return native_ != null ? native_ : Hashes.randomToken(16);
        }
        if (http.getCookies() != null) {
            for (Cookie c : http.getCookies()) {
                if (DEVICE_COOKIE.equals(c.getName()) && c.getValue().length() >= 16) {
                    return c.getValue();
                }
            }
        }
        Object pending = http.getAttribute(DEVICE_COOKIE);
        if (pending != null) {
            return (String) pending;
        }
        String id = Hashes.randomToken(16);
        http.setAttribute(DEVICE_COOKIE, id);
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(DEVICE_COOKIE, id)
                        .path("/")
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Lax")
                        .maxAge(Duration.ofDays(400))
                        .build()
                        .toString());
        return id;
    }

    static String clientIp(HttpServletRequest http) {
        return http.getRemoteAddr();
    }

    /** 邮箱与手机号二选一：只给手机号走手机号验证码；两个都给按参数错误拒绝，都不给按邮箱为空处理。 */
    private static boolean byPhone(String email, String phone) {
        boolean hasEmail = email != null && !email.isBlank();
        boolean hasPhone = phone != null && !phone.isBlank();
        if (hasEmail && hasPhone) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT, CommonError.COMMON_INVALID_ARGUMENT.defaultMessage());
        }
        return hasPhone;
    }

    static long parseId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
