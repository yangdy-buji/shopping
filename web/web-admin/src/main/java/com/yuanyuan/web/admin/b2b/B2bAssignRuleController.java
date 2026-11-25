package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyId;
import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.AssignRuleApi;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAssignRule;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAssignRuleSaveRequest;
import com.yuanyuan.web.admin.b2b.B2bOpportunityDtos.B2bAssignableStaff;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B2B 商机分派规则（按展示类目，主管）与可选员工（转交下拉，有商机权限即可）。 */
@Tag(name = "admin-b2b-assign")
@RestController
@RequestMapping("/api/admin/v1/b2b")
class B2bAssignRuleController {

    private final AssignRuleApi rules;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bAssignRuleController(AssignRuleApi rules, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.rules = rules;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bAssignableStaff", summary = "可以当负责人的在职员工")
    @GetMapping("/assignable-staff")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    List<B2bAssignableStaff> staff() {
        return rules.assignableStaff().stream().map(B2bAssignableStaff::of).toList();
    }

    @Operation(operationId = "b2bAssignRules", summary = "分派规则（列出全部展示类目）")
    @GetMapping("/assign-rules")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    List<B2bAssignRule> list() {
        return rules.list().stream().map(B2bAssignRule::of).toList();
    }

    @Operation(operationId = "b2bSaveAssignRule", summary = "指定类目的负责人")
    @PutMapping("/assign-rules/{categoryId}")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bAssignRule save(
            @PathVariable String categoryId,
            @Valid @RequestBody B2bAssignRuleSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long category = id(categoryId);
        long staffId = bodyId(req.staffId());
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.assign-rule.save",
                idempotencyKey,
                Map.of("categoryId", categoryId, "body", req),
                B2bAssignRule.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:assign-rule:save",
                            "b2b_category",
                            category,
                            Map.of("staffId", req.staffId()),
                            () -> rules.save(category, staffId, op));
                    return rules.list().stream()
                            .filter(r -> r.categoryId() == category)
                            .map(B2bAssignRule::of)
                            .findFirst()
                            .orElseThrow();
                });
    }

    @Operation(operationId = "b2bRemoveAssignRule", summary = "删除类目的分派规则（回到轮转）")
    @DeleteMapping("/assign-rules/{categoryId}")
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    void remove(@PathVariable String categoryId, HttpServletRequest http) {
        long category = id(categoryId);
        support.audited(
                http, "b2b:assign-rule:remove", "b2b_category", category, Map.of(), () -> rules.remove(category));
    }
}
