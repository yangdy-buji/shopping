package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.ClientHeaders;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 手机号注册、密码登录与找回密码（中国站注册登录分离，cn-#97）：站点登录方式含 {@code password} 时开放，否则 403 AUTH_LOGIN_METHOD_DISABLED。
 * 会话的建立与轮换同验证码登录（{@link BuyerAuthController#establish}）。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth")
class BuyerPasswordController {

    private final BuyerPasswordApi passwords;
    private final BuyerAuthController login;
    private final SysConfig config;
    private final Clock clock;
    private final WechatPayer wechatPayer;
    private final String privacyVersion;

    BuyerPasswordController(
            BuyerPasswordApi passwords,
            BuyerAuthController login,
            SysConfig config,
            Clock clock,
            WechatPayer wechatPayer,
            @Value("${shop.legal.privacy-version:2026-11-01}") String privacyVersion) {
        this.passwords = passwords;
        this.login = login;
        this.config = config;
        this.clock = clock;
        this.wechatPayer = wechatPayer;
        this.privacyVersion = privacyVersion;
    }

    /** @param challengeToken 返回 RISK_CHALLENGE_REQUIRED 后完成人机验证得到的令牌，可空 */
    record PhoneOtpRequest(@NotBlank String phone, String challengeToken) {
        @Override
        public String toString() {
            return "PhoneOtpRequest[phone=***]";
        }
    }

    /** @param agreementAccepted 勾选了“已阅读并同意《用户协议》《隐私政策》，并确认已年满十四周岁”（cn-#63），必须为 true */
    record PhoneRegisterRequest(
            @NotBlank String challengeId,
            @NotBlank String phone,
            @NotBlank String code,
            Boolean agreementAccepted,
            String challengeToken) {
        @Override
        public String toString() {
            return "PhoneRegisterRequest[challengeId=" + challengeId + ", phone=***]";
        }
    }

    /**
     * @param challengeToken 返回 RISK_CHALLENGE_REQUIRED（连续输错多次）后完成人机验证得到的令牌，可空
     * @param wechatBindToken 小程序登录时传 {@code POST /auth/wechat/login} 返回的 bindToken：不绑定微信，只让本次登录能用当前微信付款
     *     （cn-#156）；令牌过期 AUTH_SOCIAL_BIND_EXPIRED，重新取；其他端不传
     */
    record PasswordLoginRequest(
            @NotBlank String phone, @NotBlank String password, String challengeToken, String wechatBindToken) {
        @Override
        public String toString() {
            return "PasswordLoginRequest[phone=***, password=***]";
        }
    }

    record PasswordResetRequest(
            @NotBlank String challengeId,
            @NotBlank String phone,
            @NotBlank String code,
            @NotBlank String newPassword) {
        @Override
        public String toString() {
            return "PasswordResetRequest[challengeId=" + challengeId + ", phone=***, password=***]";
        }
    }

    /** @param currentPassword 已设过密码时必填 */
    record PasswordSetRequest(
            String currentPassword, @NotBlank String newPassword) {
        @Override
        public String toString() {
            return "PasswordSetRequest[password=***]";
        }
    }

    /**
     * @param available 本站开放密码登录且账号有手机号
     * @param passwordSet 已设过密码
     */
    record PasswordStatusResponse(boolean available, boolean passwordSet) {}

    @Operation(summary = "注册：给未注册的手机号发短信验证码；已注册时不发，409 AUTH_PHONE_REGISTERED")
    @PostMapping("/register/otp")
    BuyerAuthController.SendOtpResponse sendRegisterOtp(
            @Valid @RequestBody PhoneOtpRequest req, HttpServletRequest http, HttpServletResponse res) {
        return sent(passwords.sendRegisterOtp(command(req, http, res)));
    }

    @Operation(summary = "注册：校验短信验证码，建账号并登录；之后可用 PUT /auth/password 设密码")
    @PostMapping("/register")
    BuyerAuthController.BuyerSessionResponse register(
            @Valid @RequestBody PhoneRegisterRequest req, HttpServletRequest http, HttpServletResponse res) {
        return signedIn(
                passwords.register(new AuthApi.VerifyPhoneOtpCommand(
                        BuyerAuthController.parseId(req.challengeId()),
                        req.phone(),
                        req.code(),
                        LegalVersions.termsVersion(config),
                        privacyVersion,
                        BuyerAuthController.clientIp(http),
                        http.getHeader("User-Agent"),
                        req.challengeToken(),
                        req.agreementAccepted(),
                        ClientHeaders.clientType(http))),
                http,
                res);
    }

    @Operation(summary = "手机号 + 密码登录；手机号未注册、没设密码与密码错误同一错误 AUTH_PHONE_LOGIN_FAILED，多次错误后 AUTH_PASSWORD_LOCKED")
    @PostMapping("/password/login")
    BuyerAuthController.BuyerSessionResponse passwordLogin(
            @Valid @RequestBody PasswordLoginRequest req, HttpServletRequest http, HttpServletResponse res) {
        String token = req.wechatBindToken();
        // 先核对令牌再验密码：令牌过期时不占密码尝试次数
        String openid = token == null || token.isBlank() ? null : wechatPayer.pendingMiniprogramOpenid(token);
        BuyerAuthController.BuyerSessionResponse session = signedIn(
                passwords.login(new BuyerPasswordApi.PasswordLoginCommand(
                        req.phone(), req.password(), BuyerAuthController.clientIp(http), req.challengeToken())),
                http,
                res);
        if (openid != null) {
            // 会话建好之后再记：换账号登录时 establish 会清掉旧会话的属性
            WechatPayer.rememberMiniprogramPayer(http, openid);
        }
        return session;
    }

    @Operation(summary = "忘记密码：给已注册的手机号发短信验证码；未注册时不发，AUTH_PHONE_NOT_REGISTERED")
    @PostMapping("/password/reset/otp")
    BuyerAuthController.SendOtpResponse sendPasswordResetOtp(
            @Valid @RequestBody PhoneOtpRequest req, HttpServletRequest http, HttpServletResponse res) {
        return sent(passwords.sendResetOtp(command(req, http, res)));
    }

    @Operation(summary = "忘记密码：校验短信验证码并设新密码，登出其他设备，当前浏览器登录；密码不合规时验证码不消耗")
    @PostMapping("/password/reset")
    BuyerAuthController.BuyerSessionResponse resetPassword(
            @Valid @RequestBody PasswordResetRequest req, HttpServletRequest http, HttpServletResponse res) {
        long current = Auth.current(http)
                .filter(SessionPrincipal::isBuyer)
                .map(SessionPrincipal::authSessionId)
                .orElse(0L);
        return signedIn(
                passwords.reset(new BuyerPasswordApi.ResetPasswordCommand(
                        BuyerAuthController.parseId(req.challengeId()),
                        req.phone(),
                        req.code(),
                        req.newPassword(),
                        current)),
                http,
                res);
    }

    @Operation(summary = "当前账号的密码状态：本站是否开放密码登录、是否已设密码")
    @BuyerOnly
    @GetMapping("/password")
    PasswordStatusResponse passwordStatus(HttpServletRequest http) {
        BuyerPasswordApi.PasswordStatus s = passwords.status(Auth.buyer(http).accountId());
        return new PasswordStatusResponse(s.available(), s.passwordSet());
    }

    @Operation(summary = "设置或修改密码，登出其他设备：首次设置要求 15 分钟内登录过（否则 401 AUTH_REAUTH_REQUIRED），修改须给当前密码；不发短信")
    @BuyerOnly
    @PutMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setPassword(@Valid @RequestBody PasswordSetRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        passwords.setPassword(new BuyerPasswordApi.SetPasswordCommand(
                p.accountId(),
                req.currentPassword(),
                req.newPassword(),
                p.recentlyAuthenticated(clock.instant()),
                p.authSessionId()));
    }

    private AuthApi.SendPhoneOtpCommand command(PhoneOtpRequest req, HttpServletRequest http, HttpServletResponse res) {
        return new AuthApi.SendPhoneOtpCommand(
                req.phone(), BuyerAuthController.clientIp(http), login.deviceId(http, res), req.challengeToken());
    }

    private static BuyerAuthController.SendOtpResponse sent(AuthApi.SendOtpResult r) {
        return new BuyerAuthController.SendOtpResponse(String.valueOf(r.challengeId()), r.cooldownSeconds());
    }

    private BuyerAuthController.BuyerSessionResponse signedIn(
            AuthApi.BuyerLoginResult r, HttpServletRequest http, HttpServletResponse res) {
        String sid = login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(
                String.valueOf(r.userId()), r.displayName(), r.newlyRegistered(), login.sessionTokenFor(http, sid));
    }
}
