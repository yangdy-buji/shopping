package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.RedirectAdminApi;
import com.yuanyuan.b2b.api.RedirectAdminApi.B2bRedirectView;
import com.yuanyuan.b2b.api.RedirectAdminApi.RedirectKind;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * B2B 站点跳转（页面「B2B → 站点跳转」，b2b-#42）。权限 b2b:publish；写操作走 Idempotency-Key 与同事务审计 b2b:redirect-*，成功后站点待发布。
 * 商品下架时自动写的跳转也在这里看与删。
 */
@Tag(name = "admin-b2b-redirect")
@RestController
@RequestMapping("/api/admin/v1/b2b/redirects")
@RequirePermission(Permissions.B2B_PUBLISH)
class B2bRedirectController {

    record B2bRedirect(
            String id,
            String fromPath,
            String toPath,
            RedirectKind kind,
            String createdBy,
            Instant createdAt,
            Instant updatedAt) {
        static B2bRedirect of(B2bRedirectView v) {
            return new B2bRedirect(
                    String.valueOf(v.id()),
                    v.fromPath(),
                    v.toPath(),
                    v.kind(),
                    String.valueOf(v.createdBy()),
                    v.createdAt(),
                    v.updatedAt());
        }
    }

    record B2bRedirectCreateRequest(
            @NotBlank @Size(max = 255) String fromPath,
            @NotBlank @Size(max = 255) String toPath) {}

    private final RedirectAdminApi redirects;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bRedirectController(RedirectAdminApi redirects, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.redirects = redirects;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bRedirects", summary = "B2B 站点跳转列表（含商品下架时自动写的）")
    @GetMapping
    List<B2bRedirect> list() {
        return redirects.list().stream().map(B2bRedirect::of).toList();
    }

    @Operation(operationId = "b2bCreateRedirect", summary = "手工加一条站点跳转（301；来源与目标都是站内路径，不能自指、成链成环，来源不能是已上架商品等站点页面）")
    @PostMapping
    B2bRedirect create(
            @Valid @RequestBody B2bRedirectCreateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op, "b2b.admin.redirect.create", idempotencyKey, req, B2bRedirect.class, () -> {
                    long id = support.audited(
                            http,
                            "b2b:redirect-create",
                            "b2b_redirect",
                            r -> r,
                            Map.of("from", req.fromPath(), "to", req.toPath()),
                            () -> redirects.create(req.fromPath(), req.toPath(), op));
                    return redirects.list().stream()
                            .filter(v -> v.id() == id)
                            .findFirst()
                            .map(B2bRedirect::of)
                            .orElseThrow();
                });
    }

    @Operation(operationId = "b2bDeleteRedirect", summary = "删除一条站点跳转")
    @DeleteMapping("/{id}")
    void delete(@PathVariable String id, HttpServletRequest http) {
        long redirectId = id(id);
        long op = support.operator(http);
        support.audited(
                http,
                "b2b:redirect-delete",
                "b2b_redirect",
                redirectId,
                Map.of(),
                () -> redirects.delete(redirectId, op));
    }
}
