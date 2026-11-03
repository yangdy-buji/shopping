package com.yuanyuan.web.open.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import com.yuanyuan.web.open.auth.ApiKeyInterceptor;
import com.yuanyuan.web.open.auth.OpenAccess;
import com.yuanyuan.web.open.auth.OpenRateLimiter;
import com.yuanyuan.web.open.listing.OpenListingViews.CategoryHitView;
import com.yuanyuan.web.open.listing.OpenListingViews.MarkdownRequest;
import com.yuanyuan.web.open.listing.OpenListingViews.SpecView;
import com.yuanyuan.web.open.listing.OpenListingViews.SubmissionView;
import com.yuanyuan.web.open.listing.OpenListingViews.ValidationView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发品协议开放接口 /open/listing/v1（设计“三种接入形态 / 开放接口”）。规范与类目搜索公开；校验与提交需 listing:write，
 * 查询需 listing:read 或 listing:write。提交与校验的请求体为 Listing Markdown 原文（text/markdown），也接受 {"markdown": "…"}。
 */
@Tag(name = "open-listing")
@RestController
@RequestMapping("/open/listing/v1")
class ListingOpenController {

    private static final Pattern EXTERNAL_REF =
            Pattern.compile("(?m)^externalRef:\\s*\"?([A-Za-z0-9._\\-]{1,64})\"?\\s*$");

    private final ListingProtocolApi protocol;
    private final OpenRateLimiter limiter;
    private final OpenIdempotency idempotency;

    ListingOpenController(ListingProtocolApi protocol, OpenRateLimiter limiter, OpenIdempotency idempotency) {
        this.protocol = protocol;
        this.limiter = limiter;
        this.idempotency = idempotency;
    }

    @Operation(summary = "获取类目发品规范（公开；支持 If-None-Match，CDN 缓存 10 分钟）")
    @OpenAccess(public_ = true)
    @GetMapping("/spec")
    ResponseEntity<SpecView> spec(
            @RequestParam long categoryId,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        ListingProtocolApi.ListingSpec s = protocol.getSpec(categoryId, ifNoneMatch);
        ResponseEntity.BodyBuilder b = ResponseEntity.status(s.notModified() ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
                .eTag("\"" + s.etag() + "\"")
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic());
        return s.notModified() ? b.build() : b.body(SpecView.of(s));
    }

    @Operation(summary = "搜索可发品的叶子类目（公开；按相关度排序：叶子名相同（忽略单复数）> 叶子名含该词 > 叶子名包含 > 路径包含）")
    @OpenAccess(public_ = true)
    @GetMapping("/categories")
    ResponseEntity<List<CategoryHitView>> categories(
            @Parameter(description = "类目名称关键词，如 keyboard、fan") @RequestParam(required = false) String query,
            @Parameter(description = "返回条数，默认 10，最大 50（超过按 50）") @RequestParam(defaultValue = "10") int limit) {
        List<CategoryHitView> hits = protocol.searchCategories(query, limit).stream()
                .map(CategoryHitView::of)
                .toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic())
                .body(hits);
    }

    @Operation(summary = "校验（dryRun，不落记录）：请求体为 Listing Markdown 原文")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping(
            value = "/validate",
            consumes = {"text/markdown", "text/plain"})
    ValidationView validate(@RequestBody String markdown, HttpServletRequest http) {
        ApiKeyPrincipal p = ApiKeyInterceptor.principal(http);
        limiter.validate(p.sellerId());
        return ValidationView.of(protocol.validate(caller(p), markdown));
    }

    @Operation(summary = "校验（dryRun）：JSON 请求体 {markdown}")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping(value = "/validate", consumes = "application/json")
    ValidationView validateJson(@RequestBody MarkdownRequest req, HttpServletRequest http) {
        return validate(markdown(req), http);
    }

    @Operation(summary = "提交：请求体为 Listing Markdown 原文；幂等键 (externalRef, revision)，可另带 Idempotency-Key")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping(
            value = "/submissions",
            consumes = {"text/markdown", "text/plain"})
    ResponseEntity<SubmissionView> submit(
            @RequestBody String markdown,
            @Parameter(description = "客户端生成的 UUID，24 小时内重试返回首次结果")
                    @RequestHeader(value = "Idempotency-Key", required = false)
                    String idempotencyKey,
            HttpServletRequest http) {
        ApiKeyPrincipal p = ApiKeyInterceptor.principal(http);
        SubmissionView v = idempotency.run(
                "merchant-key:" + p.prefix(),
                "POST /open/listing/v1/submissions",
                idempotencyKey,
                markdown,
                SubmissionView.class,
                () -> {
                    limiter.submit(p.sellerId(), externalRef(markdown));
                    return SubmissionView.of(protocol.submit(caller(p), markdown));
                });
        return ResponseEntity.status(HttpStatus.CREATED).body(v);
    }

    @Operation(summary = "提交：JSON 请求体 {markdown}")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping(value = "/submissions", consumes = "application/json")
    ResponseEntity<SubmissionView> submitJson(
            @RequestBody MarkdownRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        return submit(markdown(req), idempotencyKey, http);
    }

    @Operation(summary = "查询提交（状态、按字段定位的问题、生成的 offer）")
    @OpenAccess(scopes = {ListingProtocolApi.SCOPE_READ, ListingProtocolApi.SCOPE_WRITE})
    @GetMapping("/submissions/{submissionNo}")
    SubmissionView get(@PathVariable String submissionNo, HttpServletRequest http) {
        return SubmissionView.of(protocol.getSubmission(caller(ApiKeyInterceptor.principal(http)), submissionNo));
    }

    @Operation(summary = "提交列表（按 externalRef、状态、时间筛选）")
    @OpenAccess(scopes = {ListingProtocolApi.SCOPE_READ, ListingProtocolApi.SCOPE_WRITE})
    @GetMapping("/submissions")
    PageResult<SubmissionView> list(
            @RequestParam(required = false) String externalRef,
            @RequestParam(required = false) SubmissionStatus status,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return protocol.listSubmissions(
                        caller(ApiKeyInterceptor.principal(http)),
                        new ListingProtocolApi.SubmissionQuery(externalRef, status, from, to),
                        new PageQuery(page, size))
                .map(SubmissionView::of);
    }

    @Operation(summary = "撤回（仅 IN_REVIEW）")
    @OpenAccess(scopes = ListingProtocolApi.SCOPE_WRITE)
    @PostMapping("/submissions/{submissionNo}/withdraw")
    SubmissionView withdraw(
            @PathVariable String submissionNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        ApiKeyPrincipal p = ApiKeyInterceptor.principal(http);
        return idempotency.run(
                "merchant-key:" + p.prefix(),
                "POST /open/listing/v1/submissions/withdraw",
                idempotencyKey,
                submissionNo,
                SubmissionView.class,
                () -> SubmissionView.of(protocol.withdraw(caller(p), submissionNo)));
    }

    private static ListingCaller caller(ApiKeyPrincipal p) {
        return new ListingCaller(p.sellerId(), ClientType.API, p.prefix(), p.scopes(), null, null);
    }

    private static String markdown(MarkdownRequest req) {
        if (req == null || req.markdown() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webOpen.markdownRequired"));
        }
        return req.markdown();
    }

    /** 限流用的 externalRef（只在头部里粗取；正式解析在商品模块）。 */
    static String externalRef(String markdown) {
        if (markdown == null) {
            return null;
        }
        Matcher m = EXTERNAL_REF.matcher(markdown.length() > 8192 ? markdown.substring(0, 8192) : markdown);
        return m.find() ? m.group(1) : null;
    }
}
