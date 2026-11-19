package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.str;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.Action;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import com.yuanyuan.supply.api.SupplyExceptionApi.ResolveCommand;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：异常工单（平台 SPI 计划 S8 步骤 5，变更 platform-spi #394）。列表与详情 supply:read；认领与处理（重试、换源、关闭并说明）
 * supply:operate，写审计 supply:exception:claim / resolve（S3 #340：审计由调用方记）。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/exceptions")
class SupplyExceptionAdminController {

    private final SupplyExceptionApi exceptions;
    private final SupplyAdminSupport support;

    SupplyExceptionAdminController(SupplyExceptionApi exceptions, SupplyAdminSupport support) {
        this.exceptions = exceptions;
        this.support = support;
    }

    record SupException(
            String id,
            String supplierId,
            String type,
            String refType,
            String refId,
            String reasonCode,
            String detail,
            String assignee,
            String status,
            String resolution,
            String resolveNote,
            Instant slaDueAt,
            String resolvedBy,
            Instant resolvedAt,
            int version,
            Instant createdAt) {
        static SupException of(ExceptionView v) {
            return new SupException(
                    String.valueOf(v.id()),
                    String.valueOf(v.supplierId()),
                    v.type(),
                    v.refType(),
                    v.refId(),
                    v.reasonCode(),
                    v.detail(),
                    str(v.assignee()),
                    v.status(),
                    v.resolution(),
                    v.resolveNote(),
                    v.slaDueAt(),
                    str(v.resolvedBy()),
                    v.resolvedAt(),
                    v.version(),
                    v.createdAt());
        }
    }

    record SupExceptionClaimRequest(int version) {}

    /**
     * @param action RETRY / SWITCH_SOURCE / CLOSE
     * @param note 说明（关闭时必填）
     * @param interceptSucceeded 只对人工拦截工单（CANCEL_INTERCEPT）的关闭：供应商侧是否拦截成功
     */
    record SupExceptionResolveRequest(int version, String action, String note, Boolean interceptSucceeded) {}

    @Operation(operationId = "supplyExceptions", summary = "异常工单列表（状态、类型筛选；按 SLA 截止排序）")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupException> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "200") int limit) {
        return exceptions.list(blankToNull(status), blankToNull(type), limit(limit, 500)).stream()
                .map(SupException::of)
                .toList();
    }

    @Operation(operationId = "supplyException", summary = "异常工单详情")
    @GetMapping("/{exceptionId}")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupException get(@PathVariable String exceptionId) {
        return SupException.of(exceptions.get(id(exceptionId)));
    }

    @Operation(operationId = "supplyClaimException", summary = "认领（已被别人认领时改派给自己）")
    @PostMapping("/{exceptionId}/claim")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupException claim(
            @PathVariable String exceptionId,
            @RequestBody SupExceptionClaimRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long eid = id(exceptionId);
        return support.write(
                http,
                p,
                "supply:exception:claim",
                "SUPPLY_EXCEPTION",
                idempotencyKey,
                req,
                SupException.class,
                SupException::id,
                null,
                () -> SupException.of(exceptions.claim(eid, req.version(), p.accountId())));
    }

    @Operation(operationId = "supplyResolveException", summary = "处理：重试 / 换源（只对未受理的采购单）/ 关闭并说明（人工拦截工单须给拦截结果）")
    @PostMapping("/{exceptionId}/resolve")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupException resolve(
            @PathVariable String exceptionId,
            @RequestBody SupExceptionResolveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long eid = id(exceptionId);
        Action action = action(req);
        String note = req.note() == null ? null : req.note().trim();
        if ((action == Action.CLOSE && (note == null || note.isEmpty())) || (note != null && note.length() > 500)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", action.name());
        if (req.interceptSucceeded() != null) {
            detail.put("interceptSucceeded", req.interceptSucceeded());
        }
        return support.write(
                http,
                p,
                "supply:exception:resolve",
                "SUPPLY_EXCEPTION",
                idempotencyKey,
                req,
                SupException.class,
                SupException::id,
                detail,
                () -> SupException.of(exceptions.resolve(new ResolveCommand(
                        eid, req.version(), action, note, req.interceptSucceeded(), p.accountId()))));
    }

    static Action action(SupExceptionResolveRequest req) {
        try {
            return Action.valueOf(
                    req == null || req.action() == null ? "" : req.action().trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
