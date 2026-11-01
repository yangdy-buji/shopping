package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuthApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工登录（API 与鉴权规范 §8）：邮箱 + 密码 + 强制 TOTP；首次登录先绑定 TOTP。
 * 会话空闲 30 分钟、绝对 12 小时；一期员工的商家视角固定为自营（seller_id = 1）。
 */
@Tag(name = "admin-auth")
@RestController
@RequestMapping("/api/admin/v1")
class AdminAuthController {

    static final Duration IDLE = Duration.ofMinutes(30);
    static final Duration ABSOLUTE = Duration.ofHours(12);

    private final AuthApi auth;
    private final Clock clock;

    AdminAuthController(AuthApi auth, Clock clock) {
        this.auth = auth;
        this.clock = clock;
    }

    record LoginRequest(@NotBlank String email, @NotBlank String password, String totp) {}

    record EnrollRequest(
            @NotBlank String enrollToken, @NotBlank String totp) {}

    record ChangePasswordRequest(
            @NotBlank String currentPassword, @NotBlank String newPassword) {}

    /**
     * @param status LOGGED_IN / MFA_ENROLL_REQUIRED
     * @param otpauthUri 绑定 TOTP 时展示为二维码；totpSecret 供手动输入
     */
    record LoginResponse(
            String status, StaffSession session, String enrollToken, String otpauthUri, String totpSecret) {}

    record StaffSession(
            String staffId, String displayName, String sellerId, Set<String> permissions, boolean mustChangePassword) {}

    @Operation(summary = "员工登录")
    @PublicEndpoint
    @PostMapping("/auth/login")
    LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        AuthApi.AdminLoginResult r = auth.adminLogin(
                new AuthApi.AdminLoginCommand(req.email(), req.password(), req.totp(), http.getRemoteAddr()));
        return respond(r, http);
    }

    @Operation(summary = "首次登录绑定 TOTP 并登录")
    @PublicEndpoint
    @PostMapping("/auth/mfa/enroll")
    LoginResponse enroll(@Valid @RequestBody EnrollRequest req, HttpServletRequest http) {
        return respond(auth.enrollAdminMfa(req.enrollToken(), req.totp()), http);
    }

    @Operation(summary = "当前员工会话（员工信息、权限点）；未登录返回 401")
    @StaffOnly
    @GetMapping("/session")
    StaffSession session(HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        Object mustChange = http.getSession().getAttribute("shop.mustChangePassword");
        return view(p, Boolean.TRUE.equals(mustChange));
    }

    @Operation(summary = "修改自己的密码")
    @StaffOnly
    @PostMapping("/auth/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@Valid @RequestBody ChangePasswordRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        auth.changeAdminPassword(p.accountId(), req.currentPassword(), req.newPassword());
        http.getSession().removeAttribute("shop.mustChangePassword");
    }

    @Operation(summary = "登出")
    @PublicEndpoint
    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest http) {
        Auth.current(http)
                .filter(SessionPrincipal::isAdmin)
                .ifPresent(p -> auth.revokeSession(p.accountType(), p.accountId(), p.authSessionId()));
        SessionLogin.logout(http);
    }

    private LoginResponse respond(AuthApi.AdminLoginResult r, HttpServletRequest http) {
        if (!"LOGGED_IN".equals(r.status())) {
            return new LoginResponse(r.status(), null, r.enrollToken(), r.otpauthUri(), r.totpSecret());
        }
        Instant now = clock.instant();
        Instant absolute = now.plus(ABSOLUTE);
        String sessionId = SessionLogin.rotate(http, IDLE);
        AuthApi.LoginRecord rec = auth.recordLogin(new AuthApi.RecordLoginCommand(
                SessionPrincipal.ADMIN,
                r.accountId(),
                sessionId,
                null,
                http.getHeader("User-Agent"),
                http.getRemoteAddr(),
                absolute,
                false));
        SessionPrincipal p = new SessionPrincipal(
                SessionPrincipal.ADMIN,
                r.accountId(),
                MerchantApi.SELF_SELLER_ID,
                r.name(),
                Set.copyOf(r.permissions()),
                now,
                absolute,
                rec.authSessionId());
        SessionLogin.bind(http, p);
        if (r.mustChangePassword()) {
            http.getSession().setAttribute("shop.mustChangePassword", Boolean.TRUE);
        }
        return new LoginResponse("LOGGED_IN", view(p, r.mustChangePassword()), null, null, null);
    }

    private static StaffSession view(SessionPrincipal p, boolean mustChange) {
        return new StaffSession(
                String.valueOf(p.accountId()),
                p.displayName(),
                String.valueOf(p.sellerId()),
                new TreeSet<>(p.permissions()),
                mustChange);
    }
}
