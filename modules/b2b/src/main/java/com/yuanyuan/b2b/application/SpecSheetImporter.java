package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.CreateListingWithProductsCommand;
import com.yuanyuan.b2b.api.ListingAdminApi.CreatedWithProducts;
import com.yuanyuan.b2b.api.ListingAdminApi.NewVariantProduct;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi.ImportCounts;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import com.yuanyuan.b2b.api.ListingTextLimits;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.ImportedTrade;
import com.yuanyuan.b2b.api.SpecSheetImportApi;
import com.yuanyuan.b2b.api.VariantItem;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.ListingPublishPolicy;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.domain.ReservedSlugs;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.domain.SnapshotRules;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository.TradeRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 规格表导入（{@link SpecSheetImportApi}）。与 {@link CatalogImporter} 同样不开大事务：类目一个事务，每个系列（展示商品 + 新建的变体产品 + 它们的底价）一个事务，
 * 已有产品的底价各自一个事务；出错只进待补清单。预演只读。
 */
@Service
class SpecSheetImporter implements SpecSheetImportApi {

    private static final Logger log = LoggerFactory.getLogger(SpecSheetImporter.class);

    static final String TRADE = "TRADE";
    static final int MAX_LISTINGS = 200;
    static final int MAX_REF = 32;
    static final int MAX_SLUG = 80;
    static final int MAX_TEXT = 255;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PRODUCT_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,39}");

    private final ListingAdminApi listings;
    private final CategoryAdminApi categories;
    private final CatalogAdminApi catalog;
    private final ListingRepository listingRepo;
    private final ImportItemRepository items;
    private final ProductTradeRepository trades;
    private final ProductTradeService tradeService;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final Clock clock;

    SpecSheetImporter(
            ListingAdminApi listings,
            CategoryAdminApi categories,
            CatalogAdminApi catalog,
            ListingRepository listingRepo,
            ImportItemRepository items,
            ProductTradeRepository trades,
            ProductTradeService tradeService,
            B2bSettings settings,
            PlatformTransactionManager txManager,
            Clock clock) {
        this.listings = listings;
        this.categories = categories;
        this.catalog = catalog;
        this.listingRepo = listingRepo;
        this.items = items;
        this.trades = trades;
        this.tradeService = tradeService;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    @Override
    public SpecSheetReport importSheet(SpecSheetRequest request, ImportOptions options, long operatorId) {
        List<SheetListing> in = request == null ? List.of() : list(request.listings());
        if (request == null || request.category() == null || in.size() > MAX_LISTINGS) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Run run = new Run(options, operatorId);
        Cat cat = run.category(request.category(), in);
        int sort = 0;
        for (SheetListing l : in) {
            sort++;
            if (cat == null) {
                run.todo(
                        nz(l.refNo()),
                        "category",
                        "CATEGORY_SKIPPED",
                        nz(request.category().slug()));
            } else {
                run.listing(l, cat);
            }
        }
        return run.report();
    }

    /** 展示类目 id（预演时新类目为 -1）与绑定的后台叶子类目（没绑定为 null）。 */
    record Cat(long id, Long leafId) {}

    /** 一个系列整理好的内容：可选款式按 products 顺序，产品 id 待回填。 */
    record Prepared(String slug, ListingContent content, List<MediaItem> media, List<SheetProduct> products) {}

    private final class Run {
        final boolean dry;
        final boolean overwrite;
        final long op;
        final List<ImportTodo> todos = new ArrayList<>();
        final Set<String> seenRefs = new HashSet<>();
        final Set<String> seenSlugs = new HashSet<>();
        final Set<String> seenKeys = new HashSet<>();
        int created;
        int updated;
        int unchanged;
        int productsCreated;
        int tradeCreated;
        int tradeUpdated;
        int tradeUnchanged;
        int catCreated;
        int catUpdated;
        int catUnchanged;

        Run(ImportOptions options, long op) {
            this.dry = options != null && options.dryRun();
            this.overwrite = options != null && options.overwriteManual();
            this.op = op;
        }

        SpecSheetReport report() {
            return new SpecSheetReport(
                    new ImportCounts(created, updated, unchanged),
                    productsCreated,
                    new ImportCounts(tradeCreated, tradeUpdated, tradeUnchanged),
                    new ImportCounts(catCreated, catUpdated, catUnchanged),
                    List.copyOf(todos));
        }

        void todo(String ref, String field, String code, String... args) {
            todos.add(new ImportTodo(ref, field, code, List.of(args)));
        }

        // ---------------------------------------------------------- 类目

        Cat category(SheetCategory c, List<SheetListing> in) {
            String slug = strip(c.slug());
            Bilingual name = trim(c.name());
            Bilingual intro = trim(c.intro());
            String backendName = blank(c.backendCategoryName())
                    ? name.en()
                    : c.backendCategoryName().strip();
            if (!SlugRules.isValid(slug, 64)
                    || !name.complete()
                    || !intro.complete()
                    || backendName.length() > MAX_TEXT) {
                todo(slug, "category", "CATEGORY_FIELDS_INVALID");
                return null;
            }
            ImportImage cover = validImage(c.cover()) ? c.cover() : null;
            for (SheetListing l : in) {
                if (cover != null) {
                    break;
                }
                cover = list(l.media()).stream()
                        .filter(this::validImage)
                        .findFirst()
                        .orElse(null);
            }
            String coverKey = cover == null ? null : cover.key();
            if (coverKey == null) {
                todo(slug, "images", "CATEGORY_NO_COVER");
            }
            Bilingual givenAlt = trim(c.coverAlt());
            Bilingual coverAlt = coverKey == null ? null : (givenAlt.complete() ? givenAlt : name);
            B2bCategoryView ex = categories.list().stream()
                    .filter(v -> v.slug().equals(slug))
                    .findFirst()
                    .orElse(null);
            List<String> hits = CategoryRules.blockedHits(settings.blockedTerms(), name, intro, coverAlt);
            if (!hits.isEmpty()) {
                todo(slug, "category", "CATEGORY_BLOCKED", String.join(", ", hits));
                return ex == null ? null : existing(ex);
            }
            try {
                Cat out = ex == null
                        ? createCategory(slug, c.sort(), name, intro, coverKey, coverAlt, backendName)
                        : updateCategory(ex, slug, c.sort(), name, intro, coverKey, coverAlt);
                if (!dry && cover != null) {
                    ImportImage image = cover;
                    tx.executeWithoutResult(st -> recordImage(image));
                }
                return out;
            } catch (BizException e) {
                todo(slug, "category", "FAILED", e.code());
            } catch (RuntimeException e) {
                log.warn("spec-sheet category {} failed", slug, e);
                todo(slug, "error", "INTERNAL_ERROR");
            }
            return null;
        }

        Cat existing(B2bCategoryView ex) {
            return new Cat(
                    ex.id(),
                    ex.categoryIds().isEmpty() ? null : ex.categoryIds().getFirst());
        }

        Cat createCategory(
                String slug,
                int sort,
                Bilingual name,
                Bilingual intro,
                String coverKey,
                Bilingual coverAlt,
                String backendName) {
            catCreated++;
            if (dry) {
                if (!CatalogImporter.leafExists(catalog, backendName)) {
                    todo(slug, "backendCategory", "BACKEND_WOULD_CREATE", backendName, CatalogImporter.B2B_ROOT);
                }
                return new Cat(-1, null);
            }
            boolean[] createdLeaf = {false};
            Cat out = tx.execute(st -> {
                long leaf = CatalogImporter.ensureLeaf(catalog, items, backendName, sort, now(), createdLeaf);
                List<Long> rel = List.of(leaf);
                long id = categories.save(
                        new SaveB2bCategoryCommand(null, null, slug, name, intro, coverKey, coverAlt, sort, rel, op));
                items.upsert(
                        ImportItemRepository.CATEGORY,
                        slug,
                        CatalogImporter.categoryHash(slug, name, intro, coverKey, coverAlt, sort, rel),
                        null,
                        now());
                return new Cat(id, leaf);
            });
            if (createdLeaf[0]) {
                todo(slug, "backendCategory", "BACKEND_CREATED", backendName, CatalogImporter.B2B_ROOT);
            }
            return out;
        }

        Cat updateCategory(
                B2bCategoryView ex,
                String slug,
                int sort,
                Bilingual name,
                Bilingual intro,
                String coverKey,
                Bilingual coverAlt) {
            List<Long> rels = ex.categoryIds();
            String current = CatalogImporter.categoryHash(
                    slug, ex.name(), ex.intro(), ex.coverKey(), ex.coverAlt(), ex.sort(), rels);
            String fresh = CatalogImporter.categoryHash(slug, name, intro, coverKey, coverAlt, sort, rels);
            String recorded = items.hash(ImportItemRepository.CATEGORY, slug).orElse(null);
            if (current.equals(fresh)) {
                catUnchanged++;
                recordIfDifferent(ImportItemRepository.CATEGORY, slug, recorded, fresh);
            } else if (!current.equals(recorded) && !overwrite) {
                todo(slug, "manual", "MANUAL_CATEGORY");
            } else {
                catUpdated++;
                if (!dry) {
                    tx.executeWithoutResult(st -> {
                        categories.save(new SaveB2bCategoryCommand(
                                ex.id(), ex.version(), slug, name, intro, coverKey, coverAlt, sort, rels, op));
                        items.upsert(ImportItemRepository.CATEGORY, slug, fresh, null, now());
                    });
                }
            }
            return existing(ex);
        }

        // ---------------------------------------------------------- 系列

        void listing(SheetListing l, Cat cat) {
            String ref = strip(l.refNo());
            Prepared prep = prepare(l, ref);
            if (prep == null) {
                return;
            }
            if (!seenRefs.add(ref) || !seenSlugs.add(prep.slug())) {
                todo(ref, "slug", "DUPLICATE_REF_OR_SLUG");
                return;
            }
            try {
                Optional<Long> existingId = listingRepo.findIdByRef(ref);
                if (existingId.isEmpty()) {
                    createListing(l, ref, prep, cat);
                } else {
                    updateListing(l, ref, prep, cat, existingId.get());
                }
            } catch (BizException e) {
                todo(ref, CatalogImporter.fieldOfError(e), "FAILED", e.code());
            } catch (RuntimeException e) {
                log.warn("spec-sheet listing {} failed", ref, e);
                todo(ref, "error", "INTERNAL_ERROR");
            }
        }

        void createListing(SheetListing l, String ref, Prepared prep, Cat cat) {
            if (listingRepo.findIdBySlug(prep.slug()).isPresent()) {
                todo(ref, "slug", "SLUG_TAKEN", prep.slug());
                return;
            }
            for (SheetProduct p : prep.products()) {
                if (trades.findBySourceKey(p.key().strip()).isPresent()) {
                    todo(ref, "products", "PRODUCT_KEY_ELSEWHERE", p.key());
                    return;
                }
            }
            if (cat.id() > 0 && cat.leafId() == null) {
                todo(ref, "backendCategory", "CATEGORY_NOT_BOUND");
                return;
            }
            if (dry) {
                created++;
                productsCreated += prep.products().size();
                tradeCreated += prep.products().size();
                return;
            }
            tx.executeWithoutResult(st -> {
                CreatedWithProducts out = listings.createWithProducts(new CreateListingWithProductsCommand(
                        "spec-" + ref,
                        cat.leafId(),
                        strip(l.familyNameEn()),
                        newProducts(prep.products()),
                        new SaveListingCommand(
                                null,
                                null,
                                0,
                                List.of(),
                                ref,
                                prep.slug(),
                                cat.id(),
                                l.sort(),
                                prep.content(),
                                prep.media(),
                                op)));
                for (int i = 0; i < prep.products().size(); i++) {
                    writeTrade(out.productIds().get(i), prep.products().get(i));
                }
                recordListing(ref, out.listingId(), l);
            });
            created++;
            productsCreated += prep.products().size();
            tradeCreated += prep.products().size();
        }

        void updateListing(SheetListing l, String ref, Prepared prep, Cat cat, long listingId) {
            B2bListingView view = listings.get(listingId);
            Map<String, Long> ids = new HashMap<>();
            List<SheetProduct> missing = new ArrayList<>();
            for (SheetProduct p : prep.products()) {
                Optional<TradeRow> row = trades.findBySourceKey(p.key().strip());
                if (row.isEmpty()) {
                    missing.add(p);
                } else if (!view.productIds().contains(row.get().productId())) {
                    todo(ref, "products", "PRODUCT_KEY_ELSEWHERE", p.key());
                    return;
                } else {
                    ids.put(p.key().strip(), row.get().productId());
                }
            }
            String current = CatalogImporter.listingHash(
                    view.refNo(), view.categoryId(), view.sort(), view.content(), view.media());
            String recorded = items.hash(ImportItemRepository.LISTING, ref).orElse(null);
            boolean manual = !current.equals(recorded) && !overwrite;
            long catId = cat.id() > 0 ? cat.id() : view.categoryId();
            if (dry) {
                productsCreated += missing.size();
                tradeCreated += missing.size();
                String fresh = CatalogImporter.listingHash(ref, catId, l.sort(), filled(prep, ids), prep.media());
                count(current.equals(fresh), manual, ref);
                existingTrades(ref, prep.products(), ids);
                return;
            }
            Boolean same = tx.execute(st -> {
                if (!missing.isEmpty()) {
                    List<Long> added = listings.addVariantProducts(listingId, newProducts(missing), op);
                    for (int i = 0; i < missing.size(); i++) {
                        ids.put(missing.get(i).key().strip(), added.get(i));
                        writeTrade(added.get(i), missing.get(i));
                    }
                }
                ListingContent content = filled(prep, ids);
                String fresh = CatalogImporter.listingHash(ref, catId, l.sort(), content, prep.media());
                if (current.equals(fresh)) {
                    if (!fresh.equals(recorded)) {
                        recordListing(ref, listingId, l);
                    }
                    return true;
                }
                if (manual) {
                    return false;
                }
                B2bListingView now = listings.get(listingId);
                // slug 沿用库里的
                listings.save(new SaveListingCommand(
                        now.id(),
                        now.version(),
                        now.familyId(),
                        now.productIds(),
                        ref,
                        now.slug(),
                        catId,
                        l.sort(),
                        content,
                        prep.media(),
                        op));
                recordListing(ref, listingId, l);
                return false;
            });
            productsCreated += missing.size();
            tradeCreated += missing.size();
            count(Boolean.TRUE.equals(same), manual, ref);
            List<SheetProduct> old =
                    prep.products().stream().filter(p -> !missing.contains(p)).toList();
            existingTrades(ref, old, ids);
        }

        void count(boolean same, boolean manual, String ref) {
            if (same) {
                unchanged++;
            } else if (manual) {
                todo(ref, "manual", "MANUAL_LISTING");
            } else {
                updated++;
            }
        }

        /** 已有产品的底价：与上次导入写入的相同才更新，后台改过的不覆盖。 */
        void existingTrades(String ref, List<SheetProduct> products, Map<String, Long> ids) {
            for (SheetProduct p : products) {
                Long productId = ids.get(p.key().strip());
                if (productId == null) {
                    // 预演里待新建的产品，已计入新建
                    continue;
                }
                String key = p.key().strip();
                try {
                    TradeRow row =
                            trades.find(List.of(productId)).stream().findFirst().orElse(null);
                    String fresh = tradeHash(trade(p));
                    String current = row == null ? null : tradeHash(row);
                    String recorded = items.hash(TRADE, key).orElse(null);
                    if (fresh.equals(current)) {
                        tradeUnchanged++;
                        recordIfDifferent(TRADE, key, recorded, fresh);
                    } else if (current != null && !current.equals(recorded) && !overwrite) {
                        todo(ref, "trade", "MANUAL_TRADE", key);
                    } else {
                        tradeUpdated++;
                        if (!dry) {
                            tx.executeWithoutResult(st -> writeTrade(productId, p));
                        }
                    }
                } catch (BizException e) {
                    todo(ref, "trade", "FAILED", e.code());
                }
            }
        }

        void writeTrade(long productId, SheetProduct p) {
            ImportedTrade t = trade(p);
            tradeService.importTrade(productId, t, op);
            items.upsert(TRADE, p.key().strip(), tradeHash(t), null, now());
        }

        void recordListing(String ref, long listingId, SheetListing l) {
            B2bListingView v = listings.get(listingId);
            items.upsert(
                    ImportItemRepository.LISTING,
                    ref,
                    CatalogImporter.listingHash(v.refNo(), v.categoryId(), v.sort(), v.content(), v.media()),
                    null,
                    now());
            list(l.media()).forEach(this::recordImage);
            list(l.detailImages()).forEach(this::recordImage);
            list(l.products()).forEach(p -> recordImage(p.image()));
        }

        /** 只读结构化字段；不合格返回 null（已记待补）。 */
        Prepared prepare(SheetListing l, String ref) {
            if (ref.isEmpty() || ref.length() > MAX_REF) {
                todo(ref, "ref", "REF_INVALID", String.valueOf(MAX_REF));
                return null;
            }
            String slug = strip(l.slug());
            if (!SlugRules.isValid(slug, MAX_SLUG) || SnapshotRules.RESERVED_LISTING_SLUGS.contains(slug)) {
                todo(ref, "slug", "SLUG_INVALID", slug, String.valueOf(MAX_SLUG));
                return null;
            }
            if (ReservedSlugs.redirected(slug)) {
                todo(ref, "slug", "SLUG_RESERVED", slug);
                return null;
            }
            ListingContent c = l.content();
            if (c == null || blank(c.title().en()) || c.title().en().length() > MAX_TEXT) {
                todo(ref, "title", "TITLE_INVALID", String.valueOf(MAX_TEXT));
                return null;
            }
            if (blank(l.familyNameEn()) || l.familyNameEn().strip().length() > MAX_TEXT) {
                todo(ref, "family", "FAMILY_NAME_INVALID", String.valueOf(MAX_TEXT));
                return null;
            }
            List<SheetProduct> products = list(l.products());
            if (products.isEmpty() || products.size() > ListingTextLimits.VARIANTS) {
                todo(ref, "products", "PRODUCTS_COUNT", String.valueOf(ListingTextLimits.VARIANTS));
                return null;
            }
            Set<String> names = new HashSet<>();
            for (SheetProduct p : products) {
                if (p.key() == null || !PRODUCT_KEY.matcher(p.key().strip()).matches()) {
                    todo(ref, "products", "PRODUCT_KEY_INVALID", nz(p.key()));
                    return null;
                }
                if (!seenKeys.add(p.key().strip())) {
                    todo(ref, "products", "PRODUCT_KEY_DUPLICATE", p.key());
                    return null;
                }
                Bilingual n = trim(p.variantName());
                if (!n.complete() || !names.add(n.en().toLowerCase(Locale.ROOT))) {
                    todo(ref, "variants", "VARIANT_NAME_INVALID", p.key());
                    return null;
                }
                if (p.image() != null && !validImage(p.image())) {
                    todo(ref, "images", "IMAGE_KEY_INVALID", p.key());
                    return null;
                }
                if (p.trade() == null) {
                    todo(ref, "trade", "TRADE_MISSING", p.key());
                    return null;
                }
                if (blank(p.gtin())) {
                    todo(ref, "gtin", "GTIN_MISSING", p.key());
                }
            }
            List<MediaItem> media = images(ref, l.media(), ListingPublishPolicy.MAX_IMAGES, c.title(), null);
            List<MediaItem> details =
                    images(ref, l.detailImages(), ListingTextLimits.DETAIL_IMAGES, c.title(), "detail");
            if (media == null || details == null) {
                return null;
            }
            List<VariantItem> variants = products.stream()
                    .map(p -> new VariantItem(
                            null,
                            trim(p.variantName()),
                            nz(p.gtin()).strip(),
                            p.image() == null ? "" : p.image().key()))
                    .toList();
            ListingContent content = new ListingContent(
                    c.title(),
                    c.shortText(),
                    c.description(),
                    c.badge(),
                    c.highlights(),
                    c.tags(),
                    c.useCases(),
                    c.specs(),
                    c.customization(),
                    c.customOptions(),
                    c.packaging(),
                    c.moq(),
                    c.sample(),
                    c.leadTime(),
                    c.documents(),
                    c.moqQty(),
                    c.ingredients(),
                    variants,
                    details);
            if (!c.title().complete()
                    || !c.shortText().complete()
                    || !c.description().complete()) {
                todo(ref, "content", "CONTENT_INCOMPLETE");
            }
            List<String> hits = BlockedTerms.hits(settings.blockedTerms(), ListingPublishPolicy.texts(content, media));
            if (!hits.isEmpty()) {
                todo(ref, "content", "CONTENT_BLOCKED", String.join(", ", hits));
            }
            if (media.isEmpty()) {
                todo(ref, "images", "NO_IMAGES");
            }
            return new Prepared(slug, content, media, products);
        }

        /** 图片：替代文本 = 标题（详情图加“详情图 n”）。 */
        List<MediaItem> images(String ref, List<ImportImage> in, int max, Bilingual title, String kind) {
            List<ImportImage> imgs = list(in);
            if (imgs.size() > max) {
                todo(ref, "images", "IMAGES_TOO_MANY", String.valueOf(max));
                return null;
            }
            List<MediaItem> out = new ArrayList<>();
            int n = 0;
            for (ImportImage i : imgs) {
                n++;
                if (!validImage(i)) {
                    todo(ref, "images", "IMAGE_KEY_INVALID", String.valueOf(n));
                    return null;
                }
                Bilingual alt = kind == null
                        ? new Bilingual(cut(title.en()), cut(title.zh()))
                        : new Bilingual(cut(title.en() + " – detail " + n), cut(title.zh() + " 详情图 " + n));
                out.add(new MediaItem(i.key(), alt));
            }
            return out;
        }

        boolean validImage(ImportImage i) {
            return i != null
                    && MediaKeys.valid(i.key())
                    && i.sha256() != null
                    && SHA256.matcher(i.sha256()).matches();
        }

        void recordImage(ImportImage i) {
            if (validImage(i)) {
                items.upsert(ImportItemRepository.IMAGE, i.sha256(), i.sha256(), i.key(), now());
            }
        }

        void recordIfDifferent(String type, String key, String recorded, String hash) {
            if (!dry && !hash.equals(recorded)) {
                tx.executeWithoutResult(st -> items.upsert(type, key, hash, null, now()));
            }
        }
    }

    // ================================================================== 小工具

    private static ListingContent filled(Prepared prep, Map<String, Long> ids) {
        List<VariantItem> out = new ArrayList<>();
        for (int i = 0; i < prep.products().size(); i++) {
            VariantItem v = prep.content().variants().get(i);
            out.add(new VariantItem(ids.get(prep.products().get(i).key().strip()), v.name(), v.code(), v.imageKey()));
        }
        return prep.content().withVariants(out);
    }

    private static List<NewVariantProduct> newProducts(List<SheetProduct> products) {
        return products.stream()
                .map(p -> new NewVariantProduct(
                        p.key().strip(),
                        blank(p.titleEn())
                                ? p.variantName().en().strip()
                                : p.titleEn().strip(),
                        blank(p.gtin()) ? null : p.gtin().strip(),
                        p.variantName().en().strip(),
                        p.weightLb(),
                        p.netValue(),
                        p.netUnit(),
                        p.image() == null ? null : p.image().key()))
                .toList();
    }

    /** 底价的来源键一律是产品的 key（入参里的 sourceKey 不读）。 */
    private static ImportedTrade trade(SheetProduct p) {
        ImportedTrade t = p.trade();
        return new ImportedTrade(
                p.key().strip(), t.floorPrice(), t.currency(), t.incoterm(), t.moqQty(), t.sourceRef(), t.raw());
    }

    private record TradeFingerprint(
            String floor, String currency, String incoterm, Integer moq, String sourceRef, Map<String, String> raw) {}

    static String tradeHash(ImportedTrade t) {
        return tradeHash(t.floorPrice(), t.currency(), t.incoterm(), t.moqQty(), t.sourceRef(), t.raw());
    }

    static String tradeHash(TradeRow r) {
        Map<String, String> raw = null;
        if (r.rawJson() != null) {
            raw = new TreeMap<>();
            Map<?, ?> m = B2bJson.JSON.readValue(r.rawJson(), Map.class);
            for (Map.Entry<?, ?> e : m.entrySet()) {
                raw.put(String.valueOf(e.getKey()), e.getValue() == null ? null : String.valueOf(e.getValue()));
            }
        }
        return tradeHash(r.floorPrice(), r.currency(), r.incoterm(), r.moqQty(), r.sourceRef(), raw);
    }

    private static String tradeHash(
            BigDecimal floor,
            String currency,
            String incoterm,
            Integer moq,
            String sourceRef,
            Map<String, String> raw) {
        return CatalogImporter.sha256(B2bJson.JSON.writeValueAsString(new TradeFingerprint(
                floor == null
                        ? null
                        : (floor.scale() <= 2 ? floor.setScale(2, RoundingMode.UNNECESSARY) : floor).toPlainString(),
                upper(currency),
                upper(incoterm),
                moq,
                blank(sourceRef) ? null : sourceRef,
                raw == null || raw.isEmpty() ? null : new TreeMap<>(raw))));
    }

    private static String upper(String s) {
        return blank(s) ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static <T> List<T> list(List<T> in) {
        return in == null ? List.of() : in.stream().filter(Objects::nonNull).toList();
    }

    private static Bilingual trim(Bilingual b) {
        return b == null ? new Bilingual("", "") : new Bilingual(strip(b.en()), strip(b.zh()));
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
