package com.yuanyuan.web.admin.settlement;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.report.api.InventoryValuationApi;
import com.yuanyuan.report.api.InventoryValuationApi.OpeningValuationView;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.settlement.api.InventoryOpeningApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.settlement.LedgerAdminController.MoneyJson;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 期初库存估值补记（UAT E20，变更 iteration-5 #726）：权限 inventory:opening-balance（与期初库存录入同一权限，归财务）。
 * GET 试算（只读）；POST 补记：服务端重新试算，金额不由操作员填写；applicable 才记账（金额为 0 返回 NOTHING，与当前账实差额不一致 409
 * REPORT_OPENING_VALUATION_MISMATCH）；记账与审计 settlement:opening-inventory:post 同一事务；结算以固定来源键保证只记一次。
 */
@Tag(name = "admin-settlement")
@RestController
@RequestMapping("/api/admin/v1/settlement/opening-valuation")
@RequirePermission(Permissions.INVENTORY_OPENING_BALANCE)
class OpeningValuationAdminController {

    static final String ACTION = "settlement:opening-inventory:post";

    private final InventoryValuationApi valuation;
    private final InventoryOpeningApi opening;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    OpeningValuationAdminController(
            InventoryValuationApi valuation, InventoryOpeningApi opening, AuditApi audit, TransactionTemplate tx) {
        this.valuation = valuation;
        this.opening = opening;
        this.audit = audit;
        this.tx = tx;
    }

    record OpeningComponentItem(String kind, String rows, String quantity, MoneyJson amount) {}

    record OpeningValuationPreview(
            Instant ledgerStart,
            List<OpeningComponentItem> components,
            MoneyJson computed,
            MoneyJson alreadyPosted,
            MoneyJson remaining,
            MoneyJson currentGap,
            MoneyJson tolerance,
            boolean consistent,
            boolean applicable) {
        static OpeningValuationPreview of(OpeningValuationView v) {
            return new OpeningValuationPreview(
                    v.ledgerStart(),
                    v.components().stream()
                            .map(c -> new OpeningComponentItem(
                                    c.kind(), String.valueOf(c.rows()), c.quantity(), MoneyJson.of(c.amount())))
                            .toList(),
                    MoneyJson.of(v.computed()),
                    MoneyJson.of(v.alreadyPosted()),
                    MoneyJson.of(v.remaining()),
                    MoneyJson.of(v.currentGap()),
                    MoneyJson.of(v.tolerance()),
                    v.consistent(),
                    v.applicable());
        }
    }

    record OpeningValuationRequest(String reason) {}

    /** @param outcome POSTED / ALREADY_POSTED / NOTHING */
    record OpeningValuationResult(String outcome, String journalNo, MoneyJson amount, OpeningValuationPreview basis) {}

    @Operation(
            operationId = "settlementOpeningValuationPreview",
            summary = "期初库存估值补记试算（只读）：D2 上线前无凭证的在库价值、当前账实差额、是否可补记")
    @GetMapping
    OpeningValuationPreview preview() {
        return OpeningValuationPreview.of(valuation.openingBackfill());
    }

    @Operation(
            operationId = "settlementOpeningValuationPost",
            summary = "补记期初库存估值（服务端重新试算；只在与当前账实差额一致时记一次：借 INVENTORY_ASSET 贷 OPENING_BALANCE_EQUITY；理由必填，记审计）")
    @PostMapping
    OpeningValuationResult post(@RequestBody(required = false) OpeningValuationRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "report.reasonRequired"));
        }
        OpeningValuationView v = valuation.openingBackfill();
        OpeningValuationPreview basis = OpeningValuationPreview.of(v);
        if (v.remaining().isZero()) {
            return new OpeningValuationResult(
                    InventoryOpeningApi.Outcome.NOTHING.name(), null, MoneyJson.of(v.remaining()), basis);
        }
        if (!v.applicable()) {
            throw new BizException(
                    ReportError.REPORT_OPENING_VALUATION_MISMATCH,
                    MessageText.of(ReportError.REPORT_OPENING_VALUATION_MISMATCH),
                    Map.of(
                            "remaining", v.remaining().toPlainString(),
                            "currentGap", v.currentGap().toPlainString(),
                            "tolerance", v.tolerance().toPlainString()));
        }
        String ip = http.getRemoteAddr();
        InventoryOpeningApi.OpeningPostResult r = tx.execute(s -> {
            InventoryOpeningApi.OpeningPostResult result = opening.postOpeningValuation(v.remaining());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("outcome", result.outcome().name());
            detail.put("journalNo", result.journalNo());
            detail.put("amount", v.remaining().toPlainString());
            detail.put("currentGap", v.currentGap().toPlainString());
            detail.put("ledgerStart", String.valueOf(v.ledgerStart()));
            Map<String, String> parts = new LinkedHashMap<>();
            v.components().forEach(c -> parts.put(c.kind(), c.amount().toPlainString()));
            detail.put("components", parts);
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    MerchantApi.SELF_SELLER_ID,
                    ACTION,
                    "LEDGER",
                    "OPENING-VALUATION",
                    detail,
                    reason,
                    ip));
            return result;
        });
        return new OpeningValuationResult(r.outcome().name(), r.journalNo(), MoneyJson.of(v.remaining()), basis);
    }
}
