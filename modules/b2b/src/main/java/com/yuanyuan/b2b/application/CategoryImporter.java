package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.CategoryAdminApi.SaveB2bCategoryCommand;
import com.yuanyuan.b2b.api.ListingImportApi.ImportCategory;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportProduct;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.MediaKeys;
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

/** 站点导入的类目部分：一个类目一个事务，新建时绑定后台叶子类目。规则见 {@link CatalogImporter}。 */
@Component
class CategoryImporter {

    private static final Logger log = LoggerFactory.getLogger(CategoryImporter.class);

    private final CategoryAdminApi categories;
    private final CatalogAdminApi catalog;
    private final ImportItemRepository items;
    private final B2bSettings settings;
    private final TransactionTemplate tx;
    private final ImportRecords records;

    CategoryImporter(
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

    /** 类目导入的结果：展示类目 id（预演时新类目为 -1）、绑定的后台叶子类目 id（没有绑定为 null，新商品进待补）。 */
    record CategoryOutcome(long id, Long leafId) {}

    CategoryOutcome importCategory(
            ImportRun run, ImportCategory c, List<ImportProduct> members, B2bCategoryView existing) {
        Bilingual name = new Bilingual(ImportTexts.strip(c.labelEn()), ImportTexts.strip(c.labelZh()));
        Bilingual intro = new Bilingual(ImportTexts.strip(c.introEn()), ImportTexts.strip(c.introZh()));
        if (!SlugRules.isValid(c.id(), 64) || !name.complete() || !intro.complete()) {
            run.todo(c.id(), "category", "CATEGORY_FIELDS_INVALID");
            return null;
        }
        ImportImage cover = c.cover() != null && MediaKeys.valid(c.cover().key()) ? c.cover() : null;
        for (ImportProduct p : members) {
            if (cover != null) {
                break;
            }
            cover = ImportTexts.list(p.images()).stream()
                    .filter(i -> MediaKeys.valid(i.key()))
                    .findFirst()
                    .orElse(null);
        }
        String coverKey = cover == null ? null : cover.key();
        if (coverKey == null) {
            run.todo(c.id(), "images", "CATEGORY_NO_COVER");
        }
        Bilingual given = new Bilingual(ImportTexts.strip(c.coverAltEn()), ImportTexts.strip(c.coverAltZh()));
        Bilingual coverAlt = coverKey == null ? null : (given.complete() && c.cover() != null ? given : name);
        List<String> hits = CategoryRules.blockedHits(settings.blockedTerms(), name, intro, coverAlt);
        if (!hits.isEmpty()) {
            run.todo(c.id(), "category", "CATEGORY_BLOCKED", String.join(", ", hits));
            // 已有的类目文字不覆盖，商品照常；新类目不建，其下商品跳过
            return existing == null ? null : existingOutcome(existing);
        }
        List<Long> rels = existing == null ? List.of() : existing.categoryIds();
        try {
            CategoryOutcome outcome = existing != null
                    ? updateCategory(run, c, existing, name, intro, coverKey, coverAlt, rels)
                    : createCategory(run, c, name, intro, coverKey, coverAlt);
            if (!run.dry && cover != null && c.cover() != null && outcome != null) {
                ImportImage image = cover;
                tx.executeWithoutResult(st -> records.recordImage(image));
            }
            return outcome;
        } catch (BizException e) {
            run.todo(c.id(), "category", "FAILED", e.code());
        } catch (RuntimeException e) {
            log.warn("import category {} failed", c.id(), e);
            run.todo(c.id(), "error", "INTERNAL_ERROR");
        }
        return null;
    }

    CategoryOutcome createCategory(
            ImportRun run, ImportCategory c, Bilingual name, Bilingual intro, String coverKey, Bilingual coverAlt) {
        if (run.dry) {
            run.catCreated++;
            if (!BackendCategories.leafExists(catalog, name.en())) {
                run.todo(c.id(), "backendCategory", "BACKEND_WOULD_CREATE", name.en(), BackendCategories.B2B_ROOT);
            }
            return new CategoryOutcome(-1, null);
        }
        boolean[] createdLeaf = {false};
        long[] ids = new long[2];
        tx.executeWithoutResult(st -> {
            long leaf = BackendCategories.ensureLeaf(catalog, items, name.en(), c.sort(), records.now(), createdLeaf);
            List<Long> rel = List.of(leaf);
            ids[0] = categories.save(new SaveB2bCategoryCommand(
                    null, null, c.id(), name, intro, coverKey, coverAlt, c.sort(), rel, run.op));
            ids[1] = leaf;
            items.upsert(
                    ImportItemRepository.CATEGORY,
                    c.id(),
                    ImportHashes.categoryHash(c.id(), name, intro, coverKey, coverAlt, c.sort(), rel),
                    null,
                    records.now());
        });
        run.catCreated++;
        if (createdLeaf[0]) {
            run.todo(c.id(), "backendCategory", "BACKEND_CREATED", name.en(), BackendCategories.B2B_ROOT);
        }
        return new CategoryOutcome(ids[0], ids[1]);
    }

    CategoryOutcome existingOutcome(B2bCategoryView ex) {
        Long leaf = ex.categoryIds().isEmpty() ? null : ex.categoryIds().getFirst();
        return new CategoryOutcome(ex.id(), leaf);
    }

    CategoryOutcome updateCategory(
            ImportRun run,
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
        String current =
                ImportHashes.categoryHash(slug, ex.name(), ex.intro(), ex.coverKey(), ex.coverAlt(), ex.sort(), rels);
        String fresh = ImportHashes.categoryHash(slug, name, intro, coverKey, coverAlt, c.sort(), rels);
        String recorded = items.hash(ImportItemRepository.CATEGORY, slug).orElse(null);
        if (current.equals(fresh)) {
            run.catUnchanged++;
            records.recordIfDifferent(run, ImportItemRepository.CATEGORY, slug, recorded, fresh);
            return outcome;
        }
        if (!current.equals(recorded) && !run.overwrite) {
            run.todo(slug, "manual", "MANUAL_CATEGORY");
            return outcome;
        }
        if (!run.dry) {
            tx.executeWithoutResult(st -> {
                categories.save(new SaveB2bCategoryCommand(
                        ex.id(), ex.version(), slug, name, intro, coverKey, coverAlt, c.sort(), rels, run.op));
                items.upsert(ImportItemRepository.CATEGORY, slug, fresh, null, records.now());
            });
        }
        run.catUpdated++;
        return outcome;
    }
}
