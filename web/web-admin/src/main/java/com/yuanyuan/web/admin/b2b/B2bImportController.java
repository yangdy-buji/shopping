package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.ListingImportApi;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportReport;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportKnownImages;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportKnownImagesRequest;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportReport;
import com.yuanyuan.web.admin.b2b.B2bImportDtos.B2bImportRequest;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站点现有商品的一次性导入（设计 22-B2B 贸易站 §4.4；脚本 scripts/b2b/import_site_catalog.py）。权限 b2b:publish（敏感）；
 * 写入的是草稿内容，不发布。预演（dryRun）只读，不记审计也不占幂等键；真跑走 Idempotency-Key，审计一条 b2b:import（只记数量）。
 * 导入器自己按商品、类目、文章分事务，所以这里不能把整个导入包进一个事务（一个出错会连累其他）。
 */
@Tag(name = "admin-b2b-import")
@RestController
@RequestMapping("/api/admin/v1/b2b/import")
class B2bImportController {

    private final ListingImportApi importer;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bImportController(ListingImportApi importer, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.importer = importer;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bImportCatalog", summary = "导入站点现有商品、类目与贸易说明（草稿；dryRun 只读预演；可重跑，后台人工改过的默认不覆盖）")
    @PostMapping
    @RequirePermission(Permissions.B2B_PUBLISH)
    B2bImportReport importCatalog(
            @Valid @RequestBody B2bImportRequest req,
            @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestParam(defaultValue = "false") boolean overwriteManual,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        ImportOptions options = new ImportOptions(dryRun, overwriteManual);
        if (dryRun) {
            return B2bImportReport.of(importer.importCatalog(req.toApi(), options, op), support);
        }
        // 请求体之外的参数（覆盖人工改动）也要进幂等指纹：同一个 Key 换了参数不能拿到上一次的结果
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.import",
                idempotencyKey,
                Map.of("request", req, "overwriteManual", overwriteManual),
                B2bImportReport.class,
                () -> {
                    ImportReport r = importer.importCatalog(req.toApi(), options, op);
                    support.audited(
                            http,
                            "b2b:import",
                            "b2b_import",
                            "site",
                            Map.of(
                                    "created", r.created(),
                                    "updated", r.updated(),
                                    "unchanged", r.unchanged(),
                                    "todos", r.todos().size(),
                                    "overwriteManual", overwriteManual),
                            () -> {});
                    return B2bImportReport.of(r, support);
                });
    }

    @Operation(operationId = "b2bImportKnownImages", summary = "已经导入过的图片（sha256 → 对象键），重跑时内容没变的图片不用再传")
    @PostMapping("/images")
    @RequirePermission(Permissions.B2B_PUBLISH)
    B2bImportKnownImages knownImages(@Valid @RequestBody B2bImportKnownImagesRequest req) {
        return new B2bImportKnownImages(importer.knownImages(req.sha256s()));
    }
}
