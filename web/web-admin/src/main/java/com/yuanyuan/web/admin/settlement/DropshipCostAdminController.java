package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.settlement.api.SettlementOpsApi;
import com.yuanyuan.settlement.api.SettlementOpsApi.DropshipBackfillResult;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 直发成本补记（平台 SPI S7，platform-spi #901）：开关 settlement.dropship-cost 打开前已暂存的直发包裹成本与索赔结果按暂存补出凭证。
 * 权限 inventory:opening-balance（财务的一次性补记权限，与期初估值补记相同）；理由必填，补记与审计同一事务；结算以固定来源键保证每个包裹、
 * 每张索赔只记一次，重复调用只补新出现的暂存。开关关闭时 409 SETTLE_DROPSHIP_COST_DISABLED。
 */
@Tag(name = "admin-settlement")
@RestController
@RequestMapping("/api/admin/v1/settlement/dropship-costs")
@RequirePermission(Permissions.INVENTORY_OPENING_BALANCE)
class DropshipCostAdminController {

    static final String ACTION = "settlement:dropship-cost:backfill";

    private final SettlementOpsApi ops;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    DropshipCostAdminController(SettlementOpsApi ops, AuditApi audit, TransactionTemplate tx) {
        this.ops = ops;
        this.audit = audit;
        this.tx = tx;
    }

    /** @param asOf 只补受理 / 结算时间不晚于此刻的暂存；空 = 现在 */
    record DropshipBackfillRequest(String reason, Instant asOf) {}

    record DropshipBackfillResponse(
            int deliveries, int packagesPosted, int journals, int claimsPosted, long pendingPackages) {
        static DropshipBackfillResponse of(DropshipBackfillResult r) {
            return new DropshipBackfillResponse(
                    r.deliveries(), r.packagesPosted(), r.journals(), r.claimsPosted(), r.pendingPackages());
        }
    }

    @Operation(
            operationId = "settlementDropshipCostBackfill",
            summary = "补记直发成本（开关打开前暂存的包裹成本与索赔结果按暂存出凭证：借 DROPSHIP_COGS 贷 SUPPLIER_PREPAID / PURCHASE_PAYABLE；"
                    + "幂等；理由必填，记审计）")
    @PostMapping("/backfill")
    DropshipBackfillResponse backfill(
            @RequestBody(required = false) DropshipBackfillRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "report.reasonRequired"));
        }
        Instant asOf = req.asOf();
        String ip = http.getRemoteAddr();
        DropshipBackfillResult r = tx.execute(s -> {
            DropshipBackfillResult result = ops.postPendingDropshipCosts(asOf);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("asOf", String.valueOf(asOf));
            detail.put("deliveries", result.deliveries());
            detail.put("packagesPosted", result.packagesPosted());
            detail.put("journals", result.journals());
            detail.put("claimsPosted", result.claimsPosted());
            detail.put("pendingPackages", result.pendingPackages());
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    MerchantApi.SELF_SELLER_ID,
                    ACTION,
                    "LEDGER",
                    "DROPSHIP-COST",
                    detail,
                    reason,
                    ip));
            return result;
        });
        return DropshipBackfillResponse.of(r);
    }
}
