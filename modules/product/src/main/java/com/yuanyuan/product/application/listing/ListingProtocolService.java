package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.product.ListingSubmissionApproved;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.application.listing.ListingConverter.ConversionResult;
import com.yuanyuan.product.application.listing.ListingConverter.OfferLink;
import com.yuanyuan.product.domain.listing.IssueCode;
import com.yuanyuan.product.domain.listing.Issues;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.listing.ListingDocument;
import com.yuanyuan.product.domain.listing.ListingMarkdownParser;
import com.yuanyuan.product.domain.listing.ListingSpecGenerator;
import com.yuanyuan.product.domain.listing.ListingValidator;
import com.yuanyuan.product.domain.listing.ValidationLookups;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferRow;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 发品协议：规范、校验、提交与状态查询（设计“Agent 发品与发品协议”）。
 *
 * <p>校验（含图片抓取）在事务外进行；落库、转换（ListingConverter）与旧版置 SUPERSEDED 在同一事务内完成。
 */
@Service
class ListingProtocolService implements ListingProtocolApi {

    private static final Logger log = LoggerFactory.getLogger(ListingProtocolService.class);
    static final int MAX_BYTES = 256 * 1024;
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final int REVIEW_BUSINESS_DAYS = 2;

    private final ListingCatalogSource catalog;
    private final ListingConverter converter;
    private final ComplianceRuleBook ruleBook;
    private final ListingImageInspector images;
    private final ListingImageStore imageStore;
    private final ListingUploads uploads;
    private final ListingSubmissions store;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final ListingMarkdownParser parser = new ListingMarkdownParser();
    private final ListingValidator validator = new ListingValidator();
    private final ListingSpecGenerator specs = new ListingSpecGenerator();

    ListingProtocolService(
            ListingCatalogSource catalog,
            ListingConverter converter,
            ListingImageInspector images,
            ListingImageStore imageStore,
            ListingUploads uploads,
            ListingSubmissions store,
            IdGenerator ids,
            TransactionTemplate tx,
            ApplicationEventPublisher events,
            ComplianceRuleBook ruleBook) {
        this.ruleBook = ruleBook;
        this.catalog = catalog;
        this.converter = converter;
        this.images = images;
        this.imageStore = imageStore;
        this.uploads = uploads;
        this.store = store;
        this.ids = ids;
        this.tx = tx;
        this.events = events;
    }

    // ------------------------------------------------------------------ 规范

    @Override
    public ListingSpec getSpec(long categoryId, String ifNoneMatch) {
        ListingCatalog.Category c = catalog.findCategory(categoryId)
                .filter(ListingCatalog.Category::enabled)
                .orElseThrow(() -> new BizException(ListingError.LISTING_CATEGORY_NOT_FOUND));
        String etag = specs.etag(c);
        if (ifNoneMatch != null && stripQuotes(ifNoneMatch).equals(etag)) {
            return new ListingSpec(true, SPEC_VERSION, etag, categoryId, null, null, null, List.of(), null, null);
        }
        return specs.spec(c);
    }

    private static String stripQuotes(String etag) {
        String e = etag.trim();
        if (e.startsWith("W/")) {
            e = e.substring(2);
        }
        return e.replace("\"", "");
    }

    @Override
    public List<CategoryHit> searchCategories(String query, int topN) {
        int n = Math.max(1, Math.min(topN, 50));
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<ListingCatalog.Category> found = catalog.searchLeafCategories(q, n);
        List<CategoryHit> out = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            ListingCatalog.Category c = found.get(i);
            if (c.restrictedType() != null && ListingCatalog.PHASE1_RESTRICTED.contains(c.restrictedType())) {
                continue; // 一期不售品类不出现在搜索结果中
            }
            out.add(new CategoryHit(c.id(), c.path(), score(c, q, i)));
        }
        return out;
    }

    /** 按相关度档位给分（{@link ListingCatalog#searchRank}）：1.0 / 0.9 / 0.8 / 0.5，同档按来源顺序递减。 */
    private static BigDecimal score(ListingCatalog.Category c, String q, int rank) {
        double base = switch (ListingCatalog.searchRank(c.name(), c.path(), q)) {
            case 0 -> 1.0;
            case 1 -> 0.9;
            case 2 -> 0.8;
            default -> 0.5;
        };
        return BigDecimal.valueOf(Math.max(0.01, base - rank * 0.001)).setScale(3, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 校验

    @Override
    public ValidationResult validate(ListingCaller caller, String markdown) {
        checkSize(markdown);
        ListingMarkdownParser.Parsed parsed = parser.parse(markdown);
        ListingValidator.Validated v = validator.validate(parsed, lookups(caller, parsed.doc()));
        List<Issue> issues = new ArrayList<>(v.issues());
        if (!parsed.fatal()) {
            revisionIssue(caller.sellerId(), parsed, Hashes.sha256Hex(markdown)).ifPresent(issues::add);
        }
        boolean passed = issues.stream().noneMatch(i -> i.severity() == IssueSeverity.ERROR);
        return new ValidationResult(passed, SPEC_VERSION, issues);
    }

    /**
     * dryRun 的 revision 检查与 submit 同口径：同一 revision 同内容 = 重试（submit 返回首次结果），只给 WARNING 说明；同一 revision
     * 不同内容、或不是最新版 + 1 才是 ERROR。
     */
    private Optional<Issue> revisionIssue(long sellerId, ListingMarkdownParser.Parsed parsed, String sha) {
        ListingDocument d = parsed.doc();
        if (d.externalRef() == null || d.revision() == null) {
            return Optional.empty();
        }
        int latest = store.latestRevision(sellerId, d.externalRef());
        Optional<ListingSubmissionRow> same = store.byRevision(sellerId, d.externalRef(), d.revision());
        if (same.isPresent()) {
            if (same.get().contentSha256.equals(sha)) {
                Issues i = new Issues(parsed.fieldLines(), parsed.sectionLines());
                i.field(
                        IssueCode.REVISION_CONFLICT,
                        IssueSeverity.WARNING,
                        "revision",
                        "Revision " + d.revision() + " was already submitted with this exact content (submission "
                                + same.get().submissionNo + ", " + same.get().status
                                + "). Submitting it again is a retry"
                                + " that returns that submission; to change the listing, use revision " + (latest + 1)
                                + ".",
                        String.valueOf(d.revision()));
                return Optional.of(i.list().getFirst());
            }
            return Optional.of(revisionIssue(parsed, latest, sameRevisionMessage(d.revision(), latest)));
        }
        if (d.revision() == latest + 1) {
            return Optional.empty();
        }
        return Optional.of(revisionIssue(parsed, latest, null));
    }

    private static String sameRevisionMessage(int revision, int latest) {
        return "Revision " + revision + " was already submitted with different content; expected revision "
                + (latest + 1) + ".";
    }

    /** REVISION_CONFLICT 问题，定位到头部 revision 字段。 */
    private static Issue revisionIssue(ListingMarkdownParser.Parsed parsed, int latest, String message) {
        Issues i = new Issues(parsed.fieldLines(), parsed.sectionLines());
        i.field(
                IssueCode.REVISION_CONFLICT,
                "revision",
                message != null ? message : expectedRevisionMessage(parsed.doc(), latest),
                String.valueOf(latest + 1));
        return i.list().getFirst();
    }

    static String expectedRevisionMessage(ListingDocument d, int latest) {
        return "Expected revision " + (latest + 1) + " for externalRef " + d.externalRef() + " (latest revision is "
                + latest + "), got " + d.revision() + ".";
    }

    private static void checkSize(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            throw new BizException(
                    ListingError.LISTING_VALIDATION_FAILED,
                    MessageText.variant(ListingError.LISTING_VALIDATION_FAILED, "emptyDocument"));
        }
        if (markdown.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new BizException(ListingError.LISTING_DOCUMENT_TOO_LARGE);
        }
    }

    ValidationLookups lookups(ListingCaller caller, ListingDocument doc) {
        long sellerId = caller.sellerId();
        return new ValidationLookups() {
            @Override
            public com.yuanyuan.product.domain.listing.RuleBook contentRules() {
                return ruleBook.current();
            }

            @Override
            public Optional<ListingCatalog.Category> category(long categoryId) {
                return catalog.findCategory(categoryId);
            }

            @Override
            public String currentSpecEtag(ListingCatalog.Category category) {
                return specs.etag(category);
            }

            @Override
            public Optional<ListingCatalog.GtinMapping> productByGtin(String gtin14) {
                return catalog.findProductByGtin(gtin14);
            }

            @Override
            public Optional<ListingCatalog.SkuOwner> offerBySellerSku(String sellerSku) {
                return catalog.findOfferBySellerSku(sellerId, sellerSku);
            }

            @Override
            public Optional<String> externalRefOfSku(String sellerSku) {
                return store.externalRefOfSku(sellerId, sellerSku);
            }

            @Override
            public boolean warrantyTermsUsable(long warrantyTermsId) {
                return catalog.warrantyTermsUsable(sellerId, warrantyTermsId);
            }

            @Override
            public boolean serviceOfferUsable(long serviceOfferId) {
                return catalog.serviceOfferUsable(sellerId, serviceOfferId);
            }

            @Override
            public ImageCheck inspectImage(ListingDocument.Image image) {
                return image.url() != null
                        ? images.inspectUrl(image.url())
                        : images.inspectUpload(sellerId, image.uploadId());
            }
        };
    }

    // ------------------------------------------------------------------ 图片上传

    @Override
    public ImageUploadTicket createImageUpload(ListingCaller caller, String contentType, long contentLength) {
        return uploads.create(caller.sellerId(), contentType, contentLength);
    }

    /** 转存结果中上传图片的键（与 CatalogListingConverter.media 同一口径）。 */
    public static String uploadKey(String uploadId) {
        return "upload:" + uploadId;
    }

    // ------------------------------------------------------------------ 提交

    @Override
    public SubmissionView submit(ListingCaller caller, String markdown) {
        checkSize(markdown);
        long sellerId = caller.sellerId();
        String sha = Hashes.sha256Hex(markdown);
        ListingMarkdownParser.Parsed parsed = parser.parse(markdown);
        ListingDocument d = parsed.doc();
        if (parsed.fatal()
                || d.externalRef() == null
                || !d.externalRef().matches("[A-Za-z0-9][A-Za-z0-9._\\-]{0,63}")
                || d.revision() == null
                || d.revision() < 1) {
            // 没有可识别的 externalRef / revision 无法形成提交记录（幂等键缺失）
            ListingValidator.Validated v = validator.validate(parsed, lookups(caller, d));
            throw new BizException(
                    ListingError.LISTING_VALIDATION_FAILED,
                    ListingError.LISTING_VALIDATION_FAILED.defaultMessage(),
                    Map.of("issues", v.issues()));
        }
        // 幂等：同一 (seller, externalRef, revision) 返回首次结果；内容不同视为版本冲突
        Optional<ListingSubmissionRow> same = store.byRevision(sellerId, d.externalRef(), d.revision());
        if (same.isPresent()) {
            if (same.get().contentSha256.equals(sha)) {
                return store.view(same.get());
            }
            throw revisionConflict(sellerId, parsed, true);
        }
        int latest = store.latestRevision(sellerId, d.externalRef());
        if (d.revision() != latest + 1) {
            throw revisionConflict(sellerId, parsed, false);
        }

        ListingValidator.Validated v = validator.validate(parsed, lookups(caller, d));
        boolean passed = v.passed();
        boolean publishIntent =
                d.publish() && caller.scopes() != null && caller.scopes().contains(SCOPE_PUBLISH);
        // 通过校验的文档：外部图片在事务外转存到平台存储（网络 I/O 不放进事务）
        Map<String, String> rehosted = passed ? rehostImages(sellerId, parsed, v.doc()) : Map.of();
        try {
            return tx.execute(s -> persist(caller, markdown, sha, v, passed, publishIntent, rehosted));
        } catch (DuplicateKeyException e) {
            // 并发的同一 revision：返回先落库的那一条
            return store.byRevision(sellerId, d.externalRef(), d.revision())
                    .filter(r -> r.contentSha256.equals(sha))
                    .map(store::view)
                    .orElseThrow(() -> revisionConflict(sellerId, parsed, false));
        }
    }

    /**
     * 转存文档中的外部图片（原地址 → 平台地址）。校验之后图片又抓不到时不落记录，按 422 返回 IMAGE_FETCH_FAILED
     * （revision 未被占用，客户端修正后可用同一 revision 重试）。
     */
    private Map<String, String> rehostImages(long sellerId, ListingMarkdownParser.Parsed parsed, ListingDocument d) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        Issues failed = new Issues(parsed.fieldLines(), parsed.sectionLines());
        for (int i = 0; i < d.images().size(); i++) {
            String url = d.images().get(i).url();
            String uploadId = d.images().get(i).uploadId();
            if (url == null && uploadId != null) {
                // 上传图片（#384）：键为 upload:{uploadId}，转换时按同一键取平台地址
                String k = uploadKey(uploadId);
                if (out.containsKey(k)) {
                    continue;
                }
                Optional<String> stored = imageStore.rehostUpload(sellerId, uploadId);
                if (stored.isPresent()) {
                    out.put(k, stored.get());
                } else {
                    failed.field(
                            IssueCode.IMAGE_FETCH_FAILED,
                            "images[" + i + "].uploadId",
                            "The uploaded image could not be stored; upload it again and use the new uploadId.",
                            "an uploadId from POST /open/listing/v1/uploads");
                }
                continue;
            }
            if (url == null || out.containsKey(url)) {
                continue;
            }
            Optional<String> stored = imageStore.rehost(url);
            if (stored.isPresent()) {
                out.put(url, stored.get());
            } else {
                failed.field(
                        IssueCode.IMAGE_FETCH_FAILED,
                        "images[" + i + "].url",
                        "The image could not be downloaded and stored; check that the URL is public and stable.",
                        "a public http(s) URL to a JPEG, PNG, GIF or WebP image");
            }
        }
        if (!failed.list().isEmpty()) {
            throw new BizException(
                    ListingError.LISTING_VALIDATION_FAILED,
                    ListingError.LISTING_VALIDATION_FAILED.defaultMessage(),
                    Map.of("issues", failed.list()));
        }
        return out;
    }

    /**
     * 409：details 带当前最新版本号与定位到 revision 字段的 REVISION_CONFLICT 问题。错误 message 用资源 key
     * （{@code LISTING_REVISION_CONFLICT.sameRevision} / {@code .expected}，与 Issue 里的英文逐字一致）；Issue 文案属于发品协议内容，仍为英文。
     *
     * @param sameRevision true：同一 revision 已以不同内容提交过；false：revision 不连续
     */
    private BizException revisionConflict(long sellerId, ListingMarkdownParser.Parsed parsed, boolean sameRevision) {
        ListingDocument d = parsed.doc();
        int latest = store.latestRevision(sellerId, d.externalRef());
        String message = sameRevision ? sameRevisionMessage(d.revision(), latest) : null;
        MessageText text = sameRevision
                ? MessageText.variant(ListingError.LISTING_REVISION_CONFLICT, "sameRevision", d.revision(), latest + 1)
                : MessageText.variant(
                        ListingError.LISTING_REVISION_CONFLICT,
                        "expected",
                        latest + 1,
                        d.externalRef(),
                        latest,
                        d.revision());
        return new BizException(
                ListingError.LISTING_REVISION_CONFLICT,
                text,
                Map.of(
                        "latestRevision",
                        latest,
                        "expectedRevision",
                        latest + 1,
                        "issues",
                        List.of(revisionIssue(parsed, latest, message))));
    }

    /** 事务内落库：校验未通过只记 VALIDATION_FAILED；通过则 IN_REVIEW、替换旧版本、调用转换端口，快速通道直接 APPROVED。 */
    private SubmissionView persist(
            ListingCaller caller,
            String markdown,
            String sha,
            ListingValidator.Validated v,
            boolean passed,
            boolean publishIntent,
            Map<String, String> rehosted) {
        LocalDateTime now = store.now();
        ListingSubmissionRow r = newSubmission(caller, markdown, sha, v, passed, publishIntent, now);
        store.submissions.insert(r);
        if (!passed) {
            log.info(
                    "listing submission {} VALIDATION_FAILED errors={} client={}",
                    r.submissionNo,
                    r.errorCount,
                    r.clientType);
            return store.view(r);
        }
        supersedeOlder(r);
        ConversionResult result = convertAndLink(caller, r, v.doc(), publishIntent, rehosted, now);
        if (result.fastTrackApproved()) {
            fastTrackApprove(r, result, publishIntent, now);
        }
        log.info(
                "listing submission {} {} offers={} client={}",
                r.submissionNo,
                r.status,
                result.offers().size(),
                r.clientType);
        return store.view(r);
    }

    private ListingSubmissionRow newSubmission(
            ListingCaller caller,
            String markdown,
            String sha,
            ListingValidator.Validated v,
            boolean passed,
            boolean publishIntent,
            LocalDateTime now) {
        ListingDocument d = v.doc();
        ListingSubmissionRow r = new ListingSubmissionRow();
        long id = ids.nextId();
        r.id = id;
        // 对外单号：LS + 雪花 id 的 36 进制（大写）；纯数字长串会被日志掩码误判为卡号
        r.submissionNo = "LS" + Long.toString(id, 36).toUpperCase(java.util.Locale.ROOT);
        r.sellerId = caller.sellerId();
        r.externalRef = d.externalRef();
        r.revision = d.revision();
        r.specVersion = d.specVersion() == null ? "" : truncate(d.specVersion(), 32);
        r.categorySpecEtag = d.categorySpecEtag() == null ? "" : truncate(d.categorySpecEtag(), 64);
        r.categoryId = d.categoryId() == null ? 0L : d.categoryId();
        r.contentKey = "db:" + r.submissionNo;
        r.content = markdown;
        r.contentSha256 = sha;
        r.publishIntent = publishIntent;
        r.status = passed ? SubmissionStatus.IN_REVIEW.name() : SubmissionStatus.VALIDATION_FAILED.name();
        r.issues = store.issuesJson(v.issues());
        r.errorCount = (int) v.issues().stream()
                .filter(i -> i.severity() == IssueSeverity.ERROR)
                .count();
        r.warningCount = v.issues().size() - r.errorCount;
        r.clientType = caller.clientType().name();
        r.clientId = truncate(caller.clientId() == null ? "" : caller.clientId(), 64);
        r.operatorId = caller.operatorId();
        r.listingTaskId = caller.listingTaskId();
        r.reviewDeadlineAt = passed ? reviewDeadline(now) : null;
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        return r;
    }

    /** 同一 externalRef 审核中的旧版本置 SUPERSEDED，并撤回其产品提交。 */
    private void supersedeOlder(ListingSubmissionRow r) {
        for (ListingSubmissionRow old : store.inReview(r.sellerId, r.externalRef)) {
            if (old.id.equals(r.id)) {
                continue;
            }
            store.transition(old, SubmissionStatus.IN_REVIEW, SubmissionStatus.SUPERSEDED, null);
            converter.withdraw(old.sellerId, old.submissionNo, old.productSubmissionId);
        }
    }

    /** 同一事务同步调用转换端口（先匹配后建品，#62），写 listing_submission_offer 并回填产品提交 id。 */
    private ConversionResult convertAndLink(
            ListingCaller caller,
            ListingSubmissionRow r,
            ListingDocument d,
            boolean publishIntent,
            Map<String, String> rehosted,
            LocalDateTime now) {
        Long brandId =
                catalog.findBrand(d.brand()).map(ListingCatalog.Brand::id).orElse(null);
        ConversionResult result = converter.convert(new ListingConverter.ConversionRequest(
                r.submissionNo,
                r.sellerId,
                caller.clientType(),
                caller.operatorId(),
                caller.listingTaskId(),
                publishIntent,
                brandId,
                d,
                rehosted));
        for (OfferLink link : result.offers()) {
            ListingSubmissionOfferRow o = new ListingSubmissionOfferRow();
            o.submissionNo = r.submissionNo;
            o.sellerId = r.sellerId;
            o.externalRef = r.externalRef;
            o.sellerSku = link.sellerSku();
            o.offerId = link.offerId();
            o.productId = link.productId();
            o.matchResult = link.matchResult().name();
            o.editSuggestionId = link.editSuggestionId();
            o.createdAt = now;
            store.offers.insert(o);
        }
        if (result.productSubmissionId() != null) {
            store.submissions.update(
                    null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ListingSubmissionRow>()
                            .set("product_submission_id", result.productSubmissionId())
                            .eq("id", r.id));
            r.productSubmissionId = result.productSubmissionId();
        }
        return result;
    }

    /** 快速通道：全部命中且内容审核已直接通过，提交直接 APPROVED 并发 ListingSubmissionApproved。 */
    private void fastTrackApprove(
            ListingSubmissionRow r, ConversionResult result, boolean publishIntent, LocalDateTime now) {
        store.transition(r, SubmissionStatus.IN_REVIEW, SubmissionStatus.APPROVED, u -> u.set("reviewed_at", now));
        r.reviewedAt = now;
        events.publishEvent(new ListingSubmissionApproved(
                DomainEvent.newEventId(),
                r.submissionNo,
                store.nowInstant(),
                r.submissionNo,
                r.sellerId,
                r.externalRef,
                r.revision,
                r.clientType,
                result.offers().stream().map(OfferLink::offerId).toList(),
                publishIntent,
                BizCoded.NONE));
    }

    /** 进入 IN_REVIEW 起 2 个工作日（业务日按 America/Los_Angeles，跳过周末；节假日表待运营日历上线）。 */
    static LocalDateTime reviewDeadline(LocalDateTime nowUtc) {
        ZonedDateTime t = nowUtc.atZone(ZoneOffset.UTC).withZoneSameInstant(BUSINESS_ZONE);
        int added = 0;
        while (added < REVIEW_BUSINESS_DAYS) {
            t = t.plusDays(1);
            if (t.getDayOfWeek() != DayOfWeek.SATURDAY && t.getDayOfWeek() != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return t.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    // ------------------------------------------------------------------ 查询与撤回

    @Override
    public SubmissionView getSubmission(ListingCaller caller, String submissionNo) {
        return store.view(store.requireOwned(caller.sellerId(), submissionNo));
    }

    @Override
    public PageResult<SubmissionView> listSubmissions(ListingCaller caller, SubmissionQuery query, PageQuery page) {
        return store.page(
                q -> {
                    q.eq("seller_id", caller.sellerId());
                    if (query != null) {
                        q.eq(query.externalRef() != null, "external_ref", query.externalRef())
                                .eq(
                                        query.status() != null,
                                        "status",
                                        query.status() == null
                                                ? null
                                                : query.status().name())
                                .ge(query.from() != null, "created_at", ListingSubmissions.utc(query.from()))
                                .lt(query.to() != null, "created_at", ListingSubmissions.utc(query.to()));
                    }
                },
                page);
    }

    @Override
    public SubmissionView withdraw(ListingCaller caller, String submissionNo) {
        return tx.execute(s -> {
            ListingSubmissionRow r = store.requireOwned(caller.sellerId(), submissionNo);
            if (!SubmissionStatus.IN_REVIEW.name().equals(r.status)) {
                throw new BizException(
                        ListingError.LISTING_ILLEGAL_STATE,
                        MessageText.variant(ListingError.LISTING_ILLEGAL_STATE, "withdrawNotInReview"));
            }
            store.transition(r, SubmissionStatus.IN_REVIEW, SubmissionStatus.WITHDRAWN, null);
            converter.withdraw(r.sellerId, r.submissionNo, r.productSubmissionId);
            return store.view(r);
        });
    }
}
