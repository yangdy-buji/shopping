package com.yuanyuan.web.admin.b2b;

import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyId;
import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.bodyIds;
import static com.yuanyuan.web.admin.b2b.B2bAdminSupport.id;

import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingQuery;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateDraft;
import com.yuanyuan.b2b.api.ListingAdminApi.TranslateListingCommand;
import com.yuanyuan.b2b.api.ListingPublishCheck;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListing;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingCheck;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingContent;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingPublishRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingSaveRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingTranslateRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingTranslation;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingUnpublishRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bListingWithProductRequest;
import com.yuanyuan.web.admin.b2b.B2bDtos.B2bMedia;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
 * B2B 商品展示内容（页面「B2B → 商品展示」）。权限 b2b:listing；写操作走 Idempotency-Key 与同事务审计 b2b:listing-*。
 * 列表不逐行做发布判定（判定会另开事务读产品状态，每次占 2 个连接），发布判定只在详情页走 {@code /check}。
 */
@Tag(name = "admin-b2b-listing")
@RestController
@RequestMapping("/api/admin/v1/b2b/listings")
class B2bListingController {

    private final ListingAdminApi listings;
    private final AdminIdempotency idempotency;
    private final B2bAdminSupport support;

    B2bListingController(ListingAdminApi listings, AdminIdempotency idempotency, B2bAdminSupport support) {
        this.listings = listings;
        this.idempotency = idempotency;
        this.support = support;
    }

    @Operation(operationId = "b2bListings", summary = "B2B 商品展示内容列表（类目、状态、关键词；不做发布判定）")
    @GetMapping
    @RequirePermission(Permissions.B2B_LISTING)
    PageResult<B2bListing> list(
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) ListingStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (keyword != null && keyword.length() > 100 || categoryId != null && categoryId.length() > 20) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Long category = categoryId == null || categoryId.isBlank() ? null : bodyId(categoryId);
        return listings.search(new B2bListingQuery(category, status, keyword), new PageQuery(page, size))
                .map(v -> B2bListing.of(v, support::mediaUrl));
    }

    @Operation(operationId = "b2bListing", summary = "B2B 商品展示内容详情")
    @GetMapping("/{id}")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing get(@PathVariable String id) {
        return B2bListing.of(listings.get(id(id)), support::mediaUrl);
    }

    @Operation(operationId = "b2bListingCheck", summary = "现在能不能发布，及不能发布的原因（与发布同一判定）")
    @GetMapping("/{id}/check")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListingCheck check(@PathVariable String id) {
        ListingPublishCheck c = listings.check(id(id));
        return new B2bListingCheck(c.ok(), support.reasons(c.reasonKeys()));
    }

    @Operation(operationId = "b2bCreateListing", summary = "新建展示草稿（挂在已有的款与产品上）")
    @PostMapping
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing create(
            @Valid @RequestBody B2bListingSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return support.localizingReasons(() -> idempotency.run(
                "admin:" + op, "b2b.admin.listing.create", idempotencyKey, req, B2bListing.class, () -> {
                    long id = support.audited(
                            http,
                            "b2b:listing-save",
                            "b2b_listing",
                            r -> r,
                            Map.of("refNo", req.refNo()),
                            () -> listings.save(command(null, req, bodyId(req.familyId()), op)));
                    return B2bListing.of(listings.get(id), support::mediaUrl);
                }));
    }

    @Operation(operationId = "b2bCreateListingWithProduct", summary = "同时建款与产品（不建 offer）并建展示草稿；requestId 幂等")
    @PostMapping("/with-product")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing createWithProduct(
            @Valid @RequestBody B2bListingWithProductRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op, "b2b.admin.listing.with-product", idempotencyKey, req, B2bListing.class, () -> {
                    long id = support.audited(
                            http,
                            "b2b:listing-create",
                            "b2b_listing",
                            r -> r,
                            Map.of("refNo", req.listing().refNo(), "requestId", req.requestId()),
                            () -> listings.createWithProduct(new CreateListingWithProductCommand(
                                    req.requestId(),
                                    bodyId(req.backendCategoryId()),
                                    req.productTitleEn(),
                                    command(null, req.listing(), 0L, op))));
                    return B2bListing.of(listings.get(id), support::mediaUrl);
                });
    }

    @Operation(operationId = "b2bUpdateListing", summary = "修改展示内容（version 乐观锁；已发布的改后仍须满足发布条件）")
    @PutMapping("/{id}")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing update(
            @PathVariable String id,
            @Valid @RequestBody B2bListingSaveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long listingId = id(id);
        if (req.version() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long op = support.operator(http);
        return support.localizingReasons(() -> idempotency.run(
                "admin:" + op,
                "b2b.admin.listing.update",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bListing.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:listing-save",
                            "b2b_listing",
                            listingId,
                            Map.of("version", req.version()),
                            () -> listings.save(command(listingId, req, bodyId(req.familyId()), op)));
                    return B2bListing.of(listings.get(listingId), support::mediaUrl);
                }));
    }

    @Operation(
            operationId = "b2bTranslateListing",
            summary = "AI 翻译草稿（中英互译，只回草稿、不写库；AI 关闭、超预算或输出不合规 503 B2B_AI_UNAVAILABLE）")
    @PostMapping("/translate")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListingTranslation translate(
            @Valid @RequestBody B2bListingTranslateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long op = support.operator(http);
        // AI 调用在事务之外（入口幂等也不在事务里）；翻译成功后才另起一个小事务记审计，审计里只有语言与调用号，没有文字
        return idempotency.run(
                "admin:" + op, "b2b.admin.listing.translate", idempotencyKey, req, B2bListingTranslation.class, () -> {
                    TranslateDraft draft = listings.translate(
                            new TranslateListingCommand(req.content().toApi(), req.from(), req.to(), op));
                    support.audited(
                            http,
                            "b2b:listing-translate",
                            "b2b_listing",
                            0L,
                            Map.of("from", req.from(), "to", req.to(), "aiCallId", draft.aiCallId()),
                            () -> {});
                    return new B2bListingTranslation(
                            B2bListingContent.of(draft.content()),
                            String.valueOf(draft.aiCallId()),
                            draft.numberWarnings(),
                            draft.languageWarnings());
                });
    }

    @Operation(operationId = "b2bPublishListing", summary = "发布（不满足条件 422，details.reasons 为 [{key, text}]）")
    @PostMapping("/{id}/publish")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing publish(
            @PathVariable String id,
            @Valid @RequestBody B2bListingPublishRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long listingId = id(id);
        long op = support.operator(http);
        return support.localizingReasons(() -> idempotency.run(
                "admin:" + op,
                "b2b.admin.listing.publish",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bListing.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:listing-publish",
                            "b2b_listing",
                            listingId,
                            Map.of("version", req.version()),
                            () -> listings.publish(listingId, req.version(), op));
                    return B2bListing.of(listings.get(listingId), support::mediaUrl);
                }));
    }

    @Operation(operationId = "b2bUnpublishListing", summary = "下架（只能下架已发布的；原因必填，最长 64）")
    @PostMapping("/{id}/unpublish")
    @RequirePermission(Permissions.B2B_LISTING)
    B2bListing unpublish(
            @PathVariable String id,
            @Valid @RequestBody B2bListingUnpublishRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long listingId = id(id);
        long op = support.operator(http);
        return idempotency.run(
                "admin:" + op,
                "b2b.admin.listing.unpublish",
                idempotencyKey,
                Map.of("id", id, "body", req),
                B2bListing.class,
                () -> {
                    support.audited(
                            http,
                            "b2b:listing-unpublish",
                            "b2b_listing",
                            listingId,
                            Map.of("version", req.version(), "reason", req.reason()),
                            () -> listings.unpublish(listingId, req.version(), req.reason(), op));
                    return B2bListing.of(listings.get(listingId), support::mediaUrl);
                });
    }

    private static SaveListingCommand command(Long id, B2bListingSaveRequest req, long familyId, long operator) {
        List<B2bMedia> media = req.media() == null ? List.of() : req.media();
        return new SaveListingCommand(
                id,
                req.version(),
                familyId,
                bodyIds(req.productIds()),
                req.refNo(),
                req.slug(),
                bodyId(req.categoryId()),
                req.sort(),
                req.content().toApi(),
                media.stream().map(B2bMedia::toApi).toList(),
                operator);
    }
}
