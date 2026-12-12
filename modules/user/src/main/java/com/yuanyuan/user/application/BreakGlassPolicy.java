package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 本地应急账号（变更 5-#785，规格 §7.8）：Passport 不可用时的最后手段。
 * <ul>
 *   <li>LOCAL 模式：本地登录照常，应急账号与普通账号没有区别；</li>
 *   <li>PASSPORT 模式：开关 {@code shop.auth.break-glass.enabled} 关闭时本地登录不存在（接口层 404）；开启时只接受
 *       {@code break_glass=1} 的账号，其余账号与密码错误同样按登录失败处理（不暴露谁是应急账号）。仍要密码 + TOTP。</li>
 * </ul>
 * 每次应急登录写审计 {@code system:break-glass:login}（与设备登录记录同一事务），并给 {@code shop.auth.break-glass.notify}
 * 的每个邮箱发一封通知（经通知模块，事务提交后发送）：时间（UTC 与站点业务日时区）、账号掩码、来源 IP。开关每次现读，不缓存。
 */
@Component
class BreakGlassPolicy {

    private static final Logger log = LoggerFactory.getLogger(BreakGlassPolicy.class);

    static final String AUDIT_ACTION = "system:break-glass:login";
    static final String TEMPLATE = "BREAK_GLASS_LOGIN";
    /** 重置应急账号凭证的通知（M10）。 */
    static final String RESET_TEMPLATE = "BREAK_GLASS_RESET";

    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss zzz", Locale.US);

    private final StaffAuthProperties props;
    private final AdminAccountMapper accounts;
    private final AuditApi audit;
    private final NotificationSendApi notifications;
    private final Clock clock;

    BreakGlassPolicy(
            StaffAuthProperties props,
            AdminAccountMapper accounts,
            AuditApi audit,
            NotificationSendApi notifications,
            Clock clock) {
        this.props = props;
        this.accounts = accounts;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** 本地密码登录是否接受该账号：LOCAL 模式一律接受；PASSPORT 模式只接受开关开启时的应急账号。 */
    boolean admits(AdminAccountRow a) {
        return props.staffMode() != StaffMode.PASSPORT || isBreakGlassLogin(a);
    }

    /** 该账号的本地登录是否算应急登录（PASSPORT 模式、开关开启、{@code break_glass=1}）。 */
    boolean isBreakGlassLogin(AdminAccountRow a) {
        return props.staffMode() == StaffMode.PASSPORT
                && props.breakGlass().isEnabled()
                && a != null
                && Boolean.TRUE.equals(a.breakGlass);
    }

    /** 记录应急登录前复核（不信任调用方）：仍是 ACTIVE 的应急账号且开关开启，否则按登录失败。 */
    AdminAccountRow requireBreakGlass(String accountType, long accountId) {
        AdminAccountRow a = "ADMIN".equals(accountType) ? accounts.selectById(accountId) : null;
        if (a == null || !AdminStatus.ACTIVE.is(a.status) || !isBreakGlassLogin(a)) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        return a;
    }

    /** 应急登录的审计与通知；须在写设备登录记录的同一事务内调用。 */
    void recordLogin(AdminAccountRow a, long authSessionId, String ip) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("method", "BREAK_GLASS");
        detail.put("authSessionId", authSessionId);
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", a.id, 1L, AUDIT_ACTION, "ADMIN_ACCOUNT", String.valueOf(a.id), detail, null, ip));
        notify(a, authSessionId, ip);
    }

    private void notify(AdminAccountRow a, long authSessionId, String ip) {
        // 幂等键按收件人区分：运营类邮件的 recipientId 一律为 0，同一请求号会把其余收件人当作重复
        send(TEMPLATE, TEMPLATE + ":" + authSessionId, a, ip, Map.of());
    }

    /**
     * 重置应急账号的凭证（M10）：给 notify 邮箱发 {@code BREAK_GLASS_RESET}（时间、账号掩码、账号 ID、操作人 ID、来源 IP）。
     * 重置人拿到初始密码后可自己绑定 TOTP，这个凭证在 Passport 管控之外，所以每次都通知。须在重置的同一事务内调用（提交后发送）。
     * 每次重置一个请求号（不按版本：并发重置也各发一封）。
     */
    void notifyReset(AdminAccountRow a, long operatorId, String ip) {
        send(
                RESET_TEMPLATE,
                "BGR:" + a.id + ":" + Hashes.randomToken(8),
                a,
                ip,
                Map.of("operatorId", String.valueOf(operatorId)));
    }

    private void send(String template, String requestPrefix, AdminAccountRow a, String ip, Map<String, String> extra) {
        String account = a.loginEmail == null ? "admin#" + a.id : PiiMasker.maskEmail(a.loginEmail);
        List<String> to = props.breakGlass().getNotify().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
        if (to.isEmpty()) {
            log.warn(
                    "break-glass notification without recipients (shop.auth.break-glass.notify is empty):"
                            + " template={} accountId={} account={}",
                    template,
                    a.id,
                    account);
            return;
        }
        Instant now = clock.instant();
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("timeUtc", TIME.format(now.atZone(ZoneOffset.UTC)));
        vars.put("timeLosAngeles", TIME.format(now.atZone(BUSINESS_ZONE)));
        vars.put("account", account);
        vars.put("accountId", String.valueOf(a.id));
        vars.put("ip", ip == null ? "unknown" : ip);
        vars.putAll(extra);
        for (String address : to) {
            String requestId = requestPrefix + ":" + Hashes.emailHash(address).substring(0, 16);
            notifications.sendNow(new NotificationSendApi.SendNowCommand(
                    requestId, template, "EMAIL", "ADMIN", 0L, address, Map.copyOf(vars)));
        }
    }
}
