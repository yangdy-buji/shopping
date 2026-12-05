package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi.KbArticleView;
import com.yuanyuan.b2b.api.KbAdminApi.SaveKbDraftCommand;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.ListingPublishPolicy;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.domain.ReservedSlugs;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.domain.SnapshotRules;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 站点现有商品的一次性导入（设计 22-B2B 贸易站 §4.4）。不放在一个大事务里：每个类目、商品、知识库文章各自一个事务（含导入记录），
 * 一个出错只进待补清单、不影响其他，也没有半截写入；预演（dryRun）只读，不写库、不新建后台类目。
 *
 * <p>重跑与人工改动：导入记录（b2b_import_item）存“上次导入写进去的内容”的哈希。库里当前内容与新内容相同 = 没变（不升版本、不标待发布）；
 * 与记录相同而与新内容不同 = 后台没动过，更新；与记录不同（含没有记录）= 后台人工改过，默认不覆盖、进待补清单。发布、下架只改状态，不算人工改动。
 * slug 在更新时永远沿用库里的。只读站点的展示字段，价格、库存、供应商、货源链接即使出现在输入里也不会被读取。
 */
@Service
class CatalogImporter implements ListingImportApi {

    private static final Logger log = LoggerFactory.getLogger(CatalogImporter.class);

    static final String B2B_ROOT = "B2B 贸易";
    static final String PAGE_PREFIX = "product-";
    static final String PAGE_SUFFIX = ".html";
    static final int MAX_CATEGORIES = 200;
    static final int MAX_PRODUCTS = 1000;
    static final int MAX_FAQ = 100;
    static final int MAX_SLUG = 80;
    static final int MAX_REF = 32;
    static final int MAX_TEXT = 255;
    private static final java.util.regex.Pattern SHA256 = java.util.regex.Pattern.compile("[0-9a-f]{64}");

    /** 站点知识库文章的标题与排序：与站点自带的快照生成脚本（scripts/make-fixture.mjs）一致，栏目名不在 trade_info 里。 */
    private static final Bilingual NOTE_TITLE = new Bilingual("Product page note", "商品页说明");

    private static final Bilingual PACK_TITLE = new Bilingual("Packaging & shipping", "包装与运输");
    private static final Bilingual TERMS_TITLE = new Bilingual("Trade terms", "交易条款");
    private static final Bilingual FLOW_TITLE = new Bilingual("How ordering works", "下单流程");

    private final ListingAdminApi listings;
    private final CategoryAdminApi categories;
    private final KbAdminApi kb;
    private final CatalogAdminApi catalog;
    private final ListingRepository listingRepo;
    private final ImportItemRepository items;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final Clock clock;

    CatalogImporter(
            ListingAdminApi listings,
            CategoryAdminApi categories,
            KbAdminApi kb,
            CatalogAdminApi catalog,
            ListingRepository listingRepo,
            ImportItemRepository items,
            B2bSettings settings,
            PlatformTransactionManager txManager,
            Clock clock) {
        this.listings = listings;
        this.categories = categories;
        this.kb = kb;
        this.catalog = catalog;
        this.listingRepo = listingRepo;
        this.items = items;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    @Override
    public Map<String, String> knownImages(Collection<String> sha256s) {
        Set<String> wanted = new HashSet<>();
        if (sha256s != null) {
            sha256s.stream()
                    .filter(s -> s != null && s.matches("[0-9a-f]{64}"))
                    .limit(2000)
                    .forEach(wanted::add);
        }
        return items.images(wanted);
    }

    @Override
    public ImportReport importCatalog(ImportRequest request, ImportOptions options, long operatorId) {
        Run run = new Run(options, operatorId);
        List<ImportCategory> cats = list(request == null ? null : request.categories());
        List<ImportProduct> prods = list(request == null ? null : request.products());
        if (cats.size() > MAX_CATEGORIES || prods.size() > MAX_PRODUCTS) {
            throw new BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT);
        }
        run.importCategoriesAndProducts(cats, prods);
        if (request != null && request.tradeInfo() != null) {
            run.importKnowledgeBase(request.tradeInfo());
        }
        return run.report();
    }

    // ================================================================== 一次导入

    /** 一次导入的状态：计数、待补清单、各类已有数据的索引。 */
    private final class Run {
        final boolean dry;
        final boolean overwrite;
        final long op;
        final List<ImportTodo> todos = new ArrayList<>();
        int created;
        int updated;
        int unchanged;
        int catCreated;
        int catUpdated;
        int catUnchanged;
        int kbCreated;
        int kbUpdated;
        int kbUnchanged;
        final Set<String> seenRefs = new HashSet<>();
        final Set<String> seenSlugs = new HashSet<>();

        Run(ImportOptions options, long op) {
            this.dry = options != null && options.dryRun();
            this.overwrite = options != null && options.overwriteManual();
            this.op = op;
        }

        ImportReport report() {
            return new ImportReport(
                    created,
                    updated,
                    unchanged,
                    List.copyOf(todos),
                    new ImportCounts(catCreated, catUpdated, catUnchanged),
                    new ImportCounts(kbCreated, kbUpdated, kbUnchanged));
        }

        void todo(String ref, String field, String code, String... args) {
            todos.add(new ImportTodo(ref, field, code, List.of(args)));
        }

        // ---------------------------------------------------------- 类目与商品

        void importCategoriesAndProducts(List<ImportCategory> cats, List<ImportProduct> prods) {
            Map<String, ImportProduct> byId = new LinkedHashMap<>();
            for (ImportProduct p : prods) {
                if (p == null || blank(p.id())) {
                    todo(p == null ? "" : nz(p.ref()), "id", "ID_MISSING");
                } else if (byId.putIfAbsent(p.id(), p) != null) {
                    todo(nz(p.ref()), "id", "ID_DUPLICATE", p.id());
                }
            }
            Map<String, B2bCategoryView> existing = new HashMap<>();
            categories.list().forEach(v -> existing.put(v.slug(), v));
            Set<String> placed = new HashSet<>();
            Set<String> seenCategories = new HashSet<>();
            for (ImportCategory c : cats) {
                if (c == null || blank(c.id()) || !seenCategories.add(c.id())) {
                    todo(c == null ? "" : nz(c.id()), "category", "CATEGORY_ID_INVALID");
                    continue;
                }
                List<ImportProduct> members = new ArrayList<>();
                for (String pid : list(c.items())) {
                    ImportProduct p = byId.get(pid);
                    if (p == null) {
                        todo(c.id(), "category", "CATEGORY_ITEM_UNKNOWN", pid);
                    } else if (placed.add(pid)) {
                        members.add(p);
                    }
                }
                CategoryOutcome outcome = importCategory(c, members, existing.get(c.id()));
                int sort = 0;
                for (ImportProduct p : members) {
                    sort++;
                    if (outcome == null) {
                        todo(nz(p.ref()), "category", "CATEGORY_SKIPPED", c.id());
                    } else {
                        importProduct(p, outcome, sort);
                    }
                }
            }
            for (ImportProduct p : byId.values()) {
                if (!placed.contains(p.id())) {
                    todo(nz(p.ref()), "category", "PRODUCT_NO_CATEGORY");
                }
            }
        }

        /** 类目导入的结果：展示类目 id（预演时新类目为 -1）、绑定的后台叶子类目 id（没有绑定为 null，新商品进待补）。 */
        record CategoryOutcome(long id, Long leafId) {}

        CategoryOutcome importCategory(ImportCategory c, List<ImportProduct> members, B2bCategoryView existing) {
            Bilingual name = new Bilingual(strip(c.labelEn()), strip(c.labelZh()));
            Bilingual intro = new Bilingual(strip(c.introEn()), strip(c.introZh()));
            if (!SlugRules.isValid(c.id(), 64) || !name.complete() || !intro.complete()) {
                todo(c.id(), "category", "CATEGORY_FIELDS_INVALID");
                return null;
            }
            ImportImage cover = c.cover() != null && MediaKeys.valid(c.cover().key()) ? c.cover() : null;
            for (ImportProduct p : members) {
                if (cover != null) {
                    break;
                }
                cover = list(p.images()).stream()
                        .filter(i -> MediaKeys.valid(i.key()))
                        .findFirst()
                        .orElse(null);
            }
            String coverKey = cover == null ? null : cover.key();
            if (coverKey == null) {
                todo(c.id(), "images", "CATEGORY_NO_COVER");
            }
            Bilingual given = new Bilingual(strip(c.coverAltEn()), strip(c.coverAltZh()));
            Bilingual coverAlt = coverKey == null ? null : (given.complete() && c.cover() != null ? given : name);
            List<String> hits = CategoryRules.blockedHits(settings.blockedTerms(), name, intro, coverAlt);
            if (!hits.isEmpty()) {
                todo(c.id(), "category", "CATEGORY_BLOCKED", String.join(", ", hits));
                // 已有的类目文字不覆盖，商品照常；新类目不建，其下商品跳过
                return existing == null ? null : existingOutcome(existing);
            }
            List<Long> rels = existing == null ? List.of() : existing.categoryIds();
            try {
                CategoryOutcome outcome = existing != null
                        ? updateCategory(c, existing, name, intro, coverKey, coverAlt, rels)
                        : createCategory(c, name, intro, coverKey, coverAlt);
                if (!dry && cover != null && c.cover() != null && outcome != null) {
                    ImportImage image = cover;
                    tx.executeWithoutResult(st -> recordImage(image));
                }
                return outcome;
            } catch (BizException e) {
                todo(c.id(), "category", "FAILED", e.code());
            } catch (RuntimeException e) {
                log.warn("import category {} failed", c.id(), e);
                todo(c.id(), "error", "INTERNAL_ERROR");
            }
            return null;
        }

        CategoryOutcome createCategory(
                ImportCategory c, Bilingual name, Bilingual intro, String coverKey, Bilingual coverAlt) {
            if (dry) {
                catCreated++;
                if (find(catalog.getCategoryTree(), leafNamed(name.en())).isEmpty()) {
                    todo(c.id(), "backendCategory", "BACKEND_WOULD_CREATE", name.en(), B2B_ROOT);
                }
                return new CategoryOutcome(-1, null);
            }
            boolean[] createdLeaf = {false};
            long[] ids = new long[2];
            tx.executeWithoutResult(st -> {
                long leaf = ensureLeaf(name.en(), c.sort(), createdLeaf);
                List<Long> rel = List.of(leaf);
                ids[0] = categories.save(new SaveB2bCategoryCommand(
                        null, null, c.id(), name, intro, coverKey, coverAlt, c.sort(), rel, op));
                ids[1] = leaf;
                items.upsert(
                        ImportItemRepository.CATEGORY,
                        c.id(),
                        categoryHash(c.id(), name, intro, coverKey, coverAlt, c.sort(), rel),
                        null,
                        now());
            });
            catCreated++;
            if (createdLeaf[0]) {
                todo(c.id(), "backendCategory", "BACKEND_CREATED", name.en(), B2B_ROOT);
            }
            return new CategoryOutcome(ids[0], ids[1]);
        }

        CategoryOutcome existingOutcome(B2bCategoryView ex) {
            Long leaf = ex.categoryIds().isEmpty() ? null : ex.categoryIds().getFirst();
            return new CategoryOutcome(ex.id(), leaf);
        }

        CategoryOutcome updateCategory(
                ImportCategory c,
                B2bCategoryView ex,
                Bilingual name,
                Bilingual intro,
                String coverKey,
                Bilingual coverAlt,
                List<Long> rels) {
            String slug = c.id();
            CategoryOutcome outcome = existingOutcome(ex);
            // 后台类目绑定沿用库里的（人工调整过的不动）
            String current = categoryHash(slug, ex.name(), ex.intro(), ex.coverKey(), ex.coverAlt(), ex.sort(), rels);
            String fresh = categoryHash(slug, name, intro, coverKey, coverAlt, c.sort(), rels);
            String recorded = items.hash(ImportItemRepository.CATEGORY, slug).orElse(null);
            if (current.equals(fresh)) {
                catUnchanged++;
                recordIfDifferent(ImportItemRepository.CATEGORY, slug, recorded, fresh);
                return outcome;
            }
            if (!current.equals(recorded) && !overwrite) {
                todo(slug, "manual", "MANUAL_CATEGORY");
                return outcome;
            }
            if (!dry) {
                tx.executeWithoutResult(st -> {
                    categories.save(new SaveB2bCategoryCommand(
                            ex.id(), ex.version(), slug, name, intro, coverKey, coverAlt, c.sort(), rels, op));
                    items.upsert(ImportItemRepository.CATEGORY, slug, fresh, null, now());
                });
            }
            catUpdated++;
            return outcome;
        }

        long ensureLeaf(String name, int sort, boolean[] created) {
            return CatalogImporter.ensureLeaf(catalog, items, name, sort, now(), created);
        }

        // ---------------------------------------------------------- 商品

        void importProduct(ImportProduct p, CategoryOutcome cat, int sort) {
            String ref = nz(p.ref()).strip();
            Prepared prep = prepare(p, ref);
            if (prep == null) {
                return;
            }
            if (!seenRefs.add(ref) || !seenSlugs.add(prep.slug())) {
                todo(ref, "slug", "DUPLICATE_REF_OR_SLUG");
                return;
            }
            try {
                String hash = listingHash(ref, cat.id(), sort, prep.content(), prep.media());
                Optional<Long> existingId = listingRepo.findIdByRef(ref);
                if (existingId.isEmpty()) {
                    if (listingRepo.findIdBySlug(prep.slug()).isPresent()) {
                        todo(ref, "slug", "SLUG_TAKEN", prep.slug());
                        return;
                    }
                    if (cat.id() > 0 && cat.leafId() == null) {
                        // 绑定由人决定：产品只能建在所选类目绑定的叶子类目下
                        todo(ref, "backendCategory", "CATEGORY_NOT_BOUND");
                        return;
                    }
                    if (!dry) {
                        tx.executeWithoutResult(st -> {
                            listings.createWithProduct(new CreateListingWithProductCommand(
                                    "import-" + ref,
                                    cat.leafId(),
                                    strip(p.titleEn()),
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
                                            op)));
                            record(ref, hash, p);
                        });
                    }
                    created++;
                    return;
                }
                B2bListingView view = listings.get(existingId.get());
                String current =
                        listingHash(view.refNo(), view.categoryId(), view.sort(), view.content(), view.media());
                String recorded = items.hash(ImportItemRepository.LISTING, ref).orElse(null);
                if (current.equals(hash)) {
                    if (!dry && !hash.equals(recorded)) {
                        tx.executeWithoutResult(st -> record(ref, hash, p));
                    }
                    unchanged++;
                    return;
                }
                if (!current.equals(recorded) && !overwrite) {
                    todo(ref, "manual", "MANUAL_LISTING");
                    return;
                }
                if (!dry) {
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
                                op));
                        record(ref, hash, p);
                    });
                }
                updated++;
            } catch (BizException e) {
                todo(ref, fieldOf(e), "FAILED", e.code());
            } catch (RuntimeException e) {
                log.warn("import listing {} failed", ref, e);
                todo(ref, "error", "INTERNAL_ERROR");
            }
        }

        void record(String ref, String hash, ImportProduct p) {
            items.upsert(ImportItemRepository.LISTING, ref, hash, null, now());
            list(p.images()).forEach(this::recordImage);
        }

        /** 记下“这个内容哈希已经上传为这个对象键”，重跑时脚本据此跳过上传。 */
        void recordImage(ImportImage i) {
            if (i != null && i.sha256() != null && SHA256.matcher(i.sha256()).matches() && MediaKeys.valid(i.key())) {
                items.upsert(
                        ImportItemRepository.IMAGE,
                        i.sha256().strip(),
                        i.sha256().strip(),
                        i.key(),
                        now());
            }
        }

        /** 站点商品 → 展示内容的字段映射与不依赖库的校验；不合格返回 null（已记待补）。 */
        Prepared prepare(ImportProduct p, String ref) {
            if (ref.isEmpty() || ref.length() > MAX_REF) {
                todo(ref, "ref", "REF_INVALID", String.valueOf(MAX_REF));
                return null;
            }
            String page = nz(p.page()).strip();
            String slug = page.startsWith(PAGE_PREFIX) && page.endsWith(PAGE_SUFFIX)
                    ? page.substring(PAGE_PREFIX.length(), page.length() - PAGE_SUFFIX.length())
                    : "";
            if (!SlugRules.isValid(slug, MAX_SLUG) || SnapshotRules.RESERVED_LISTING_SLUGS.contains(slug)) {
                todo(ref, "slug", "SLUG_INVALID", page, String.valueOf(MAX_SLUG));
                return null;
            }
            if (ReservedSlugs.redirected(slug)) {
                todo(ref, "slug", "SLUG_RESERVED", slug);
                return null;
            }
            if (blank(p.titleEn()) || strip(p.titleEn()).length() > MAX_TEXT) {
                todo(ref, "title", "TITLE_INVALID", String.valueOf(MAX_TEXT));
                return null;
            }
            List<SpecRow> specs = specs(p, ref);
            if (specs == null) {
                return null;
            }
            List<MediaItem> media = media(p, ref);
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
                todo(ref, "content", "CONTENT_INCOMPLETE");
            }
            List<String> hits = BlockedTerms.hits(settings.blockedTerms(), ListingPublishPolicy.texts(content, media));
            if (!hits.isEmpty()) {
                todo(ref, "content", "CONTENT_BLOCKED", String.join(", ", hits));
            }
            if (media.isEmpty()) {
                todo(ref, "images", "NO_IMAGES");
            }
            return new Prepared(slug, content, media);
        }

        List<SpecRow> specs(ImportProduct p, String ref) {
            List<List<String>> en = list(p.specsEn());
            List<List<String>> zh = list(p.specsZh());
            if (en.size() != zh.size()) {
                todo(ref, "specs", "SPECS_ROWS_MISMATCH", String.valueOf(en.size()), String.valueOf(zh.size()));
                return null;
            }
            List<SpecRow> out = new ArrayList<>();
            for (int i = 0; i < en.size(); i++) {
                List<String> e = list(en.get(i));
                List<String> z = list(zh.get(i));
                if (e.size() != 2 || z.size() != 2) {
                    todo(ref, "specs", "SPECS_ROW_SHAPE", String.valueOf(i + 1));
                    return null;
                }
                Bilingual name = new Bilingual(e.get(0), z.get(0));
                Bilingual value = new Bilingual(e.get(1), z.get(1));
                if (!name.complete() || !value.complete()) {
                    todo(ref, "specs", "SPECS_ROW_INCOMPLETE", String.valueOf(i + 1));
                    return null;
                }
                out.add(new SpecRow(name, value));
            }
            return out;
        }

        List<MediaItem> media(ImportProduct p, String ref) {
            List<ImportImage> images = list(p.images());
            if (images.size() > ListingPublishPolicy.MAX_IMAGES) {
                todo(ref, "images", "IMAGES_TOO_MANY", String.valueOf(ListingPublishPolicy.MAX_IMAGES));
                return null;
            }
            List<MediaItem> out = new ArrayList<>();
            int n = 0;
            for (ImportImage i : images) {
                n++;
                if (i == null
                        || !MediaKeys.valid(i.key())
                        || i.sha256() == null
                        || !SHA256.matcher(i.sha256()).matches()) {
                    todo(ref, "images", "IMAGE_KEY_INVALID", String.valueOf(n));
                    return null;
                }
                // 与站点页面一致：每张图的替代文本就是商品标题
                out.add(new MediaItem(i.key(), new Bilingual(cut(strip(p.titleEn())), cut(strip(p.titleZh())))));
            }
            return out;
        }

        // ---------------------------------------------------------- 知识库

        void importKnowledgeBase(ImportTradeInfo t) {
            Map<String, KbArticleView> existing = new HashMap<>();
            kb.list(null).forEach(a -> existing.put(a.code(), a));
            List<KbDraft> drafts = new ArrayList<>();
            addKb(drafts, "site-note", KbCategory.COMPANY, 1, NOTE_TITLE, new Bilingual(t.noteEn(), t.noteZh()));
            addKb(drafts, "site-packaging", KbCategory.PACKAGING, 2, PACK_TITLE, lines(t.packEn(), t.packZh()));
            addKb(drafts, "site-terms", KbCategory.TERMS, 3, TERMS_TITLE, lines(t.termsEn(), t.termsZh()));
            addKb(drafts, "site-flow", KbCategory.PROCESS, 4, FLOW_TITLE, lines(t.flowEn(), t.flowZh()));
            List<List<String>> faqEn = list(t.faqEn());
            List<List<String>> faqZh = list(t.faqZh());
            if (faqEn.size() != faqZh.size() || faqEn.size() > MAX_FAQ) {
                todo(
                        "faq",
                        "kb",
                        "FAQ_COUNT",
                        String.valueOf(faqEn.size()),
                        String.valueOf(faqZh.size()),
                        String.valueOf(MAX_FAQ));
            } else {
                for (int i = 0; i < faqEn.size(); i++) {
                    List<String> e = list(faqEn.get(i));
                    List<String> z = list(faqZh.get(i));
                    String code = "faq-" + (i + 1);
                    if (e.size() != 2 || z.size() != 2) {
                        todo(code, "kb", "FAQ_SHAPE");
                        continue;
                    }
                    addKb(
                            drafts,
                            code,
                            KbCategory.FAQ,
                            i + 1,
                            new Bilingual(e.get(0), z.get(0)),
                            new Bilingual(e.get(1), z.get(1)));
                }
            }
            for (KbDraft d : drafts) {
                importArticle(d, existing.get(d.code()));
            }
        }

        void addKb(List<KbDraft> out, String code, KbCategory category, int sort, Bilingual title, Bilingual body) {
            Bilingual b = new Bilingual(strip(body.en()), strip(body.zh()));
            if (b.en().isEmpty() && b.zh().isEmpty()) {
                return;
            }
            out.add(new KbDraft(code, category, sort, new Bilingual(strip(title.en()), strip(title.zh())), b));
        }

        Bilingual lines(List<String> en, List<String> zh) {
            return new Bilingual(String.join("\n", clean(en)), String.join("\n", clean(zh)));
        }

        void importArticle(KbDraft d, KbArticleView ex) {
            List<String> hits = BlockedTerms.hits(
                    settings.blockedTerms(),
                    List.of(
                            d.title().en(),
                            d.title().zh(),
                            d.body().en(),
                            d.body().zh()));
            if (!hits.isEmpty()) {
                todo(d.code(), "kb", "KB_BLOCKED", String.join(", ", hits));
                return;
            }
            String hash = kbHash(d.category(), d.sort(), d.title(), d.body());
            try {
                if (ex == null) {
                    kbCreated++;
                    if (!dry) {
                        tx.executeWithoutResult(st -> {
                            kb.saveDraft(new SaveKbDraftCommand(
                                    null, d.code(), d.category(), d.sort(), d.title(), d.body(), op));
                            items.upsert(ImportItemRepository.KB, d.code(), hash, null, now());
                        });
                    }
                    return;
                }
                var latest = ex.latest();
                String current = latest == null ? "" : kbHash(ex.category(), ex.sort(), latest.title(), latest.body());
                String recorded = items.hash(ImportItemRepository.KB, d.code()).orElse(null);
                if (current.equals(hash)) {
                    kbUnchanged++;
                    recordIfDifferent(ImportItemRepository.KB, d.code(), recorded, hash);
                    return;
                }
                if (!current.equals(recorded) && !overwrite) {
                    todo(d.code(), "manual", "MANUAL_KB");
                    return;
                }
                kbUpdated++;
                if (!dry) {
                    tx.executeWithoutResult(st -> {
                        kb.saveDraft(new SaveKbDraftCommand(
                                ex.id(), d.code(), d.category(), d.sort(), d.title(), d.body(), op));
                        items.upsert(ImportItemRepository.KB, d.code(), hash, null, now());
                    });
                }
            } catch (BizException e) {
                todo(d.code(), "kb", "FAILED", e.code());
            } catch (RuntimeException e) {
                log.warn("import kb article {} failed", d.code(), e);
                todo(d.code(), "error", "INTERNAL_ERROR");
            }
        }

        /** 内容没变但导入记录不同（人工改成了一样的、或记录丢了）：补记录，不算改动。 */
        void recordIfDifferent(String type, String key, String recorded, String hash) {
            if (!dry && !hash.equals(recorded)) {
                tx.executeWithoutResult(st -> items.upsert(type, key, hash, null, now()));
            }
        }
    }

    record Prepared(String slug, ListingContent content, List<MediaItem> media) {}

    record KbDraft(String code, KbCategory category, int sort, Bilingual title, Bilingual body) {}

    // ================================================================== 哈希（规范化内容的 SHA-256）

    /** 内容相关的字段：参考编号、类目、排序、展示内容、图片（key + 替代文本）。slug 与款、产品不参与（更新时不改）。 */
    private record ListingFingerprint(
            String refNo, long categoryId, int sort, ListingContent content, List<MediaItem> media) {}

    private record CategoryFingerprint(
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            List<Long> rels) {}

    private record KbFingerprint(String category, int sort, Bilingual title, Bilingual body) {}

    static String listingHash(String ref, long categoryId, int sort, ListingContent content, List<MediaItem> media) {
        return sha256(B2bJson.JSON.writeValueAsString(new ListingFingerprint(ref, categoryId, sort, content, media)));
    }

    static String categoryHash(
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            List<Long> rels) {
        List<Long> sorted = rels == null ? List.of() : rels.stream().sorted().toList();
        return sha256(B2bJson.JSON.writeValueAsString(new CategoryFingerprint(
                slug, norm(name), norm(intro), coverKey, coverKey == null ? null : norm(coverAlt), sort, sorted)));
    }

    static String kbHash(KbCategory category, int sort, Bilingual title, Bilingual body) {
        return sha256(
                B2bJson.JSON.writeValueAsString(new KbFingerprint(category.name(), sort, norm(title), norm(body))));
    }

    private static Bilingual norm(Bilingual b) {
        return b == null ? new Bilingual("", "") : new Bilingual(strip(b.en()), strip(b.zh()));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 现有同名叶子类目优先复用；没有就在根「B2B 贸易」（没有则先建）下建叶子，无合规标记。须在事务内。规格表导入共用。
     */
    static long ensureLeaf(
            CatalogAdminApi catalog,
            ImportItemRepository items,
            String name,
            int sort,
            LocalDateTime now,
            boolean[] created) {
        // 后台类目名没有唯一键：先锁住哨兵行（事务内第一件事），把“查树再建”串行化，并发的两次导入只会建一份根与叶子
        items.lockCategoryTree(now);
        List<CategoryNode> tree = catalog.getCategoryTree();
        Optional<CategoryNode> reuse = find(tree, leafNamed(name));
        if (reuse.isPresent()) {
            return reuse.get().categoryId();
        }
        long root = tree.stream()
                .filter(n -> n.parentId() == 0 && B2B_ROOT.equals(n.name()))
                .findFirst()
                .map(CategoryNode::categoryId)
                .orElseGet(() -> catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                        null, 0, B2B_ROOT, 0, null, null, null, List.of(), null, null)));
        long leaf = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, root, name.strip(), sort, null, null, null, List.of(), null, null));
        created[0] = true;
        return leaf;
    }

    /** 后台有没有这个名字的叶子类目（预演时提示“将新建”）。 */
    static boolean leafExists(CatalogAdminApi catalog, String name) {
        return find(catalog.getCategoryTree(), leafNamed(name)).isPresent();
    }

    static String fieldOfError(BizException e) {
        return fieldOf(e);
    }

    // ================================================================== 小工具

    private static java.util.function.Predicate<CategoryNode> leafNamed(String name) {
        return n -> n.leaf() && n.name().equalsIgnoreCase(name.strip());
    }

    private static Optional<CategoryNode> find(List<CategoryNode> nodes, java.util.function.Predicate<CategoryNode> p) {
        for (CategoryNode n : nodes) {
            if (p.test(n)) {
                return Optional.of(n);
            }
            Optional<CategoryNode> inner = find(n.children() == null ? List.of() : n.children(), p);
            if (inner.isPresent()) {
                return inner;
            }
        }
        return Optional.empty();
    }

    private static String fieldOf(BizException e) {
        String code = e.code();
        if (B2bError.B2B_SLUG_TAKEN.code().equals(code)
                || B2bError.B2B_SLUG_RESERVED.code().equals(code)
                || B2bError.B2B_SLUG_LOCKED.code().equals(code)) {
            return "slug";
        }
        if (B2bError.B2B_CATEGORY_NOT_BOUND.code().equals(code)) {
            return "backendCategory";
        }
        if (B2bError.B2B_REF_TAKEN.code().equals(code)) {
            return "ref";
        }
        if (B2bError.B2B_CONFLICT.code().equals(code)) {
            return "conflict";
        }
        if (B2bError.B2B_LISTING_NOT_PUBLISHABLE.code().equals(code)
                || B2bError.B2B_CONTENT_BLOCKED.code().equals(code)) {
            return "content";
        }
        return "error";
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static <T> List<T> list(List<T> in) {
        return in == null ? List.of() : in.stream().filter(Objects::nonNull).toList();
    }

    private static List<String> clean(List<String> in) {
        return list(in).stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String strip(String s) {
        return s == null ? "" : s.strip();
    }

    private static String cut(String s) {
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT);
    }
}
