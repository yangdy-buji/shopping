package com.yuanyuan.web.admin.report;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.report.api.ConsistencyReviewApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 钱货互锁巡检差异按现行规则复核（UAT E17，变更 iteration-5 #721）：权限 payment:reconcile（“对账与差异处置”，财务持有）；
 * 复核与逐条审计 report:consistency:recheck（targetType CONSISTENCY_DIFF）在同一事务内。理由必填。
 */
@Tag(name = "admin-report")
@RestController
@RequestMapping("/api/admin/v1/reports/consistency-diffs")
@RequirePermission(Permissions.PAYMENT_RECONCILE)
class ConsistencyRecheckAdminController {

    static final String ACTION = "report:consistency:recheck";

    private final ConsistencyReviewApi review;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ConsistencyRecheckAdminController(ConsistencyReviewApi review, AuditApi audit, TransactionTemplate tx) {
        this.review = review;
        this.audit = audit;
        this.tx = tx;
    }

    record ReportRecheckRequest(String reason) {}

    record ReportRecheckedDiff(String id, String orderNo, String businessDay) {}

    record ReportRecheckResult(
            int checkNo,
            int checked,
            int resolved,
            int stillOpen,
            int skipped,
            List<ReportRecheckedDiff> resolvedDiffs) {}

    @Operation(
            operationId = "reportRecheckConsistencyDiffs",
            summary = "按现行规则复核某组合的 OPEN 差异（只支持组合 4）：不再命中的置 RESOLVED，逐条记审计；单次最多 1000 条")
    @PostMapping("/checks/{checkNo}/recheck")
    ReportRecheckResult recheck(
            @PathVariable int checkNo,
            @RequestBody(required = false) ReportRecheckRequest req,
            HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        String reason =
                req == null || req.reason() == null ? null : req.reason().strip();
        String ip = http.getRemoteAddr();
        ConsistencyReviewApi.RecheckResult r = tx.execute(s -> {
            ConsistencyReviewApi.RecheckResult result =
                    review.recheck(new ConsistencyReviewApi.RecheckCommand(checkNo, reason));
            for (ConsistencyReviewApi.ResolvedDiff d : result.resolvedDiffs()) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("checkNo", d.checkNo());
                detail.put("orderNo", d.orderNo());
                detail.put("businessDay", String.valueOf(d.businessDay()));
                detail.put("from", "OPEN");
                detail.put("to", "RESOLVED");
                audit.record(new AuditApi.AuditRecordCommand(
                        null,
                        "ADMIN",
                        operator,
                        MerchantApi.SELF_SELLER_ID,
                        ACTION,
                        "CONSISTENCY_DIFF",
                        String.valueOf(d.id()),
                        detail,
                        reason,
                        ip));
            }
            return result;
        });
        return new ReportRecheckResult(
                r.checkNo(),
                r.checked(),
                r.resolvedDiffs().size(),
                r.stillOpen(),
                r.skipped(),
                r.resolvedDiffs().stream()
                        .map(d -> new ReportRecheckedDiff(
                                String.valueOf(d.id()), d.orderNo(), String.valueOf(d.businessDay())))
                        .toList());
    }
}
