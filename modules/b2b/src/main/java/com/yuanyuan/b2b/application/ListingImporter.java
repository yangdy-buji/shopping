package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportProduct;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.ListingPublishPolicy;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.domain.ReservedSlugs;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.domain.SnapshotRules;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 站点导入的商品部分：字段映射与校验、新建或更新展示商品，一个商品一个事务。规则见 {@link CatalogImporter}。 */
@Component
class ListingImporter {

    private static final Logger log = LoggerFactory.getLogger(ListingImporter.class);

    static final String PAGE_PREFIX = "product-";
    static final String PAGE_SUFFIX = ".html";
    static final int MAX_SLUG = 80;
    static final int MAX_REF = 32;

    private final ListingAdminApi listings;
    private final ListingRepository listingRepo;
    private final ImportItemRepository items;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final ImportRecords records;

    ListingImporter(
            ListingAdminApi listings,
            ListingRepository listingRepo,
            ImportItemRepository items,
            B2bSettings settings,
            PlatformTransactionManager txManager,
            ImportRecords records) {
        this.listings = listings;
        this.listingRepo = listingRepo;
        this.items = items;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.records = records;
    }

    record Prepared(String slug, ListingContent content, List<MediaItem> media) {}

    /**
     * 站点导入单个商品：映射与校验不过的记待补；同一批里 ref 或 slug 重复记 DUPLICATE_REF_OR_SLUG。
     * 按 ref 找不到展示商品就连产品一起新建：slug 已被占用记 SLUG_TAKEN，所选类目没绑定叶子类目记 CATEGORY_NOT_BOUND。
     * 已有的比内容哈希：一致只补记导入记录；库里被人工改过（与上次导入哈希不同）且未选覆盖记 MANUAL_LISTING，否则沿用库里 slug 更新内容。
     * 试运行只计数不写库；写库一个商品一个事务并记导入哈希与图片；BizException 记 FAILED，其他异常记 INTERNAL_ERROR。
     */
    void importProduct(ImportRun run, ImportProduct p, CategoryImporter.CategoryOutcome cat, int sort) {
        String ref = ImportTexts.nz(p.ref()).strip();
        Prepared prep = prepare(run, p, ref);
        if (prep == null) {
            return;
        }
        if (!run.seenRefs.add(ref) || !run.seenSlugs.add(prep.slug())) {
            run.todo(ref, "slug", "DUPLICATE_REF_OR_SLUG");
            return;
        }
        try {
            String hash = ImportHashes.listingHash(ref, cat.id(), sort, prep.content(), prep.media());
            Optional<Long> existingId = listingRepo.findIdByRef(ref);
            if (existingId.isEmpty()) {
                createListing(run, p, cat, sort, ref, prep, hash);
                return;
            }
            updateListing(run, p, cat, sort, ref, prep, hash, existingId.get());
        } catch (BizException e) {
            run.todo(ref, ImportTexts.fieldOf(e), "FAILED", e.code());
        } catch (RuntimeException e) {
            log.warn("import listing {} failed", ref, e);
            run.todo(ref, "error", "INTERNAL_ERROR");
        }
    }

    /** 按 ref 找不到时连产品一起新建：slug 被占用记 SLUG_TAKEN，所选类目没绑定叶子记 CATEGORY_NOT_BOUND；试运行只计数。 */
    private void createListing(
            ImportRun run,
            ImportProduct p,
            CategoryImporter.CategoryOutcome cat,
            int sort,
            String ref,
            Prepared prep,
            String hash) {
        if (listingRepo.findIdBySlug(prep.slug()).isPresent()) {
            run.todo(ref, "slug", "SLUG_TAKEN", prep.slug());
            return;
        }
        if (cat.id() > 0 && cat.leafId() == null) {
            // 绑定由人决定：产品只能建在所选类目绑定的叶子类目下
            run.todo(ref, "backendCategory", "CATEGORY_NOT_BOUND");
            return;
        }
        if (!run.dry) {
            tx.executeWithoutResult(st -> {
                listings.createWithProduct(new CreateListingWithProductCommand(
                        "import-" + ref,
                        cat.leafId(),
                        ImportTexts.strip(p.titleEn()),
                        new SaveListingCommand(
                                null,
                                null,
                                0,
                                List.of(),
                                ref,
                                prep.slug(),
                                cat.id(),
                                sort,
                                prep.content(),
                                prep.media(),
                                run.op)));
                record(ref, hash, p);
            });
        }
        run.created++;
    }

    /** 已有的比内容哈希：一致只补记导入记录；后台改过且未选覆盖记 MANUAL_LISTING；否则沿用库里 slug 更新内容。试运行只计数。 */
    private void updateListing(
            ImportRun run,
            ImportProduct p,
            CategoryImporter.CategoryOutcome cat,
            int sort,
            String ref,
            Prepared prep,
            String hash,
            long existingId) {
        B2bListingView view = listings.get(existingId);
        String current =
                ImportHashes.listingHash(view.refNo(), view.categoryId(), view.sort(), view.content(), view.media());
        String recorded = items.hash(ImportItemRepository.LISTING, ref).orElse(null);
        if (current.equals(hash)) {
            if (!run.dry && !hash.equals(recorded)) {
                tx.executeWithoutResult(st -> record(ref, hash, p));
            }
            run.unchanged++;
            return;
        }
        if (!current.equals(recorded) && !run.overwrite) {
            run.todo(ref, "manual", "MANUAL_LISTING");
            return;
        }
        if (!run.dry) {
            tx.executeWithoutResult(st -> {
                // slug 沿用库里的；款与产品不动
                listings.save(new SaveListingCommand(
                        view.id(),
                        view.version(),
                        view.familyId(),
                        view.productIds(),
                        ref,
                        view.slug(),
                        cat.id(),
                        sort,
                        prep.content(),
                        prep.media(),
                        run.op));
                record(ref, hash, p);
            });
        }
        run.updated++;
    }

    void record(String ref, String hash, ImportProduct p) {
        items.upsert(ImportItemRepository.LISTING, ref, hash, null, records.now());
        ImportTexts.list(p.images()).forEach(records::recordImage);
    }

    /** 站点商品 → 展示内容的字段映射与不依赖库的校验；不合格返回 null（已记待补）。 */
    Prepared prepare(ImportRun run, ImportProduct p, String ref) {
        if (ref.isEmpty() || ref.length() > MAX_REF) {
            run.todo(ref, "ref", "REF_INVALID", String.valueOf(MAX_REF));
            return null;
        }
        String page = ImportTexts.nz(p.page()).strip();
        String slug = page.startsWith(PAGE_PREFIX) && page.endsWith(PAGE_SUFFIX)
                ? page.substring(PAGE_PREFIX.length(), page.length() - PAGE_SUFFIX.length())
                : "";
        if (!SlugRules.isValid(slug, MAX_SLUG) || SnapshotRules.RESERVED_LISTING_SLUGS.contains(slug)) {
            run.todo(ref, "slug", "SLUG_INVALID", page, String.valueOf(MAX_SLUG));
            return null;
        }
        if (ReservedSlugs.redirected(slug)) {
            run.todo(ref, "slug", "SLUG_RESERVED", slug);
            return null;
        }
        if (ImportTexts.blank(p.titleEn()) || ImportTexts.strip(p.titleEn()).length() > ImportTexts.MAX_TEXT) {
            run.todo(ref, "title", "TITLE_INVALID", String.valueOf(ImportTexts.MAX_TEXT));
            return null;
        }
        List<SpecRow> specs = specs(run, p, ref);
        if (specs == null) {
            return null;
        }
        List<MediaItem> media = media(run, p, ref);
        if (media == null) {
            return null;
        }
        ListingContent content = new ListingContent(
                new Bilingual(p.titleEn(), p.titleZh()),
                new Bilingual(p.shortEn(), p.shortZh()),
                new Bilingual(p.descEn(), p.descZh()),
                new Bilingual(p.badgeEn(), p.badgeZh()),
                new BilingualList(p.highlightsEn(), p.highlightsZh()),
                new BilingualList(p.tagsEn(), p.tagsZh()),
                new Bilingual(p.useEn(), p.useZh()),
                specs,
                new Bilingual(p.customEn(), p.customZh()),
                new BilingualList(p.customOptsEn(), p.customOptsZh()),
                BilingualList.EMPTY,
                null,
                null,
                null,
                null,
                null);
        if (!content.title().complete()
                || !content.shortText().complete()
                || !content.description().complete()) {
            run.todo(ref, "content", "CONTENT_INCOMPLETE");
        }
        List<String> hits = BlockedTerms.hits(settings.blockedTerms(), ListingPublishPolicy.texts(content, media));
        if (!hits.isEmpty()) {
            run.todo(ref, "content", "CONTENT_BLOCKED", String.join(", ", hits));
        }
        if (media.isEmpty()) {
            run.todo(ref, "images", "NO_IMAGES");
        }
        return new Prepared(slug, content, media);
    }

    List<SpecRow> specs(ImportRun run, ImportProduct p, String ref) {
        List<List<String>> en = ImportTexts.list(p.specsEn());
        List<List<String>> zh = ImportTexts.list(p.specsZh());
        if (en.size() != zh.size()) {
            run.todo(ref, "specs", "SPECS_ROWS_MISMATCH", String.valueOf(en.size()), String.valueOf(zh.size()));
            return null;
        }
        List<SpecRow> out = new ArrayList<>();
        for (int i = 0; i < en.size(); i++) {
            List<String> e = ImportTexts.list(en.get(i));
            List<String> z = ImportTexts.list(zh.get(i));
            if (e.size() != 2 || z.size() != 2) {
                run.todo(ref, "specs", "SPECS_ROW_SHAPE", String.valueOf(i + 1));
                return null;
            }
            Bilingual name = new Bilingual(e.get(0), z.get(0));
            Bilingual value = new Bilingual(e.get(1), z.get(1));
            if (!name.complete() || !value.complete()) {
                run.todo(ref, "specs", "SPECS_ROW_INCOMPLETE", String.valueOf(i + 1));
                return null;
            }
            out.add(new SpecRow(name, value));
        }
        return out;
    }

    List<MediaItem> media(ImportRun run, ImportProduct p, String ref) {
        List<ImportImage> images = ImportTexts.list(p.images());
        if (images.size() > ListingPublishPolicy.MAX_IMAGES) {
            run.todo(ref, "images", "IMAGES_TOO_MANY", String.valueOf(ListingPublishPolicy.MAX_IMAGES));
            return null;
        }
        List<MediaItem> out = new ArrayList<>();
        int n = 0;
        for (ImportImage i : images) {
            n++;
            if (i == null
                    || !MediaKeys.valid(i.key())
                    || i.sha256() == null
                    || !ImportRecords.SHA256.matcher(i.sha256()).matches()) {
                run.todo(ref, "images", "IMAGE_KEY_INVALID", String.valueOf(n));
                return null;
            }
            // 与站点页面一致：每张图的替代文本就是商品标题
            out.add(new MediaItem(
                    i.key(),
                    new Bilingual(
                            ImportTexts.cut(ImportTexts.strip(p.titleEn())),
                            ImportTexts.cut(ImportTexts.strip(p.titleZh())))));
        }
        return out;
    }
}
