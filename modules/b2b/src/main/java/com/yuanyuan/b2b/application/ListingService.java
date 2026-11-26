package com.yuanyuan.b2b.application;

import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingPublishCheck;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.ListingPublishPolicy;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.domain.ReservedSlugs;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.domain.SnapshotRules;
import com.yuanyuan.b2b.infrastructure.CategoryRepository;
import com.yuanyuan.b2b.infrastructure.CategoryRepository.CategoryRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.MediaRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * B2B 商品展示内容。写操作的加锁顺序：类目行 → 展示内容行 → b2b_publish_request（markDirty 放最后）；类目停用锁同一类目行，
 * 所以“类目启用”的判定与发布同成同败。发布判定用锁后读到的内容、类目与最新已提交的产品状态。
 */
@Service
class ListingService implements ListingAdminApi {

    /** 站点快照契约：slug 最长 80；参考编号列宽 32；下架原因列宽 64。 */
    private static final int MAX_SLUG = 80;

    private static final int MAX_REF = 32;
    /** 内容红线分段时相邻两段重叠的字符数（够放下最长的违规短语）。 */
    private static final int GUARD_OVERLAP = 200;

    private static final int MAX_REASON = 64;
    /** product 域的标题、媒体替代文本列宽。 */
    private static final int MAX_TEXT = 255;

    /** product 域的请求号最长 64，留出前缀。 */
    private static final int MAX_REQUEST_ID = 60;

    private static final String PRODUCT_REQUEST_PREFIX = "b2b:";
    private static final String B2B_TAG = "plat.b2b";

    private final ListingRepository repo;
    private final CategoryRepository categories;
    private final ListingProducts products;
    private final CatalogAdminApi catalog;
    private final EntityTagApi tags;
    private final ObjectStorage storage;
    private final B2bSettings settings;
    private final PublishRequests publishRequests;
    private final RedirectService redirects;
    private final IdGenerator ids;
    private final Clock clock;
    private final ListingTranslator translator;
    private final ContentGuardApi guard;

    ListingService(
            ListingRepository repo,
            CategoryRepository categories,
            ListingProducts products,
            CatalogAdminApi catalog,
            EntityTagApi tags,
            ObjectStorage storage,
            B2bSettings settings,
            PublishRequests publishRequests,
            RedirectService redirects,
            IdGenerator ids,
            Clock clock,
            ListingTranslator translator,
            ContentGuardApi guard) {
        this.repo = repo;
        this.categories = categories;
        this.products = products;
        this.catalog = catalog;
        this.tags = tags;
        this.storage = storage;
        this.settings = settings;
        this.publishRequests = publishRequests;
        this.redirects = redirects;
        this.ids = ids;
        this.clock = clock;
        this.translator = translator;
        this.guard = guard;
    }

    /** 不开事务：AI 调用不能占着数据库连接。 */
    @Override
    public TranslateDraft translate(TranslateListingCommand cmd) {
        return translator.translate(cmd);
    }

    @Override
    @Transactional
    public long save(SaveListingCommand cmd) {
        validate(cmd);
        boolean categoryReady = lockCategory(cmd.categoryId());
        return cmd.id() == null ? insert(cmd, null) : update(cmd, categoryReady);
    }

    @Override
    @Transactional
    public long createWithProduct(CreateListingWithProductCommand cmd) {
        SaveListingCommand in = cmd.listing();
        if (in == null
                || in.id() != null
                || blank(cmd.productTitleEn())
                || cmd.productTitleEn().strip().length() > MAX_TEXT
                || blank(cmd.requestId())
                || cmd.requestId().length() > MAX_REQUEST_ID) {
            throw invalid();
        }
        validate(in);
        // 同一请求的并发重放在类目行上排队，后到的在这里看到先到的结果
        lockCategory(in.categoryId());
        Long done = repo.findByRequestId(cmd.requestId()).orElse(null);
        if (done != null) {
            return done;
        }
        if (!categories.relsOfCurrent(in.categoryId()).contains(cmd.backendCategoryId())) {
            throw new BizException(B2bError.B2B_CATEGORY_NOT_BOUND);
        }
        long familyId = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null,
                null,
                cmd.backendCategoryId(),
                null,
                cmd.productTitleEn(),
                null,
                List.of(),
                List.of(),
                in.operatorId()));
        long productId = saveProduct(cmd, familyId);
        tags.tag(new EntityTagApi.TagCommand(
                EntityTagApi.PRODUCT, productId, B2B_TAG, "", "SYSTEM", cmd.requestId(), null, in.operatorId()));
        return insert(
                new SaveListingCommand(
                        null,
                        null,
                        familyId,
                        List.of(productId),
                        in.refNo(),
                        in.slug(),
                        in.categoryId(),
                        in.sort(),
                        in.content(),
                        in.media(),
                        in.operatorId()),
                cmd.requestId());
    }

    private long saveProduct(CreateListingWithProductCommand cmd, long familyId) {
        List<MediaInput> media = media(cmd.listing()).stream()
                .map(m -> new MediaInput(
                        "IMAGE", storage.publicUrl(m.objectKey()), m.alt().en()))
                .toList();
        return catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                        PRODUCT_REQUEST_PREFIX + cmd.requestId(),
                        null,
                        null,
                        familyId,
                        ProductType.GOODS,
                        null,
                        null,
                        null,
                        cmd.productTitleEn(),
                        List.of(),
                        List.of(),
                        media.isEmpty() ? null : media.getFirst().url(),
                        media,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DataSource.PLATFORM,
                        List.of(),
                        List.of(),
                        null,
                        cmd.listing().operatorId()))
                .productId();
    }

    private long insert(SaveListingCommand cmd, String requestId) {
        Set<Long> productIds = productIdsInFamily(cmd);
        LocalDateTime now = now();
        long id = ids.nextId();
        try {
            repo.insert(
                    id,
                    cmd.familyId(),
                    cmd.refNo().strip(),
                    cmd.slug(),
                    cmd.categoryId(),
                    cmd.sort(),
                    B2bJson.write(cmd.content()),
                    requestId,
                    cmd.operatorId(),
                    now);
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        repo.replaceProducts(id, productIds, now);
        writeMedia(id, media(cmd), now);
        return id;
    }

    private long update(SaveListingCommand cmd, boolean categoryReady) {
        if (cmd.version() == null) {
            throw invalid();
        }
        long id = cmd.id();
        ListingRow cur = repo.lock(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (cur.version() != cmd.version()) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        if (cur.firstPublishedAt() != null && !cur.slug().equals(cmd.slug())) {
            throw new BizException(B2bError.B2B_SLUG_LOCKED);
        }
        Set<Long> productIds = productIdsInFamily(cmd);
        LocalDateTime now = now();
        try {
            int rows = repo.update(
                    id,
                    cmd.version(),
                    cmd.familyId(),
                    cmd.refNo().strip(),
                    cmd.slug(),
                    cmd.categoryId(),
                    cmd.sort(),
                    B2bJson.write(cmd.content()),
                    cmd.operatorId(),
                    now);
            if (rows == 0) {
                throw new BizException(B2bError.B2B_CONFLICT);
            }
        } catch (DuplicateKeyException e) {
            throw duplicate(e);
        }
        repo.replaceProducts(id, productIds, now);
        repo.deleteMedia(id);
        writeMedia(id, media(cmd), now);
        if (ListingStatus.PUBLISHED.name().equals(cur.status())) {
            // 改的是线上内容：判定放在关联行写好之后（封禁联动的前提），不满足则整个保存回滚
            requirePublishable(cmd.slug(), cmd.content(), media(cmd), categoryReady, productIds);
            publishRequests.markDirty(cmd.operatorId());
        }
        return id;
    }

    @Override
    @Transactional(readOnly = true)
    public ListingPublishCheck check(long id) {
        ListingRow row = repo.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        boolean ready =
                categories.find(row.categoryId()).map(ListingService::ready).orElse(false);
        return evaluate(
                row.slug(),
                B2bJson.readContent(row.content()),
                items(repo.media(List.of(id))),
                ready,
                repo.productIds(id));
    }

    @Override
    @Transactional
    public void publish(long id, int version, long operatorId) {
        ListingRow seen = repo.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        boolean categoryReady = categories
                .findForUpdate(seen.categoryId())
                .map(ListingService::ready)
                .orElse(false);
        ListingRow cur = repo.lock(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        // 加锁前读的只用来定位类目行：期间被改过（含外层事务快照偏旧）一律冲突；之后用到的都取锁后的当前读
        if (cur.version() != version || seen.version() != cur.version() || cur.categoryId() != seen.categoryId()) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        if (ListingStatus.PUBLISHED.name().equals(cur.status())) {
            return;
        }
        requirePublishable(
                cur.slug(),
                B2bJson.readContent(cur.content()),
                items(repo.mediaCurrent(id)),
                categoryReady,
                repo.productIdsCurrent(id));
        if (repo.publish(id, version, operatorId, now()) == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        // 下架时写的跳转（及期间手工加的）以这两个商品页为来源：留着会遮住页面，快照整份失败（b2b-#42）
        redirects.published(cur.slug());
        publishRequests.markDirty(operatorId);
    }

    @Override
    @Transactional
    public void unpublish(long id, int version, String reason, long operatorId) {
        if (blank(reason) || reason.strip().length() > MAX_REASON) {
            throw invalid();
        }
        ListingRow row = repo.lock(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (repo.unpublish(id, version, reason.strip(), operatorId, now()) == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        // 旧商品页 301 到所属类目页（b2b-#42）
        redirects.unpublished(List.of(row), operatorId);
        publishRequests.markDirty(operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<B2bListingView> search(B2bListingQuery q, PageQuery page) {
        String status = q.status() == null ? null : q.status().name();
        String keyword = blank(q.keyword()) ? null : q.keyword().strip();
        long total = repo.count(q.categoryId(), status, keyword);
        List<ListingRow> rows =
                total == 0 ? List.of() : repo.search(q.categoryId(), status, keyword, page.size(), page.offset());
        return PageResult.of(views(rows), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public B2bListingView get(long id) {
        ListingRow row = repo.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        return views(List.of(row)).getFirst();
    }

    // ---------- 判定 ----------

    private void requirePublishable(
            String slug,
            ListingContent content,
            List<MediaItem> media,
            boolean categoryReady,
            Collection<Long> products) {
        ListingPublishCheck check = evaluate(slug, content, media, categoryReady, products);
        if (!check.ok()) {
            throw new BizException(
                    B2bError.B2B_LISTING_NOT_PUBLISHABLE,
                    B2bError.B2B_LISTING_NOT_PUBLISHABLE.defaultMessage(),
                    Map.of("reasons", check.reasonKeys()));
        }
    }

    private ListingPublishCheck evaluate(
            String slug,
            ListingContent content,
            List<MediaItem> media,
            boolean categoryReady,
            Collection<Long> productIds) {
        List<ProductStatus> statuses = products.currentStatuses(productIds);
        List<String> hits = BlockedTerms.hits(settings.blockedTerms(), ListingPublishPolicy.texts(content, media));
        return ListingPublishPolicy.check(new ListingPublishPolicy.Facts(
                content, media, categoryReady, statuses, hits, guardHits(content, media), slug));
    }

    /**
     * 内容红线（设计 §4.1 发布条件）：开关 agent.content-guard 打开才查；ContentGuardApi 是纯规则（合规规则库 + 内置红线），不调用 AI、没有外部 IO，
     * 可以在判定里同步跑。文字按 {@link ContentGuardApi#MAX_TEXT} 分段，空文字不查。
     */
    private List<String> guardHits(ListingContent content, List<MediaItem> media) {
        if (!settings.contentGuardEnabled()) {
            return List.of();
        }
        String all = ListingPublishPolicy.texts(content, media).stream()
                .filter(t -> t != null && !t.isBlank())
                .collect(java.util.stream.Collectors.joining("\n"));
        List<String> codes = new ArrayList<>();
        // 超长时分段，相邻两段重叠 GUARD_OVERLAP 个字符，跨界的短语也能命中
        int step = ContentGuardApi.MAX_TEXT - GUARD_OVERLAP;
        for (int i = 0; i < all.length(); i += step) {
            String part = all.substring(i, Math.min(all.length(), i + ContentGuardApi.MAX_TEXT));
            if (!part.isBlank()) {
                scan(part, codes);
            }
            if (i + ContentGuardApi.MAX_TEXT >= all.length()) {
                break;
            }
        }
        return codes;
    }

    private void scan(String text, List<String> codes) {
        guard.check(new ContentGuardApi.ContentCheckRequest(text, null, List.of(), "en"))
                .violations()
                .forEach(v -> {
                    if (!codes.contains(v.code())) {
                        codes.add(v.code());
                    }
                });
    }

    // ---------- 校验与读取 ----------

    private static void validate(SaveListingCommand cmd) {
        if (!SlugRules.isValid(cmd.slug(), MAX_SLUG)
                || SnapshotRules.RESERVED_LISTING_SLUGS.contains(cmd.slug())
                || blank(cmd.refNo())
                || cmd.refNo().strip().length() > MAX_REF
                || cmd.content() == null
                || (cmd.content().moqQty() != null && cmd.content().moqQty() < 1)
                || media(cmd).size() > ListingPublishPolicy.MAX_IMAGES
                || media(cmd).stream().anyMatch(m -> !validMedia(m))) {
            throw invalid();
        }
        if (ReservedSlugs.redirected(cmd.slug())) {
            throw new BizException(B2bError.B2B_SLUG_RESERVED);
        }
    }

    private static boolean validMedia(MediaItem m) {
        return m != null
                && MediaKeys.valid(m.objectKey())
                && m.alt().en().length() <= MAX_TEXT
                && m.alt().zh().length() <= MAX_TEXT;
    }

    private static boolean ready(CategoryRow c) {
        return c.enabled()
                && CategoryRules.complete(
                        B2bJson.read(c.name()), B2bJson.read(c.intro()), c.coverKey(), B2bJson.read(c.coverAlt()));
    }

    /** 锁类目行；返回类目是否启用且完整（能承载已发布内容）。 */
    private boolean lockCategory(long categoryId) {
        return ready(categories.findForUpdate(categoryId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND)));
    }

    private Set<Long> productIdsInFamily(SaveListingCommand cmd) {
        Set<Long> wanted = new LinkedHashSet<>();
        if (cmd.productIds() != null) {
            cmd.productIds().stream().filter(Objects::nonNull).forEach(wanted::add);
        }
        Map<Long, ListingProducts.Ref> refs = products.find(wanted);
        for (Long id : wanted) {
            if (!refs.containsKey(id) || refs.get(id).familyId() != cmd.familyId()) {
                throw new BizException(B2bError.B2B_NOT_FOUND);
            }
        }
        return wanted;
    }

    private void writeMedia(long listingId, List<MediaItem> media, LocalDateTime now) {
        int sort = 0;
        for (MediaItem m : media) {
            repo.insertMedia(ids.nextId(), listingId, sort++, m.objectKey(), B2bJson.write(m.alt()), now);
        }
    }

    private static List<MediaItem> items(List<MediaRow> rows) {
        return rows.stream().map(ListingService::item).toList();
    }

    private List<B2bListingView> views(List<ListingRow> rows) {
        List<Long> listingIds = rows.stream().map(ListingRow::id).toList();
        Map<Long, List<Long>> productIds = new HashMap<>();
        for (ProductRel r : repo.productRels(listingIds)) {
            productIds.computeIfAbsent(r.listingId(), k -> new ArrayList<>()).add(r.productId());
        }
        Map<Long, List<MediaItem>> media = new HashMap<>();
        for (MediaRow m : repo.media(listingIds)) {
            media.computeIfAbsent(m.listingId(), k -> new ArrayList<>()).add(item(m));
        }
        return rows.stream()
                .map(r -> new B2bListingView(
                        r.id(),
                        r.version(),
                        r.familyId(),
                        productIds.getOrDefault(r.id(), List.of()),
                        r.refNo(),
                        r.slug(),
                        r.categoryId(),
                        r.sort(),
                        B2bJson.readContent(r.content()),
                        media.getOrDefault(r.id(), List.of()),
                        ListingStatus.valueOf(r.status()),
                        r.firstPublishedAt() == null
                                ? null
                                : r.firstPublishedAt().toInstant(ZoneOffset.UTC),
                        r.unpublishReason(),
                        r.updatedAt().toInstant(ZoneOffset.UTC)))
                .toList();
    }

    private static MediaItem item(MediaRow m) {
        return new MediaItem(m.objectKey(), B2bJson.read(m.alt()));
    }

    private static List<MediaItem> media(SaveListingCommand cmd) {
        return cmd.media() == null ? List.of() : cmd.media();
    }

    private static BizException duplicate(DuplicateKeyException e) {
        String msg = String.valueOf(e.getMessage());
        if (msg.contains("uk_b2b_listing_slug")) {
            return new BizException(B2bError.B2B_SLUG_TAKEN);
        }
        if (msg.contains("uk_b2b_listing_request")) {
            return new BizException(CommonError.COMMON_IDEMPOTENCY_IN_PROGRESS);
        }
        return new BizException(B2bError.B2B_REF_TAKEN);
    }

    private static BizException invalid() {
        return new BizException(CommonError.COMMON_INVALID_ARGUMENT);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
