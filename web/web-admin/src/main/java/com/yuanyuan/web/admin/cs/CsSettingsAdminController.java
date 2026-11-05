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
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

    private final CsSettingsApi settings;
    private final OpsCaseApi cases;
    private final AdminAccountApi accounts;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    CsSettingsAdminController(
            CsSettingsApi settings,
            OpsCaseApi cases,
            AdminAccountApi accounts,
            AuditApi audit,
            TransactionTemplate tx) {
        this.settings = settings;
        this.cases = cases;
        this.accounts = accounts;
        this.audit = audit;
        this.tx = tx;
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
    private List<CsStaffOption> agents() {
        return accounts.listAccounts(new PageQuery(1, 100)).items().stream()
                .filter(a -> "ACTIVE".equals(a.status()))
                .filter(a -> a.roles().stream()
                        .anyMatch(r -> r.permissions().contains(Permissions.CS_CASE)
                                || r.permissions().contains("*")))
                .map(a -> new CsStaffOption(String.valueOf(a.accountId()), a.name()))
                .toList();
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
