package com.yuanyuan.web.admin.cs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.cs.api.CsSettingsApi;
import com.yuanyuan.cs.api.OpsCaseApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import com.yuanyuan.user.api.UserError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 客服队列、分派方式、成员与处理时限（cs:settings，客服 §6，变更 iteration-5 #362–#365）。节假日在系统设置的参数 cs.sla.holidays。写操作与审计同一事务。 */
@Tag(name = "admin-cs-settings")
@RestController
@RequestMapping("/api/admin/v1/cs/settings")
@RequirePermission(Permissions.CS_SETTINGS)
class CsSettingsAdminController {

    private static final Logger log = LoggerFactory.getLogger(CsSettingsAdminController.class);

    /** Passport 成员分页大小（Passport 上限 500）。 */
    private static final int PASSPORT_PAGE_SIZE = 500;

    /** 翻页上限（防御 Passport 返回异常 total 导致死循环）。 */
    private static final int MAX_PASSPORT_PAGES = 200;

    private final CsSettingsApi settings;
    private final OpsCaseApi cases;
    private final AdminAccountApi accounts;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final StaffAuthProperties staffAuth;
    private final PassportApi passport;
    private final StaffDirectoryApi staffDirectory;
    private final StaffSessionRevoker revoker;

    CsSettingsAdminController(
            CsSettingsApi settings,
            OpsCaseApi cases,
            AdminAccountApi accounts,
            AuditApi audit,
            TransactionTemplate tx,
            StaffAuthProperties staffAuth,
            PassportApi passport,
            StaffDirectoryApi staffDirectory,
            StaffSessionRevoker revoker) {
        this.settings = settings;
        this.cases = cases;
        this.accounts = accounts;
        this.audit = audit;
        this.tx = tx;
        this.staffAuth = staffAuth;
        this.passport = passport;
        this.staffDirectory = staffDirectory;
        this.revoker = revoker;
    }

    record CsQueueItem(
            String code,
            String name,
            List<String> caseTypes,
            String assignMode,
            Map<String, Object> businessHours,
            boolean enabled) {}

    record CsSlaPolicyItem(
            String queueCode,
            String priority,
            String channel,
            int firstResponseMinutes,
            int resolveMinutes,
            boolean businessHoursOnly,
            List<Map<String, Object>> escalation) {}

    record CsQueueMemberItem(
            String staffId, String name, Instant lastAssignedAt, long openCases, List<String> skills, boolean online) {}

    record SaveCsMemberSkillsRequest(List<String> skills) {}

    record CsStaffOption(String staffId, String name) {}

    record CsSettingsOverview(List<CsQueueItem> queues, List<CsSlaPolicyItem> policies, List<CsStaffOption> staff) {}

    record SaveCsQueueRequest(
            @NotBlank String name,
            List<String> caseTypes,
            @NotBlank String assignMode,
            Map<String, Object> businessHours,
            boolean enabled) {}

    record SaveCsSlaPolicyRequest(
            @NotBlank String queueCode,
            @NotBlank String priority,
            String channel,
            int firstResponseMinutes,
            int resolveMinutes,
            boolean businessHoursOnly,
            List<Map<String, Object>> escalation) {}

    record SaveCsMembersRequest(List<String> staffIds) {}

    @Operation(operationId = "csSettingsOverview", summary = "队列、时限策略与可选坐席")
    @GetMapping
    CsSettingsOverview overview() {
        return new CsSettingsOverview(
                settings.listQueues().stream()
                        .map(q -> new CsQueueItem(
                                q.code(), q.name(), q.caseTypes(), q.assignMode(), q.businessHours(), q.enabled()))
                        .toList(),
                settings.listSlaPolicies().stream()
                        .map(p -> new CsSlaPolicyItem(
                                p.queueCode(),
                                p.priority().name(),
                                p.channel(),
                                p.firstResponseMinutes(),
                                p.resolveMinutes(),
                                p.businessHoursOnly(),
                                p.escalation()))
                        .toList(),
                agents());
    }

    /** 可分派的坐席：账号正常且有 cs:case 权限。 */
    List<CsStaffOption> agents() {
        if (staffAuth.staffMode() == StaffAuthProperties.StaffMode.PASSPORT) {
            return passportAgents();
        }
        return accounts.listAccounts(new PageQuery(1, 100)).items().stream()
                .filter(a -> "ACTIVE".equals(a.status()))
                .filter(a -> a.roles().stream()
                        .anyMatch(r -> r.permissions().contains(Permissions.CS_CASE)
                                || r.permissions().contains("*")))
                .map(a -> new CsStaffOption(String.valueOf(a.accountId()), a.name()))
                .toList();
    }

    /**
     * PASSPORT 模式：员工与权限在 Passport，本地只有影子账号。分页取全有 cs:case 的 ACTIVE 成员（Passport 的 permission 过滤已含 * 持有者），
     * 映射到影子账号（缺失的即时创建），只保留本地 status=ACTIVE 的。单个成员同步冲突时跳过并告警，不让整个列表失败。
     *
     * <p>注意：这个 GET 会创建影子账号行、状态变化时写同步审计行（applyMember 的副作用）。
     */
    private List<CsStaffOption> passportAgents() {
        List<CsStaffOption> out = new ArrayList<>();
        try {
            int page = 0;
            long fetched = 0;
            while (true) {
                if (page >= MAX_PASSPORT_PAGES) {
                    log.error("passport members paging stopped at the page cap: pages={}", MAX_PASSPORT_PAGES);
                    return out;
                }
                PassportApi.Page<PassportMember> batch =
                        passport.members(null, Permissions.CS_CASE, "ACTIVE", page, PASSPORT_PAGE_SIZE);
                for (PassportMember m : batch.items()) {
                    try {
                        StaffDirectoryApi.Change c = staffDirectory.applyMember(m);
                        revokeIfNeeded(m, c);
                        if ("ACTIVE".equals(c.newStatus())) {
                            // 优先用本地影子账号规范化后的姓名，取不到再用 Passport 的
                            String name = staffDirectory
                                    .findBySubject(m.sub())
                                    .map(StaffDirectoryApi.Staff::name)
                                    .filter(n -> n != null && !n.isBlank())
                                    .orElse(m.name());
                            out.add(new CsStaffOption(String.valueOf(c.accountId()), name));
                        }
                    } catch (BizException e) {
                        log.warn(
                                "cs agent skipped, passport member cannot be mapped: sub={} code={}",
                                shortSub(m.sub()),
                                e.errorCode().code());
                    }
                }
                fetched += batch.items().size();
                page++;
                if (batch.items().isEmpty() || fetched >= batch.total()) {
                    return out;
                }
            }
        } catch (PassportCallException e) {
            log.warn("passport members unavailable for cs agents: status={} error={}", e.status(), e.error());
            throw new BizException(
                    UserError.USER_PASSPORT_UNAVAILABLE, UserError.USER_PASSPORT_UNAVAILABLE.defaultMessage(), e);
        }
    }

    /**
     * 与对账、事件一样（M1）：这次同步把影子账号改成 DISABLED、或角色指纹变了时删其会话，删成功后才记下新指纹。删失败只记 WARN，
     * 不让列表失败：状态已写成 DISABLED 的由对账每轮补删；指纹没记下，对账还会看到变化。
     */
    private void revokeIfNeeded(PassportMember m, StaffDirectoryApi.Change c) {
        boolean disabled = c.statusChanged() && "DISABLED".equals(c.newStatus());
        if (!disabled && !c.accessChanged()) {
            return;
        }
        try {
            revoker.revoke(c.accountId());
            if (c.accessChanged()) {
                staffDirectory.acknowledgeAccess(m);
            }
        } catch (RuntimeException e) {
            log.warn(
                    "cs agent sessions not revoked, left to reconcile: accountId={} cause={}",
                    c.accountId(),
                    e.getClass().getSimpleName());
        }
    }

    private static String shortSub(String sub) {
        return sub == null ? "null" : sub.length() <= 8 ? sub : sub.substring(0, 8);
    }

    @Operation(operationId = "saveCsQueue", summary = "保存队列（分派方式 MANUAL / ROUND_ROBIN / LEAST_LOAD、服务时间）")
    @PutMapping("/queues/{code}")
    void saveQueue(@PathVariable String code, @Valid @RequestBody SaveCsQueueRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(
                http,
                "cs:settings:queue",
                code,
                Map.of("assignMode", r.assignMode(), "enabled", r.enabled()),
                () -> cases.saveQueue(
                        new OpsCaseApi.QueueDto(
                                code, r.name(), r.caseTypes(), r.assignMode(), r.businessHours(), r.enabled()),
                        op));
    }

    @Operation(operationId = "saveCsSlaPolicy", summary = "保存处理时限策略（队列 + 优先级 + 渠道）")
    @PostMapping("/policies")
    void savePolicy(@Valid @RequestBody SaveCsSlaPolicyRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(
                http,
                "cs:settings:policy",
                r.queueCode(),
                Map.of("priority", r.priority(), "first", r.firstResponseMinutes(), "resolve", r.resolveMinutes()),
                () -> cases.saveSlaPolicy(
                        new OpsCaseApi.SlaPolicyDto(
                                r.queueCode(),
                                null,
                                priority(r.priority()),
                                r.channel(),
                                r.firstResponseMinutes(),
                                r.resolveMinutes(),
                                r.businessHoursOnly(),
                                r.escalation()),
                        op));
    }

    @Operation(operationId = "listCsQueueMembers", summary = "队列成员")
    @GetMapping("/queues/{code}/members")
    List<CsQueueMemberItem> members(@PathVariable String code) {
        Map<String, String> names = new java.util.HashMap<>();
        agents().forEach(a -> names.put(a.staffId(), a.name()));
        return settings.listMembers(code).stream()
                .map(m -> new CsQueueMemberItem(
                        String.valueOf(m.staffId()),
                        names.get(String.valueOf(m.staffId())),
                        m.lastAssignedAt(),
                        m.openCases(),
                        m.skills(),
                        m.online()))
                .toList();
    }

    @Operation(operationId = "saveCsMemberSkills", summary = "成员能处理的工单类型（空表示全部）")
    @PutMapping("/queues/{code}/members/{staffId}/skills")
    void saveMemberSkills(
            @PathVariable String code,
            @PathVariable String staffId,
            @RequestBody SaveCsMemberSkillsRequest r,
            HttpServletRequest http) {
        audited(
                http,
                "cs:settings:skills",
                code + ":" + staffId,
                Map.of("skills", r.skills() == null ? List.of() : r.skills()),
                () -> settings.saveMemberSkills(code, staffId(staffId), r.skills()));
    }

    @Operation(operationId = "saveCsQueueMembers", summary = "整体替换队列成员（员工须存在）")
    @PutMapping("/queues/{code}/members")
    List<CsQueueMemberItem> saveMembers(
            @PathVariable String code, @RequestBody SaveCsMembersRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        List<Long> ids = (r.staffIds() == null ? List.<String>of() : r.staffIds())
                .stream().map(CsSettingsAdminController::staffId).toList();
        ids.forEach(accounts::getAccount);
        audited(
                http,
                "cs:settings:members",
                code,
                Map.of("count", ids.size()),
                () -> settings.saveMembers(code, ids, op));
        return members(code);
    }

    /** 请求参数不合法是 400，不是 500（功能收尾 E，变更 iteration-5 #413）。 */
    private static Priority priority(String value) {
        try {
            return Priority.valueOf(value);
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.slaPolicyRequired"));
        }
    }

    private static Long staffId(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.staffIdInvalid"));
        }
    }

    private void audited(
            HttpServletRequest http, String action, String target, Map<String, Object> detail, Runnable w) {
        long op = Auth.admin(http).accountId();
        tx.executeWithoutResult(st -> {
            w.run();
            audit.record(new AuditApi.AuditRecordCommand(
                    null, "ADMIN", op, 1L, action, "CS_SETTINGS", target, detail, null, http.getRemoteAddr()));
        });
    }
}
