package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.fulfillment.api.DropshipIssueApi;
import com.yuanyuan.fulfillment.api.DropshipIssueApi.DropshipIssueView;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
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
 * 供应链后台：直发发货单待办（{@code delivery_order.supplier_issue}：交接失败、采购失败原因、承运商未映射、超期未签收；平台 SPI 计划 S8，变更
 * platform-spi #397）。列表 supply:read；重新交接（只对交接失败）与标记已处理 supply:operate，写审计 supply:delivery-issue:retry / resolve。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/delivery-issues")
class DeliveryIssueAdminController {

    private final DropshipIssueApi issues;
    private final SupplyAdminSupport support;

    DeliveryIssueAdminController(DropshipIssueApi issues, SupplyAdminSupport support) {
        this.issues = issues;
        this.support = support;
    }

    record SupDeliveryIssue(
            String deliveryNo,
            String orderNo,
            String status,
            String supplierPoNo,
            String issue,
            int handoffAttempts,
            Instant currentShipBy,
            Instant shippedAt,
            Instant updatedAt) {
        static SupDeliveryIssue of(DropshipIssueView v) {
            return new SupDeliveryIssue(
                    v.deliveryNo(),
                    v.orderNo(),
                    v.status(),
                    v.supplierPoNo(),
                    v.issue(),
                    v.handoffAttempts(),
                    v.currentShipBy(),
                    v.shippedAt(),
                    v.updatedAt());
        }
    }

    /** @param note 处理说明（标记已处理时必填，记审计） */
    record SupDeliveryIssueRequest(String note) {}

    @Operation(operationId = "supplyDeliveryIssues", summary = "有待办的直发发货单（可按待办类型筛选，最近更新的在前）")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupDeliveryIssue> list(
            @RequestParam(required = false) String issue, @RequestParam(defaultValue = "200") int limit) {
        return issues.list(issue, limit(limit, 500)).stream()
                .map(SupDeliveryIssue::of)
                .toList();
    }

    @Operation(operationId = "supplyRetryHandoff", summary = "重新交接（只对交接失败且还没有采购单的发货单；下一轮交接任务再建采购单）")
    @PostMapping("/{deliveryNo}/retry-handoff")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupDeliveryIssue retryHandoff(
            @PathVariable String deliveryNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return support.write(
                http,
                p,
                "supply:delivery-issue:retry",
                "DELIVERY",
                idempotencyKey,
                Map.of("deliveryNo", deliveryNo),
                SupDeliveryIssue.class,
                SupDeliveryIssue::deliveryNo,
                null,
                () -> SupDeliveryIssue.of(issues.retryHandoff(deliveryNo)));
    }

    @Operation(operationId = "supplyResolveDeliveryIssue", summary = "标记已处理（清除待办，说明必填并记审计）")
    @PostMapping("/{deliveryNo}/resolve")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupDeliveryIssue resolve(
            @PathVariable String deliveryNo,
            @RequestBody SupDeliveryIssueRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        String note = req == null || req.note() == null ? "" : req.note().trim();
        if (note.isEmpty() || note.length() > 500) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return support.write(
                http,
                p,
                "supply:delivery-issue:resolve",
                "DELIVERY",
                idempotencyKey,
                req,
                SupDeliveryIssue.class,
                SupDeliveryIssue::deliveryNo,
                Map.of("note", note),
                () -> SupDeliveryIssue.of(issues.resolve(deliveryNo)));
    }
}
