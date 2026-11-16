package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接收 Passport 推送的安全事件（变更 5-#785，规格 §7.4，计划 Task 5）：{@code POST /auth/passport/events}，请求体是
 * {@code application/secevent+jwt} 的紧凑 JWT。只在 PASSPORT 模式可用，LOCAL 模式 404 且不访问 Passport（Review Focus 4）；不要求 CSRF
 * 令牌（CsrfFilter 豁免，凭签名）。
 *
 * <ol>
 *   <li>{@link PassportOidc#verifyEvent} 校验签名、{@code typ}、{@code iss}、{@code aud}、{@code iat}（±5 分钟）与格式，不合格 400；
 *       发现文档或 JWKS 暂不可达 500；
 *   <li>{@code jti} 在 Redis 去重（键 {@code admin-passport-set:<jti>}，校验通过后才登记，伪造的令牌占不了键）：先以 5 分钟的处理中
 *       占位 SET NX，成功后延长为 48 小时；已见过返回 202 不再处理；处理失败时删键（删不掉则占位 5 分钟后过期），Passport 用同一
 *       {@code jti} 重试时照常处理；
 *   <li>本地没有该 {@code sub_id.sub} 的影子账号：202、不建账号、不调 Passport（由对账处理）；
 *   <li>事件只表示“这个人变了”，不信任载荷里的状态（重试的旧事件不能覆盖较新的状态）：向 Passport 重新取成员
 *       （{@link PassportApi#member}），按取回的状态、邮箱、姓名同步（{@link StaffDirectoryApi#applyMember}；邮箱冲突时退而只同步状态）；
 *       不再是成员时停用；Passport 不可达 500；
 *   <li>同步提交之后删该员工的全部会话（{@link StaffSessionRevoker#revoke}，先写删会话标记，供并发的登录回调作废刚建的会话）：不论状态
 *       是否变化都删，角色变化也要重新取权限；提交失败不删；
 *   <li>202。其他错误 500，交给 Passport 重试。
 * </ol>
 *
 * 日志只记 sub 前 8 位、jti 与事件类型，不记邮箱与令牌。
 */
@Tag(name = "admin-auth")
@RestController
@RequestMapping("/api/admin/v1/auth")
class PassportEventController {

    private static final Logger log = LoggerFactory.getLogger(PassportEventController.class);

    static final String MEDIA_TYPE = "application/secevent+jwt";
    static final String DEDUPE_PREFIX = "admin-passport-set:";
    static final Duration DEDUPE_TTL = Duration.ofHours(48);
    /** 处理中占位的有效期：处理失败且删键也失败时，最迟这么久后 Passport 的重试能再处理。 */
    static final Duration PROCESSING_TTL = Duration.ofMinutes(5);

    static final String PLATFORM_SCOPE = "platform";
    /** 不再是本应用成员（Passport 404 member_not_found）：按非 ACTIVE 处理，影子账号停用。 */
    static final String NOT_MEMBER = "NOT_MEMBER";

    /** 请求体上限：Passport 的 SET 不到 2 KB。 */
    static final int MAX_BODY = 16 * 1024;

    private final PassportOidc oidc;
    private final StaffDirectoryApi directory;
    private final PassportApi members;
    private final StaffSessionRevoker revoker;
    private final StringRedisTemplate redis;
    private final StaffAuthProperties staffAuth;
    private final PassportProperties passport;

    PassportEventController(
            PassportOidc oidc,
            StaffDirectoryApi directory,
            PassportApi members,
            StaffSessionRevoker revoker,
            StringRedisTemplate redis,
            StaffAuthProperties staffAuth,
            PassportProperties passport) {
        this.oidc = oidc;
        this.directory = directory;
        this.members = members;
        this.revoker = revoker;
        this.redis = redis;
        this.staffAuth = staffAuth;
        this.passport = passport;
    }

    @Operation(summary = "接收 Passport 安全事件（SET，签名即其认证与 CSRF 防护）")
    @PublicEndpoint
    @PostMapping(path = "/passport/events", consumes = MEDIA_TYPE)
    ResponseEntity<Void> receive(@RequestBody(required = false) String body) {
        if (staffAuth.staffMode() != StaffMode.PASSPORT) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
        if (body == null || body.length() > MAX_BODY) {
            log.warn("passport security event rejected: reason=body empty or too large");
            return status(HttpStatus.BAD_REQUEST);
        }
        PassportOidc.SecurityEvent event;
        try {
            event = oidc.verifyEvent(body);
        } catch (PassportOidc.EventRejected e) {
            if (e.isTransient()) {
                log.error("passport security event not verified, passport unavailable: reason={}", e.getMessage());
                return status(HttpStatus.INTERNAL_SERVER_ERROR);
            }
            log.warn("passport security event rejected: reason={}", e.getMessage());
            return status(HttpStatus.BAD_REQUEST);
        }
        String key = DEDUPE_PREFIX + event.jti();
        Boolean first;
        try {
            first = redis.opsForValue().setIfAbsent(key, "processing", PROCESSING_TTL);
        } catch (RuntimeException e) {
            log.error(
                    "passport security event dedupe failed: jti={} cause={}",
                    event.jti(),
                    e.getClass().getSimpleName());
            return status(HttpStatus.INTERNAL_SERVER_ERROR);
        }
        if (!Boolean.TRUE.equals(first)) {
            log.info("passport security event already handled: jti={}", event.jti());
            return status(HttpStatus.ACCEPTED);
        }
        try {
            handle(event);
        } catch (RuntimeException e) {
            forget(key);
            log.error(
                    "passport security event failed, passport will retry: jti={} type={} sub={} cause={}",
                    event.jti(),
                    event.type(),
                    shortSub(event.subject()),
                    e.getClass().getSimpleName());
            return status(HttpStatus.INTERNAL_SERVER_ERROR);
        }
        remember(key, event.jti());
        return status(HttpStatus.ACCEPTED);
    }

    private void handle(PassportOidc.SecurityEvent event) {
        if (!passport.appKey().equals(event.app()) || !PLATFORM_SCOPE.equals(event.scope())) {
            // 不是本应用平台范围的成员资格（一期 Passport 只发 platform）：与本地影子账号无关
            log.warn(
                    "passport security event ignored, not this application's platform scope: jti={} type={}",
                    event.jti(),
                    event.type());
            return;
        }
        String sub = event.subject();
        if (directory.findBySubject(sub).isEmpty()) {
            log.info(
                    "passport security event for a subject without a shadow account, left to reconcile: jti={} type={}"
                            + " sub={}",
                    event.jti(),
                    event.type(),
                    shortSub(sub));
            return;
        }
        // 事件只表示“这个人变了”：不信任载荷里的状态（重试的旧事件可能晚于较新的变更到达），向 Passport 重新取成员
        Optional<PassportApi.PassportMember> member = members.member(sub);
        if (member.isPresent() && !sub.equals(member.get().sub())) {
            throw new IllegalStateException("passport returned another member");
        }
        // 这几个方法都在自己的事务里执行，返回时已提交；提交失败抛异常，不会走到删会话
        Optional<StaffDirectoryApi.Change> change =
                member.isEmpty() ? directory.applyStatus(sub, false, NOT_MEMBER, null) : apply(member.get());
        if (change.isEmpty()) {
            return;
        }
        StaffDirectoryApi.Change c = change.get();
        revoker.revoke(c.accountId());
        // 会话已删：记下取回成员的角色指纹，对账不会再为同一变更删一次（重新登录后的）会话
        member.ifPresent(directory::acknowledgeAccess);
        log.info(
                "passport security event applied, sessions revoked: jti={} type={} accountId={} status={} changed={}",
                event.jti(),
                event.type(),
                c.accountId(),
                c.newStatus(),
                c.statusChanged());
    }

    /** 按取回的成员同步状态、邮箱、姓名；邮箱冲突或无效时（{@link BizException}）退而只同步状态，停用不能因此卡住。 */
    private Optional<StaffDirectoryApi.Change> apply(PassportApi.PassportMember m) {
        try {
            return Optional.of(directory.applyMember(m));
        } catch (BizException e) {
            log.warn(
                    "passport member profile not applied, syncing status only: sub={} error={}",
                    shortSub(m.sub()),
                    e.code());
            return directory.applyStatus(m.sub(), m.accountEnabled(), m.status(), m.externalId());
        }
    }

    /** 处理成功：占位延长为 48 小时的去重记录。失败只记日志（最迟 5 分钟后同一 jti 会再处理一次，处理是幂等的）。 */
    private void remember(String key, String jti) {
        try {
            redis.opsForValue().set(key, "done", DEDUPE_TTL);
        } catch (RuntimeException e) {
            log.warn(
                    "passport security event dedupe not extended: jti={} cause={}",
                    jti,
                    e.getClass().getSimpleName());
        }
    }

    private void forget(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException e) {
            // 占位 5 分钟后过期，之后的重试照常处理
            log.error(
                    "passport security event dedupe key not cleared: cause={}",
                    e.getClass().getSimpleName());
        }
    }

    private static ResponseEntity<Void> status(HttpStatus status) {
        return ResponseEntity.status(status).build();
    }

    private static String shortSub(String sub) {
        return sub == null ? "null" : sub.length() <= 8 ? sub : sub.substring(0, 8);
    }
}
