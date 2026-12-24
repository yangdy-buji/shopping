package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.str;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.strs;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.RestrictedType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.product.ProductAdminSupport.IdResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 类目与属性（管理后台 #2 后台类目与属性、#3 前台类目映射）：类目树、属性、类目模板、品牌、前台类目。 */
@Tag(name = "admin-catalog")
@RestController
@RequestMapping("/api/admin/v1/catalog")
class CatalogAdminController {

    private final CatalogAdminApi catalog;
    private final OfferSellerApi offers;
    private final ProductAdminSupport support;

    CatalogAdminController(CatalogAdminApi catalog, OfferSellerApi offers, ProductAdminSupport support) {
        this.catalog = catalog;
        this.offers = offers;
        this.support = support;
    }

    // ---------- 类目 ----------

    record CategoryItem(
            String categoryId,
            String parentId,
            int level,
            String name,
            boolean leaf,
            int sort,
            String status,
            String taxCode,
            ReturnPolicy defaultReturnPolicy,
            Integer defaultHandlingDays,
            List<String> complianceFlags,
            ShipRestriction shipRestriction,
            RestrictedType restrictedType,
            List<CategoryItem> children) {}

    record SaveCategoryRequest(
            String parentId,
            @NotBlank String name,
            Integer sort,
            String taxCode,
            ReturnPolicy defaultReturnPolicy,
            Integer defaultHandlingDays,
            List<String> complianceFlags,
            ShipRestriction shipRestriction,
            RestrictedType restrictedType) {}

    @Operation(summary = "后台类目树")
    @RequirePermission({Permissions.PRODUCT_CATEGORY, Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/categories")
    List<CategoryItem> categories() {
        return catalog.getCategoryTree().stream()
                .map(CatalogAdminController::category)
                .toList();
    }

    @Operation(summary = "新建类目（父类目变为非叶子；已挂产品的不允许）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createCategory(@Valid @RequestBody SaveCategoryRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:category:save",
                "CATEGORY",
                r -> r,
                Map.of("name", req.name()),
                () -> catalog.saveCategory(command(null, req)));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改类目")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/categories/{categoryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateCategory(
            @PathVariable String categoryId, @Valid @RequestBody SaveCategoryRequest req, HttpServletRequest http) {
        support.audited(
                http,
                "product:category:save",
                "CATEGORY",
                categoryId,
                Map.of("name", req.name()),
                () -> catalog.saveCategory(command(id(categoryId), req)));
    }

    @Operation(summary = "停用类目（含子类目）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PostMapping("/categories/{categoryId}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disableCategory(@PathVariable String categoryId, HttpServletRequest http) {
        support.audited(
                http,
                "product:category:disable",
                "CATEGORY",
                categoryId,
                Map.of(),
                () -> catalog.disableCategory(id(categoryId)));
    }

    @Operation(operationId = "deleteCatalogCategory", summary = "删除类目（有子类目或商品的不能删）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @DeleteMapping("/categories/{categoryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteCategory(@PathVariable String categoryId, HttpServletRequest http) {
        support.audited(
                http,
                "product:category:delete",
                "CATEGORY",
                categoryId,
                Map.of(),
                () -> catalog.deleteCategory(id(categoryId)));
    }

    private static CatalogAdminApi.SaveCategoryCommand command(Long id, SaveCategoryRequest r) {
        return new CatalogAdminApi.SaveCategoryCommand(
                id,
                r.parentId() == null || r.parentId().isBlank() ? 0L : id(r.parentId()),
                r.name(),
                r.sort() == null ? 0 : r.sort(),
                r.taxCode(),
                r.defaultReturnPolicy(),
                r.defaultHandlingDays(),
                r.complianceFlags(),
                r.shipRestriction(),
                r.restrictedType());
    }

    private static CategoryItem category(CatalogAdminApi.CategoryNode n) {
        return new CategoryItem(
                String.valueOf(n.categoryId()),
                String.valueOf(n.parentId()),
                n.level(),
                n.name(),
                n.leaf(),
                n.sort(),
                n.status(),
                n.taxCode(),
                n.defaultReturnPolicy(),
                n.defaultHandlingDays(),
                n.complianceFlags(),
                n.shipRestriction(),
                n.restrictedType(),
                n.children().stream().map(CatalogAdminController::category).toList());
    }

    // ---------- 类目模板 ----------

    record AttributeValueItem(String valueId, String value) {}

    record TemplateAttrItem(
            String attributeId,
            String code,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            boolean required,
            boolean searchable,
            int sort,
            List<AttributeValueItem> values) {}

    record TemplateResponse(
            String categoryId,
            String categoryPath,
            boolean leaf,
            RestrictedType restrictedType,
            List<TemplateAttrItem> attributes) {}

    record TemplateItemRequest(@NotNull String attributeId, boolean required, boolean searchable, Integer sort) {}

    record SaveTemplateRequest(List<TemplateItemRequest> items) {}

    @Operation(summary = "类目属性模板（发品表单按此渲染）")
    @RequirePermission({Permissions.PRODUCT_CATEGORY, Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/categories/{categoryId}/template")
    TemplateResponse template(@PathVariable String categoryId) {
        OfferSellerApi.CategoryTemplateView v = offers.getCategoryTemplate(id(categoryId));
        return new TemplateResponse(
                String.valueOf(v.categoryId()),
                v.categoryPath(),
                v.leaf(),
                v.restrictedType(),
                v.attributes().stream()
                        .map(a -> new TemplateAttrItem(
                                String.valueOf(a.attributeId()),
                                a.code(),
                                a.name(),
                                a.type(),
                                a.inputType(),
                                a.unit(),
                                a.required(),
                                a.searchable(),
                                a.sort(),
                                values(a.values())))
                        .toList());
    }

    @Operation(summary = "保存类目属性模板（只能是叶子类目；整体替换）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/categories/{categoryId}/template")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void saveTemplate(@PathVariable String categoryId, @RequestBody SaveTemplateRequest req, HttpServletRequest http) {
        List<TemplateItemRequest> items = req.items() == null ? List.of() : req.items();
        support.audited(
                http,
                "product:category:template",
                "CATEGORY",
                categoryId,
                Map.of("attributes", items.size()),
                () -> catalog.saveCategoryTemplate(
                        id(categoryId),
                        items.stream()
                                .map(i -> new CatalogAdminApi.CategoryAttrItem(
                                        id(i.attributeId()),
                                        i.required(),
                                        i.searchable(),
                                        i.sort() == null ? 0 : i.sort()))
                                .toList()));
    }

    // ---------- 属性 ----------

    record AttributeItem(
            String attributeId,
            String code,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            List<AttributeValueItem> values) {}

    record SaveAttributeRequest(
            @NotBlank String code,
            @NotBlank String name,
            @NotNull AttributeType type,
            @NotNull InputType inputType,
            String unit,
            List<String> values) {}

    @Operation(summary = "属性列表（含可选值）")
    @RequirePermission({Permissions.PRODUCT_CATEGORY, Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/attributes")
    List<AttributeItem> attributes() {
        return catalog.listAttributes().stream()
                .map(a -> new AttributeItem(
                        String.valueOf(a.attributeId()),
                        a.code(),
                        a.name(),
                        a.type(),
                        a.inputType(),
                        a.unit(),
                        values(a.values())))
                .toList();
    }

    @Operation(summary = "新建属性（code 创建后不可改）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PostMapping("/attributes")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createAttribute(@Valid @RequestBody SaveAttributeRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:attribute:save",
                "ATTRIBUTE",
                r -> r,
                Map.of("code", req.code()),
                () -> catalog.saveAttribute(attribute(null, req)));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改属性与可选值")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/attributes/{attributeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateAttribute(
            @PathVariable String attributeId, @Valid @RequestBody SaveAttributeRequest req, HttpServletRequest http) {
        support.audited(
                http,
                "product:attribute:save",
                "ATTRIBUTE",
                attributeId,
                Map.of("code", req.code()),
                () -> catalog.saveAttribute(attribute(id(attributeId), req)));
    }

    private static CatalogAdminApi.SaveAttributeCommand attribute(Long id, SaveAttributeRequest r) {
        return new CatalogAdminApi.SaveAttributeCommand(
                id, r.code(), r.name(), r.type(), r.inputType(), r.unit(), r.values());
    }

    private static List<AttributeValueItem> values(List<CatalogAdminApi.AttributeValueView> vs) {
        return vs.stream()
                .map(v -> new AttributeValueItem(String.valueOf(v.valueId()), v.value()))
                .toList();
    }

    // ---------- 品牌 ----------

    record BrandItem(String brandId, String name, String logo, String status) {}

    record SaveBrandRequest(@NotBlank String name, String logo, Boolean enabled) {}

    @Operation(summary = "品牌列表")
    @RequirePermission({Permissions.PRODUCT_CATEGORY, Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/brands")
    List<BrandItem> brands() {
        return catalog.listBrands().stream()
                .map(b -> new BrandItem(String.valueOf(b.brandId()), b.name(), b.logo(), b.status()))
                .toList();
    }

    @Operation(summary = "新建品牌")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PostMapping("/brands")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createBrand(@Valid @RequestBody SaveBrandRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:brand:save",
                "BRAND",
                r -> r,
                Map.of("name", req.name()),
                () -> catalog.saveBrand(new CatalogAdminApi.SaveBrandCommand(
                        null, req.name(), req.logo(), !Boolean.FALSE.equals(req.enabled()))));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改品牌")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/brands/{brandId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateBrand(@PathVariable String brandId, @Valid @RequestBody SaveBrandRequest req, HttpServletRequest http) {
        support.audited(
                http,
                "product:brand:save",
                "BRAND",
                brandId,
                Map.of("name", req.name()),
                () -> catalog.saveBrand(new CatalogAdminApi.SaveBrandCommand(
                        id(brandId), req.name(), req.logo(), !Boolean.FALSE.equals(req.enabled()))));
    }

    // ---------- 前台类目 ----------

    record FrontendCategoryItem(
            String frontendCategoryId,
            String parentId,
            String name,
            String icon,
            int sort,
            String status,
            List<String> categoryIds,
            List<FrontendCategoryItem> children) {}

    record SaveFrontendCategoryRequest(
            String parentId, @NotBlank String name, String icon, Integer sort, Boolean enabled) {}

    record BindRequest(List<String> categoryIds) {}

    @Operation(summary = "前台类目树（含绑定的后台叶子类目）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @GetMapping("/frontend-categories")
    List<FrontendCategoryItem> frontendCategories() {
        return catalog.getFrontendCategoryTreeForAdmin().stream()
                .map(CatalogAdminController::frontend)
                .toList();
    }

    @Operation(summary = "新建前台类目")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PostMapping("/frontend-categories")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createFrontend(@Valid @RequestBody SaveFrontendCategoryRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:frontend-category:save",
                "FRONTEND_CATEGORY",
                r -> r,
                Map.of("name", req.name()),
                () -> catalog.saveFrontendCategory(frontendCommand(null, req)));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改前台类目")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/frontend-categories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateFrontend(
            @PathVariable("id") String fcId,
            @Valid @RequestBody SaveFrontendCategoryRequest req,
            HttpServletRequest http) {
        support.audited(
                http,
                "product:frontend-category:save",
                "FRONTEND_CATEGORY",
                fcId,
                Map.of("name", req.name()),
                () -> catalog.saveFrontendCategory(frontendCommand(id(fcId), req)));
    }

    @Operation(summary = "绑定后台叶子类目（整体替换）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @PutMapping("/frontend-categories/{id}/bindings")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void bind(@PathVariable("id") String fcId, @RequestBody BindRequest req, HttpServletRequest http) {
        support.audited(
                http,
                "product:frontend-category:bind",
                "FRONTEND_CATEGORY",
                fcId,
                Map.of("categoryIds", req.categoryIds() == null ? List.of() : req.categoryIds()),
                () -> catalog.bindFrontendCategory(id(fcId), ids(req.categoryIds())));
    }

    @Operation(operationId = "deleteFrontendCategory", summary = "删除前台类目（有子类目或绑定的类目下还有商品的不能删）")
    @RequirePermission(Permissions.PRODUCT_CATEGORY)
    @DeleteMapping("/frontend-categories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteFrontend(@PathVariable("id") String fcId, HttpServletRequest http) {
        support.audited(
                http,
                "product:frontend-category:delete",
                "FRONTEND_CATEGORY",
                fcId,
                Map.of(),
                () -> catalog.deleteFrontendCategory(id(fcId)));
    }

    private static CatalogAdminApi.SaveFrontendCategoryCommand frontendCommand(Long id, SaveFrontendCategoryRequest r) {
        return new CatalogAdminApi.SaveFrontendCategoryCommand(
                id,
                r.parentId() == null || r.parentId().isBlank() ? 0L : id(r.parentId()),
                r.name(),
                r.icon(),
                r.sort() == null ? 0 : r.sort(),
                !Boolean.FALSE.equals(r.enabled()));
    }

    private static FrontendCategoryItem frontend(CatalogAdminApi.FrontendCategoryAdminNode n) {
        return new FrontendCategoryItem(
                String.valueOf(n.frontendCategoryId()),
                str(n.parentId()),
                n.name(),
                n.icon(),
                n.sort(),
                n.status(),
                strs(n.categoryIds()),
                n.children().stream().map(CatalogAdminController::frontend).toList());
    }
}
