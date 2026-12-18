package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 员工经 Passport 登录（变更 5-#785，规格 §7.2，计划 Task 3）：
 *
 * <ul>
 *   <li>{@code GET /auth/passport/start?return=}：存 state / nonce / PKCE / 回跳路径，302 到 Passport 授权端点；
 *   <li>{@code GET /auth/passport/callback}：校验后建会话，302 到回跳路径；失败 302 到 {@code /login?error=<code>}；
 *   <li>{@code POST /auth/passport/logout}：删本地会话，返回 Passport 结束会话地址，由前端跳转；
 *   <li>{@code GET /auth/config}：登录页用的模式、应急登录开关与 Passport 控制台地址（两种模式都可用）。
 * </ul>
 *
 * start 与 callback 只在 PASSPORT 模式可用，LOCAL 模式 404（LOCAL 下不访问 Passport，Review Focus 4）。start 按 IP 限频，超限 302 到
 * {@code /login?error=rate_limited}（start 是整页跳转，429 只会让浏览器显示原始响应）。
 *
 * <p>浏览器绑定：start 下发只发往回调路径的 HttpOnly、SameSite=Lax Cookie（随机值，Redis 里只存哈希），callback 以常量时间比较，
 * 不一致或缺失按 {@code state_invalid}，并清除该 Cookie。别的浏览器拿到 state 与授权码也无法完成登录（登录 CSRF、授权码注入）。
 * 同一浏览器同时开两次登录时，先开的那次会因 Cookie 被覆盖而失败，重新登录即可。
 *
 * <p>会话：与本地登录相同（{@link SessionLogin#rotate}、{@code recordLogin}、{@link SessionLogin#bind}），空闲 30 分钟；权限取
 * {@code authz.permissions}，{@code authenticatedAt = auth_time}，{@code absoluteExpiresAt = auth_time + 12h}。影子账号每次重新读库，
 * 以库里的 status 为准（停用事件先于回调提交时拒绝登录，Review Focus 2）。
 *
 * <p>错误码的对应：IdP 回调带 {@code error}（如员工在 Passport 取消）按 {@code token_invalid}；影子账号解析被拒（同邮箱已关联别的
 * Passport 主体、邮箱缺失无法建号）按 {@code account_disabled}。日志只记 sub 前 8 位与原因类别，不记邮箱与令牌。
 */
@Tag(name = "admin-auth")
@RestController
@RequestMapping("/api/admin/v1/auth")
class PassportLoginController {

    private static final Logger log = LoggerFactory.getLogger(PassportLoginController.class);

    /** 会话属性：Passport 签发的 ID Token，退出时作 id_token_hint。 */
    static final String ID_TOKEN_ATTR = "shop.passport.idToken";

    static final Duration ABSOLUTE = Duration.ofHours(12);
    /** 比对删会话标记时容忍的跨实例时钟偏差。 */
    static final Duration REVOCATION_SKEW = Duration.ofSeconds(2);

    static final String LOGIN_ACTION = "system:auth:login";
    static final String LOGOUT_ACTION = "system:auth:logout";

    /** start 超限：start 是整页跳转，回登录页显示说明，而不是让浏览器显示 429 原始响应。 */
    static final String RATE_LIMITED = "rate_limited";

    /** 浏览器绑定 Cookie：只发往回调路径，10 分钟（与授权状态同寿）。 */
    static final String BINDING_COOKIE = "SHOP_ADMIN_OIDC";

    private final PassportOidc oidc;
    private final PassportStateStore states;
    private final StaffDirectoryApi directory;
    private final AuthApi auth;
    private final AuditApi audit;
    private final StaffAuthProperties staffAuth;
    private final PassportProperties passport;
    private final PassportStartRateLimiter startLimiter;
    private final StaffSessionRevoker revoker;
    private final Clock clock;
    private final boolean secureCookies;

    PassportLoginController(
            PassportOidc oidc,
            PassportStateStore states,
            StaffDirectoryApi directory,
            AuthApi auth,
            AuditApi audit,
            StaffAuthProperties staffAuth,
            PassportProperties passport,
            PassportStartRateLimiter startLimiter,
            StaffSessionRevoker revoker,
            Clock clock,
            @Value("${shop.security.secure-cookies:true}") boolean secureCookies) {
        this.oidc = oidc;
        this.states = states;
        this.directory = directory;
        this.auth = auth;
        this.audit = audit;
        this.staffAuth = staffAuth;
        this.passport = passport;
        this.startLimiter = startLimiter;
        this.revoker = revoker;
        this.clock = clock;
        this.secureCookies = secureCookies;
    }

    /**
     * @param mode LOCAL / PASSPORT
     * @param breakGlass PASSPORT 模式下是否开放本地应急登录（登录页据此显示应急表单）
     * @param consoleUrl Passport 控制台地址（员工账号与角色的管理入口）
     * @param appKey 本环境在 Passport 的应用键（成员与角色页 /apps/{appKey}/…；staging 为 shopping-staging）
     * @param brandName 站点品牌名（{@link SiteBrand}，后台登录页、侧栏与标签页标题用；后台验收 2026-12-18 D1）
     * @param brandWordmark 站点字标（如 vsgoods.com）
     */
    record StaffAuthConfig(
            String mode,
            boolean breakGlass,
            String consoleUrl,
            String appKey,
            String brandName,
            String brandWordmark) {}

    record PassportLogoutResponse(String endSessionUrl) {}

    @Operation(summary = "员工登录方式（登录页用）")
    @PublicEndpoint
    @GetMapping("/config")
    StaffAuthConfig config() {
        boolean passportMode = staffAuth.staffMode() == StaffMode.PASSPORT;
        return new StaffAuthConfig(
                staffAuth.staffMode().name(),
                passportMode && staffAuth.breakGlass().isEnabled(),
                passportMode ? passport.consoleUrl() : null,
                passportMode ? passport.appKey() : null,
                SiteBrand.name(),
                SiteBrand.wordmark());
    }

    @Operation(summary = "跳转到 Passport 登录（PASSPORT 模式）")
    @PublicEndpoint
    @GetMapping("/passport/start")
    void start(
            @RequestParam(name = "return", required = false) String returnTo,
            HttpServletRequest http,
            HttpServletResponse res) {
        requirePassportMode();
        try {
            startLimiter.check(http.getRemoteAddr());
        } catch (BizException e) {
            if (!CommonError.COMMON_RATE_LIMITED.name().equals(e.code())) {
                throw e;
            }
            log.warn("passport sign-in start rate limited");
            fail(res, RATE_LIMITED);
            return;
        }
        String binding = Hashes.randomToken();
        PassportOidc.Pending pending = oidc.newPending(returnTo, binding);
        String url;
        try {
            url = oidc.authorizationUrl(pending);
        } catch (PassportOidc.LoginFailure f) {
            log.warn("passport sign-in could not start: code={} reason={}", f.code(), f.getMessage());
            fail(res, f.code());
            return;
        }
        states.save(pending);
        bindingCookie(res, binding, PassportStateStore.TTL);
        redirect(res, url);
    }

    @Operation(summary = "Passport 登录回调（state + 浏览器绑定 Cookie 即其 CSRF 防护）")
    @PublicEndpoint
    @GetMapping("/passport/callback")
    void callback(
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String error,
            HttpServletRequest http,
            HttpServletResponse res) {
        requirePassportMode();
        String binding = readCookie(http, BINDING_COOKIE);
        bindingCookie(res, "", Duration.ZERO);
        PassportOidc.Pending pending = takeBoundState(state, binding, res);
        if (pending == null) {
            return;
        }
        if (rejectWithoutCode(error, code, res)) {
            return;
        }
        // 登录开始时刻（换令牌之前）：之后写下的删会话标记（安全事件、对账）使本次建的会话作废。减去 REVOCATION_SKEW 容忍
        // 写标记的实例与本实例的时钟偏差（代价：停用后 REVOCATION_SKEW 内恰好发起的登录会被作废一次，重新登录即可）
        Instant started = clock.instant().minus(REVOCATION_SKEW);
        PassportOidc.Verified v = completeLogin(pending, code, res);
        if (v == null) {
            return;
        }
        if (!signIn(v, started, http, res)) {
            return;
        }
        redirect(res, PassportOidc.safeReturn(pending.returnTo()));
    }

    /** 取出 state（只能用一次）并核对浏览器绑定；不通过时回登录页并返回 null。 */
    private PassportOidc.Pending takeBoundState(String state, String binding, HttpServletResponse res) {
        // 取出即删：state 只能用一次；且只能由发起登录的同一浏览器使用（登录 CSRF、授权码注入）
        PassportOidc.Pending pending = states.take(state);
        if (pending == null
                || binding == null
                || pending.browserHash() == null
                || !Hashes.constantTimeEquals(pending.browserHash(), Hashes.sha256Hex(binding))) {
            fail(res, PassportOidc.STATE_INVALID);
            return null;
        }
        return pending;
    }

    /** Passport 没回授权码（含拒绝访问）时回登录页并返回 true。 */
    private boolean rejectWithoutCode(String error, String code, HttpServletResponse res) {
        if (error != null || code == null || code.isBlank()) {
            log.warn("passport sign-in returned without a code: error={}", error == null ? "none" : clip(error));
            // Passport 对非本应用成员（requireMembership）回 access_denied：按“没有访问权限”提示，并给出切换账号的入口；
            // 不当作“凭证无效”，否则用户点“使用 Passport 登录”会被同一个 Passport 会话再次拒绝、看似死循环（2026-11-28 staging）
            fail(res, "access_denied".equals(error) ? PassportOidc.NOT_MEMBER : PassportOidc.TOKEN_INVALID);
            return true;
        }
        return false;
    }

    /** 用授权码换令牌并校验；被拒时回登录页并返回 null。 */
    private PassportOidc.Verified completeLogin(PassportOidc.Pending pending, String code, HttpServletResponse res) {
        PassportOidc.Verified v;
        try {
            v = oidc.complete(pending, code);
        } catch (PassportOidc.LoginFailure f) {
            log.warn("passport sign-in rejected: code={} reason={}", f.code(), f.getMessage());
            fail(res, f.code());
            return null;
        }
        return v;
    }

    /** 令牌通过后建会话：确认员工可用、建会话、记角色基线与权限快照、检查登录期间的删会话标记；失败已回登录页时返回 false。 */
    private boolean signIn(PassportOidc.Verified v, Instant started, HttpServletRequest http, HttpServletResponse res) {
        StaffDirectoryApi.Staff staff = null;
        Long authSessionId = null;
        try {
            staff = activeStaff(v, res);
            if (staff == null) {
                return false;
            }
            authSessionId = establish(v, staff, http);
            // 角色指纹基线（已有基线时不覆盖）：事件关闭时对账据此发现之后的角色变更
            directory.baselineAccess(v.subject(), v.roles());
            // 权限快照：PASSPORT 模式下按权限找员工（分派、坐席、通知收件人）读它（变更 5-#788）
            directory.recordPermissions(v.subject(), v.permissions());
            // 读库确认 ACTIVE 之后、会话记录写下之前处理完的事件删不到这个会话（Review Focus 2 的反向）：凭标记作废
            if (revoker.revokedSince(staff.accountId(), started)) {
                log.warn(
                        "passport sign-in revoked, staff changed in passport during sign-in: accountId={}",
                        staff.accountId());
                revokeNew(staff.accountId(), authSessionId, http);
                fail(res, PassportOidc.SESSION_REVOKED);
                return false;
            }
        } catch (RuntimeException e) {
            abortUnexpected(v, staff, authSessionId, e, http, res);
            return false;
        }
        return true;
    }

    /** 按 Passport 身份找员工并要求 ACTIVE；找不到或已停用时回登录页并返回 null。 */
    private StaffDirectoryApi.Staff activeStaff(PassportOidc.Verified v, HttpServletResponse res) {
        StaffDirectoryApi.Staff staff;
        try {
            staff = directory.resolveForLogin(v.subject(), v.email(), v.name());
        } catch (BizException e) {
            log.warn("passport sign-in refused: sub={} error={}", shortSub(v.subject()), e.code());
            fail(res, PassportOidc.ACCOUNT_DISABLED);
            return null;
        }
        if (!"ACTIVE".equals(staff.status())) {
            log.warn("passport sign-in refused, staff account not active: accountId={}", staff.accountId());
            fail(res, PassportOidc.ACCOUNT_DISABLED);
            return null;
        }
        return staff;
    }

    /** 令牌通过后的意外故障：作废已建的会话（或清掉浏览器会话），回登录页提示暂不可用。 */
    private void abortUnexpected(
            PassportOidc.Verified v,
            StaffDirectoryApi.Staff staff,
            Long authSessionId,
            RuntimeException e,
            HttpServletRequest http,
            HttpServletResponse res) {
        // 令牌已校验通过之后的意外故障（库、Redis、审计）：不留半建的会话，按暂不可用回登录页
        log.error(
                "passport sign-in failed unexpectedly: sub={} cause={}",
                shortSub(v.subject()),
                e.getClass().getSimpleName());
        if (staff != null && authSessionId != null) {
            revokeNew(staff.accountId(), authSessionId, http);
        } else {
            SessionLogin.logout(http);
        }
        fail(res, PassportOidc.PASSPORT_UNAVAILABLE);
    }

    @Operation(operationId = "passportLogout", summary = "退出（删本地会话，返回 Passport 结束会话地址，由前端跳转）")
    @StaffOnly
    @PostMapping("/passport/logout")
    PassportLogoutResponse logout(HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        HttpSession s = http.getSession(false);
        String idToken = s == null ? null : (String) s.getAttribute(ID_TOKEN_ATTR);
        auth.revokeSession(p.accountType(), p.accountId(), p.authSessionId());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                SessionPrincipal.ADMIN,
                p.accountId(),
                p.sellerId(),
                LOGOUT_ACTION,
                "ADMIN_ACCOUNT",
                String.valueOf(p.accountId()),
                Map.of("method", authMode(s)),
                null,
                http.getRemoteAddr()));
        SessionLogin.logout(http);
        return new PassportLogoutResponse(oidc.endSessionUrl(idToken));
    }

    /**
     * 建会话。浏览器已有的会话整个作废（不只是轮换 id）：旧会话的 {@code shop.*} 属性（改密标记、应急标记、旧 ID Token）不会带进新会话，
     * 旧会话对应的设备登录记录同时吊销。
     */
    private long establish(PassportOidc.Verified v, StaffDirectoryApi.Staff staff, HttpServletRequest http) {
        discardPreviousSession(http);
        Instant absolute = v.authTime().plus(ABSOLUTE);
        String sessionId = SessionLogin.rotate(http, AdminAuthController.IDLE);
        AuthApi.LoginRecord rec = auth.recordLogin(new AuthApi.RecordLoginCommand(
                SessionPrincipal.ADMIN,
                staff.accountId(),
                sessionId,
                null,
                http.getHeader("User-Agent"),
                http.getRemoteAddr(),
                absolute,
                false));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("method", AdminAuthController.MODE_PASSPORT);
        detail.put("acr", v.acr());
        detail.put("amr", v.amr());
        detail.put("authTime", v.authTime().toString());
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                SessionPrincipal.ADMIN,
                staff.accountId(),
                MerchantApi.SELF_SELLER_ID,
                LOGIN_ACTION,
                "ADMIN_ACCOUNT",
                String.valueOf(staff.accountId()),
                detail,
                null,
                http.getRemoteAddr()));
        SessionPrincipal p = new SessionPrincipal(
                SessionPrincipal.ADMIN,
                staff.accountId(),
                MerchantApi.SELF_SELLER_ID,
                staff.name(),
                Set.copyOf(v.permissions()),
                v.authTime(),
                absolute,
                rec.authSessionId());
        SessionLogin.bind(http, p);
        HttpSession s = http.getSession(false);
        s.setAttribute(ID_TOKEN_ATTR, v.idToken());
        s.setAttribute(AdminAuthController.AUTH_MODE_ATTR, AdminAuthController.MODE_PASSPORT);
        return rec.authSessionId();
    }

    /** 作废刚建的会话：浏览器会话与设备登录记录都删。 */
    private void revokeNew(long accountId, long authSessionId, HttpServletRequest http) {
        SessionLogin.logout(http);
        try {
            auth.revokeSession(SessionPrincipal.ADMIN, accountId, authSessionId);
        } catch (RuntimeException e) {
            log.warn(
                    "new auth session not revoked: accountId={} cause={}",
                    accountId,
                    e.getClass().getSimpleName());
        }
    }

    private void discardPreviousSession(HttpServletRequest http) {
        HttpSession old = http.getSession(false);
        if (old == null) {
            return;
        }
        SessionPrincipal previous = Auth.current(http).orElse(null);
        old.invalidate();
        if (previous != null) {
            try {
                auth.revokeSession(previous.accountType(), previous.accountId(), previous.authSessionId());
            } catch (BizException e) {
                // 记录已不存在或已吊销：无需再处理
                log.debug("previous auth session not revoked: error={}", e.code());
            }
        }
    }

    private void bindingCookie(HttpServletResponse res, String value, Duration maxAge) {
        res.addHeader(
                "Set-Cookie",
                ResponseCookie.from(BINDING_COOKIE, value)
                        .path(PassportOidc.CALLBACK_PATH)
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Lax")
                        .maxAge(maxAge)
                        .build()
                        .toString());
    }

    private static String readCookie(HttpServletRequest http, String name) {
        if (http.getCookies() == null) {
            return null;
        }
        for (Cookie c : http.getCookies()) {
            if (name.equals(c.getName()) && !c.getValue().isBlank()) {
                return c.getValue();
            }
        }
        return null;
    }

    private void requirePassportMode() {
        if (staffAuth.staffMode() != StaffMode.PASSPORT) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    private static String authMode(HttpSession s) {
        Object m = s == null ? null : s.getAttribute(AdminAuthController.AUTH_MODE_ATTR);
        return m instanceof String str ? str : AdminAuthController.MODE_LOCAL;
    }

    private static void fail(HttpServletResponse res, String code) {
        redirect(res, "/login?error=" + code);
    }

    /**
     * 302，Location 原样写出（站内为相对路径）。不用 sendRedirect：容器会按请求的 Host 补成绝对地址，经网关时可能是内部主机名。
     */
    private static void redirect(HttpServletResponse res, String location) {
        res.setStatus(HttpServletResponse.SC_FOUND);
        res.setHeader("Location", location);
    }

    private static String shortSub(String sub) {
        return sub == null ? "null" : sub.length() <= 8 ? sub : sub.substring(0, 8);
    }

    /** IdP 的 error 参数是外部输入：只留安全字符、限长后再记日志。 */
    private static String clip(String s) {
        String safe = s.replaceAll("[^A-Za-z0-9_.-]", "?");
        return safe.length() <= 40 ? safe : safe.substring(0, 40);
    }
}
