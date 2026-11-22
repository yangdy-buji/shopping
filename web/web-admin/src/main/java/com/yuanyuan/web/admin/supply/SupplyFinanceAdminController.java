package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.str;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.supply.api.SupplyFinanceApi;
import com.yuanyuan.supply.api.SupplyFinanceApi.ReconDiffView;
import com.yuanyuan.supply.api.SupplyFinanceApi.WalletOverview;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.supply.ManualSupplyAdminController.SupMoney;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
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
 * 供应链后台：供应商资金对账（平台 SPI 计划 S9 步骤 5–6，变更 platform-spi #907、#908、#912）。权限 supply:finance（财务）：余额概览、对账差异、
 * 标记已解决或忽略（说明必填，审计 supply:recon:resolve）。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply/finance")
@RequirePermission(Permissions.SUPPLY_FINANCE)
class SupplyFinanceAdminController {

    private final SupplyFinanceApi finance;
    private final SupplyAdminSupport support;

    SupplyFinanceAdminController(SupplyFinanceApi finance, SupplyAdminSupport support) {
        this.finance = finance;
        this.support = support;
    }

    record SupWallet(
            String supplierId,
            String supplierName,
            String connectionId,
            SupMoney available,
            SupMoney frozen,
            Instant observedAt,
            SupMoney avgDailySpend,
            SupMoney lowWatermark,
            java.math.BigDecimal daysLeft,
            boolean low,
            Instant lastPaymentAt,
            long openDiffs) {
        static SupWallet of(WalletOverview w) {
            return new SupWallet(
                    String.valueOf(w.supplierId()),
                    w.supplierName(),
                    w.connectionId(),
                    SupMoney.of(w.available()),
                    SupMoney.of(w.frozen()),
                    w.observedAt(),
                    SupMoney.of(w.avgDailySpend()),
                    SupMoney.of(w.lowWatermark()),
                    w.daysLeft(),
                    w.low(),
                    w.lastPaymentAt(),
                    w.openDiffs());
        }
    }

    record SupReconDiff(
            String id,
            String supplierId,
            String connectionId,
            LocalDate businessDay,
            String diffType,
            String refType,
            String refId,
            SupMoney expected,
            SupMoney actual,
            String status,
            LocalDate detectedOn,
            String note,
            String resolvedBy,
            Instant resolvedAt,
            int version) {
        static SupReconDiff of(ReconDiffView d) {
            return new SupReconDiff(
                    String.valueOf(d.id()),
                    String.valueOf(d.supplierId()),
                    d.connectionId(),
                    d.businessDay(),
                    d.diffType(),
                    d.refType(),
                    d.refId(),
                    SupMoney.of(d.expected()),
                    SupMoney.of(d.actual()),
                    d.status(),
                    d.detectedOn(),
                    d.note(),
                    str(d.resolvedBy()),
                    d.resolvedAt(),
                    d.version());
        }
    }

    /** @param outcome RESOLVED / IGNORED */
    record SupReconResolveRequest(int version, String outcome, String note) {}

    @Operation(operationId = "supplyWallets", summary = "供应商余额概览（最新余额、近 7 天日均扣款、水位、可用天数、未结差异）")
    @GetMapping("/wallets")
    List<SupWallet> wallets() {
        return finance.walletOverview().stream().map(SupWallet::of).toList();
    }

    @Operation(operationId = "supplyReconDiffs", summary = "余额流水对账差异（缺省未结：待次日复核与未处理）")
    @GetMapping("/recon-diffs")
    List<SupReconDiff> diffs(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String connectionId,
            @RequestParam(defaultValue = "200") int limit) {
        return finance.reconDiffs(status, connectionId, limit(limit, 500)).stream()
                .map(SupReconDiff::of)
                .toList();
    }

    @Operation(operationId = "supplyResolveReconDiff", summary = "标记对账差异已解决或忽略（说明必填，同时关闭工单）")
    @PostMapping("/recon-diffs/{diffId}/resolve")
    SupReconDiff resolve(
            @PathVariable String diffId,
            @RequestBody SupReconResolveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long did = id(diffId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("outcome", req.outcome());
        detail.put("note", req.note());
        return support.write(
                http,
                p,
                "supply:recon:resolve",
                "SUPPLY_RECON_DIFF",
                idempotencyKey,
                req,
                SupReconDiff.class,
                SupReconDiff::id,
                detail,
                () -> SupReconDiff.of(
                        finance.resolveDiff(did, req.version(), req.outcome(), req.note(), p.accountId())));
    }
}
