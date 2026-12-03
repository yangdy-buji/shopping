package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;

import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ProductTransferApi;
import com.yuanyuan.product.api.ProductTransferApi.TransferDocument;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商品导出导入（中国站 §5.11 第 1 条，C4-1c，cn-#16、#42）：导出产品为 JSON（product-transfer/v1，不带价格库存），在另一站导入为待审核的发品提交与草稿
 * offer。导出与导入都记审计（product:product:export / product:product:import）。
 */
@Tag(name = "admin-product-library")
@RestController
@RequestMapping("/api/admin/v1/product-library")
class ProductTransferController {

    private final ProductTransferApi transfer;
    private final ProductAdminSupport support;
    private final AuditApi audit;

    ProductTransferController(ProductTransferApi transfer, ProductAdminSupport support, AuditApi audit) {
        this.transfer = transfer;
        this.support = support;
        this.audit = audit;
    }

    @Operation(summary = "导出产品（JSON 文件 product-transfer/v1；只支持实物，不带价格、库存）")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/products/{productId}/export")
    ResponseEntity<TransferDocument> exportProductTransfer(@PathVariable String productId, HttpServletRequest http) {
        TransferDocument d = support.audited(
                http,
                "product:product:export",
                "PRODUCT",
                x -> productId,
                Map.of(),
                () -> transfer.export(id(productId)));
        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"product-" + d.sourceProductId() + ".json\"")
                .body(d);
    }

    record TransferSuggestRequest(@NotNull TransferDocument document) {}

    record TransferCategorySuggestion(String categoryId, String path, BigDecimal score) {}

    @Operation(summary = "导入前按导出文件的叶子类目名称推荐本站类目（最多 5 个）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/import/category-suggestions")
    List<TransferCategorySuggestion> suggestTransferCategories(@Valid @RequestBody TransferSuggestRequest req) {
        return transfer.suggestCategories(req.document()).stream()
                .map(h -> new TransferCategorySuggestion(String.valueOf(h.categoryId()), h.path(), h.score()))
                .toList();
    }

    /** @param packageDimsIn 包装长宽高（英寸）；来源站没有尺寸时必填，否则发品校验不过 */
    record TransferImportRequest(
            @NotNull TransferDocument document, @NotBlank String categoryId, List<BigDecimal> packageDimsIn) {}

    record TransferIssue(String code, String severity, String path, String message) {}

    /**
     * @param status 发品提交状态：VALIDATION_FAILED 时按 issues 修改（可把 markdown 带到发品工作台改了再提交）
     * @param droppedAttributes 本站类目没有、未带过来的属性编码
     */
    record TransferImportResponse(
            String submissionNo,
            String externalRef,
            int revision,
            String status,
            List<TransferIssue> issues,
            List<String> droppedAttributes,
            String markdown) {}

    @Operation(summary = "导入为待审核草稿：转成发品文档按本站类目提交（不建价格与库存，图片转存本站）；同一来源重复导入修订号递增")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/import")
    TransferImportResponse importProductTransfer(
            @Valid @RequestBody TransferImportRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        // 发品提交自己管事务（图片转存在事务外），审计在提交之后单独记
        ProductTransferApi.ImportResult r = transfer.importAsDraft(
                new ProductTransferApi.ImportCommand(req.document(), id(req.categoryId()), req.packageDimsIn(), op));
        ListingProtocolApi.SubmissionView s = r.submission();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("externalRef", r.externalRef());
        detail.put("revision", r.revision());
        detail.put("status", s.status().name());
        detail.put("sourceSite", String.valueOf(req.document().sourceSite()));
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                ProductAdminSupport.SELLER,
                "product:product:import",
                "LISTING_SUBMISSION",
                s.submissionNo(),
                detail,
                null,
                http.getRemoteAddr()));
        return new TransferImportResponse(
                s.submissionNo(),
                r.externalRef(),
                r.revision(),
                s.status().name(),
                s.issues() == null
                        ? List.of()
                        : s.issues().stream()
                                .map(i -> new TransferIssue(
                                        i.code(),
                                        i.severity() == null
                                                ? null
                                                : i.severity().name(),
                                        i.location() == null
                                                ? null
                                                : i.location().path(),
                                        i.message()))
                                .toList(),
                r.droppedAttributes(),
                r.markdown());
    }
}
