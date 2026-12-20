package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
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
 *
 * <p>PASSPORT 模式（变更 5-#785，规格 §7.1）：员工经 {@link PassportLoginController} 登录，本地 {@code /auth/login}、
 * {@code /auth/mfa/enroll}、{@code /auth/password}（自助改密）返回 404。
 *
 * <p>应急账号（规格 §7.8）：PASSPORT 模式下开关 {@code shop.auth.break-glass.enabled} 开启时，本地登录与首次绑定 TOTP 开放，但只接受
 * {@code break_glass=1} 的账号（由 user 模块判定，其余账号与密码错误同样按登录失败，不暴露谁是应急账号）；开关关闭时对所有人 404。
 * 应急会话绝对 2 小时，会话属性 {@code shop.breakGlass=true}，经 {@link AuthApi#recordBreakGlassLogin} 记录（审计与通知）；
 * 自助改密只对应急会话开放（凭证重置后须改密）。
 */
@Tag(name = "admin-auth")
@RestController
@RequestMapping("/api/admin/v1")
class AdminAuthController {

    static final Duration IDLE = Duration.ofMinutes(30);
    static final Duration ABSOLUTE = Duration.ofHours(12);
    /** 应急会话的绝对时长（规格 §7.8）。 */
    static final Duration BREAK_GLASS_ABSOLUTE = Duration.ofHours(2);

    /** 会话属性：本会话的登录方式（LOCAL / PASSPORT），/session 的 authMode 取它；退出时前端据此选退出接口。 */
    static final String AUTH_MODE_ATTR = "shop.authMode";
    /** 会话属性：应急账号会话（/session 的 breakGlass，前端据此显示告警条）。 */
    static final String BREAK_GLASS_ATTR = "shop.breakGlass";

    /** 会话属性：须先改密（重置凭证后的首次登录）；改密成功后清除。 */
    static final String MUST_CHANGE_PASSWORD_ATTR = "shop.mustChangePassword";

    static final String MODE_LOCAL = "LOCAL";
    static final String MODE_PASSPORT = "PASSPORT";

    private final AuthApi auth;
    private final Clock clock;
    private final StaffAuthProperties staffAuth;

    AdminAuthController(AuthApi auth, Clock clock, StaffAuthProperties staffAuth) {
        this.auth = auth;
        this.clock = clock;
        this.staffAuth = staffAuth;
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

    /**
     * @param breakGlass 应急账号会话（前端显示告警条）
     * @param authMode 本会话的登录方式：LOCAL / PASSPORT
     * @param siteCountry 站点国家（US / CN，中国站 C4-2d2，cn-#47）：后台页按站点显示公斤、省份等录入方式
     * @param siteBusinessZone 站点业务日时区（shop.site.business-zone，cn-#2）：后台页按它算“今天”、显示业务日口径的时间
     */
    record StaffSession(
            String staffId,
            String displayName,
            String sellerId,
            Set<String> permissions,
            boolean mustChangePassword,
            boolean breakGlass,
            String authMode,
            String siteCountry,
            String siteBusinessZone) {

        /** 旧构造器（变更 iteration-5 #919 之前）：业务日时区取当前站点。 */
        StaffSession(
                String staffId,
                String displayName,
                String sellerId,
                Set<String> permissions,
                boolean mustChangePassword,
                boolean breakGlass,
                String authMode,
                String siteCountry) {
            this(
                    staffId,
                    displayName,
                    sellerId,
                    permissions,
                    mustChangePassword,
                    breakGlass,
                    authMode,
                    siteCountry,
                    SiteContext.businessZone().getId());
        }

        /** 旧构造器（C4-2d2 之前）：站点国家取当前站点。 */
        StaffSession(
                String staffId,
                String displayName,
                String sellerId,
                Set<String> permissions,
                boolean mustChangePassword,
                boolean breakGlass,
                String authMode) {
            this(
                    staffId,
                    displayName,
                    sellerId,
                    permissions,
                    mustChangePassword,
                    breakGlass,
                    authMode,
                    SiteContext.country());
        }
    }

    @Operation(summary = "员工登录")
    @PublicEndpoint
    @PostMapping("/auth/login")
    LoginResponse login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        requireLocalLogin();
        AuthApi.AdminLoginResult r = auth.adminLogin(
                new AuthApi.AdminLoginCommand(req.email(), req.password(), req.totp(), http.getRemoteAddr()));
        return respond(r, http);
    }

    @Operation(summary = "首次登录绑定 TOTP 并登录")
    @PublicEndpoint
    @PostMapping("/auth/mfa/enroll")
    LoginResponse enroll(@Valid @RequestBody EnrollRequest req, HttpServletRequest http) {
        requireLocalLogin();
        return respond(auth.enrollAdminMfa(req.enrollToken(), req.totp()), http);
    }

    @Operation(summary = "当前员工会话（员工信息、权限点）；未登录返回 401")
    @StaffOnly
    @GetMapping("/session")
    StaffSession session(HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return view(p, http.getSession());
    }

    @Operation(summary = "修改自己的密码")
    @StaffOnly
    @PostMapping("/auth/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changePassword(@Valid @RequestBody ChangePasswordRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        // PASSPORT 模式下密码在 Passport 修改（个人安全页）；应急会话除外
        requireLocalLogin();
        if (staffAuth.staffMode() == StaffMode.PASSPORT
                && !Boolean.TRUE.equals(http.getSession().getAttribute(BREAK_GLASS_ATTR))) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        auth.changeAdminPassword(p.accountId(), req.currentPassword(), req.newPassword());
        // 改密后其他设备上的会话一律下线（旧密码可能已泄露，全局 review 2026-12-19 S-03）；当前会话保留
        auth.revokeOtherSessions(p.accountType(), p.accountId(), p.authSessionId());
        http.getSession().removeAttribute(MUST_CHANGE_PASSWORD_ATTR);
    }

    @Operation(operationId = "logout", summary = "登出")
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
        Instant absolute = now.plus(r.breakGlass() ? BREAK_GLASS_ABSOLUTE : ABSOLUTE);
        String sessionId = SessionLogin.rotate(http, IDLE);
        AuthApi.RecordLoginCommand record = new AuthApi.RecordLoginCommand(
                SessionPrincipal.ADMIN,
                r.accountId(),
                sessionId,
                null,
                http.getHeader("User-Agent"),
                http.getRemoteAddr(),
                absolute,
                false);
        AuthApi.LoginRecord rec = r.breakGlass() ? auth.recordBreakGlassLogin(record) : auth.recordLogin(record);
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
        HttpSession session = http.getSession();
        // 轮换会话 id 会带上旧属性（同一浏览器先前的本地或 Passport 会话）：认证相关属性逐个显式写入或清除，不依赖属性缺省
        session.setAttribute(AUTH_MODE_ATTR, MODE_LOCAL);
        session.removeAttribute(PassportLoginController.ID_TOKEN_ATTR);
        if (r.breakGlass()) {
            session.setAttribute(BREAK_GLASS_ATTR, Boolean.TRUE);
        } else {
            session.removeAttribute(BREAK_GLASS_ATTR);
        }
        if (r.mustChangePassword()) {
            session.setAttribute(MUST_CHANGE_PASSWORD_ATTR, Boolean.TRUE);
        } else {
            session.removeAttribute(MUST_CHANGE_PASSWORD_ATTR);
        }
        return new LoginResponse("LOGGED_IN", view(p, session), null, null, null);
    }

    /**
     * PASSPORT 模式下本地登录、绑定 TOTP、自助改密不存在（404），应急开关开启时除外。这里只看模式与开关、不看账号：
     * 开关开启后是否应急账号由 user 模块在密码比对之后判定，失败与密码错误相同。
     */
    private void requireLocalLogin() {
        if (staffAuth.staffMode() == StaffMode.PASSPORT
                && !staffAuth.breakGlass().isEnabled()) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    private static StaffSession view(SessionPrincipal p, HttpSession session) {
        Object mode = session.getAttribute(AUTH_MODE_ATTR);
        return new StaffSession(
                String.valueOf(p.accountId()),
                p.displayName(),
                String.valueOf(p.sellerId()),
                new TreeSet<>(p.permissions()),
                Boolean.TRUE.equals(session.getAttribute(MUST_CHANGE_PASSWORD_ATTR)),
                Boolean.TRUE.equals(session.getAttribute(BREAK_GLASS_ATTR)),
                mode instanceof String m ? m : MODE_LOCAL,
                SiteContext.country(),
                SiteContext.businessZone().getId());
    }
}
