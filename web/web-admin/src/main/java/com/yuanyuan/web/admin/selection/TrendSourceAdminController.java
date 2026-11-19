package com.yuanyuan.web.admin.selection;

import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.selection.api.SignalImportApi;
import com.yuanyuan.selection.api.SignalImportApi.ImportResult;
import com.yuanyuan.selection.api.SignalImportApi.ImportRow;
import com.yuanyuan.selection.api.TrendSourceAdminApi;
import com.yuanyuan.selection.api.TrendSourceAdminApi.CollectRunView;
import com.yuanyuan.selection.api.TrendSourceAdminApi.SignalView;
import com.yuanyuan.selection.api.TrendSourceAdminApi.SourceView;
import com.yuanyuan.selection.api.TrendSourceAdminApi.UpdateSourceCommand;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能选品 · 热度来源（平台 SPI 计划 X1 步骤 8；选品页「注册与契约测试」）：列出已装配的来源与配置、启停与合规确认、最近的采集记录与信号、人工导入线索。
 * 写操作要求总开关 {@code selection.enabled}（关闭时 SEL_DISABLED，后台只读），带 Idempotency-Key 并写审计。
 */
@Tag(name = "admin-selection")
@RestController
@RequestMapping("/api/admin/v1/selection")
class TrendSourceAdminController {

    private final TrendSourceAdminApi sources;
    private final SignalImportApi imports;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    TrendSourceAdminController(
            TrendSourceAdminApi sources, SignalImportApi imports, AuditApi audit, AdminIdempotency idempotency) {
        this.sources = sources;
        this.imports = imports;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    /** 来源列表与总开关状态。 */
    record SourcesResponse(boolean enabled, List<SourceView> sources) {}

    /**
     * @param complianceConfirmed 启用时须为 true（已确认合规等级）
     * @param settings 来源参数，为 null 不改
     */
    record UpdateSourceRequest(
            int version,
            boolean enabled,
            boolean complianceConfirmed,
            BigDecimal weight,
            Map<String, String> settings,
            String contractNo,
            LocalDate contractExpiresAt) {}

    /** 逐行（rows）或 CSV 文本（csv）二选一；都给时用 rows。 */
    record ImportRequest(List<ImportRow> rows, String csv) {}

    @Operation(operationId = "selectionListSources", summary = "热度来源：已装配的提供方、配置与最近一次采集结果")
    @GetMapping("/sources")
    @RequirePermission(Permissions.SELECTION_READ)
    SourcesResponse list() {
        return new SourcesResponse(sources.enabled(), sources.listSources());
    }

    @Operation(
            operationId = "selectionUpdateSource",
            summary = "改热度来源：启停（启用须确认合规等级；有授权合同的数据服务商须填合同编号与到期日）、权重、来源参数；版本冲突 SEL_SOURCE_VERSION_CONFLICT")
    @PutMapping("/sources/{code}")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    SourceView update(
            @PathVariable String code,
            @RequestBody UpdateSourceRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(), "selection.source.update", idempotencyKey, req, SourceView.class, () -> {
                    SourceView v = sources.updateSource(new UpdateSourceCommand(
                            code,
                            req.version(),
                            req.enabled(),
                            req.complianceConfirmed(),
                            req.weight(),
                            req.settings(),
                            req.contractNo(),
                            req.contractExpiresAt(),
                            p.accountId()));
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("enabled", v.enabled());
                    d.put("weight", v.weight());
                    d.put("compliance", v.compliance());
                    d.put("complianceConfirmed", req.complianceConfirmed());
                    d.put(
                            "contractExpiresAt",
                            v.contractExpiresAt() == null
                                    ? null
                                    : v.contractExpiresAt().toString());
                    record(http, p, "SELECTION_SOURCE_UPDATE", code, d);
                    return v;
                });
    }

    @Operation(operationId = "selectionListRuns", summary = "最近的采集记录（业务日 × 来源：状态、条数、失败分类）")
    @GetMapping("/runs")
    @RequirePermission(Permissions.SELECTION_READ)
    List<CollectRunView> runs(@RequestParam(required = false) Integer limit) {
        return sources.recentRuns(limit == null ? 50 : limit);
    }

    @Operation(operationId = "selectionListSignals", summary = "最近入库的热度信号（可按来源过滤，最多 200 条）")
    @GetMapping("/signals")
    @RequirePermission(Permissions.SELECTION_READ)
    List<SignalView> signals(
            @RequestParam(required = false) String source, @RequestParam(required = false) Integer limit) {
        return sources.recentSignals(source, limit == null ? 50 : limit);
    }

    @Operation(operationId = "selectionImportSignals", summary = "人工导入线索（关键词必填，链接须 https，备注可空；同一行导入两次只入一次；最多 500 行）")
    @PostMapping("/signals/import")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    ImportResult importSignals(
            @RequestBody ImportRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(), "selection.signals.import", idempotencyKey, req, ImportResult.class, () -> {
                    ImportResult r = req.rows() != null && !req.rows().isEmpty()
                            ? imports.importSignals(p.accountId(), req.rows())
                            : imports.importCsv(p.accountId(), req.csv());
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("received", r.received());
                    d.put("imported", r.imported());
                    d.put("duplicates", r.duplicates());
                    d.put("rejected", r.rejected());
                    record(http, p, "SELECTION_SIGNAL_IMPORT", "manual", d);
                    return r;
                });
    }

    private void record(
            HttpServletRequest http, SessionPrincipal p, String action, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", p.accountId(), 1L, action, "TREND_SOURCE", target, detail, null, http.getRemoteAddr()));
    }
}
