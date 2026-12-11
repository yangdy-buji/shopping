package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.ListingImportApi;
import com.yuanyuan.b2b.infrastructure.ImportItemRepository;
import com.yuanyuan.common.BizException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 站点现有商品的一次性导入（设计 22-B2B 贸易站 §4.4）。不放在一个大事务里：每个类目、商品、知识库文章各自一个事务（含导入记录），
 * 一个出错只进待补清单、不影响其他，也没有半截写入；预演（dryRun）只读，不写库、不新建后台类目。
 *
 * <p>重跑与人工改动：导入记录（b2b_import_item）存“上次导入写进去的内容”的哈希。库里当前内容与新内容相同 = 没变（不升版本、不标待发布）；
 * 与记录相同而与新内容不同 = 后台没动过，更新；与记录不同（含没有记录）= 后台人工改过，默认不覆盖、进待补清单。发布、下架只改状态，不算人工改动。
 * slug 在更新时永远沿用库里的。只读站点的展示字段，价格、库存、供应商、货源链接即使出现在输入里也不会被读取。
 *
 * <p>本类只管入口与编排：类目在 {@link CategoryImporter}、商品在 {@link ListingImporter}、知识库在 {@link KbImporter}（iteration-5 #881）。
 */
@Service
class CatalogImporter implements ListingImportApi {

    static final int MAX_CATEGORIES = 200;
    static final int MAX_PRODUCTS = 1000;

    private final CategoryAdminApi categories;
    private final ImportItemRepository items;
    private final CategoryImporter categoryImporter;
    private final ListingImporter listingImporter;
    private final KbImporter kbImporter;

    CatalogImporter(
            CategoryAdminApi categories,
            ImportItemRepository items,
            CategoryImporter categoryImporter,
            ListingImporter listingImporter,
            KbImporter kbImporter) {
        this.categories = categories;
        this.items = items;
        this.categoryImporter = categoryImporter;
        this.listingImporter = listingImporter;
        this.kbImporter = kbImporter;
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
        ImportRun run = new ImportRun(options, operatorId);
        List<ImportCategory> cats = ImportTexts.list(request == null ? null : request.categories());
        List<ImportProduct> prods = ImportTexts.list(request == null ? null : request.products());
        if (cats.size() > MAX_CATEGORIES || prods.size() > MAX_PRODUCTS) {
            throw new BizException(com.yuanyuan.common.CommonError.COMMON_INVALID_ARGUMENT);
        }
        importCategoriesAndProducts(run, cats, prods);
        if (request != null && request.tradeInfo() != null) {
            kbImporter.importKnowledgeBase(run, request.tradeInfo());
        }
        return run.report();
    }

    private void importCategoriesAndProducts(ImportRun run, List<ImportCategory> cats, List<ImportProduct> prods) {
        Map<String, ImportProduct> byId = new LinkedHashMap<>();
        for (ImportProduct p : prods) {
            if (p == null || ImportTexts.blank(p.id())) {
                run.todo(p == null ? "" : ImportTexts.nz(p.ref()), "id", "ID_MISSING");
            } else if (byId.putIfAbsent(p.id(), p) != null) {
                run.todo(ImportTexts.nz(p.ref()), "id", "ID_DUPLICATE", p.id());
            }
        }
        Map<String, B2bCategoryView> existing = new HashMap<>();
        categories.list().forEach(v -> existing.put(v.slug(), v));
        Set<String> placed = new HashSet<>();
        Set<String> seenCategories = new HashSet<>();
        for (ImportCategory c : cats) {
            if (c == null || ImportTexts.blank(c.id()) || !seenCategories.add(c.id())) {
                run.todo(c == null ? "" : ImportTexts.nz(c.id()), "category", "CATEGORY_ID_INVALID");
                continue;
            }
            List<ImportProduct> members = new ArrayList<>();
            for (String pid : ImportTexts.list(c.items())) {
                ImportProduct p = byId.get(pid);
                if (p == null) {
                    run.todo(c.id(), "category", "CATEGORY_ITEM_UNKNOWN", pid);
                } else if (placed.add(pid)) {
                    members.add(p);
                }
            }
            CategoryImporter.CategoryOutcome outcome =
                    categoryImporter.importCategory(run, c, members, existing.get(c.id()));
            int sort = 0;
            for (ImportProduct p : members) {
                sort++;
                if (outcome == null) {
                    run.todo(ImportTexts.nz(p.ref()), "category", "CATEGORY_SKIPPED", c.id());
                } else {
                    listingImporter.importProduct(run, p, outcome, sort);
                }
            }
        }
        for (ImportProduct p : byId.values()) {
            if (!placed.contains(p.id())) {
                run.todo(ImportTexts.nz(p.ref()), "category", "PRODUCT_NO_CATEGORY");
            }
        }
    }
}
