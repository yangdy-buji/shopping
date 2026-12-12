package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.PrivacyAdminApi;
import com.yuanyuan.user.api.PrivacyAdminApi.ConsentLookup;
import com.yuanyuan.user.api.PrivacyAdminApi.DataInventoryItem;
import com.yuanyuan.user.api.PrivacyAdminApi.LegalHoldView;
import com.yuanyuan.user.api.PrivacyAdminApi.PrivacyRequestDetail;
import com.yuanyuan.user.api.PrivacyAdminApi.PrivacyRequestRow;
import com.yuanyuan.user.api.PrivacyRequestStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“隐私与同意”（管理后台 #14；权限 privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）：权利请求工单、各模块执行进度、
 * 延期 / 驳回 / 人工完成 / 重新派发 / 标记任务、法律保留、同意记录查询（记审计 privacy:consent:view）与个人数据清单。
 * 写操作的审计在用户模块内与业务同一事务（privacy:*）。响应 record 以 Privacy 前缀命名。
 */
@Tag(name = "admin-privacy")
@RestController
@RequestMapping("/api/admin/v1/privacy")
class PrivacyAdminController {

    private final PrivacyAdminApi privacy;
    private final AuditApi audit;

    PrivacyAdminController(PrivacyAdminApi privacy, AuditApi audit) {
        this.privacy = privacy;
        this.audit = audit;
    }

    record PrivacyExtendRequest(Integer days, String reason) {}

    record PrivacyNoteRequest(String note) {}

    record PrivacyReasonRequest(String reason) {}

    record PrivacyTaskMarkRequest(String module, String action, String status, String note) {}

    record PrivacyHoldRequest(String scopeType, String scopeId, String reason) {}

    record PrivacyDeleteOnBehalfRequest(Long userId, String requestId, String reason) {}

    @Operation(summary = "隐私请求列表（status、type、dueWithinDays 只看 N 天内到期的进行中请求、requestNo）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @GetMapping("/requests")
    PageResult<PrivacyRequestRow> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Integer dueWithinDays,
            @RequestParam(required = false) String requestNo,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (page < 1 || size < 1) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return privacy.list(
                new PrivacyAdminApi.PrivacyRequestQuery(
                        status == null || status.isBlank() ? null : parse(PrivacyRequestStatus.class, status),
                        type == null || type.isBlank() ? null : parse(PrivacyRequestType.class, type),
                        dueWithinDays,
                        requestNo),
                new PageQuery(page, size));
    }

    @Operation(summary = "隐私请求详情（含各模块任务与保留例外、法律保留标记）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @GetMapping("/requests/{requestNo}")
    PrivacyRequestDetail detail(@PathVariable String requestNo) {
        return privacy.detail(requestNo);
    }

    @Operation(summary = "延期一次（1–45 天，原因必填，通知买家）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/{requestNo}/extend")
    PrivacyRequestDetail extend(
            @PathVariable String requestNo, @RequestBody PrivacyExtendRequest req, HttpServletRequest http) {
        return privacy.extend(
                requestNo,
                req.days() == null ? 0 : req.days(),
                req.reason(),
                Auth.admin(http).accountId());
    }

    @Operation(summary = "人工完成（全部任务结清后；说明进入完成通知）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/{requestNo}/complete")
    PrivacyRequestDetail complete(
            @PathVariable String requestNo, @RequestBody PrivacyNoteRequest req, HttpServletRequest http) {
        return privacy.complete(
                requestNo, req == null ? null : req.note(), Auth.admin(http).accountId());
    }

    @Operation(summary = "驳回（原因必填，通知买家）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/{requestNo}/reject")
    PrivacyRequestDetail reject(
            @PathVariable String requestNo, @RequestBody PrivacyReasonRequest req, HttpServletRequest http) {
        return privacy.reject(
                requestNo, req == null ? null : req.reason(), Auth.admin(http).accountId());
    }

    @Operation(summary = "重新派发待处理 / 失败的任务")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/{requestNo}/retry")
    PrivacyRequestDetail retry(@PathVariable String requestNo, HttpServletRequest http) {
        return privacy.retry(requestNo, Auth.admin(http).accountId());
    }

    @Operation(summary = "标记任务结果（人工处理，如更正请求已在后台完成）：status = DONE / NOT_APPLICABLE / FAILED")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/{requestNo}/tasks/mark")
    PrivacyRequestDetail markTask(
            @PathVariable String requestNo, @RequestBody PrivacyTaskMarkRequest req, HttpServletRequest http) {
        return privacy.markTask(
                requestNo,
                req.module(),
                req.action(),
                req.status(),
                req.note(),
                Auth.admin(http).accountId());
    }

    @Operation(
            summary = "代买家提交删除请求（如监护人反映不满十四周岁的儿童未经同意注册；原因必填，requestId 幂等；"
                    + "走与买家注销同一删除流程；记审计 privacy:request:create-on-behalf；中国站 cn-#63）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/requests/delete-on-behalf")
    PrivacyRequestDetail deleteOnBehalf(@RequestBody PrivacyDeleteOnBehalfRequest req, HttpServletRequest http) {
        if (req == null || req.userId() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        return privacy.submitDeleteOnBehalf(
                req.userId(), req.requestId(), req.reason(), Auth.admin(http).accountId());
    }

    @Operation(summary = "法律保留列表")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @GetMapping("/holds")
    List<LegalHoldView> holds(@RequestParam(defaultValue = "true") boolean activeOnly) {
        return privacy.listHolds(activeOnly);
    }

    @Operation(summary = "建立法律保留（scopeType = USER / ORDER / CASE，原因必填）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/holds")
    LegalHoldView createHold(@RequestBody PrivacyHoldRequest req, HttpServletRequest http) {
        return privacy.createHold(
                req.scopeType(), req.scopeId(), req.reason(), Auth.admin(http).accountId());
    }

    @Operation(summary = "解除法律保留（原因必填）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @PostMapping("/holds/{holdNo}/release")
    LegalHoldView releaseHold(
            @PathVariable String holdNo, @RequestBody PrivacyReasonRequest req, HttpServletRequest http) {
        return privacy.releaseHold(
                holdNo, req == null ? null : req.reason(), Auth.admin(http).accountId());
    }

    @Operation(summary = "同意记录查询（subjectType = USER 买家 id / VISITOR 访客 id；记审计 privacy:consent:view）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @GetMapping("/consents")
    ConsentLookup consents(
            @RequestParam(defaultValue = "USER") String subjectType,
            @RequestParam String subjectId,
            HttpServletRequest http) {
        ConsentLookup r = privacy.consents(subjectType, subjectId);
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                null,
                "privacy:consent:view",
                "CONSENT_SUBJECT",
                r.subjectType() + ":" + r.subjectId(),
                Map.of(),
                null,
                http.getRemoteAddr()));
        return r;
    }

    @Operation(summary = "个人数据清单（只读）")
    @RequirePermission(Permissions.PRIVACY_HANDLE)
    @GetMapping("/inventory")
    List<DataInventoryItem> inventory() {
        return privacy.inventory();
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw) {
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
