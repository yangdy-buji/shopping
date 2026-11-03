package com.yuanyuan.web.open.listing;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.ImageUploadTicket;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import com.yuanyuan.web.open.auth.OpenRateLimiter;
import com.yuanyuan.web.open.listing.OpenListingViews.SubmissionView;
import com.yuanyuan.web.open.listing.OpenListingViews.ValidationView;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 开放接口与 MCP 共用的发品协议适配（设计“三种接入形态”：MCP 与开放接口同一实现，变更 iteration-5 #61）：限流档位、入口幂等、
 * 调用方身份（clientType 区分 API / MCP，写入 listing_submission.client_type）都在这里，REST 控制器与 MCP 工具只做协议转换。
 */
@Component
class ListingOpenService {

    private static final Pattern EXTERNAL_REF =
            Pattern.compile("(?m)^externalRef:\\s*\"?([A-Za-z0-9._\\-]{1,64})\"?\\s*$");

    private final ListingProtocolApi protocol;
    private final OpenRateLimiter limiter;
    private final OpenIdempotency idempotency;

    ListingOpenService(ListingProtocolApi protocol, OpenRateLimiter limiter, OpenIdempotency idempotency) {
        this.protocol = protocol;
        this.limiter = limiter;
        this.idempotency = idempotency;
    }

    public ListingProtocolApi.ListingSpec spec(long categoryId, String ifNoneMatch) {
        return protocol.getSpec(categoryId, ifNoneMatch);
    }

    public java.util.List<OpenListingViews.CategoryHitView> categories(String query, int limit) {
        return protocol.searchCategories(query, limit).stream()
                .map(OpenListingViews.CategoryHitView::of)
                .toList();
    }

    /** dryRun：按商家每分钟限频（listing.rate.validate-per-minute）。 */
    public ValidationView validate(ApiKeyPrincipal p, ClientType client, String markdown) {
        limiter.validate(p.sellerId());
        return ValidationView.of(protocol.validate(caller(p, client), markdown));
    }

    /** 提交：入口幂等（Idempotency-Key，按 Key 前缀 + 接口）→ 每日限频 → 协议提交。 */
    public SubmissionView submit(ApiKeyPrincipal p, ClientType client, String markdown, String idempotencyKey) {
        return idempotency.run(
                "merchant-key:" + p.prefix(),
                "POST /open/listing/v1/submissions",
                idempotencyKey,
                markdown,
                SubmissionView.class,
                () -> {
                    limiter.submit(p.sellerId(), externalRef(markdown));
                    return SubmissionView.of(protocol.submit(caller(p, client), markdown));
                });
    }

    public SubmissionView get(ApiKeyPrincipal p, ClientType client, String submissionNo) {
        return SubmissionView.of(protocol.getSubmission(caller(p, client), submissionNo));
    }

    public PageResult<SubmissionView> list(
            ApiKeyPrincipal p,
            ClientType client,
            String externalRef,
            SubmissionStatus status,
            Instant from,
            Instant to,
            int page,
            int size) {
        return protocol.listSubmissions(
                        caller(p, client),
                        new ListingProtocolApi.SubmissionQuery(externalRef, status, from, to),
                        new PageQuery(page, size))
                .map(SubmissionView::of);
    }

    public SubmissionView withdraw(ApiKeyPrincipal p, ClientType client, String submissionNo, String idempotencyKey) {
        return idempotency.run(
                "merchant-key:" + p.prefix(),
                "POST /open/listing/v1/submissions/withdraw",
                idempotencyKey,
                submissionNo,
                SubmissionView.class,
                () -> SubmissionView.of(protocol.withdraw(caller(p, client), submissionNo)));
    }

    /** 图片预签名上传：与校验共用限频档位（#384）。 */
    public ImageUploadTicket upload(ApiKeyPrincipal p, ClientType client, String contentType, long contentLength) {
        limiter.validate(p.sellerId());
        return protocol.createImageUpload(caller(p, client), contentType, contentLength);
    }

    static ListingCaller caller(ApiKeyPrincipal p, ClientType client) {
        return new ListingCaller(p.sellerId(), client, p.prefix(), p.scopes(), null, null);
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
