package com.yuanyuan.web.admin.supply;

import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.id;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.limit;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.money;
import static com.yuanyuan.web.admin.supply.SupplyAdminSupport.optionalId;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionQuery;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.CurationReport;
import com.yuanyuan.supply.api.SourceCatalogApi.ImportSourceProductCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.SearchCommand;
import com.yuanyuan.supply.api.SourceCatalogApi.SearchResult;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceVariantView;
import com.yuanyuan.supply.api.SourceCatalogApi.VariantInput;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应链后台：货源选品与入库（平台 SPI 计划 S8 步骤 2，变更 platform-spi #393）。
 *
 * <ul>
 *   <li>登记：{@code /source-products}（S4 的不经目录端口的登记，保留原路径）；目录搜索 {@code /catalog/search}（经供应商的目录端口，同一查询缓存
 *       24 小时，结果标注是否来自缓存），{@code /catalog/import} 按外部商品 id 拉详情并登记为候选（加入候选）。
 *   <li>审核：{@code /catalog/{id}} 详情与变体、{@code /catalog/{id}/checks} 自动校验、{@code approve} / {@code reject}。
 *   <li>发品草稿：{@code /catalog/{id}/listing-draft} 用平台类目的 listing-md/v1 模板与货源数据拼出草稿（运营在页面上补全、可先用发品校验），
 *       {@code /catalog/{id}/listing-submissions} 提交到现有发品协议（工作台导入，进入发品审核），不在这里直接建商品；提交未被校验拒绝时货源标为已发品。
 * </ul>
 * 读 supply:read；搜索（消耗供应商额度）、登记、审核、草稿与提交 supply:manage。
 */
@Tag(name = "admin-supply")
@RestController
@RequestMapping("/api/admin/v1/supply")
class SourceCatalogAdminController {

    private final SourceCatalogApi catalog;
    private final ListingProtocolApi listing;
    private final SupplyAdminSupport support;

    SourceCatalogAdminController(SourceCatalogApi catalog, ListingProtocolApi listing, SupplyAdminSupport support) {
        this.catalog = catalog;
        this.listing = listing;
        this.support = support;
    }

    // ---------------------------------------------------------------- DTO

    record SupVariantRequest(String extVariantId, String extSku, Map<String, String> options, String cost) {}

    record SupSourceProductRequest(
            String supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            List<SupVariantRequest> variants) {}

    record SupVariantResponse(
            String sourceVariantId,
            String extVariantId,
            String extSku,
            String cost,
            String status,
            Map<String, String> options,
            Integer weightG,
            String dimsMm) {}

    record SupSourceProductResponse(
            String sourceProductId,
            String supplierId,
            String extProductId,
            String title,
            String status,
            String curationStatus,
            List<SupVariantResponse> variants,
            String extCategoryId,
            String curationNote,
            Instant lastSyncedAt) {
        static SupSourceProductResponse of(SourceProductView v) {
            return new SupSourceProductResponse(
                    String.valueOf(v.sourceProductId()),
                    String.valueOf(v.supplierId()),
                    v.extProductId(),
                    v.title(),
                    v.status(),
                    v.curationStatus(),
                    v.variants().stream()
                            .map(x -> new SupVariantResponse(
                                    String.valueOf(x.sourceVariantId()),
                                    x.extVariantId(),
                                    x.extSku(),
                                    x.cost() == null ? null : x.cost().toPlainString(),
                                    x.status(),
                                    x.options(),
                                    x.weightG(),
                                    x.dimsMm()))
                            .toList(),
                    v.extCategoryId(),
                    v.curationNote(),
                    v.lastSyncedAt());
        }
    }

    record SupCatalogItem(
            String extProductId,
            String title,
            String extCategoryId,
            String minCost,
            int variantCount,
            boolean imported) {}

    /** @param cached 结果来自缓存（这次没有消耗供应商额度） */
    record SupCatalogSearchResponse(List<SupCatalogItem> items, int page, boolean hasMore, boolean cached) {}

    record SupCatalogImportRequest(String supplierId, String extProductId) {}

    record SupCurationNoteRequest(String note) {}

    record SupCurationCheck(String code, String result, String detail) {}

    record SupCurationReport(String sourceProductId, String overall, List<SupCurationCheck> checks) {
        static SupCurationReport of(CurationReport r) {
            return new SupCurationReport(
                    String.valueOf(r.sourceProductId()),
                    r.overall(),
                    r.checks().stream()
                            .map(c -> new SupCurationCheck(c.code(), c.result(), c.detail()))
                            .toList());
        }
    }

    record SupListingCategory(String categoryId, String path) {}

    /** @param revision 本草稿的修订号（同一货源再次提交时为上次 + 1） */
    record SupListingDraft(String externalRef, int revision, String markdown) {}

    record SupListingSubmitRequest(String markdown) {}

    record SupListingSubmitResponse(
            String submissionNo, String status, int errorCount, int warningCount, String curationStatus) {}

    // ---------------------------------------------------------------- 登记与列表

    @Operation(operationId = "supplySourceProducts", summary = "已登记的货源商品（可按供应商与选品状态筛选）")
    @GetMapping("/source-products")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    List<SupSourceProductResponse> sourceProducts(
            @RequestParam(required = false) String supplierId,
            @RequestParam(required = false) String curationStatus,
            @RequestParam(defaultValue = "50") int limit) {
        String status = curationStatus == null || curationStatus.isBlank() ? null : curationStatus.trim();
        if (status != null
                && !List.of(
                                SourceCatalogApi.CANDIDATE,
                                SourceCatalogApi.APPROVED,
                                SourceCatalogApi.REJECTED,
                                SourceCatalogApi.LISTED)
                        .contains(status)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return catalog.listProducts(optionalId(supplierId), status, limit(limit, 200)).stream()
                .map(SupSourceProductResponse::of)
                .toList();
    }

    @Operation(operationId = "supplyImportSourceProduct", summary = "登记货源商品（不经目录端口，按供应商 + 外部商品 id 幂等；人工供应商用它录入货源与成本）")
    @PostMapping("/source-products")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSourceProductResponse importSourceProduct(
            @RequestBody SupSourceProductRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        List<VariantInput> variants = req.variants() == null
                ? List.of()
                : req.variants().stream()
                        .map(v -> new VariantInput(
                                v.extVariantId(),
                                v.extSku(),
                                v.options() == null ? Map.of() : v.options(),
                                null,
                                null,
                                null,
                                money(v.cost())))
                        .toList();
        return support.write(
                http,
                p,
                "supply:source-product:import",
                "SOURCE_PRODUCT",
                idempotencyKey,
                req,
                SupSourceProductResponse.class,
                SupSourceProductResponse::sourceProductId,
                null,
                () -> SupSourceProductResponse.of(catalog.importProduct(new ImportSourceProductCommand(
                        id(req.supplierId()),
                        req.extProductId(),
                        req.title(),
                        req.extCategoryId(),
                        Map.of(),
                        variants,
                        p.accountId()))));
    }

    // ---------------------------------------------------------------- 目录搜索与加入候选

    @Operation(
            operationId = "supplyCatalogSearch",
            summary = "经供应商目录端口搜索货源（同一查询缓存 24 小时；没有目录端口 SUP_CATALOG_UNSUPPORTED）")
    @GetMapping("/catalog/search")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupCatalogSearchResponse search(
            @RequestParam String supplierId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String categoryId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        SearchResult r = catalog.search(new SearchCommand(id(supplierId), keyword, categoryId, page, pageSize));
        return new SupCatalogSearchResponse(
                r.items().stream()
                        .map(i -> new SupCatalogItem(
                                i.extProductId(),
                                i.title(),
                                i.extCategoryId(),
                                i.minCost() == null ? null : i.minCost().toPlainString(),
                                i.variantCount(),
                                i.imported()))
                        .toList(),
                r.page(),
                r.hasMore(),
                r.cached());
    }

    @Operation(operationId = "supplyCatalogImport", summary = "加入候选：按外部商品 id 经目录端口拉详情并登记（候选 CANDIDATE）")
    @PostMapping("/catalog/import")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSourceProductResponse importFromCatalog(
            @RequestBody SupCatalogImportRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return support.write(
                http,
                p,
                "supply:catalog:import",
                "SOURCE_PRODUCT",
                idempotencyKey,
                req,
                SupSourceProductResponse.class,
                SupSourceProductResponse::sourceProductId,
                null,
                () -> SupSourceProductResponse.of(
                        catalog.importFromCatalog(id(req.supplierId()), req.extProductId(), p.accountId())));
    }

    // ---------------------------------------------------------------- 详情、校验与审核

    @Operation(operationId = "supplyCatalogProduct", summary = "货源详情与变体")
    @GetMapping("/catalog/{sourceProductId}")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupSourceProductResponse product(@PathVariable String sourceProductId) {
        return SupSourceProductResponse.of(catalog.getProduct(id(sourceProductId)));
    }

    @Operation(operationId = "supplyCatalogChecks", summary = "自动校验（禁售类目、第三方品牌、重量尺寸、库存阈值、发货时效、feed 必填项；只是提示）")
    @GetMapping("/catalog/{sourceProductId}/checks")
    @RequirePermission({Permissions.SUPPLY_READ, Permissions.SUPPLY_MANAGE, Permissions.SUPPLY_OPERATE})
    SupCurationReport checks(@PathVariable String sourceProductId) {
        return SupCurationReport.of(catalog.checks(id(sourceProductId)));
    }

    @Operation(operationId = "supplyCatalogApprove", summary = "候选 → 通过")
    @PostMapping("/catalog/{sourceProductId}/approve")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSourceProductResponse approve(
            @PathVariable String sourceProductId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(sourceProductId);
        return support.write(
                http,
                p,
                "supply:catalog:approve",
                "SOURCE_PRODUCT",
                idempotencyKey,
                Map.of("sourceProductId", sourceProductId),
                SupSourceProductResponse.class,
                SupSourceProductResponse::sourceProductId,
                null,
                () -> {
                    catalog.approve(sid, p.accountId());
                    return SupSourceProductResponse.of(catalog.getProduct(sid));
                });
    }

    @Operation(operationId = "supplyCatalogReject", summary = "候选 → 驳回（说明必填）")
    @PostMapping("/catalog/{sourceProductId}/reject")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupSourceProductResponse reject(
            @PathVariable String sourceProductId,
            @RequestBody SupCurationNoteRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(sourceProductId);
        if (req == null
                || req.note() == null
                || req.note().isBlank()
                || req.note().length() > 255) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return support.write(
                http,
                p,
                "supply:catalog:reject",
                "SOURCE_PRODUCT",
                idempotencyKey,
                req,
                SupSourceProductResponse.class,
                SupSourceProductResponse::sourceProductId,
                null,
                () -> {
                    catalog.reject(sid, req.note().trim(), p.accountId());
                    return SupSourceProductResponse.of(catalog.getProduct(sid));
                });
    }

    // ---------------------------------------------------------------- 发品草稿

    @Operation(operationId = "supplyListingCategories", summary = "按名称搜索可发品的平台叶子类目（发品草稿选类目）")
    @GetMapping("/catalog/listing-categories")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    List<SupListingCategory> listingCategories(@RequestParam String q) {
        return listing.searchCategories(q, 10).stream()
                .map(c -> new SupListingCategory(String.valueOf(c.categoryId()), c.path()))
                .toList();
    }

    @Operation(
            operationId = "supplyListingDraft",
            summary = "生成 listing-md/v1 发品草稿（平台类目模板 + 货源标题、变体、重量尺寸；品牌、图片、卖点等由运营补全）")
    @GetMapping("/catalog/{sourceProductId}/listing-draft")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupListingDraft listingDraft(
            @PathVariable String sourceProductId, @RequestParam String categoryId, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        SourceProductView src = catalog.getProduct(id(sourceProductId));
        String ref = externalRef(src.sourceProductId());
        int revision = nextRevision(caller(p), ref);
        String template = listing.getSpec(id(categoryId), null).templateMarkdown();
        return new SupListingDraft(ref, revision, draft(template, src, ref, revision));
    }

    @Operation(operationId = "supplyListingSubmit", summary = "把发品草稿提交到发品协议（工作台导入，进入发品审核；未被校验拒绝时货源标为已发品）")
    @PostMapping("/catalog/{sourceProductId}/listing-submissions")
    @RequirePermission(Permissions.SUPPLY_MANAGE)
    SupListingSubmitResponse listingSubmit(
            @PathVariable String sourceProductId,
            @RequestBody SupListingSubmitRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long sid = id(sourceProductId);
        if (req == null || req.markdown() == null || req.markdown().isBlank()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return support.write(
                http,
                p,
                "supply:catalog:listing-submit",
                "SOURCE_PRODUCT",
                idempotencyKey,
                req,
                SupListingSubmitResponse.class,
                r -> sourceProductId,
                null,
                () -> {
                    SourceProductView src = catalog.getProduct(sid);
                    SubmissionView s = listing.submit(caller(p), req.markdown());
                    String curation = src.curationStatus();
                    if (s.status() != SubmissionStatus.VALIDATION_FAILED
                            && SourceCatalogApi.APPROVED.equals(src.curationStatus())) {
                        catalog.markListed(sid, p.accountId());
                        curation = SourceCatalogApi.LISTED;
                    }
                    return new SupListingSubmitResponse(
                            s.submissionNo(), s.status().name(), s.errorCount(), s.warningCount(), curation);
                });
    }

    private static ListingCaller caller(SessionPrincipal p) {
        return new ListingCaller(
                p.sellerId() == null ? 1L : p.sellerId(),
                ClientType.WORKBENCH,
                "workbench",
                Set.of(ListingProtocolApi.SCOPE_WRITE),
                p.accountId(),
                null);
    }

    static String externalRef(long sourceProductId) {
        return "SRC-" + sourceProductId;
    }

    /** 同一货源（externalRef）已提交过的最大修订号 + 1；没提交过为 1。 */
    private int nextRevision(ListingCaller caller, String ref) {
        return listing
                        .listSubmissions(caller, new SubmissionQuery(ref, null, null, null), new PageQuery(1, 100))
                        .items()
                        .stream()
                        .mapToInt(SubmissionView::revision)
                        .max()
                        .orElse(0)
                + 1;
    }

    private static final Pattern SKU = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
    private static final Pattern DIMS = Pattern.compile(
            "^\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*[xX*×]\\s*(\\d+(?:\\.\\d+)?)\\s*$");
    private static final BigDecimal GRAMS_PER_LB = new BigDecimal("453.59237");
    private static final BigDecimal MM_PER_IN = new BigDecimal("25.4");

    /**
     * 用类目模板拼草稿：externalRef / revision、按货源变体展开 variants（卖家 SKU 取货源 SKU，不合规时用 SRC-变体 id；没有 GTIN 的去掉 gtin
     * 行，按无标识商品申报；重量克 → 磅、尺寸毫米 → 英寸，缺的保留占位）、标题、来源。其余占位（品牌、图片、卖点、描述、合规）留给运营。
     */
    static String draft(String template, SourceProductView src, String ref, int revision) {
        String md = template.replaceFirst("(?m)^externalRef: .*$", "externalRef: " + ref)
                .replaceFirst("(?m)^revision: 1$", "revision: " + revision);
        int start = md.indexOf("  - sellerSku: ");
        int dimsAt = start < 0 ? -1 : md.indexOf("    packageDimsIn:", start);
        if (start >= 0 && dimsAt >= 0) {
            int end = md.indexOf('\n', dimsAt) + 1;
            String block = md.substring(start, end);
            StringBuilder variants = new StringBuilder();
            for (SourceVariantView v : src.variants()) {
                if (!"ACTIVE".equals(v.status())) {
                    continue;
                }
                variants.append(variant(block, v));
            }
            md = md.substring(0, start) + (variants.isEmpty() ? block : variants) + md.substring(end);
        }
        md = md.replace(
                "## Title\n<Brand Model Product Type, Key Attribute, Key Attribute>\n",
                "## Title\n" + oneLine(src.title()) + "\n");
        md = md.replace(
                "- <URL or uploadId> (<which fields it supports>)",
                "- supplier source " + oneLine(src.extProductId()) + " (title, variants, weight, dimensions)");
        return md;
    }

    private static String variant(String block, SourceVariantView v) {
        String sku = v.extSku() != null && SKU.matcher(v.extSku()).matches()
                ? v.extSku()
                : ("SRC-" + v.extVariantId().replaceAll("[^A-Za-z0-9._-]", "-"));
        if (sku.length() > 64) {
            sku = sku.substring(0, 64);
        }
        List<String> out = new ArrayList<>();
        for (String line : block.split("\n")) {
            if (line.startsWith("  - sellerSku: ")) {
                out.add("  - sellerSku: " + sku);
            } else if (line.startsWith("    gtin: ")) {
                continue;
            } else if (line.startsWith("    weightLb: ") && v.weightG() != null && v.weightG() > 0) {
                out.add("    weightLb: "
                        + BigDecimal.valueOf(v.weightG())
                                .divide(GRAMS_PER_LB, 2, RoundingMode.HALF_UP)
                                .toPlainString());
            } else if (line.startsWith("    packageDimsIn: ") && v.dimsMm() != null) {
                Matcher m = DIMS.matcher(v.dimsMm());
                out.add(
                        m.matches()
                                ? "    packageDimsIn: [" + inches(m.group(1)) + ", " + inches(m.group(2)) + ", "
                                        + inches(m.group(3)) + "]"
                                : line);
            } else {
                out.add(line);
            }
        }
        return String.join("\n", out) + "\n";
    }

    private static String inches(String mm) {
        return new BigDecimal(mm).divide(MM_PER_IN, 1, RoundingMode.HALF_UP).toPlainString();
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n]+", " ").trim();
    }
}
