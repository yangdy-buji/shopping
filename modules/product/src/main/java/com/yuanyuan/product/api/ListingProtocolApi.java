package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 发品协议 listing-md/v1（product 模块的 listing-protocol 子域；设计“Agent 发品与发品协议”）。
 * web-open 以 REST 与 MCP（/mcp，迭代 5）对外暴露，站内发品助手与管理后台在进程内调用同一实现——只有一个校验器。
 *
 * <p>DTO 按“对外 DTO 直接放 api 包”的约定嵌套在本接口内（设计中的 Issue、SubmissionView 等与商品提交的同名类型区分）。
 */
public interface ListingProtocolApi {

    String SPEC_VERSION = "listing-md/v1";

    String SCOPE_READ = "listing:read";
    String SCOPE_WRITE = "listing:write";
    String SCOPE_PUBLISH = "listing:publish";

    /** 公开；ifNoneMatch 与当前 ETag 相同时返回 notModified = true（其余字段为空）。类目不存在抛 LISTING_CATEGORY_NOT_FOUND。 */
    ListingSpec getSpec(long categoryId, String ifNoneMatch);

    /** 公开：按名称搜索可发品的叶子类目。 */
    List<CategoryHit> searchCategories(String query, int topN);

    /** dryRun：只返回结果不落记录；包含 revision 连续性检查（以 Issue 形式返回）。 */
    ValidationResult validate(ListingCaller caller, String markdown);

    /**
     * 提交：幂等键 (sellerId, externalRef, revision)——重复提交返回首次结果；revision 不连续抛 LISTING_REVISION_CONFLICT（409，
     * details.latestRevision）；同步校验有 ERROR 时记录为 VALIDATION_FAILED 并返回（不抛异常）；通过则转换为 offer 草稿与产品提交并进入
     * IN_REVIEW（快速通道直接 APPROVED）。文档缺少可识别的 externalRef / revision 时无法记录，抛 LISTING_VALIDATION_FAILED（422，
     * details.issues）。
     */
    SubmissionView submit(ListingCaller caller, String markdown);

    SubmissionView getSubmission(ListingCaller caller, String submissionNo);

    PageResult<SubmissionView> listSubmissions(ListingCaller caller, SubmissionQuery query, PageQuery page);

    /** 仅 IN_REVIEW 可撤回。 */
    SubmissionView withdraw(ListingCaller caller, String submissionNo);

    /**
     * 签发图片上传（预签名 PUT，15 分钟）：JPEG / PNG / WebP、≤ 10 MB，否则 PRODUCT_MEDIA_INVALID。上传后在文档 images[].uploadId 引用；
     * uploadId 只对签发它的卖家有效（变更 iteration-4 #384）。
     */
    ImageUploadTicket createImageUpload(ListingCaller caller, String contentType, long contentLength);

    /** 上传须带同样的 Content-Type 与 Content-Length 请求头，否则签名不匹配。 */
    record ImageUploadTicket(
            String uploadId, String uploadUrl, String contentType, long contentLength, Instant expiresAt) {}

    enum SubmissionStatus {
        SUBMITTED,
        VALIDATION_FAILED,
        IN_REVIEW,
        REJECTED,
        APPROVED,
        PUBLISHED,
        WITHDRAWN,
        SUPERSEDED
    }

    enum ClientType {
        API,
        MCP,
        AGENT_INTERNAL,
        WORKBENCH,
        /** 智能选品的一键上架（平台 SPI 计划 X3，待定 X3-1；站内进程内调用，operatorId 为做「通过并上架」决定的员工）。 */
        SELECTION
    }

    enum IssueSeverity {
        ERROR,
        WARNING
    }

    enum LocationKind {
        FRONTMATTER,
        SECTION
    }

    /**
     * @param path 头部字段路径，如 variants[1].gtin；章节问题为空
     * @param section 章节标题，如 Key Features；头部问题为空
     * @param line 原文行号（从 1 开始），无法定位时为空
     */
    record IssueLocation(LocationKind kind, String path, String section, Integer line) {}

    record Issue(
            String code,
            IssueSeverity severity,
            IssueLocation location,
            String message,
            String expected,
            String suggestion) {}

    /** 调用方身份：web-open 从 API Key 解析（二期 OAuth 令牌），站内由 web-admin 传入。clientId 为 API Key 前缀或站内固定值。 */
    record ListingCaller(
            long sellerId,
            ClientType clientType,
            String clientId,
            Set<String> scopes,
            Long operatorId,
            Long listingTaskId) {}

    record ListingSpec(
            boolean notModified,
            String specVersion,
            String etag,
            long categoryId,
            String categoryPath,
            String templateMarkdown,
            String frontmatterJsonSchema,
            List<FieldDoc> fields,
            String exampleMarkdown,
            String specMarkdown) {}

    record FieldDoc(
            String path, String type, boolean required, String unit, List<String> allowedValues, String description) {}

    record CategoryHit(long categoryId, String path, BigDecimal score) {}

    record ValidationResult(boolean passed, String specVersion, List<Issue> issues) {}

    record SubmissionView(
            String submissionNo,
            String externalRef,
            int revision,
            long categoryId,
            SubmissionStatus status,
            boolean publishIntent,
            ClientType clientType,
            List<Issue> issues,
            int errorCount,
            int warningCount,
            List<SubmissionOfferView> offers,
            Instant createdAt,
            Instant reviewedAt) {}

    /** @param matchResult MATCHED / NEW_PRODUCT；offerStatus 取商品服务当前状态，查不到时为空 */
    record SubmissionOfferView(
            String sellerSku, long offerId, Long productId, String matchResult, String offerStatus) {}

    record SubmissionQuery(String externalRef, SubmissionStatus status, Instant from, Instant to) {}
}
