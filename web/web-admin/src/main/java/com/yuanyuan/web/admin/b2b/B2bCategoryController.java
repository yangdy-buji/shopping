package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyIds;
import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bBilingual;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bCategory;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bCategoryEnabledRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bCategorySaveRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** B2B 展示类目（页面「B2B → 类目」）。权限 b2b:listing；写操作走 Idempotency-Key 与同事务审计 b2b:category-*。 */
@Tag(name = "admin-b2b-category")
@RestController
@RequestMapping("/api/admin/v1/b2b/categories")
class B2bCategoryController {

    private final CategoryAdminApi categories;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bCategoryController(CategoryAdminApi categories, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.categories = categories;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bCategories", summary = "B2B 展示类目列表")
    @GetMapping
    @RequirePermission(Permissions.B2B_LISTING)
    List<B2bCategory> list() {
        return categories.list().stream().map(B2bCategory::of).toList();
    }

    @Operation(operationId = "b2bCreateCategory", summary = "新建 B2B 展示类目")
    @PostMapping
    @RequirePermission(Permissions.B2B_LISTING)
    B2bCategory create(
            @Valid @RequestBody B2bCategorySaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op, "b2b.admin.category.create", idempotencyKey, req, B2bCategory.class, () -> {
                    long id = support.audited(
                            http,
                            "b2b:category-save",
                            "b2b_category",
                            r -> r,
                            Map.of("slug", req.slug()),
                            () -> categories.save(command(null, req, op)));
                    return view(id);
                });
    }

    @Operation(operationId = "b2bUpdateCategory", summary = "修改 B2B 展示类目（version 乐观锁）")
    @PutMapping("/{id}")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bCategory update(
            @PathVariable String id,
            @Valid @RequestBody B2bCategorySaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long categoryId = id(id);
        if (req.version() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.category.update",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bCategory.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:category-save",
                            "b2b_category",
                            categoryId,
                            Map.of("version", req.version()),
                            () -> categories.save(command(categoryId, req, op)));
                    return view(categoryId);
                });
    }

    @Operation(operationId = "b2bSetCategoryEnabled", summary = "启用或停用 B2B 展示类目（停用时仍有已发布内容则拒绝）")
    @PostMapping("/{id}/enabled")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bCategory setEnabled(
            @PathVariable String id,
            @Valid @RequestBody B2bCategoryEnabledRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long categoryId = id(id);
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.category.enabled",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bCategory.class,
                () -> {
                    Map<String, Object> detail = new HashMap<>();
                    detail.put("enabled", req.enabled());
                    detail.put("version", req.version());
                    support.audited(
                            http,
                            "b2b:category-enabled",
                            "b2b_category",
                            categoryId,
                            detail,
                            () -> categories.setEnabled(categoryId, req.version(), req.enabled(), op));
                    return view(categoryId);
                });
    }

    private B2bCategory view(long id) {
        return categories.list().stream()
                .filter(v -> v.id() == id)
                .findFirst()
                .map(B2bCategory::of)
                .orElseThrow(() -> new BizException(com.yuanyuan.b2b.api.B2bError.B2B_NOT_FOUND));
    }

    private static SaveB2bCategoryCommand command(Long id, B2bCategorySaveRequest req, long operator) {
        return new SaveB2bCategoryCommand(
                id,
                req.version(),
                req.slug(),
                bi(req.name()),
                bi(req.intro()),
                req.coverKey(),
                bi(req.coverAlt()),
                req.sort(),
                bodyIds(req.categoryIds()),
                operator);
    }

    private static com.yuanyuan.b2b.api.Bilingual bi(B2bBilingual b) {
        return b == null ? null : b.toApi();
    }
}
