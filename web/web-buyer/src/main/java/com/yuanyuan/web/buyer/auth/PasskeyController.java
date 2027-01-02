package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PasskeyApi;
import com.yuanyuan.user.api.UserError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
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
 * 通行密钥（指纹 / 面容登录，中国站 cn-#152）。二进制字段一律 base64url（不补位）。登录的挑战绑定发起的浏览器：
 * 取挑战时下发 HttpOnly Cookie，提交时核对，别人的登录结果不能塞进这个浏览器。只给浏览器用，小程序仍用微信登录。
 */
@Tag(name = "buyer-auth")
@RestController
@RequestMapping("/api/buyer/v1/auth/passkeys")
class PasskeyController {

    static final String BIND_COOKIE = "SHOP_PK_BIND";
    private static final String PATH = "/api/buyer/v1/auth/passkeys";
    /** 单个二进制字段的上限（base64url 字符数）；正常的开通结果在 1 KB 左右。 */
    private static final int MAX_FIELD = 16_384;

    private final PasskeyApi passkeys;
    private final BuyerAuthController login;
    private final boolean secure;

    PasskeyController(
            PasskeyApi passkeys,
            BuyerAuthController login,
            @Value("${shop.security.secure-cookies:true}") boolean secure) {
        this.passkeys = passkeys;
        this.login = login;
        this.secure = secure;
    }

    record PasskeyLoginOptionsResponse(String challenge, String rpId, int timeoutSeconds) {}

    record PasskeyLoginRequest(
            @NotBlank @Size(max = MAX_FIELD) String credentialId,
            @Size(max = MAX_FIELD) String userHandle,
            @NotBlank @Size(max = MAX_FIELD) String clientDataJSON,
            @NotBlank @Size(max = MAX_FIELD) String authenticatorData,
            @NotBlank @Size(max = MAX_FIELD) String signature) {
        @Override
        public String toString() {
            return "PasskeyLoginRequest[***]";
        }
    }

    /**
     * @param passkeyId 字符串：雪花 id 超出 JavaScript 安全整数范围
     * @param credentialId 设备凭证 id（base64url），与登录时提交的 credentialId 相同；页面用它认出本机
     */
    record PasskeyItemResponse(
            String passkeyId, String label, Instant createdAt, Instant lastUsedAt, String credentialId) {}

    /**
     * @param available 本站开放且账号有手机号
     * @param limit 每个账号最多几台（sys_config user.passkey.max-per-account）
     */
    record PasskeyListResponse(boolean available, int limit, List<PasskeyItemResponse> items) {}

    /** @param challengeToken 返回 RISK_CHALLENGE_REQUIRED 后完成人机验证得到的令牌，可空 */
    record PasskeyCodeRequest(String challengeToken) {}

    record PasskeyCodeResponse(String challengeId, String maskedPhone, int cooldownSeconds) {}

    record PasskeyConfirmRequest(
            @NotBlank String challengeId, @NotBlank String code) {
        @Override
        public String toString() {
            return "PasskeyConfirmRequest[challengeId=" + challengeId + "]";
        }
    }

    record PasskeyDescriptor(String id, List<String> transports) {}

    /** @param accountName 设备上显示的账号名（掩码手机号） */
    record PasskeyRegistrationOptionsResponse(
            String challenge,
            String rpId,
            String rpName,
            String userId,
            String accountName,
            List<Integer> algorithms,
            List<PasskeyDescriptor> excludeCredentials,
            int timeoutSeconds) {}

    record PasskeyRegisterRequest(
            @NotBlank @Size(max = MAX_FIELD) String clientDataJSON,
            @NotBlank @Size(max = MAX_FIELD) String attestationObject,
            @Size(max = 10) List<String> transports) {
        @Override
        public String toString() {
            return "PasskeyRegisterRequest[***]";
        }
    }

    @Operation(summary = "指纹 / 面容登录：取挑战（5 分钟有效、只能用一次、只在本浏览器有效）；本站是否开放见站点设置 passkeyLogin")
    @PostMapping("/login/options")
    PasskeyLoginOptionsResponse loginOptions(HttpServletRequest http, HttpServletResponse res) {
        String browserKey = Hashes.randomToken();
        PasskeyApi.LoginOptions o = passkeys.loginOptions(browserKey, BuyerAuthController.clientIp(http));
        bind(res, browserKey, Duration.ofSeconds(o.timeoutSeconds()));
        noStore(res);
        return new PasskeyLoginOptionsResponse(encode(o.challenge()), o.rpId(), o.timeoutSeconds());
    }

    @Operation(summary = "指纹 / 面容登录：提交设备签名并登录；失败统一 AUTH_PASSKEY_FAILED，挑战过期为 AUTH_PASSKEY_EXPIRED。不能注册新账号")
    @PostMapping("/login")
    BuyerAuthController.BuyerSessionResponse login(
            @Valid @RequestBody PasskeyLoginRequest req, HttpServletRequest http, HttpServletResponse res) {
        String browserKey = cookie(http);
        bind(res, "", Duration.ZERO);
        AuthApi.BuyerLoginResult r = passkeys.login(new PasskeyApi.LoginCommand(
                browserKey,
                decode(req.credentialId(), UserError.AUTH_PASSKEY_FAILED),
                req.userHandle() == null ? null : decode(req.userHandle(), UserError.AUTH_PASSKEY_FAILED),
                decode(req.clientDataJSON(), UserError.AUTH_PASSKEY_FAILED),
                decode(req.authenticatorData(), UserError.AUTH_PASSKEY_FAILED),
                decode(req.signature(), UserError.AUTH_PASSKEY_FAILED)));
        String sid = login.establish(r, http, res);
        return new BuyerAuthController.BuyerSessionResponse(
                String.valueOf(r.userId()), r.displayName(), false, login.sessionTokenFor(http, sid));
    }

    @Operation(summary = "已开通指纹 / 面容登录的设备")
    @BuyerOnly
    @GetMapping
    PasskeyListResponse list(HttpServletRequest http) {
        PasskeyApi.PasskeyList l = passkeys.list(Auth.buyer(http).accountId());
        return new PasskeyListResponse(
                l.available(),
                l.limit(),
                l.items().stream().map(PasskeyController::item).toList());
    }

    @Operation(summary = "开通或删除前确认本人：给账号手机号发短信验证码")
    @BuyerOnly
    @PostMapping("/verification")
    PasskeyCodeResponse sendCode(
            @RequestBody PasskeyCodeRequest req, HttpServletRequest http, HttpServletResponse res) {
        PasskeyApi.CodeSent s = passkeys.sendCode(
                Auth.buyer(http).accountId(),
                BuyerAuthController.clientIp(http),
                login.deviceId(http, res),
                req.challengeToken());
        return new PasskeyCodeResponse(String.valueOf(s.challengeId()), s.maskedPhone(), s.cooldownSeconds());
    }

    @Operation(summary = "校验短信验证码；之后 10 分钟内可在当前登录会话里开通或删除")
    @BuyerOnly
    @PostMapping("/verification/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirm(@Valid @RequestBody PasskeyConfirmRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        passkeys.confirmCode(
                p.accountId(), p.authSessionId(), BuyerAuthController.parseId(req.challengeId()), req.code());
    }

    @Operation(summary = "开通：取创建参数；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED")
    @BuyerOnly
    @PostMapping("/registration/options")
    PasskeyRegistrationOptionsResponse registrationOptions(HttpServletRequest http, HttpServletResponse res) {
        SessionPrincipal p = Auth.buyer(http);
        PasskeyApi.RegistrationOptions o = passkeys.registrationOptions(p.accountId(), p.authSessionId());
        noStore(res);
        return new PasskeyRegistrationOptionsResponse(
                encode(o.challenge()),
                o.rpId(),
                o.rpName(),
                encode(o.userHandle()),
                o.accountName(),
                o.algorithms(),
                o.exclude().stream()
                        .map(e -> new PasskeyDescriptor(encode(e.credentialId()), e.transports()))
                        .toList(),
                o.timeoutSeconds());
    }

    @Operation(summary = "开通：提交设备创建的通行密钥；成功后发站内信提醒")
    @BuyerOnly
    @PostMapping
    PasskeyItemResponse register(@Valid @RequestBody PasskeyRegisterRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        return item(passkeys.register(new PasskeyApi.RegisterCommand(
                p.accountId(),
                p.authSessionId(),
                decode(req.clientDataJSON(), UserError.AUTH_PASSKEY_INVALID),
                decode(req.attestationObject(), UserError.AUTH_PASSKEY_INVALID),
                req.transports(),
                http.getHeader("User-Agent"))));
    }

    @Operation(summary = "删除一台设备的指纹 / 面容登录；没先确认短信验证码时 403 AUTH_PASSKEY_VERIFY_REQUIRED")
    @BuyerOnly
    @DeleteMapping("/{passkeyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable String passkeyId, HttpServletRequest http) {
        SessionPrincipal p = Auth.buyer(http);
        passkeys.remove(p.accountId(), p.authSessionId(), BuyerAuthController.parseId(passkeyId));
    }

    private static PasskeyItemResponse item(PasskeyApi.PasskeyItem i) {
        return new PasskeyItemResponse(
                String.valueOf(i.id()), i.label(), i.createdAt(), i.lastUsedAt(), encode(i.credentialId()));
    }

    private void bind(HttpServletResponse res, String value, Duration maxAge) {
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(BIND_COOKIE, value)
                        .path(PATH)
                        .httpOnly(true)
                        .secure(secure)
                        .sameSite("Strict")
                        .maxAge(maxAge)
                        .build()
                        .toString());
    }

    private static String cookie(HttpServletRequest http) {
        if (http.getCookies() == null) {
            return null;
        }
        for (Cookie c : http.getCookies()) {
            if (BIND_COOKIE.equals(c.getName()) && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }

    private static void noStore(HttpServletResponse res) {
        res.setHeader("Cache-Control", "no-store");
    }

    private static String encode(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] decode(String s, UserError error) {
        try {
            return Base64.getUrlDecoder().decode(s);
        } catch (IllegalArgumentException e) {
            throw new BizException(error);
        }
    }
}
