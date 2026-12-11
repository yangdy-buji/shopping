package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetCategory;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 规格表导入的类目部分：一个类目一个事务，新建时绑定后台叶子类目。 */
@Component
class SpecSheetCategories {

    private static final Logger log = LoggerFactory.getLogger(SpecSheetCategories.class);

    private final CategoryAdminApi categories;
    private final CatalogAdminApi catalog;
    private final ImportItemRepository items;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final ImportRecords records;

    SpecSheetCategories(
            CategoryAdminApi categories,
            CatalogAdminApi catalog,
            ImportItemRepository items,
            B2bSettings settings,
            PlatformTransactionManager txManager,
            ImportRecords records) {
        this.categories = categories;
        this.catalog = catalog;
        this.items = items;
        this.settings = settings;
        this.tx = new TransactionTemplate(txManager);
        this.records = records;
    }

    /** 展示类目 id（预演时新类目为 -1）与绑定的后台叶子类目（没绑定为 null）。 */
    record Cat(long id, Long leafId) {}

    Cat category(SpecSheetRun run, SheetCategory c, List<SheetListing> in) {
        String slug = ImportTexts.strip(c.slug());
        Bilingual name = ImportTexts.trim(c.name());
        Bilingual intro = ImportTexts.trim(c.intro());
        String backendName = ImportTexts.blank(c.backendCategoryName())
                ? name.en()
                : c.backendCategoryName().strip();
        if (!SlugRules.isValid(slug, 64)
                || !name.complete()
                || !intro.complete()
                || backendName.length() > ImportTexts.MAX_TEXT) {
            run.todo(slug, "category", "CATEGORY_FIELDS_INVALID");
            return null;
        }
        ImportImage cover = ImportRecords.validImage(c.cover()) ? c.cover() : null;
        for (SheetListing l : in) {
            if (cover != null) {
                break;
            }
            cover = ImportTexts.list(l.media()).stream()
                    .filter(ImportRecords::validImage)
                    .findFirst()
                    .orElse(null);
        }
        String coverKey = cover == null ? null : cover.key();
        if (coverKey == null) {
            run.todo(slug, "images", "CATEGORY_NO_COVER");
        }
        Bilingual givenAlt = ImportTexts.trim(c.coverAlt());
        Bilingual coverAlt = coverKey == null ? null : (givenAlt.complete() ? givenAlt : name);
        B2bCategoryView ex = categories.list().stream()
                .filter(v -> v.slug().equals(slug))
                .findFirst()
                .orElse(null);
        List<String> hits = CategoryRules.blockedHits(settings.blockedTerms(), name, intro, coverAlt);
        if (!hits.isEmpty()) {
            run.todo(slug, "category", "CATEGORY_BLOCKED", String.join(", ", hits));
            return ex == null ? null : existing(ex);
        }
        try {
            Cat out = ex == null
                    ? createCategory(run, slug, c.sort(), name, intro, coverKey, coverAlt, backendName)
                    : updateCategory(run, ex, slug, c.sort(), name, intro, coverKey, coverAlt);
            if (!run.dry && cover != null) {
                ImportImage image = cover;
                tx.executeWithoutResult(st -> records.recordImage(image));
            }
            return out;
        } catch (BizException e) {
            run.todo(slug, "category", "FAILED", e.code());
        } catch (RuntimeException e) {
            log.warn("spec-sheet category {} failed", slug, e);
            run.todo(slug, "error", "INTERNAL_ERROR");
        }
        return null;
    }

    Cat existing(B2bCategoryView ex) {
        return new Cat(
                ex.id(), ex.categoryIds().isEmpty() ? null : ex.categoryIds().getFirst());
    }

    Cat createCategory(
            SpecSheetRun run,
            String slug,
            int sort,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            String backendName) {
        run.catCreated++;
        if (run.dry) {
            if (!BackendCategories.leafExists(catalog, backendName)) {
                run.todo(slug, "backendCategory", "BACKEND_WOULD_CREATE", backendName, BackendCategories.B2B_ROOT);
            }
            return new Cat(-1, null);
        }
        boolean[] createdLeaf = {false};
        Cat out = tx.execute(st -> {
            long leaf = BackendCategories.ensureLeaf(catalog, items, backendName, sort, records.now(), createdLeaf);
            List<Long> rel = List.of(leaf);
            long id = categories.save(
                    new SaveB2bCategoryCommand(null, null, slug, name, intro, coverKey, coverAlt, sort, rel, run.op));
            items.upsert(
                    ImportItemRepository.CATEGORY,
                    slug,
                    ImportHashes.categoryHash(slug, name, intro, coverKey, coverAlt, sort, rel),
                    null,
                    records.now());
            return new Cat(id, leaf);
        });
        if (createdLeaf[0]) {
            run.todo(slug, "backendCategory", "BACKEND_CREATED", backendName, BackendCategories.B2B_ROOT);
        }
        return out;
    }

    Cat updateCategory(
            SpecSheetRun run,
            B2bCategoryView ex,
            String slug,
            int sort,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt) {
        List<Long> rels = ex.categoryIds();
        String current =
                ImportHashes.categoryHash(slug, ex.name(), ex.intro(), ex.coverKey(), ex.coverAlt(), ex.sort(), rels);
        String fresh = ImportHashes.categoryHash(slug, name, intro, coverKey, coverAlt, sort, rels);
        String recorded = items.hash(ImportItemRepository.CATEGORY, slug).orElse(null);
        if (current.equals(fresh)) {
            run.catUnchanged++;
            records.recordIfDifferent(run, ImportItemRepository.CATEGORY, slug, recorded, fresh);
        } else if (!current.equals(recorded) && !run.overwrite) {
            run.todo(slug, "manual", "MANUAL_CATEGORY");
        } else {
            run.catUpdated++;
            if (!run.dry) {
                tx.executeWithoutResult(st -> {
                    categories.save(new SaveB2bCategoryCommand(
                            ex.id(), ex.version(), slug, name, intro, coverKey, coverAlt, sort, rels, run.op));
                    items.upsert(ImportItemRepository.CATEGORY, slug, fresh, null, records.now());
                });
            }
        }
        return existing(ex);
    }
}
