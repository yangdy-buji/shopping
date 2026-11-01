package com.yuanyuan.web.open.listing;

import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 开放接口的响应体（id 一律为字符串，API 与鉴权规范 §2）。Issue 结构与设计一致。 */
final class OpenListingViews {

    private OpenListingViews() {}

    record CategoryHitView(String categoryId, String path, BigDecimal score) {
        static CategoryHitView of(ListingProtocolApi.CategoryHit h) {
            return new CategoryHitView(String.valueOf(h.categoryId()), h.path(), h.score());
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 类目规范。frontmatterSchema 为 JSON Schema 对象（Agent 直接使用，不必二次解析）；frontmatterJsonSchema 是同一份 Schema 的 JSON
     * 字符串，为兼容 1.0 客户端保留，已弃用。
     */
    record SpecView(
            String specVersion,
            String etag,
            String categoryId,
            String categoryPath,
            String templateMarkdown,

            @Schema(description = "已弃用：与 frontmatterSchema 相同的 JSON Schema，序列化为字符串", deprecated = true) @Deprecated
            String frontmatterJsonSchema,

            @Schema(description = "头部 JSON Schema（draft 2020-12）对象")
            Map<String, Object> frontmatterSchema,

            List<ListingProtocolApi.FieldDoc> fields,
            String exampleMarkdown,
            String specMarkdown) {
        static SpecView of(ListingProtocolApi.ListingSpec s) {
            return new SpecView(
                    s.specVersion(),
                    s.etag(),
                    String.valueOf(s.categoryId()),
                    s.categoryPath(),
                    s.templateMarkdown(),
                    s.frontmatterJsonSchema(),
                    schemaObject(s.frontmatterJsonSchema()),
                    s.fields(),
                    s.exampleMarkdown(),
                    s.specMarkdown());
        }

        static Map<String, Object> schemaObject(String json) {
            return json == null ? null : JSON.readValue(json, new TypeReference<Map<String, Object>>() {});
        }
    }

    record ValidationView(boolean passed, String specVersion, List<Issue> issues) {
        static ValidationView of(ListingProtocolApi.ValidationResult r) {
            return new ValidationView(r.passed(), r.specVersion(), r.issues());
        }
    }

    record SubmissionOfferItem(
            String sellerSku, String offerId, String productId, String matchResult, String offerStatus) {}

    record SubmissionView(
            String submissionNo,
            String externalRef,
            int revision,
            String categoryId,
            ListingProtocolApi.SubmissionStatus status,
            boolean publishIntent,
            List<Issue> issues,
            int errorCount,
            int warningCount,
            List<SubmissionOfferItem> offers,
            Instant createdAt,
            Instant reviewedAt) {
        static SubmissionView of(ListingProtocolApi.SubmissionView v) {
            return new SubmissionView(
                    v.submissionNo(),
                    v.externalRef(),
                    v.revision(),
                    String.valueOf(v.categoryId()),
                    v.status(),
                    v.publishIntent(),
                    v.issues(),
                    v.errorCount(),
                    v.warningCount(),
                    v.offers().stream()
                            .map(o -> new SubmissionOfferItem(
                                    o.sellerSku(),
                                    String.valueOf(o.offerId()),
                                    o.productId() == null ? null : String.valueOf(o.productId()),
                                    o.matchResult(),
                                    o.offerStatus()))
                            .toList(),
                    v.createdAt(),
                    v.reviewedAt());
        }
    }

    record MarkdownRequest(String markdown) {}
}
