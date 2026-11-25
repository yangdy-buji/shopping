package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.CompanyAdminApi;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyEdit;
import com.yuanyuan.b2b.api.CompanyAdminApi.CompanyQuery;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bCompanyAck;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bCompanyDetail;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bCompanyItem;
import com.yuanyuan.web.admin.b2b.B2bCompanyDtos.B2bCompanySaveRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B2B 采购商公司（设计 22-B2B 贸易站 §4.2、§5.1，b2b-#37）。联系人的更正在 {@link B2bContactController}。 */
@Tag(name = "admin-b2b-company")
@RestController
@RequestMapping("/api/admin/v1/b2b/companies")
class B2bCompanyController {

    private final CompanyAdminApi companies;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bCompanyController(CompanyAdminApi companies, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.companies = companies;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bCompanies", summary = "采购商公司列表（业务员只看自己可见商机涉及的公司，主管全部；不含已匿名化的）")
    @GetMapping
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    PageResult<B2bCompanyItem> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String market,
            @RequestParam(defaultValue = "false") boolean openOnly,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return companies
                .search(
                        new CompanyQuery(keyword, market, openOnly, mine),
                        support.viewer(http),
                        new PageQuery(page, size))
                .map(B2bCompanyItem::of);
    }

    @Operation(operationId = "b2bCompany", summary = "采购商公司详情：联系人（掩码）、看得到的商机与询盘")
    @GetMapping("/{companyId}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bCompanyDetail get(@PathVariable String companyId, HttpServletRequest http) {
        return B2bCompanyDetail.of(companies.get(id(companyId), support.viewer(http)));
    }

    @Operation(operationId = "b2bUpdateCompany", summary = "改公司资料（名称、市场、网站、规模备注；主管，或涉及的商机由自己负责）")
    @PutMapping("/{companyId}")
    @RequirePermission({Permissions.B2B_OPPORTUNITY, Permissions.B2B_OPPORTUNITY_LEAD})
    B2bCompanyAck update(
            @PathVariable String companyId,
            @Valid @RequestBody B2bCompanySaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        B2bViewer viewer = support.viewer(http);
        long id = id(companyId);
        return idempotency.run(
                "admin:" + viewer.staffId(),
                "b2b.admin.company.update",
                idempotencyKey,
                Map.of("id", companyId, "body", req),
                B2bCompanyAck.class,
                () -> {
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("version", req.version());
                    Set<String> changed =
                            support.audited(http, "b2b:company:update", "b2b_company", x -> id, detail, () -> {
                                Set<String> c = companies.updateCompany(
                                        id,
                                        new CompanyEdit(
                                                req.version(),
                                                req.name(),
                                                req.market(),
                                                req.website(),
                                                req.scaleNote()),
                                        viewer);
                                detail.put("fields", List.copyOf(c));
                                return c;
                            });
                    return new B2bCompanyAck(companyId, List.copyOf(changed));
                });
    }
}
