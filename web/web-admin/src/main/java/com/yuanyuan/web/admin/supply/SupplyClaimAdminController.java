package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.money;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimSubmitCommand;
import com.yuanyuan.supply.api.SupplyClaimApi.ClaimView;
import com.yuanyuan.supply.api.SupplyClaimApi.OfflineResultCommand;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.supply.ManualSupplyAdminController.SupMoney;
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
 * 供应链后台：供应商索赔（平台 SPI 计划 S9 步骤 1，变更 platform-spi #905、#906、#912）。列表与详情 supply:read / supply:operate；提交、取消、回复、
 * 线下登记 supply:operate，写审计 supply:claim:*（审计由调用方记）。写操作带 Idempotency-Key。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/claims")
class SupplyClaimAdminController {

    private final SupplyClaimApi claims;
    private final SupplyAdminSupport support;

    SupplyClaimAdminController(SupplyClaimApi claims, SupplyAdminSupport support) {
        this.claims = claims;
        this.support = support;
    }

    record SupClaimLine(String itemId, String lineNo, int quantity) {}

    record SupClaim(
            String claimNo,
            String aftersaleNo,
            String supplierId,
            String supplierName,
            String providerCode,
            String poNo,
            String orderNo,
            String type,
            String reasonCode,
            String status,
            String extClaimId,
            String extStatus,
            SupMoney requestedAmount,
            SupMoney settledAmount,
            SupMoney maxAmount,
            String settlementType,
            boolean offline,
            boolean supportsClaims,
            List<SupClaimLine> lines,
            Instant deadlineAt,
            Instant submittedAt,
            Instant settledAt,
            Instant createdAt,
            int version) {
        static SupClaim of(ClaimView v) {
            return new SupClaim(
                    v.claimNo(),
                    v.aftersaleNo(),
                    String.valueOf(v.supplierId()),
                    v.supplierName(),
                    v.providerCode(),
                    v.poNo(),
                    v.orderNo(),
                    v.type(),
                    v.reasonCode(),
                    v.status(),
                    v.extClaimId(),
                    v.extStatus(),
                    SupMoney.of(v.requestedAmount()),
                    SupMoney.of(v.settledAmount()),
                    SupMoney.of(v.maxAmount()),
                    v.settlementType(),
                    v.offline(),
                    v.supportsClaims(),
                    v.lines().stream()
                            .map(l -> new SupClaimLine(String.valueOf(l.itemId()), l.lineNo(), l.quantity()))
                            .toList(),
                    v.deadlineAt(),
                    v.submittedAt(),
                    v.settledAt(),
                    v.createdAt(),
                    v.version());
        }
    }

    /**
     * @param type REFUND / RESHIP（空 = 草稿上的建议类型）
     * @param amount 请求金额（美元，两位小数；补发可空）
     * @param evidenceUrls 证据链接（https，最多 10 个）
     */
    record SupClaimSubmitRequest(
            String type, String amount, String reasonCode, String description, List<String> evidenceUrls) {}

    record SupClaimReplyRequest(String message, List<String> evidenceUrls) {}

    /** @param approved 供应商是否同意；同意时 amount 为赔付金额（补发可为 0） */
    record SupClaimOfflineRequest(boolean approved, String amount, String note) {}

    @Operation(operationId = "supplyClaims", summary = "供应商索赔列表（状态筛选；按提交截止排序）")
    @GetMapping
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_OPERATE})
    List<SupClaim> list(@RequestParam(required = false) String status, @RequestParam(defaultValue = "200") int limit) {
        return claims.list(status, limit(limit, 500)).stream().map(SupClaim::of).toList();
    }

    @Operation(operationId = "supplyClaim", summary = "索赔详情")
    @GetMapping("/{claimNo}")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_OPERATE})
    SupClaim get(@PathVariable String claimNo) {
        return SupClaim.of(claims.get(claimNo));
    }

    @Operation(
            operationId = "supplySubmitClaim",
            summary = "提交给供应商（金额不超过所选行采购实付与供应商可赔上限；没有索赔端口的供应商 409 SUP_CLAIM_UNSUPPORTED，改为线下登记）")
    @PostMapping("/{claimNo}/submit")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupClaim submit(
            @PathVariable String claimNo,
            @RequestBody SupClaimSubmitRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", req.type());
        detail.put("amount", req.amount());
        detail.put(
                "evidence", req.evidenceUrls() == null ? 0 : req.evidenceUrls().size());
        return support.write(
                http,
                p,
                "supply:claim:submit",
                "SUPPLY_CLAIM",
                idempotencyKey,
                req,
                SupClaim.class,
                SupClaim::claimNo,
                detail,
                () -> SupClaim.of(claims.submit(
                        claimNo,
                        new ClaimSubmitCommand(
                                req.type(),
                                money(req.amount()),
                                req.reasonCode(),
                                req.description(),
                                req.evidenceUrls(),
                                p.accountId()))));
    }

    @Operation(operationId = "supplyCancelClaim", summary = "取消索赔（草稿直接取消；已提交的向供应商撤回）")
    @PostMapping("/{claimNo}/cancel")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupClaim cancel(
            @PathVariable String claimNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return support.write(
                http,
                p,
                "supply:claim:cancel",
                "SUPPLY_CLAIM",
                idempotencyKey,
                Map.of("claimNo", claimNo),
                SupClaim.class,
                SupClaim::claimNo,
                null,
                () -> SupClaim.of(claims.cancel(claimNo, p.accountId())));
    }

    @Operation(operationId = "supplyReplyClaim", summary = "回复供应商追问或申诉（说明不得含买家个人信息）")
    @PostMapping("/{claimNo}/reply")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupClaim reply(
            @PathVariable String claimNo,
            @RequestBody SupClaimReplyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return support.write(
                http,
                p,
                "supply:claim:reply",
                "SUPPLY_CLAIM",
                idempotencyKey,
                req,
                SupClaim.class,
                SupClaim::claimNo,
                null,
                () -> SupClaim.of(claims.reply(claimNo, req.message(), req.evidenceUrls(), p.accountId())));
    }

    @Operation(operationId = "supplyRecordOfflineClaim", summary = "线下索赔登记结果（供应商没有索赔端口；同意时金额不超过采购实付）")
    @PostMapping("/{claimNo}/offline-result")
    @RequirePermission(Permissions.SUPPLY_OPERATE)
    SupClaim offline(
            @PathVariable String claimNo,
            @RequestBody SupClaimOfflineRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("approved", req.approved());
        detail.put("amount", req.amount());
        return support.write(
                http,
                p,
                "supply:claim:offline-result",
                "SUPPLY_CLAIM",
                idempotencyKey,
                req,
                SupClaim.class,
                SupClaim::claimNo,
                detail,
                () -> SupClaim.of(claims.recordOffline(
                        claimNo,
                        new OfflineResultCommand(req.approved(), money(req.amount()), req.note(), p.accountId()))));
    }
}
