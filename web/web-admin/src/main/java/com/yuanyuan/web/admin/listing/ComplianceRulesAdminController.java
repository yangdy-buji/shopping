package com.yuanyuan.web.admin.listing;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.ComplianceRulesApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 合规规则库（listing:rules，版本化发布，发布人 ≠ 复核人）与已上架商品巡检（listing:inspection：下架、驳回、白名单）。管理后台 #5，变更 iteration-5 #368–#373。写操作与审计同一事务。
 */
@Tag(name = "admin-compliance")
@RestController
@RequestMapping("/api/admin/v1/listing")
class ComplianceRulesAdminController {

    private final ComplianceRulesApi rules;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ComplianceRulesAdminController(ComplianceRulesApi rules, AuditApi audit, TransactionTemplate tx) {
        this.rules = rules;
        this.audit = audit;
        this.tx = tx;
    }

    record RuleSetItem(
            String id,
            int ruleVersion,
            String status,
            ComplianceRulesApi.RuleSetContent content,
            String note,
            String createdBy,
            String submittedBy,
            String reviewedBy,
            Instant publishedAt,
            int version,
            Instant createdAt) {
        static RuleSetItem of(ComplianceRulesApi.RuleSetView v) {
            return new RuleSetItem(
                    String.valueOf(v.id()),
                    v.ruleVersion(),
                    v.status(),
                    v.content(),
                    v.note(),
                    String.valueOf(v.createdBy()),
                    v.submittedBy() == null ? null : String.valueOf(v.submittedBy()),
                    v.reviewedBy() == null ? null : String.valueOf(v.reviewedBy()),
                    v.publishedAt(),
                    v.version(),
                    v.createdAt());
        }
    }

    record RuleSetDraftRequest(ComplianceRulesApi.RuleSetContent content, String note, Integer expectedVersion) {}

    record RuleSetActionRequest(int expectedVersion, String note) {}

    @Operation(operationId = "listRuleSets", summary = "规则版本（最近 50 个）")
    @RequirePermission(Permissions.LISTING_RULES)
    @GetMapping("/rule-sets")
    List<RuleSetItem> listRuleSets() {
        return rules.listRuleSets().stream().map(RuleSetItem::of).toList();
    }

    @Operation(operationId = "createRuleSetDraft", summary = "新建草稿（不给内容时复制当前已发布版本）")
    @RequirePermission(Permissions.LISTING_RULES)
    @PostMapping("/rule-sets")
    RuleSetItem createDraft(@RequestBody RuleSetDraftRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        long id = audited(
                http, "listing:rules:create", "new", Map.of(), () -> rules.createDraft(r.content(), r.note(), op));
        return RuleSetItem.of(rules.getRuleSet(id));
    }

    @Operation(operationId = "updateRuleSetDraft", summary = "改草稿")
    @RequirePermission(Permissions.LISTING_RULES)
    @PutMapping("/rule-sets/{id}")
    RuleSetItem updateDraft(@PathVariable long id, @RequestBody RuleSetDraftRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:rules:update", String.valueOf(id), Map.of(), () -> {
            rules.updateDraft(id, r.content(), r.note(), r.expectedVersion() == null ? -1 : r.expectedVersion(), op);
            return id;
        });
        return RuleSetItem.of(rules.getRuleSet(id));
    }

    @Operation(operationId = "submitRuleSet", summary = "提交复核")
    @RequirePermission(Permissions.LISTING_RULES)
    @PostMapping("/rule-sets/{id}/submit")
    RuleSetItem submit(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:rules:submit", String.valueOf(id), Map.of(), () -> {
            rules.submit(id, r.expectedVersion(), op);
            return id;
        });
        return RuleSetItem.of(rules.getRuleSet(id));
    }

    @Operation(operationId = "approveRuleSet", summary = "复核通过并发布（复核人须不同于提交人）")
    @RequirePermission(Permissions.LISTING_RULES)
    @PostMapping("/rule-sets/{id}/approve")
    RuleSetItem approve(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:rules:approve", String.valueOf(id), Map.of(), () -> {
            rules.approve(id, r.expectedVersion(), op);
            return id;
        });
        return RuleSetItem.of(rules.getRuleSet(id));
    }

    @Operation(operationId = "rejectRuleSet", summary = "复核驳回")
    @RequirePermission(Permissions.LISTING_RULES)
    @PostMapping("/rule-sets/{id}/reject")
    RuleSetItem reject(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(
                http,
                "listing:rules:reject",
                String.valueOf(id),
                Map.of("note", r.note() == null ? "" : r.note()),
                () -> {
                    rules.reject(id, r.expectedVersion(), r.note(), op);
                    return id;
                });
        return RuleSetItem.of(rules.getRuleSet(id));
    }

    record InspectionCaseItem(
            String id,
            String offerId,
            String productId,
            String title,
            int ruleVersion,
            List<ComplianceRulesApi.InspectionHit> hits,
            String status,
            String note,
            String handledBy,
            Instant handledAt,
            int version,
            Instant createdAt) {
        static InspectionCaseItem of(ComplianceRulesApi.InspectionCaseView v) {
            return new InspectionCaseItem(
                    String.valueOf(v.id()),
                    String.valueOf(v.offerId()),
                    String.valueOf(v.productId()),
                    v.title(),
                    v.ruleVersion(),
                    v.hits(),
                    v.status(),
                    v.note(),
                    v.handledBy() == null ? null : String.valueOf(v.handledBy()),
                    v.handledAt(),
                    v.version(),
                    v.createdAt());
        }
    }

    record InspectionCasePage(List<InspectionCaseItem> items, long total, int page, int size) {}

    record InspectionScanResponse(int opened) {}

    @Operation(operationId = "listInspectionCases", summary = "巡检案件")
    @RequirePermission({Permissions.LISTING_INSPECTION, Permissions.PRODUCT_REVIEW})
    @GetMapping("/inspection-cases")
    InspectionCasePage cases(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<ComplianceRulesApi.InspectionCaseView> r = rules.listCases(status, new PageQuery(page, size));
        return new InspectionCasePage(
                r.items().stream().map(InspectionCaseItem::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(operationId = "runInspectionScan", summary = "立即巡检一轮（定时任务每天也跑；发布新规则后用）")
    @RequirePermission(Permissions.LISTING_INSPECTION)
    @PostMapping("/inspection-cases/scan")
    InspectionScanResponse scan(HttpServletRequest http) {
        int opened = rules.scan();
        audited(http, "listing:inspection:scan", "all", Map.of("opened", opened), () -> opened);
        return new InspectionScanResponse(opened);
    }

    @Operation(operationId = "delistInspectionCase", summary = "下架")
    @RequirePermission(Permissions.LISTING_INSPECTION)
    @PostMapping("/inspection-cases/{id}/delist")
    void delist(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:inspection:delist", String.valueOf(id), detail(r), () -> {
            rules.delistCase(id, r.expectedVersion(), r.note(), op);
            return id;
        });
    }

    @Operation(operationId = "rejectInspectionCase", summary = "驳回：内容审核置驳回并下架，改完重新过审才能上架")
    @RequirePermission(Permissions.LISTING_INSPECTION)
    @PostMapping("/inspection-cases/{id}/reject")
    void rejectCase(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:inspection:reject", String.valueOf(id), detail(r), () -> {
            rules.rejectCase(id, r.expectedVersion(), r.note(), op);
            return id;
        });
    }

    @Operation(operationId = "whitelistInspectionCase", summary = "加白名单：这些命中以后不再开案")
    @RequirePermission(Permissions.LISTING_INSPECTION)
    @PostMapping("/inspection-cases/{id}/whitelist")
    void whitelist(@PathVariable long id, @RequestBody RuleSetActionRequest r, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        audited(http, "listing:inspection:whitelist", String.valueOf(id), detail(r), () -> {
            rules.whitelistCase(id, r.expectedVersion(), r.note(), op);
            return id;
        });
    }

    private static Map<String, Object> detail(RuleSetActionRequest r) {
        return Map.of("note", r.note() == null ? "" : r.note());
    }

    private <T> T audited(
            HttpServletRequest http,
            String action,
            String target,
            Map<String, Object> detail,
            java.util.function.Supplier<T> work) {
        long op = Auth.admin(http).accountId();
        return tx.execute(st -> {
            T result = work.get();
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    op,
                    1L,
                    action,
                    "COMPLIANCE",
                    target,
                    detail,
                    null,
                    http.getRemoteAddr()));
            return result;
        });
    }
}
